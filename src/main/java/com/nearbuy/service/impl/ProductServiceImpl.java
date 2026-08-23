package com.nearbuy.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.nearbuy.dto.Result;
import com.nearbuy.entity.Product;
import com.nearbuy.mapper.ProductMapper;
import com.nearbuy.service.IProductService;
import com.nearbuy.utils.SystemConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 商品服务实现类
 */
@Slf4j
@Service
public class ProductServiceImpl extends ServiceImpl<ProductMapper, Product> implements IProductService {

    @Override
    public Result queryByShop(Long shopId, Integer current) {
        if (shopId == null) {
            return Result.fail("店铺id不能为空");
        }
        // 只查上架商品，走联合索引 idx_shop_status(shop_id, status)
        Page<Product> page = lambdaQuery()
                .eq(Product::getShopId, shopId)
                .eq(Product::getStatus, 1)
                .orderByDesc(Product::getCreateTime)
                .page(new Page<>(current, SystemConstants.DEFAULT_PAGE_SIZE));
        return Result.ok(page.getRecords());
    }

    @Override
    public Result queryById(Long id) {
        Product product = lambdaQuery()
                .eq(Product::getId, id)
                .eq(Product::getStatus, 1)
                .one();
        if (product == null) {
            return Result.fail("商品不存在或已下架");
        }
        return Result.ok(product);
    }

    @Override
    public Result queryByCategory(String category, Integer current) {
        Page<Product> page = lambdaQuery()
                .eq(Product::getCategory, category)
                .eq(Product::getStatus, 1)
                .orderByDesc(Product::getCreateTime)
                .page(new Page<>(current, SystemConstants.DEFAULT_PAGE_SIZE));
        return Result.ok(page.getRecords());
    }

    @Override
    public boolean deductStock(Long productId, Integer quantity) {
        // 条件更新：商品仍在售且 stock >= quantity 才扣减，数据库层面防止超卖和下架商品成交
        return lambdaUpdate()
                .setSql("stock = stock - " + quantity)
                .eq(Product::getId, productId)
                .eq(Product::getStatus, 1)
                .ge(Product::getStock, quantity)
                .update();
    }

    @Override
    public boolean restoreStock(Long productId, Integer quantity) {
        return lambdaUpdate()
                .setSql("stock = stock + " + quantity)
                .eq(Product::getId, productId)
                .update();
    }

}
