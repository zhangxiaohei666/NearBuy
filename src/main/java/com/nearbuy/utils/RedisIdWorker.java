package com.nearbuy.utils;

import io.lettuce.core.ScriptOutputType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

@Component
public class RedisIdWorker {

    private static final long BEGIN_TIMESTAMP = 1767225600 ;

   /* public static void main(String[] args) {
        LocalDateTime dateTime = LocalDateTime.of(2026, 1, 1, 0, 0, 0);
        long l = dateTime.toEpochSecond(ZoneOffset.UTC);
        System.out.println(l);
    }
*/
//
//    包裹 try-catch
//    选中代码 Ctrl + Alt + T 选择 try/catch
//    生成构造函数
//    Alt + Insert 选择 Constructor
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    public RedisIdWorker(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public long setId(String keyPrefix){
        LocalDateTime now = LocalDateTime.now();
        long l = now.toEpochSecond(ZoneOffset.UTC);

        long timestamp = l - BEGIN_TIMESTAMP;

        String date = now.format(DateTimeFormatter.ofPattern("yyyy:MM:dd"));
        Long increment = stringRedisTemplate.opsForValue().increment("icr" + keyPrefix + ":" + date);

        return timestamp << 32 | increment;//等于timestamp * 2的32次方 + increment
    }
}
