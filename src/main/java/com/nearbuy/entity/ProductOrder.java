package com.nearbuy.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 商品订单主表实体（与券订单 tb_voucher_order 完全独立）
 *
 * 设计说明：
 * - 主键由 RedisIdWorker 生成（IdType.INPUT），避免自增主键规律暴露
 * - total_amount 为下单时价格快照，防止商家改价影响已下单订单
 * - 状态机五态：1未支付 2已支付 3已送达 4已取消 5退款中 6已退款
 */
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_product_order")
public class ProductOrder implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 主键（RedisIdWorker 生成）
     */
    @TableId(value = "id", type = IdType.INPUT)
    private Long id;

    /**
     * 下单用户id
     */
    private Long userId;

    /**
     * 店铺id
     */
    private Long shopId;

    /**
     * 订单总金额，单位分（下单时快照）
     */
    private Long totalAmount;

    /**
     * 订单状态 1未支付 2已支付 3已送达 4已取消 5退款中 6已退款
     */
    private Integer status;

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

    /**
     * 下单时间
     */
    private LocalDateTime createTime;

    /**
     * 支付时间
     */
    private LocalDateTime payTime;

    /**
     * 送达时间
     */
    private LocalDateTime deliverTime;

    /**
     * 退款时间
     */
    private LocalDateTime refundTime;

    /**
     * 更新时间
     */
    private LocalDateTime updateTime;

    /**
     * 订单明细（非表字段，仅查订单详情时组装返回）
     */
    @TableField(exist = false)
    private List<OrderItem> items;

}
