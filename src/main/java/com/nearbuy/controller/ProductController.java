package com.nearbuy.controller;

import com.nearbuy.dto.Result;
import com.nearbuy.service.IProductService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * 商品控制器
 */
@RestController
@RequestMapping("/product")
public class ProductController {

    @Resource
    public IProductService productService;

    /**
     * 分页查询某店铺的上架商品
     * @param shopId 店铺id
     * @param current 页码
     * @return 商品列表
     */
    @GetMapping("/shop/{shopId}")
    public Result queryByShop(
            @PathVariable("shopId") Long shopId,
            @RequestParam(value = "current", defaultValue = "1") Integer current) {
        return productService.queryByShop(shopId, current);
    }

    /**
     * 查询商品详情
     * @param id 商品id
     * @return 商品详情
     */
    @GetMapping("/{id}")
    public Result queryById(@PathVariable("id") Long id) {
        return productService.queryById(id);
    }

    /**
     * 按分类分页查询上架商品
     * @param category 分类
     * @param current 页码
     * @return 商品列表
     */
    @GetMapping("/of/category")
    public Result queryByCategory(
            @RequestParam("category") String category,
            @RequestParam(value = "current", defaultValue = "1") Integer current) {
        return productService.queryByCategory(category, current);
    }

}
