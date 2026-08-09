package com.nearbuy;

import cn.hutool.core.lang.UUID;
import cn.hutool.core.util.NumberUtil;
import com.nearbuy.service.impl.ShopServiceImpl;
import com.nearbuy.utils.RedisIdWorker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SpringBootTest
class NearBuyApplicationTests {

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private RedisIdWorker redisIdWorker;
    @Autowired
    private ShopServiceImpl shopService;

    @Test
    void test(){
        shopService.saveShopToRedis(1l,10l);
    }

    private ExecutorService es = Executors.newFixedThreadPool(500);
    @Test
    void testSetId() throws InterruptedException {
        CountDownLatch countDownLatch = new CountDownLatch(300);
        Runnable task = () ->{
            for (int i = 0; i < 100; i++) {
                long id = redisIdWorker.setId("order");
                System.out.println("ID" + id);
            }
            countDownLatch.countDown();
        };
        long begin = System.currentTimeMillis();
        for (int i = 0; i < 300; i++) {
            es.submit(task);
        }
        countDownLatch.await();
        long end = System.currentTimeMillis();
        System.out.println("time = "+(end - begin));
    }


}
