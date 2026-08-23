package com.nearbuy.service.impl;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.nearbuy.config.RabbitMQConfig;
import com.nearbuy.dto.Result;
import com.nearbuy.dto.UserDTO;
import com.nearbuy.entity.VoucherOrder;
import com.nearbuy.mapper.VoucherOrderMapper;
import com.nearbuy.mq.OrderClosePublisher;
import com.nearbuy.service.ISeckillVoucherService;
import com.nearbuy.service.IVoucherOrderService;
import com.nearbuy.utils.RedisIdWorker;
import com.nearbuy.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.aop.framework.AopContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 优惠券订单服务实现类 - 秒杀订单处理
 *
 * 核心功能：
 * 1. 秒杀优惠券下单（高并发场景）
 * 2. 基于RabbitMQ的异步订单处理
 * 3. 分布式锁保证一人一单
 * 4. Lua脚本保证库存扣减和下单判断的原子性
 *
 * 解决的并发问题：
 * - 超卖问题：通过Lua脚本原子扣减库存
 * - 重复下单：通过Redis Set记录已下单用户 + 分布式锁
 * - 高并发性能：异步队列处理，降低数据库压力
 * - 消息可靠性：发送确认(ConfirmCallback) + 手动ACK + 死信队列
 *
 * @since 2021-12-22
 */
@Service
@Slf4j
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    /** 秒杀优惠券服务，用于库存管理 */
    @Autowired
    private ISeckillVoucherService iSeckillVoucherService;

    /** Redis ID生成器，用于生成分布式唯一订单ID */
    @Autowired
    private RedisIdWorker redisIdWorker;

    /** String类型Redis模板，用于Redis操作 */
    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    /** Redisson客户端，用于分布式锁实现 */
    @Resource
    private RedissonClient redissonClient;

    /** RabbitMQ模板，用于发送订单消息 */
    @Autowired
    private RabbitTemplate rabbitTemplate;

    /** RabbitMQ配置，用于注册待确认订单（发送确认失败时的补偿依据） */
    @Autowired
    private RabbitMQConfig rabbitMQConfig;

    /** 关单延时消息发布器 */
    @Autowired
    private OrderClosePublisher orderClosePublisher;

    /**
     * Lua脚本加载 - 用于秒杀下单的原子操作
     * 脚本位置：resources/seckill.lua
     * 功能：在Redis中原子执行库存校验、一人一单校验和库存扣减，防止超卖和重复下单
     * 注意：消息发送已移至Java端（Lua无法直接发送RabbitMQ消息）
     */
    private static final DefaultRedisScript<Long> SECKILL_LUA;
    static {
        SECKILL_LUA = new DefaultRedisScript<>();
        SECKILL_LUA.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_LUA.setResultType(Long.class);
    }

    /**
     * 秒杀优惠券下单（入口方法）
     *
     * 工作流程：
     * 1. 准备Lua脚本需要的参数（库存key、订单key）
     * 2. 获取当前用户ID，生成分布式唯一订单ID
     * 3. 执行Lua脚本（原子操作）：检查库存、检查一人一单、扣减库存、记录用户
     * 4. Lua成功后在Java端发送订单消息到RabbitMQ
     * 5. 消息发送异常时回滚Redis状态（ConfirmCallback兜底未确认场景）
     * 6. 返回订单ID给用户
     *
     * @param voucherId 优惠券ID
     * @return 秒杀结果，成功返回订单ID
     */
    @Override
    public Result seckillVoucher(Long voucherId) {

        List<String> keys = new ArrayList<>();
        keys.add("seckill:stock:" + voucherId);  // KEY[1] - 库存
        keys.add("seckill:order:" + voucherId);  // KEY[2] - 订单集合

        UserDTO use = UserHolder.getUser();
        long orderId = redisIdWorker.setId("order");

        Long result = stringRedisTemplate.execute(SECKILL_LUA,
                keys,
                use.getId().toString(), voucherId.toString(), String.valueOf(orderId)
        );

        int r = result.intValue();
        if (r != 0) {
            return Result.fail(r == 1 ? "库存不足" : "不能重复下单");
        }

        // Lua脚本成功后，构建订单并发送到RabbitMQ
        try {
            sendOrderMessage(orderId, use.getId(), voucherId);
        } catch (Exception e) {
            // 发送代码本身抛异常（如连接断开）：立即回滚Redis状态
            log.error("发送订单消息异常，回滚Redis状态，orderId: {}", orderId, e);
            rollbackRedisState(voucherId, use.getId());
            return Result.fail("下单失败，请重试");
        }

        log.info("订单已加入队列，orderId: {}, userId: {}", orderId, use.getId());
        return Result.ok(orderId);
    }

    /**
     * 发送订单消息到RabbitMQ
     * 携带CorrelationData：id为订单号；发送前在RabbitMQConfig的待确认订单表中注册订单JSON，
     * 供ConfirmCallback确认失败时按orderId取出并回滚Redis状态
     * （替代已弃用的CorrelationData.setReturnedMessage方案）
     *
     * @param orderId   订单ID
     * @param userId    用户ID
     * @param voucherId 优惠券ID
     */
    private void sendOrderMessage(long orderId, Long userId, Long voucherId) {
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(orderId);
        voucherOrder.setUserId(userId);
        voucherOrder.setVoucherId(voucherId);

        String orderJson = JSONUtil.toJsonStr(voucherOrder);

        CorrelationData correlationData = new CorrelationData(String.valueOf(orderId));
        // 注册待确认订单，确认失败回调中可按orderId取出订单JSON做补偿
        rabbitMQConfig.registerPendingOrder(correlationData.getId(), orderJson);

        rabbitTemplate.convertAndSend(
                RabbitMQConfig.ORDER_EXCHANGE,
                RabbitMQConfig.ORDER_ROUTING_KEY,
                orderJson,
                correlationData
        );
    }

    /**
     * 补偿回滚Redis状态：库存+1、移除用户下单记录
     *
     * @param voucherId 优惠券ID
     * @param userId    用户ID
     */
    private void rollbackRedisState(Long voucherId, Long userId) {
        stringRedisTemplate.opsForValue().increment("seckill:stock:" + voucherId);
        stringRedisTemplate.opsForSet().remove("seckill:order:" + voucherId, userId.toString());
    }

    /**
     * 处理单个订单 - 由RabbitMQ消费者调用
     *
     * 工作流程：
     * 1. 根据userId+voucherId获取分布式锁（券级粒度，防止同一用户并发重复消费同一条消息，
     *    同时不阻塞同一用户抢购不同券）
     * 2. 获取锁成功则经AOP代理调用creatVoucherOrder（保证事务生效）
     * 3. 抢锁失败或创建订单异常向上抛出，由消费者重试，重试耗尽nack进死信队列，绝不静默丢单
     * 4. finally块中释放锁
     *
     * @param take 订单对象
     */
    @Override
    public void handleVoucherOrder(VoucherOrder take) {
        Long userId = take.getUserId();
        // 锁粒度细化到券级：同一用户抢不同券互不阻塞，只防同一条消息的并发重复消费
        RLock simpleRedisLock = redissonClient.getLock("order:" + userId + ":" + take.getVoucherId());

        boolean tryLock = false;
        try {
            tryLock = simpleRedisLock.tryLock(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("获取分布式锁异常", e);
            throw new RuntimeException("获取分布式锁异常", e);
        }

        if (!tryLock) {
            // 抢锁失败只是临时状态，不能静默return（会被消费者ACK导致丢单），
            // 抛异常触发消费者重试，重试耗尽进死信队列人工排查
            log.warn("获取分布式锁失败，稍后重试，userId: {}, voucherId: {}", userId, take.getVoucherId());
            throw new RuntimeException("获取分布式锁失败，userId: " + userId);
        }

        try {
            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
            proxy.creatVoucherOrder(take);
            log.info("订单创建成功，orderId: {}", take.getId());
        } finally {
            simpleRedisLock.unlock();
        }
    }

    /**
     * 创建优惠券订单（事务方法）
     *
     * 工作流程：
     * 1. 一人一单兜底校验：查询数据库确认用户未购买过该优惠券
     * 2. 扣减库存：使用乐观锁(gt stock>0)更新秒杀券表库存
     * 3. 创建订单：保存订单到数据库
     *
     * 注意：此方法通过AOP代理调用，确保事务生效
     *
     * @param voucherOrder 订单对象
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void creatVoucherOrder(VoucherOrder voucherOrder) {
        // 1. 一人一单兜底校验（防止极端情况重复下单）
        Long userId = voucherOrder.getUserId();
        Long voucherId = voucherOrder.getVoucherId();
        long count = query().eq("user_id", userId).eq("voucher_id", voucherId).count();
        if (count > 0) {
            log.error("用户{}已经购买过该优惠券", userId);
            return;
        }

        // 2. 扣减秒杀券表库存，乐观锁防止超卖
        boolean success = iSeckillVoucherService.update()
                .setSql("stock = stock - 1")
                .eq("voucher_id", voucherId)
                .gt("stock", 0)
                .update();

        if (!success) {
            log.error("优惠券{}库存扣减失败，库存不足", voucherId);
            return;
        }

        // 3. 创建订单（显式设置未支付状态，支付模块依赖该状态判断可支付）
        voucherOrder.setStatus(1);
        try {
            save(voucherOrder);
        } catch (DuplicateKeyException e) {
            // 唯一索引uk_user_voucher兜底：极端并发竞态下的重复插入，
            // 属于预期内的幂等场景，手动标记回滚（撤销已执行的库存扣减）后正常返回，
            // 避免抛异常被消费者误判为失败而重试进死信队列
            log.warn("一人一单唯一索引拦截，幂等跳过，userId: {}, voucherId: {}", userId, voucherId);
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return;
        }
        log.info("订单创建成功，orderId: {}", voucherOrder.getId());

        // 4. 发送关单延时消息，15分钟未支付自动关闭并归还Redis预扣库存
        orderClosePublisher.sendCloseDelayMessage(voucherOrder.getId(), 1);
    }

    /**
     * 超时关单（事务方法）
     *
     * 工作流程：
     * 1. 条件更新订单 未支付->已取消，已支付/已核销的订单不受影响
     * 2. 关单成功则归还Redis预扣库存并移除一人一单标记，用户可重新抢购
     *
     * @param orderId 订单id
     * @return true 实际执行了关单，false 订单无需关闭
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean closeIfUnpaid(Long orderId) {
        VoucherOrder order = getById(orderId);
        if (order == null) {
            return false;
        }
        boolean closed = lambdaUpdate()
                .eq(VoucherOrder::getId, orderId)
                .eq(VoucherOrder::getStatus, 1)
                .set(VoucherOrder::getStatus, 4)
                .update();
        if (closed) {
            // 归还Redis预扣的库存和一人一单标记
            rollbackRedisState(order.getVoucherId(), order.getUserId());
            log.info("券订单超时关闭，orderId: {}, voucherId: {}", orderId, order.getVoucherId());
        }
        return closed;
    }

}
