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
 * 商品实体（挂在店铺下，通过 shop_id 关联）
 *
 * 设计说明：
 * - price 单位为分，与券的 pay_value 规范一致
 * - 查询某店铺上架商品走联合索引 idx_shop_status(shop_id, status)
 */
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_product")
public class Product implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 主键
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 所属店铺id
     */
    private Long shopId;

    /**
     * 商品名称
     */
    private String name;

    /**
     * 副标题
     */
    private String subTitle;

    /**
     * 价格，单位分
     */
    private Long price;

    /**
     * 库存
     */
    private Integer stock;

    /**
     * 分类（美食/饮品/甜点/KTV等）
     */
    private String category;

    /**
     * 图片URL，逗号分隔
     */
    private String images;

    /**
     * 状态 1上架 0下架
     */
    private Integer status;

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    private LocalDateTime updateTime;

}
