package com.nearbuy.mq;

import cn.hutool.json.JSONUtil;
import com.nearbuy.config.RabbitMQConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.annotation.Resource;
import java.util.HashMap;
import java.util.Map;

/**
 * 关单延时消息发布器
 *
 * 消息体：{"orderId": xxx, "orderType": 1或2}
 * 发送到延时队列睡15分钟，TTL到期后自动转发到关单队列由 OrderCloseListener 消费。
 *
 * 注意：
 * 1. 不携带 CorrelationData —— RabbitMQConfig 的 ConfirmCallback 是秒杀消息专用的
 *    Redis补偿通道，关单消息丢失最坏后果只是订单不自动关闭（可手动取消），不需要补偿回滚
 * 2. 事务提交后才真正发送，避免事务回滚但消息已发出产生孤儿消息；
 *    提交后发送失败不回滚订单（也回滚不了），最坏后果是订单不自动关闭，可手动取消兜底
 */
@Slf4j
@Component
public class OrderClosePublisher {

    @Resource
    private RabbitTemplate rabbitTemplate;

    /**
     * 发送关单延时消息
     *
     * @param orderId   订单id
     * @param orderType 订单类型 1券订单 2商品订单
     */
    public void sendCloseDelayMessage(Long orderId, Integer orderType) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // 有事务：注册到事务提交后发送，避免回滚后残留孤儿消息
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    doSend(orderId, orderType);
                }
            });
            return;
        }
        doSend(orderId, orderType);
    }

    private void doSend(Long orderId, Integer orderType) {
        try {
            Map<String, Object> msg = new HashMap<>();
            msg.put("orderId", orderId);
            msg.put("orderType", orderType);
            // 直接发到延时队列，TTL由队列声明控制，消息在15分钟后自动转入关单队列
            rabbitTemplate.convertAndSend(RabbitMQConfig.ORDER_DELAY_QUEUE, JSONUtil.toJsonStr(msg));
            log.info("已发送关单延时消息，orderId: {}, orderType: {}, {}分钟后检查",
                    orderId, orderType, RabbitMQConfig.ORDER_CLOSE_TTL_MILLIS / 60000);
        } catch (Exception e) {
            // 事务已提交，发送失败不能回滚：订单保持未支付，可手动取消兜底
            log.error("关单延时消息发送失败，订单将不会自动关闭，orderId: {}, orderType: {}", orderId, orderType, e);
        }
    }

}
