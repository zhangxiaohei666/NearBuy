package com.nearbuy.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.nearbuy.dto.OrderCreateDTO;
import com.nearbuy.dto.Result;
import com.nearbuy.entity.ProductOrder;

/**
 * 商品订单服务
 */
public interface IProductOrderService extends IService<ProductOrder> {

    /**
     * 领取下单幂等token（进结算页时调用，每个结算页独立一份，多开页面可并存，消费时校验归属）
     *
     * @return token
     */
    Result getOrderToken();

    /**
     * 下单（扣库存 + 服务端取价生成价格快照）
     * 库存不足等失败场景抛 RuntimeException 以回滚事务，由 Controller 捕获转 Result.fail
     *
     * @param dto 下单请求
     * @return 订单id
     */
    Result createOrder(OrderCreateDTO dto);

    /**
     * 取消订单（仅未支付状态可取消，成功后回补库存）
     *
     * @param orderId 订单id
     * @return 操作结果
     */
    Result cancelOrder(Long orderId);

    /**
     * 确认送达（已支付 -> 已送达）
     *
     * @param orderId 订单id
     * @return 操作结果
     */
    Result deliverOrder(Long orderId);

    /**
     * 分页查询当前用户的订单（走联合索引 idx_user_status）
     *
     * @param status  订单状态，可为 null 表示查全部
     * @param current 页码
     * @return 订单列表
     */
    Result queryMyOrders(Integer status, Integer current);

    /**
     * 查询订单详情（含明细）
     *
     * @param orderId 订单id
     * @return 订单详情
     */
    Result queryOrderDetail(Long orderId);

    /**
     * 支付成功后更新订单状态（未支付 -> 已支付，条件更新保证幂等）
     * 供支付模块调用
     *
     * @param orderId 订单id
     * @return true 状态更新成功，false 订单已不是未支付状态
     */
    boolean paySuccess(Long orderId);

    /**
     * 发起退款（已支付 -> 退款中，条件更新）
     * 供支付模块调用
     *
     * @param orderId 订单id
     * @return true 状态更新成功
     */
    boolean startRefund(Long orderId);

    /**
     * 退款完成（退款中 -> 已退款，记录退款时间）
     * 供支付模块调用
     *
     * @param orderId 订单id
     * @return true 状态更新成功
     */
    boolean refundSuccess(Long orderId);

    /**
     * 超时关单（未支付 -> 已取消，条件更新 + 回补库存）
     * 由关单延时消息消费者调用，已支付/已取消的订单不会被关闭
     *
     * @param orderId 订单id
     * @return true 实际执行了关单，false 订单无需关闭
     */
    boolean closeIfUnpaid(Long orderId);

}
