package com.nearbuy.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 统一支付记录实体（券订单与商品订单共用，order_type 区分）
 *
 * 设计说明：
 * - 支付与订单分离，订单表只管生命周期状态，本表只管钱的流转，便于对账
 * - uk_order(order_id, order_type) 唯一索引兜底防重复支付记录
 * - trade_no 存第三方支付流水号，模拟支付阶段为模拟网关返回的号
 */
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_payment_record")
public class PaymentRecord implements Serializable {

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
     * 订单类型 1券订单 2商品订单
     */
    private Integer orderType;

    /**
     * 用户id
     */
    private Long userId;

    /**
     * 支付方式 1：余额支付；2：支付宝；3：微信
     */
    private Integer payType;

    /**
     * 支付金额，单位分
     */
    private Long payValue;

    /**
     * 第三方支付流水号
     */
    private String tradeNo;

    /**
     * 支付记录状态 0待支付 1已支付 2已退款
     */
    private Integer status;

    /**
     * 支付完成时间
     */
    private LocalDateTime payTime;

    /**
     * 支付宝异步通知时间（真实支付时记录，便于对账）
     */
    private LocalDateTime notifyTime;

    /**
     * 对账状态 0未对账 1已对平 2有差异
     */
    private Integer reconcileStatus;

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

}
