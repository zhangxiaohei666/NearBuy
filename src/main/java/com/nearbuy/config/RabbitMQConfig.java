package com.nearbuy.config;

import cn.hutool.json.JSONUtil;
import com.nearbuy.entity.VoucherOrder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.amqp.RabbitProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.retry.backoff.ExponentialBackOffPolicy;
import org.springframework.retry.policy.SimpleRetryPolicy;
import org.springframework.retry.support.RetryTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * RabbitMQ配置类 - 秒杀订单消息队列
 *
 * 队列结构：
 * seckill.order.exchange --(seckill.order)--> seckill.order.queue
 *                                              | 消费失败重试耗尽后
 *                                              v (x-dead-letter-exchange)
 * seckill.order.dlx.exchange --(seckill.order.dlx)--> seckill.order.dlx.queue
 *
 * 可靠性配置：
 * 1. ConfirmCallback：消息未到达交换机时，从待确认订单表取出订单JSON，回滚Redis中的库存和用户下单记录
 * 2. ReturnsCallback：消息无法路由到队列时，同样回滚Redis状态
 * 3. 生产者发送重试：RetryTemplate包裹convertAndSend，发送异常（如连接断开）自动重试，重试耗尽才抛异常触发回滚
 * 注：CorrelationData.setReturnedMessage已弃用，改用pendingOrders本地表关联消息与补偿数据
 */
@Slf4j
@Configuration
public class RabbitMQConfig {

    /** 订单业务交换机、队列、路由键 */
    public static final String ORDER_EXCHANGE = "seckill.order.exchange";
    public static final String ORDER_QUEUE = "seckill.order.queue";
    public static final String ORDER_ROUTING_KEY = "seckill.order";

    /** 死信交换机、队列、路由键 */
    public static final String DLX_EXCHANGE = "seckill.order.dlx.exchange";
    public static final String DLX_QUEUE = "seckill.order.dlx.queue";
    public static final String DLX_ROUTING_KEY = "seckill.order.dlx";

    /** 关单延时队列三件套（独立于秒杀死信链路）：
     * 消息先进延时队列（无消费者），TTL 到期后按死信参数转发到关单交换机 -> 关单队列 */
    public static final String ORDER_DELAY_QUEUE = "order.delay.queue";
    public static final String ORDER_CLOSE_EXCHANGE = "order.close.exchange";
    public static final String ORDER_CLOSE_QUEUE = "order.close.queue";
    public static final String ORDER_CLOSE_ROUTING_KEY = "order.close";

    /** 未支付订单自动关单时长：15分钟 */
    public static final int ORDER_CLOSE_TTL_MILLIS = 15 * 60 * 1000;

    /** 支付宝异步通知解耦队列三件套：
     * notify 接口验签后把通知参数丢进队列"快进快出"，由消费端慢慢处理订单状态流转，
     * 避免回调处理耗时导致支付宝判定超时重推 */
    public static final String PAY_CALLBACK_EXCHANGE = "pay.callback.exchange";
    public static final String PAY_CALLBACK_QUEUE = "pay.callback.queue";
    public static final String PAY_CALLBACK_ROUTING_KEY = "pay.callback";

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    /** RabbitMQ配置属性，用于读取spring.rabbitmq.template.retry.*重试参数 */
    @Autowired
    private RabbitProperties rabbitProperties;

    /**
     * 待确认订单表：orderId -> 订单JSON
     * 发送消息前注册，确认成功(ack)后移除；确认失败(nack)时取出订单JSON做Redis补偿回滚。
     * 替代已弃用的CorrelationData.setReturnedMessage方案
     */
    private final Map<String, String> pendingOrders = new ConcurrentHashMap<>();

    /**
     * 注册待确认订单，发送消息前调用
     *
     * @param orderId   订单ID（同时作为CorrelationData的关联id）
     * @param orderJson 订单JSON
     */
    public void registerPendingOrder(String orderId, String orderJson) {
        pendingOrders.put(orderId, orderJson);
    }

    @Bean
    public DirectExchange orderExchange() {
        return new DirectExchange(ORDER_EXCHANGE, true, false);
    }

    @Bean
    public Queue orderQueue() {
        // 绑定死信参数：消息被拒绝且不重回队列时，投递到死信交换机
        return QueueBuilder.durable(ORDER_QUEUE)
                .withArgument("x-dead-letter-exchange", DLX_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", DLX_ROUTING_KEY)
                .build();
    }

    @Bean
    public Binding orderBinding() {
        return BindingBuilder.bind(orderQueue()).to(orderExchange()).with(ORDER_ROUTING_KEY);
    }

    @Bean
    public DirectExchange dlxExchange() {
        return new DirectExchange(DLX_EXCHANGE, true, false);
    }

    @Bean
    public Queue dlxQueue() {
        return QueueBuilder.durable(DLX_QUEUE).build();
    }

    @Bean
    public Binding dlxBinding() {
        return BindingBuilder.bind(dlxQueue()).to(dlxExchange()).with(DLX_ROUTING_KEY);
    }

    // ==================== 关单延时队列（TTL + 死信转发，无需 delay 插件） ====================

    /**
     * 延时队列：只负责让消息"睡"15分钟，无消费者。
     * TTL 到期后消息变死信，按 x-dead-letter-* 参数转发到关单交换机
     */
    @Bean
    public Queue orderDelayQueue() {
        return QueueBuilder.durable(ORDER_DELAY_QUEUE)
                .withArgument("x-message-ttl", ORDER_CLOSE_TTL_MILLIS)
                .withArgument("x-dead-letter-exchange", ORDER_CLOSE_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", ORDER_CLOSE_ROUTING_KEY)
                .build();
    }

    @Bean
    public DirectExchange orderCloseExchange() {
        return new DirectExchange(ORDER_CLOSE_EXCHANGE, true, false);
    }

    @Bean
    public Queue orderCloseQueue() {
        return QueueBuilder.durable(ORDER_CLOSE_QUEUE).build();
    }

    @Bean
    public Binding orderCloseBinding() {
        return BindingBuilder.bind(orderCloseQueue()).to(orderCloseExchange()).with(ORDER_CLOSE_ROUTING_KEY);
    }

    // ==================== 支付宝支付回调解耦队列 ====================

    @Bean
    public DirectExchange payCallbackExchange() {
        return new DirectExchange(PAY_CALLBACK_EXCHANGE, true, false);
    }

    @Bean
    public Queue payCallbackQueue() {
        return QueueBuilder.durable(PAY_CALLBACK_QUEUE).build();
    }

    @Bean
    public Binding payCallbackBinding() {
        return BindingBuilder.bind(payCallbackQueue()).to(payCallbackExchange()).with(PAY_CALLBACK_ROUTING_KEY);
    }

    /**
     * 自定义RabbitTemplate，注册发送确认回调和发送重试
     * 发送失败或消息未到达交换机/队列时，回滚Redis状态（库存+1、移除用户下单记录），
     * 避免出现"Redis已扣库存但订单消息丢失"的不一致
     *
     * 注意：自定义RabbitTemplate Bean会跳过Spring Boot的自动装配，
     * yaml中的spring.rabbitmq.template.retry.*不会自动生效，需在此手动装配RetryTemplate
     */
    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory) {
        RabbitTemplate rabbitTemplate = new RabbitTemplate(connectionFactory);

        // 生产者发送重试：读取spring.rabbitmq.template.retry.*配置
        RabbitProperties.Retry retry = rabbitProperties.getTemplate().getRetry();
        if (retry.isEnabled()) {
            RetryTemplate retryTemplate = new RetryTemplate();
            // 最大尝试次数（含首次发送）
            retryTemplate.setRetryPolicy(new SimpleRetryPolicy(retry.getMaxAttempts()));
            // 指数退避：初始间隔 * 倍增系数递增，不超过最大间隔
            ExponentialBackOffPolicy backOffPolicy = new ExponentialBackOffPolicy();
            backOffPolicy.setInitialInterval(retry.getInitialInterval().toMillis());
            backOffPolicy.setMultiplier(retry.getMultiplier());
            backOffPolicy.setMaxInterval(retry.getMaxInterval().toMillis());
            retryTemplate.setBackOffPolicy(backOffPolicy);
            rabbitTemplate.setRetryTemplate(retryTemplate);
            log.info("已开启生产者发送重试：maxAttempts={}, initialInterval={}ms, multiplier={}",
                    retry.getMaxAttempts(), retry.getInitialInterval().toMillis(), retry.getMultiplier());
        }

        // 消息是否到达交换机的确认回调
        rabbitTemplate.setConfirmCallback((correlationData, ack, cause) -> {
            if (correlationData == null) {
                return;
            }
            String orderId = correlationData.getId();
            if (ack) {
                // 确认成功，清理待确认记录
                pendingOrders.remove(orderId);
                log.info("订单消息成功到达交换机，orderId: {}", orderId);
                return;
            }
            log.error("订单消息未到达交换机，orderId: {}，原因：{}", orderId, cause);
            // 确认失败，从待确认表取出订单JSON做补偿回滚
            String body = pendingOrders.remove(orderId);
            if (body != null) {
                rollbackRedisState(body);
            }
        });

        // 消息到达交换机但无法路由到队列时的退回回调
        rabbitTemplate.setReturnsCallback(returned -> {
            String body = new String(returned.getMessage().getBody(), StandardCharsets.UTF_8);
            log.error("订单消息无法路由到队列，被退回，replyText: {}，消息体: {}",
                    returned.getReplyText(), body);
            rollbackRedisState(body);
        });

        return rabbitTemplate;
    }

    /**
     * 补偿回滚：还原Lua脚本在Redis中做的扣库存和记录用户操作
     *
     * @param orderJson 订单JSON（发送前已注册到待确认订单表）
     */
    private void rollbackRedisState(String orderJson) {
        try {
            VoucherOrder order = JSONUtil.toBean(orderJson, VoucherOrder.class);
            // 同步清理待确认记录（ack路径未清理时兜底）
            pendingOrders.remove(String.valueOf(order.getId()));
            stringRedisTemplate.opsForValue().increment("seckill:stock:" + order.getVoucherId());
            stringRedisTemplate.opsForSet().remove("seckill:order:" + order.getVoucherId(),
                    order.getUserId().toString());
            log.error("已回滚Redis状态，orderId: {}, userId: {}, voucherId: {}",
                    order.getId(), order.getUserId(), order.getVoucherId());
        } catch (Exception e) {
            log.error("回滚Redis状态失败，消息体: {}", orderJson, e);
        }
    }
}
