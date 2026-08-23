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

    /**
     * 超时关单（未支付 -> 已取消，条件更新 + 归还Redis预扣库存和一人一单标记）
     * 由关单延时消息消费者调用
     *
     * @param orderId 订单id
     * @return true 实际执行了关单，false 订单无需关闭
     */
    boolean closeIfUnpaid(Long orderId);

}
