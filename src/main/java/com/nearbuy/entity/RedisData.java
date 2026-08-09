package com.nearbuy.entity;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class RedisData{//泛型擦除特

    private LocalDateTime expireTime;
    private Object data;

}
