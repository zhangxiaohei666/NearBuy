package com.nearbuy.listener;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.nearbuy.config.RabbitMQConfig;
import com.nearbuy.service.IPaymentService;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 支付宝支付回调消费者
 *
 * notify 接口验签后"快进快出"，真正的订单状态流转在这里异步完成。
 * 消息体：{"outTradeNo": "2-8801", "tradeNo": "...", "tradeStatus": "TRADE_SUCCESS", "totalAmount": "58.00"}
 *
 * 幂等保障：processPaidNotify 内部全部使用前置状态条件更新，
 * 支付宝重推/消息重复投递都只会有一个赢家；消费异常 nack 不重回队列，
 * 避免坏消息无限重投，兜底靠支付宝重推策略和主动查单
 */
@Slf4j
@Component
public class PayCallbackListener {

    @Resource
    private IPaymentService paymentService;

    @RabbitListener(queues = RabbitMQConfig.PAY_CALLBACK_QUEUE)
    public void onMessage(Message message, Channel channel) throws IOException {
        long deliveryTag = message.getMessageProperties().getDeliveryTag();
        String json = new String(message.getBody(), StandardCharsets.UTF_8);

        String outTradeNo;
        String tradeNo;
        String tradeStatus;
        String totalAmount;
        try {
            JSONObject obj = JSONUtil.parseObj(json);
            outTradeNo = obj.getStr("outTradeNo");
            tradeNo = obj.getStr("tradeNo");
            tradeStatus = obj.getStr("tradeStatus");
            totalAmount = obj.getStr("totalAmount");
        } catch (Exception e) {
            log.error("支付回调消息解析失败，直接确认丢弃，消息体: {}", json, e);
            channel.basicAck(deliveryTag, false);
            return;
        }

        try {
            paymentService.processPaidNotify(outTradeNo, tradeNo, tradeStatus, totalAmount);
            channel.basicAck(deliveryTag, false);
        } catch (Exception e) {
            // 处理异常：拒绝且不重回队列，避免坏消息无限重投；漏掉的支付由主动查单兜底
            log.error("支付回调处理异常，outTradeNo: {}", outTradeNo, e);
            channel.basicNack(deliveryTag, false, false);
        }
    }
}
