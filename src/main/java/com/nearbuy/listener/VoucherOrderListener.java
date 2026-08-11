package com.nearbuy.listener;

import cn.hutool.json.JSONUtil;
import com.nearbuy.config.RabbitMQConfig;
import com.nearbuy.entity.VoucherOrder;
import com.nearbuy.service.IVoucherOrderService;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 秒杀订单消息消费者 - 基于RabbitMQ手动ACK
 *
 * 消费流程：
 * 1. 从seckill.order.queue接收订单消息
 * 2. 调用Service处理订单（分布式锁+事务落库），最多本地重试3次
 * 3. 处理成功：basicAck确认，消息从队列删除
 * 4. 重试耗尽仍失败：basicNack且不重回队列，消息按队列配置进入死信队列
 *
 * 可靠性保证：
 * - 手动ACK：消费者崩溃时未确认的消息会由Broker重新投递，不会丢单
 * - 死信队列：坏消息不会无限阻塞正常消费，转入死信队列人工排查
 */
@Slf4j
@Component
public class VoucherOrderListener {

    /** 消费失败本地最大重试次数 */
    private static final int MAX_RETRY_TIMES = 3;

    @Autowired
    private IVoucherOrderService voucherOrderService;

    /**
     * 消费秒杀订单消息
     *
     * @param message 原始消息（包含消息体与属性）
     * @param channel 通道，用于手动ACK/NACK
     */
    @RabbitListener(queues = RabbitMQConfig.ORDER_QUEUE)
    public void onMessage(Message message, Channel channel) throws IOException {
        long deliveryTag = message.getMessageProperties().getDeliveryTag();
        String json = new String(message.getBody(), StandardCharsets.UTF_8);

        VoucherOrder voucherOrder;
        try {
            voucherOrder = JSONUtil.toBean(json, VoucherOrder.class);
        } catch (Exception e) {
            // 消息体格式错误，重试也无意义，直接进死信队列
            log.error("订单消息解析失败，直接投入死信队列，消息体: {}", json, e);
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        // 本地重试3次
        for (int attempt = 1; attempt <= MAX_RETRY_TIMES; attempt++) {
            try {
                voucherOrderService.handleVoucherOrder(voucherOrder);
                // 处理成功，手动确认
                channel.basicAck(deliveryTag, false);
                log.info("订单消息消费成功，orderId: {}", voucherOrder.getId());
                return;
            } catch (Exception e) {
                log.error("订单处理失败，第{}次尝试，orderId: {}", attempt, voucherOrder.getId(), e);
                if (attempt < MAX_RETRY_TIMES) {
                    try {
                        // 递增等待后重试
                        Thread.sleep(100L * attempt);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }

        // 重试耗尽：拒绝消息且不重回队列，由死信交换机转入死信队列
        channel.basicNack(deliveryTag, false, false);
        log.error("订单消息重试{}次后仍失败，已投入死信队列，orderId: {}",
                MAX_RETRY_TIMES, voucherOrder.getId());
    }

    /**
     * 死信队列监听 - 记录日志供人工排查
     * 进入死信队列的消息说明多次处理失败，需要人工介入
     */
    @RabbitListener(queues = RabbitMQConfig.DLX_QUEUE)
    public void onDeadLetterMessage(Message message, Channel channel) throws IOException {
        long deliveryTag = message.getMessageProperties().getDeliveryTag();
        String json = new String(message.getBody(), StandardCharsets.UTF_8);
        log.error("收到死信消息，请人工排查处理，消息体: {}", json);
        // 记录后确认，避免死信队列无限堆积
        channel.basicAck(deliveryTag, false);
    }
}
