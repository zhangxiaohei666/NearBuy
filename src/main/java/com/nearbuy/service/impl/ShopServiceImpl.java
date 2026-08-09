package com.nearbuy.service.impl;

import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.nearbuy.dto.Result;
import com.nearbuy.entity.RedisData;
import com.nearbuy.entity.Shop;
import com.nearbuy.mapper.ShopMapper;
import com.nearbuy.service.IShopService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.nearbuy.utils.RedisConstants.*;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @since 2021-12-22
 */
@Service
@Slf4j
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {

    @Autowired
    private StringRedisTemplate stringRedisTemplate;
    
    /**
     * 根据ID查询店铺信息（入口方法）
     * 提供三种缓存策略实现：
     * 1. queryByIdWithPassThrough - 缓存空值解决缓存穿透问题
     * 2. queryByIdWithMutex - 使用互斥锁解决缓存击穿问题（当前使用）
     * 3. queryByIdWithLogicalExpire - 使用逻辑过期解决缓存击穿问题
     * 
     * 缓存穿透：查询不存在的数据，导致每次请求都打到数据库
     * 缓存击穿：热点key过期瞬间，大量请求同时打到数据库
     * 缓存雪崩：大量key同时过期，导致数据库压力骤增
     * 
     * @param id 店铺ID
     * @return 包含店铺信息的Result对象
     */
    @Override
    public Result queryById(Long id) {
        Shop shop = queryByIdWithMutex(id);

        if (shop == null){
            return Result.fail("店铺不存在");
        }

        return Result.ok(shop);
    }

    // 线程池用于异步重建缓存，避免阻塞主线程
    private static final ExecutorService CACHE_REBUILD_EXECUTOR = Executors.newFixedThreadPool(10);

    /**
     * 使用逻辑过期策略查询店铺信息（解决缓存击穿问题）
     * 
     * 工作原理：
     * 1. 从Redis获取缓存数据
     * 2. 缓存未命中返回null
     * 3. 缓存命中则反序列化并检查逻辑过期时间
     * 4. 未过期直接返回缓存数据
     * 5. 已过期则获取分布式锁，成功则异步重建缓存，失败则返回旧数据
     * 
     * 解决的问题：缓存击穿（热点key过期时大量请求打到数据库）
     * 优点：不会阻塞线程，用户始终能获取数据（可能是旧数据）
     * 缺点：存在数据不一致的时间窗口
     * 适用场景：对数据一致性要求不高，但要求高可用的场景
     * 
     * @param id 店铺ID
     * @return 店铺信息对象
     */
    private Shop queryByIdWithLogicalExpire(Long id){

        //查询redis中是否有，有直接return
        String shopJson = stringRedisTemplate.opsForValue().get(CACHE_SHOP_KEY + id);

        if(StrUtil.isBlank(shopJson)){
            return null;
        }

        //,命中，json反序列化为bean
        RedisData redisData = JSONUtil.toBean(shopJson, RedisData.class);
        JSONObject data = (JSONObject) redisData.getData();
        Shop shop = JSONUtil.toBean(data, Shop.class);
        LocalDateTime expireTime = redisData.getExpireTime();


        //判断是否过期

        if (expireTime.isAfter(LocalDateTime.now())) {
            //没过期
            log.info("逻辑缓存没有过期，直接从缓存返回");
            return shop;
        }

        //获取互斥锁

        String lockKey = LOCK_SHOP_KEY + id;
        boolean isLock = tryLock(lockKey);
        //判断获取锁是否成功 ，创建线程池

        if(isLock){
            CACHE_REBUILD_EXECUTOR.submit(() ->{
                try {
                    long time = 120;
                    log.info("逻辑缓存过期，创一个新线程，来给缓存存新数据,过期时间：{}s",time);
                    saveShopToRedis(id,time);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    tryUnlock(lockKey);
                }
            });
        }

        log.info("返回旧数据");
        return shop;
    }

    /**
     * 使用互斥锁策略查询店铺信息（解决缓存击穿问题）
     * 
     * 工作原理：
     * 1. 从Redis获取缓存数据
     * 2. 缓存命中直接返回
     * 3. 缓存为空字符串（数据库无此数据）返回null
     * 4. 缓存为null（未命中）则尝试获取分布式锁
     * 5. 获取锁失败则递归重试（等待其他线程重建缓存）
     * 6. 获取锁成功则查询数据库并设置缓存
     * 7. finally块中释放锁
     * 
     * 解决的问题：缓存击穿（热点key过期时大量请求打到数据库）
     * 优点：保证数据一致性，不会出现并发查询数据库的问题
     * 缺点：线程可能阻塞等待，性能相对较低
     * 适用场景：对数据一致性要求高的场景
     * 
     * @param id 店铺ID
     * @return 店铺信息对象
     */
    private Shop queryByIdWithMutex(Long id){
        //查询redis中是否有，有直接return
        String shopJson = stringRedisTemplate.opsForValue().get(CACHE_SHOP_KEY + id);

        if(StrUtil.isNotBlank(shopJson)){
            log.info("缓存中有，直接返回");
            Shop shop = JSONUtil.toBean(shopJson, Shop.class);
            return shop;
        }

        //命中空字符串，也就是数据库查不到值时
        if (shopJson != null) {
            return null;
        }

        //这里是shopJson为null时
        String lockKey = LOCK_SHOP_KEY+id;
        //获取互斥锁
        //判断获取成功与否
        //失败，循环等待
        try {
            if (!tryLock(lockKey)) {
                Thread.sleep(50);
                log.info("从数据库中查询，并上锁");
                return queryByIdWithMutex(id);
            }
            //成功，调用数据库，加入缓存
            return getShop(id);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        } finally {
            //释放锁
            tryUnlock(lockKey);
        }
    }


    /**
     * 使用缓存空值策略查询店铺信息（解决缓存穿透问题）
     * 
     * 工作原理：
     * 1. 从Redis获取缓存数据
     * 2. 缓存命中且不为空字符串，反序列化后返回
     * 3. 缓存为空字符串，说明数据库也无此数据，返回null
     * 4. 缓存为null（未命中）则查询数据库并缓存结果（包括null值）
     * 
     * 解决的问题：缓存穿透（查询不存在的数据导致请求直达数据库）
     * 解决方法：即使数据库中没有该数据，也缓存空字符串
     * 优点：实现简单，有效防止恶意查询不存在的数据
     * 缺点：需要额外存储空间缓存空值
     * 
     * @param id 店铺ID
     * @return 店铺信息对象
     */
    private Shop queryByIdWithPassThrough(Long id){

        //查询redis中是否有，有直接return
        String shopJson = stringRedisTemplate.opsForValue().get(CACHE_SHOP_KEY + id);

        if(StrUtil.isNotBlank(shopJson)){
            Shop shop = JSONUtil.toBean(shopJson, Shop.class);
            return shop;
        }

        if (shopJson != null) {
            return null;
        }

        return getShop(id);
    }


    /**
     * 将店铺信息保存到Redis中（用于逻辑过期策略的缓存重建）
     * 
     * 工作流程：
     * 1. 从数据库查询店铺信息
     * 2. 封装成RedisData对象，包含数据和逻辑过期时间
     * 3. 序列化后存入Redis（不设置Redis TTL，通过逻辑过期时间控制）
     * 
     * 注意：此方法用于异步重建缓存，不设置Redis的物理过期时间
     * 过期判断通过RedisData中的expireTime字段进行逻辑判断
     * 
     * @param id 店铺ID
     * @param expireTime 逻辑过期时间（秒）
     */
    public void saveShopToRedis(Long id, long expireTime){
        Shop shop = getById(id);

        //封装过期时间
        RedisData redisData = new RedisData();
        redisData.setData(shop);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(expireTime));

        stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY+id,JSONUtil.toJsonStr(redisData));
    }
    /**
     * 从数据库查询店铺信息并设置缓存
     * 
     * 工作流程：
     * 1. 根据ID从数据库查询店铺信息
     * 2. 查询结果为null：缓存空字符串（防穿透），设置较短TTL（CACHE_NULL_TTL）
     * 3. 查询结果不为null：序列化店铺信息并缓存，设置正常TTL（CACHE_SHOP_TTL）
     * 
     * 解决的问题：
     * - 缓存穿透：通过缓存空字符串防止重复查询不存在的数据
     * - 缓存雪崩：通过设置TTL避免所有缓存同时失效
     * 
     * @param id 店铺ID
     * @return 店铺信息对象，数据库中不存在时返回null
     */
    private Shop getShop(Long id) {
        Shop shop = getById(id);

        if (shop == null) {
            stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY+id,"",CACHE_NULL_TTL, TimeUnit.MINUTES);
            return null;
        }

        String value = JSONUtil.toJsonStr(shop);
        stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY+id,value,CACHE_SHOP_TTL, TimeUnit.MINUTES);

        return shop;
    }

    /**
     * 尝试获取分布式锁
     * 
     * 实现原理：使用Redis的SETNX（SET if Not eXists）命令
     * - 当key不存在时设置成功，返回true
     * - 当key已存在时设置失败，返回false
     * - 同时设置过期时间防止死锁
     * 
     * 解决的问题：
     * - 分布式环境下的并发控制
     * - 防止多个线程同时执行临界区代码
     * - 通过TTL防止死锁（即使未正常释放锁，也会自动过期）
     * 
     * @param lockKey 锁的key
     * @return true-获取成功，false-获取失败
     */
    private boolean tryLock(String lockKey){
        Boolean aBoolean = stringRedisTemplate.opsForValue().setIfAbsent(lockKey, "1", LOCK_SHOP_TTL, TimeUnit.MINUTES);
        return BooleanUtil.isTrue(aBoolean);
    }

    /**
     * 释放分布式锁
     * 
     * 实现原理：删除Redis中的锁key
     * 注意：应该在finally块中调用，确保锁一定会被释放
     * 
     * @param lockKey 锁的key
     */
    private void tryUnlock(String lockKey){
        Boolean delete = stringRedisTemplate.delete(lockKey);
    }

    /**
     * 更新店铺信息
     * 
     * 工作流程：
     * 1. 验证店铺ID不为空
     * 2. 更新数据库中的店铺信息（@Transactional保证事务）
     * 3. 删除Redis中的缓存（保证下次查询获取最新数据）
     * 
     * 解决的问题：缓存与数据库数据一致性问题
     * 采用的策略：Cache Aside Pattern（旁路缓存模式）
     * - 先更新数据库
     * - 再删除缓存（不是更新缓存）
     * 
     * 为什么删除而不是更新缓存？
     * 1. 如果更新缓存时计算复杂，删除更简单高效
     * 2. 避免并发更新导致的数据不一致问题
     * 3. 遵循"懒加载"原则，等下次查询时再缓存
     * 
     * @param shop 包含更新信息的Shop对象
     * @return 操作结果
     */
    @Override
    @Transactional
    public Result update(Shop shop) {
        //更新数据库
        Long id = shop.getId();
        if (id == null){
            return Result.fail("店铺id不能为空");
        }

        updateById(shop);

        //删除缓存
        stringRedisTemplate.delete(CACHE_SHOP_KEY + id);

        return Result.ok();
    }
}
