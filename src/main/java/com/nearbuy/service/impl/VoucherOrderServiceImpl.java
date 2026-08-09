package com.nearbuy.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.nearbuy.dto.Result;
import com.nearbuy.dto.UserDTO;
import com.nearbuy.entity.VoucherOrder;
import com.nearbuy.mapper.VoucherOrderMapper;
import com.nearbuy.service.ISeckillVoucherService;
import com.nearbuy.service.IVoucherOrderService;
import com.nearbuy.utils.RedisIdWorker;
import com.nearbuy.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.aop.framework.AopContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.annotation.Resource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 优惠券订单服务实现类 - 秒杀订单处理
 * 
 * 核心功能：
 * 1. 秒杀优惠券下单（高并发场景）
 * 2. 基于Redis Stream的异步订单处理
 * 3. 分布式锁保证一人一单
 * 4. Lua脚本保证库存扣减和下单的原子性
 * 
 * 解决的并发问题：
 * - 超卖问题：通过Lua脚本原子扣减库存
 * - 重复下单：通过Redis Set记录已下单用户 + 分布式锁
 * - 高并发性能：异步队列处理，降低数据库压力
 * - 消息可靠性：Stream消费组 + ACK机制 + pending list处理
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


    /**
     * Lua脚本加载 - 用于秒杀下单的原子操作
     * 脚本位置：resources/seckill.lua
     * 功能：在Redis中原子执行库存扣减和下单判断，防止超卖和重复下单
     */
    private static final DefaultRedisScript<Long> SECKILL_LUA;
    static {
        SECKILL_LUA = new DefaultRedisScript<>();
        SECKILL_LUA.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_LUA.setResultType(Long.class);
    }

    /**
     * 秒杀订单处理线程池 - 单线程执行
     * 使用单线程的原因：
     * 1. 保证订单顺序处理
     * 2. 避免多线程并发写入数据库
     * 3. 配合Redis Stream实现异步下单
     */
    private static final ExecutorService SECKILL_ORDER_EXECUTOR = Executors.newSingleThreadExecutor();

    /**
     * 初始化方法 - 应用启动时启动订单处理线程
     * @PostConstruct：在Bean初始化完成后执行
     * 功能：启动VoucherOrderHandler线程，持续监听Redis Stream中的订单消息
     */
    @PostConstruct
    private void init(){
        SECKILL_ORDER_EXECUTOR.submit(new VoucherOrderHandler());
    }

    /**
     * 销毁方法 - 应用关闭时优雅关闭线程池
     * @PreDestroy：在Bean销毁前执行
     * 功能：关闭订单处理线程池，确保正在处理的任务完成
     */
    @PreDestroy
    public void destroy(){
        SECKILL_ORDER_EXECUTOR.shutdown();
    }

    /**
     * 订单处理线程 - 基于Redis Stream实现
     * 
     * 工作原理：
     * 1. 使用消费者组(g1, c1)从stream.order队列读取订单消息
     * 2. 阻塞等待2秒，每次读取1条消息
     * 3. 从lastConsumed位置开始读取（未消费的消息）
     * 4. 解析消息为VoucherOrder对象
     * 5. 调用handleVoucherOrder处理订单
     * 6. 发送ACK确认消息已处理
     * 7. 异常时处理pending list（未确认的消息）
     * 
     * 解决的问题：
     * - 异步处理：用户请求立即返回，后台异步创建订单
     * - 削峰填谷：高并发请求排队处理，保护数据库
     * - 消息可靠性：消费组+ACK机制保证消息不丢失
     * 
     * Redis命令对应：XREADGROUP GROUP g1 c1 COUNT 1 BLOCK 2000 STREAMS stream.order >
     */
    private class VoucherOrderHandler implements Runnable{
        String queueName = "stream.order";
        @Override
        public void run() {
            while (true){
                try {//从redis,stream,消息队列里获取订单信息XREADGROUJP GROUP g1 c1 COUNT 1 BLOCK 2000 STREAMS steams.order
                    List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
                            Consumer.from("g1", "c1"),
                            StreamReadOptions.empty().count(1).block(Duration.ofSeconds(2)),
                            StreamOffset.create(queueName, ReadOffset.lastConsumed())
                    );
                    if(list == null || list.isEmpty()){
                        continue;
                    }

                    MapRecord<String, Object, Object> record = list.get(0);
                    Map<Object, Object> values = record.getValue();
                    VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(values, new VoucherOrder(), true);
                    //添加订单
                    handleVoucherOrder(voucherOrder);
                    stringRedisTemplate.opsForStream().acknowledge(queueName, "g1", record.getId());
                } catch (Exception e) {
                    log.error("订单处理线程被中断", e);
                    handlePendingList();
                }
            }
        }
    }

        /**
         * 处理Pending List - 处理未确认的异常订单
         * 
         * 触发场景：
         * 当VoucherOrderHandler处理订单异常时调用
         * 
         * 工作原理：
         * 1. 从stream.order的pending list中读取未ACK的消息
         * 2. 从起始位置(0)开始读取，确保处理所有未确认消息
         * 3. 不设置阻塞时间，立即返回
         * 4. 成功处理后发送ACK确认
         * 5. 异常时等待20ms后重试
         * 6. 直到pending list为空才退出
         * 
         * 解决的问题：
         * - 消息丢失：异常订单不会丢失，会从pending list重新处理
         * - 故障恢复：服务重启后能继续处理未完成的订单
         * 
         * Redis命令对应：XREADGROUP GROUP g1 c1 COUNT 1 STREAMS stream.order 0
         */
        private void handlePendingList() {
            String queueName = "stream.order";
            while (true){
                try {//从redis,stream,消息队列里获取订单信息XREADGROUJP GROUP g1 c1 COUNT 1 STREAMS steams.order 0
                    List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
                            Consumer.from("g1", "c1"),
                            StreamReadOptions.empty().count(1),
                            StreamOffset.create(queueName, ReadOffset.from("0"))
                    );
                    if(list == null || list.isEmpty()){
                        break;//如果获取失败，说明没有异常
                    }
                    //解析消息中的订单信息
                    MapRecord<String, Object, Object> record = list.get(0);
                    Map<Object, Object> values = record.getValue();
                    VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(values, new VoucherOrder(), true);
                   //获取成功，可以下单
                    handleVoucherOrder(voucherOrder);
                    stringRedisTemplate.opsForStream().acknowledge(queueName, "g1", record.getId());
                    } catch (Exception e) {
                    log.error("处理pending list订单异常", e);
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ex) {
                        throw new RuntimeException(ex);
                    }
                }
            }
        }

    /**
     * 处理单个订单 - 创建订单到数据库
     * 
     * 工作流程：
     * 1. 根据userId获取分布式锁（防止同一用户并发下单）
     * 2. 尝试获取锁，等待时间1秒
     * 3. 获取锁失败说明用户正在下单，拒绝重复下单
     * 4. 获取锁成功则调用creatVoucherOrder创建订单
     * 5. finally块中释放锁
     * 
     * 解决的问题：
     * - 一人一单：通过分布式锁保证同一用户只能同时创建一个订单
     * - 并发安全：分布式锁确保多线程环境下订单创建的安全性
     * 
     * @param take 订单对象
     */
    private void handleVoucherOrder(VoucherOrder take) {
        Long userId = take.getUserId();
        RLock simpleRedisLock = redissonClient.getLock("order:" + userId);

        boolean tryLock = false;
        try {
            tryLock = simpleRedisLock.tryLock(1,TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            log.error("获取分布式锁异常", e);
            return;
        }

        if (!tryLock) {
            log.error("不能重复下单，userId: {}", userId);
            return;
        }

        try {
            proxy.creatVoucherOrder(take);
            log.info("订单创建成功，orderId: {}", take.getId());
        } catch (Exception e) {
            log.error("创建订单失败，orderId: {}", take.getId(), e);
        } finally {
            simpleRedisLock.unlock();
        }
    }

    /** Spring AOP代理对象，用于调用带事务的方法 */
    private IVoucherOrderService proxy;

        /**
         * 秒杀优惠券下单（入口方法）
         * 
         * 工作流程：
         * 1. 准备Lua脚本需要的参数（库存key、订单key）
         * 2. 获取当前用户ID
         * 3. 生成分布式唯一订单ID
         * 4. 执行Lua脚本（原子操作）：
         *    - 检查库存是否充足
         *    - 检查用户是否已下单（一人一单）
         *    - 扣减库存
         *    - 记录已下单用户
         *    - 将订单信息写入Redis Stream
         * 5. 根据Lua脚本返回结果判断是否成功
         * 6. 获取AOP代理对象（用于后续事务调用）
         * 7. 返回订单ID给用户
         * 
         * 解决的问题：
         * - 超卖：Lua脚本原子扣减库存，保证库存不为负
         * - 重复下单：Redis Set记录已下单用户，Lua脚本中原子判断
         * - 高并发：所有判断和扣减在Redis中完成，性能极高
         * - 异步处理：订单写入Stream，后台异步创建数据库订单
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
            proxy = (IVoucherOrderService) AopContext.currentProxy();
            log.info("订单已加入队列，orderId: {}, userId: {}", orderId, use.getId());

            return Result.ok(orderId);

        }

    /**
     * 创建优惠券订单（事务方法）
     * 
     * 工作流程：
     * 1. 一人一单兜底校验：查询数据库确认用户未购买过该优惠券
     * 2. 扣减库存：使用乐观锁(gt stock>0)更新秒杀券表库存
     * 3. 创建订单：保存订单到数据库
     * 
     * 关键点：
     * - @Transactional(rollbackFor = Exception.class)：任何异常都回滚
     * - 乐观锁防止超卖：.gt("stock", 0) 保证库存扣减时仍大于0
     * - 一人一单双重保障：Redis中判断 + 数据库中兜底校验
     * 
     * 注意：此方法通过AOP代理调用，确保事务生效
     * 
     * @param voucherOrder 订单对象
     */
    @Transactional(rollbackFor = Exception.class)
    public void creatVoucherOrder(VoucherOrder voucherOrder) {
        // 1. 一人一单兜底校验（建议恢复，防止极端情况重复下单）
        Long userId = voucherOrder.getUserId();
        Long voucherId = voucherOrder.getVoucherId();
        long count = query().eq("user_id", userId).eq("voucher_id", voucherId).count();
        if (count > 0) {
            log.error("用户{}已经购买过该优惠券", userId);
            return;
        }

        // 2. 【关键修复】正确扣减优惠券表的库存，不再操作订单表
        boolean success = iSeckillVoucherService.update()
                .setSql("stock = stock - 1")
                .eq("voucher_id", voucherId)
                .gt("stock", 0) // 乐观锁，防止超卖
                .update();

        if (!success) {
            log.error("优惠券{}库存扣减失败，库存不足", voucherId);
            return;
        }

        // 3. 正确创建订单（操作订单表）
        save(voucherOrder);
        log.info("订单创建成功，orderId: {}", voucherOrder.getId());
    }

}
