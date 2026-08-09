package com.nearbuy.service.impl;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.nearbuy.dto.Result;
import com.nearbuy.entity.ShopType;
import com.nearbuy.mapper.ShopTypeMapper;
import com.nearbuy.service.IShopTypeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.nearbuy.utils.RedisConstants.CACHE_SHOP_KEY;
import static com.nearbuy.utils.RedisConstants.CACHE_SHOP_TTL;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @since 2021-12-22
 */
@Service
@Slf4j
public class ShopTypeServiceImpl extends ServiceImpl<ShopTypeMapper, ShopType> implements IShopTypeService {

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

//    @Override
//    public Result typeList() {
//        //定义一个key
//        String key = CACHE_SHOP_KEY + "typeList";
//
//        //通过key在redis中找数据
//        List<String> stringList = stringRedisTemplate.opsForList().range(key, 0, -1);
//
//        //有数据，返回result
//        if (stringList != null && !stringList.isEmpty()) {
//            List<ShopType> shopTypeList = stringList.stream()
//                    .map(json -> JSONUtil.toBean(json, ShopType.class))
//                    .collect(Collectors.toList());
//            return Result.ok(shopTypeList);
//        }
//
//        //无数据，在数据库中找
//        List<ShopType> shopTypeList = this.query()
//                .orderByAsc("sort")
//                .list();
//
//        //有数据，添加到redis中，并返回
//        if (shopTypeList != null && !shopTypeList.isEmpty()) {
//            // 将对象转换为JSON字符串并存入Redis List
//            List<String> jsonList = shopTypeList.stream()
//                    .map(JSONUtil::toJsonStr)
//                    .collect(Collectors.toList());
//
//            // 存入Redis List
//            stringRedisTemplate.opsForList().rightPushAll(key, jsonList);
//            // 设置过期时间
//            stringRedisTemplate.expire(key, CACHE_SHOP_TTL, TimeUnit.MINUTES);
//
//            return Result.ok(shopTypeList);
//        }
//
//        //无数据，返回错误
//        return Result.fail("店铺类型不存在");
//
//
//    }

    @Override
    //没有传参数，不用做缓存穿透
    public Result typeList() {
        //定义一个key
        String key = CACHE_SHOP_KEY + "typeMap";

        //通过key在redis中找数据（使用Hash结构）
      List<Object> values = stringRedisTemplate.opsForHash().values(key);

        //有数据，返回result
        if (values != null && !values.isEmpty()) {
            log.info("有数据，返回result");
            List<ShopType> shopTypeList = values.stream()
                    .map(json -> JSONUtil.toBean(json.toString(), ShopType.class))
                    .collect(Collectors.toList());
            return Result.ok(shopTypeList);
        }

        //无数据，在数据库中找
        log.info("无数据，在数据库中找");
        List<ShopType> shopTypeList = this.query()
                .orderByAsc("sort")
                .list();

        //有数据，添加到redis中，并返回
        if (shopTypeList != null && !shopTypeList.isEmpty()) {
            // 将对象转换为JSON字符串并存入Redis Hash
            Map<String, String> shopTypeMap = new HashMap<>();
            for (ShopType shopType : shopTypeList) {
                // 使用店铺类型ID作为hashKey，JSON字符串作为value
                shopTypeMap.put(shopType.getId().toString(), JSONUtil.toJsonStr(shopType));
            }

            // 存入Redis Hash
//            stringRedisTemplate.opsForHash().putAll(key, shopTypeMap);
            stringRedisTemplate.<String,String>opsForHash().putAll(key,shopTypeMap);
            // 设置过期时间
            stringRedisTemplate.expire(key, CACHE_SHOP_TTL, TimeUnit.MINUTES);

            return Result.ok(shopTypeList);
        }

        //无数据，返回错误
        return Result.fail("店铺类型不存在");
    }
}
