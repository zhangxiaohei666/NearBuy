package com.nearbuy.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.io.Serializable;

/**
 * 订单明细实体（一个订单可买多件商品）
 *
 * 设计说明：
 * - product_name 与 price 存下单时刻快照，商家后续改名/改价不影响历史订单
 * - 主表存订单级信息（总额、状态），明细表存商品级信息，查列表只查主表
 */
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_order_item")
public class OrderItem implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 主键
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 订单id
     */
    private Long orderId;

    /**
     * 商品id
     */
    private Long productId;

    /**
     * 商品名快照
     */
    private String productName;

    /**
     * 成交单价快照，单位分
     */
    private Long price;

    /**
     * 数量
     */
    private Integer quantity;

}
