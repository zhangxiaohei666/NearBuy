package com.nearbuy.service.impl;

import com.nearbuy.entity.SeckillVoucher;
import com.nearbuy.mapper.SeckillVoucherMapper;
import com.nearbuy.service.ISeckillVoucherService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

/**
 * <p>
 * 秒杀优惠券表，与优惠券是一对一关系 服务实现
 * </p>
 *
 * @since 2022-01-04
 */
@Service
public class SeckillVoucherServiceImpl extends ServiceImpl<SeckillVoucherMapper, SeckillVoucher> implements ISeckillVoucherService {

}
