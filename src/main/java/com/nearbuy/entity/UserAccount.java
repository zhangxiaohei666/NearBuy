package com.nearbuy.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.io.Serializable;

/**
 * 支付专用用户账户实体（映射 tb_user 表，仅声明余额相关字段）
 *
 * 设计说明：
 * - 与现有 User.java 同表共存，MyBatis-Plus 按实体声明的字段生成 SQL，
 *   通过本实体执行的 UPDATE 只触碰 balance 列，与登录等现有逻辑互不干扰
 * - 余额单位为分（1000000 = 10000 元），建表默认值保证人人有余额
 */
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_user")
public class UserAccount implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 用户id（tb_user 主键）
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 账户余额，单位分
     */
    private Long balance;

}
