package com.nearbuy.service;

import com.nearbuy.dto.Result;
import com.nearbuy.entity.VoucherOrder;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * <p>
 *  服务
 * </p>
 *
 * @since 2021-12-22
 */
public interface IVoucherOrderService extends IService<VoucherOrder> {

    Result seckillVoucher(Long voucherId);
    void creatVoucherOrder(VoucherOrder voucherOrder);

    /**
     * 处理单个订单（分布式锁保证一人一单，内部经代理调用事务方法）
     * 由RabbitMQ消费者调用
     *
     * @param take 订单对象
     */
    void handleVoucherOrder(VoucherOrder take);

}
