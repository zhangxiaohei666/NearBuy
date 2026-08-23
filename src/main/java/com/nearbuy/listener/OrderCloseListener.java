package com.nearbuy.listener;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.nearbuy.config.RabbitMQConfig;
import com.nearbuy.service.IProductOrderService;
import com.nearbuy.service.IVoucherOrderService;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 关单消息消费者
 *
 * 只信数据库状态：消息15分钟后到达时订单可能已被支付/已取消，
 * 关单动作全部用"前置状态=未支付"的条件更新，天然幂等，不会误关已支付订单
 */
@Slf4j
@Component
public class OrderCloseListener {

    private static final int ORDER_TYPE_VOUCHER = 1;
    private static final int ORDER_TYPE_PRODUCT = 2;

    @Resource
    private IProductOrderService productOrderService;

    @Resource
    private IVoucherOrderService voucherOrderService;

    @RabbitListener(queues = RabbitMQConfig.ORDER_CLOSE_QUEUE)
    public void onMessage(Message message, Channel channel) throws IOException {
        long deliveryTag = message.getMessageProperties().getDeliveryTag();
        String json = new String(message.getBody(), StandardCharsets.UTF_8);

        Long orderId;
        Integer orderType;
        try {
            JSONObject obj = JSONUtil.parseObj(json);
            orderId = obj.getLong("orderId");
            orderType = obj.getInt("orderType");
        } catch (Exception e) {
            log.error("关单消息解析失败，直接确认丢弃，消息体: {}", json, e);
            channel.basicAck(deliveryTag, false);
            return;
        }

        try {
            if (orderType == ORDER_TYPE_PRODUCT) {
                boolean closed = productOrderService.closeIfUnpaid(orderId);
                log.info("商品订单关单检查，orderId: {}, 是否关闭: {}", orderId, closed);
            } else if (orderType == ORDER_TYPE_VOUCHER) {
                boolean closed = voucherOrderService.closeIfUnpaid(orderId);
                log.info("券订单关单检查，orderId: {}, 是否关闭: {}", orderId, closed);
            } else {
                log.error("未知订单类型，丢弃消息: {}", json);
            }
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            // 处理异常：拒绝且不重回队列（关单失败可由用户手动取消兜底，避免无限重投）
            log.error("关单处理异常，orderId: {}, orderType: {}", orderId, orderType, e);
            channel.basicNack(deliveryTag, false, false);
        }
    }

}
