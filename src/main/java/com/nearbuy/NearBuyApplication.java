package com.nearbuy;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.EnableAspectJAutoProxy;

@EnableAspectJAutoProxy(exposeProxy = true)

@MapperScan("com.nearbuy.mapper")
@SpringBootApplication
public class NearBuyApplication {

    public static void main(String[] args) {
        SpringApplication.run(NearBuyApplication.class, args);
    }

}
