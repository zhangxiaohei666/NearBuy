package com.nearbuy.dto;

import lombok.Data;

import java.util.List;

/**
 * 商品下单请求体
 *
 * 约束：同一订单内所有商品必须属于同一店铺（外卖场景一单一店）
 */
@Data
public class OrderCreateDTO {

    /**
     * 幂等token，进结算页时调 GET /product-order/token 领取，提交时带上防重复下单
     */
    private String token;

    /**
     * 商品清单（商品id + 数量）
     */
    private List<OrderItemDTO> items;

    /**
     * 配送地址
     */
    private String address;

    /**
     * 联系电话
     */
    private String contactPhone;

    /**
     * 订单备注
     */
    private String remark;

    @Data
    public static class OrderItemDTO {

        /**
         * 商品id
         */
        private Long productId;

        /**
         * 数量
         */
        private Integer quantity;
    }

}
