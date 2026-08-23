package com.nearbuy.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.nearbuy.dto.Result;
import com.nearbuy.entity.Product;

/**
 * 商品服务
 */
public interface IProductService extends IService<Product> {

    /**
     * 分页查询某店铺的上架商品（走联合索引 idx_shop_status）
     *
     * @param shopId  店铺id
     * @param current 页码
     * @return 商品列表
     */
    Result queryByShop(Long shopId, Integer current);

    /**
     * 查询商品详情（仅返回上架商品）
     *
     * @param id 商品id
     * @return 商品详情
     */
    Result queryById(Long id);

    /**
     * 按分类分页查询上架商品
     *
     * @param category 分类
     * @param current  页码
     * @return 商品列表
     */
    Result queryByCategory(String category, Integer current);

    /**
     * 扣减库存（条件更新防止超卖：stock >= quantity 才扣）
     *
     * @param productId 商品id
     * @param quantity  数量
     * @return true 扣减成功，false 库存不足或商品不存在
     */
    boolean deductStock(Long productId, Integer quantity);

    /**
     * 回补库存（订单取消/退款时调用）
     *
     * @param productId 商品id
     * @param quantity  数量
     * @return true 回补成功
     */
    boolean restoreStock(Long productId, Integer quantity);

}
