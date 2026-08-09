package com.nearbuy.utils;

import cn.hutool.core.lang.UUID;
import cn.hutool.core.util.StrUtil;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.PathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.Collections;
import java.util.concurrent.TimeUnit;

public class SimpleRedisLock implements lLock{

    private StringRedisTemplate stringRedisTemplate;
    private String name;

    public SimpleRedisLock(StringRedisTemplate stringRedisTemplate, String name) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.name = name;
    }

    private static final String KEY_PREFIX = "lock:";
    private static final String ID_PREFIX = UUID.randomUUID().toString(true) + "-";
    private static final DefaultRedisScript<Long> UNLOCK_LUA;//ctrl shift u    ctrl h
    static {
        UNLOCK_LUA = new DefaultRedisScript<>();
        UNLOCK_LUA.setLocation(new ClassPathResource("unlock.lua"));//ctrl p
        UNLOCK_LUA.setResultType(Long.class);
    }
    

    @Override
    public boolean tryLock(long timeoutSec) {
        String threadId =ID_PREFIX + Thread.currentThread().getId();

        Boolean success = stringRedisTemplate.opsForValue()
                .setIfAbsent(KEY_PREFIX + name ,threadId + "",timeoutSec, TimeUnit.SECONDS);

        return Boolean.TRUE.equals(success);
    }

//    @Override
//    public void unLock() {
//        String threadId =ID_PREFIX + Thread.currentThread().getId();
//
//        String value = stringRedisTemplate.opsForValue().get(KEY_PREFIX + name);
//
//        if (StrUtil.isBlank(value)) {
//            return ;
//        }
//
//        if (value.equals(threadId + "")){
//            stringRedisTemplate.delete(KEY_PREFIX + name);
//        }
//
//    }

    @Override
    public void unLock() {

        stringRedisTemplate.execute(UNLOCK_LUA
                , Collections.singletonList(KEY_PREFIX + name)
                ,ID_PREFIX + Thread.currentThread().getId());

    }
}
