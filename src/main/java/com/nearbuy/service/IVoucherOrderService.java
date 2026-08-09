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

}
