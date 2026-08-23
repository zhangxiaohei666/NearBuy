package com.nearbuy.service;

import com.nearbuy.dto.Result;

/**
 * 统一支付服务（同时支持券订单 orderType=1 和商品订单 orderType=2）
 *
 * 订单与支付分离：订单表管生命周期状态，支付记录表管钱的流转
 */
public interface IPaymentService {

    /**
     * 余额支付（先条件更新订单 1->2，成功后再扣余额，防止"钱扣了订单已被关单"）
     *
     * @param orderId   订单id
     * @param orderType 订单类型 1券订单 2商品订单
     * @return 支付结果
     */
    Result payByBalance(Long orderId, Integer orderType);

    /**
     * 模拟第三方支付下单（支付宝 payType=2 / 微信 payType=3）
     * 创建待支付记录并返回模拟收银台信息
     *
     * @param orderId   订单id
     * @param orderType 订单类型
     * @param payType   支付方式 2支付宝 3微信
     * @return 模拟收银台信息（含 tradeNo）
     */
    Result mockThirdPartyPay(Long orderId, Integer orderType, Integer payType);

    /**
     * 模拟支付回调（模拟网关通知支付成功）
     * 回调天然可能重复投递，必须幂等处理
     *
     * @param orderId   订单id
     * @param orderType 订单类型
     * @param tradeNo   支付流水号
     * @return 回调处理结果
     */
    Result mockCallback(Long orderId, Integer orderType, String tradeNo);

    /**
     * 真实支付宝下单（电脑网站支付 alipay.trade.page.pay）
     * 创建待支付记录并返回支付宝唤起表单 HTML，前端拿到后渲染并自动提交跳转收银台
     *
     * @param orderId   订单id
     * @param orderType 订单类型
     * @param subject   订单标题（展示在支付宝收银台）
     * @return 唤起表单 HTML
     */
    Result alipayPay(Long orderId, Integer orderType, String subject);

    /**
     * 支付宝异步通知处理（notify_url）
     * 验签 + app_id/金额/状态校验通过后投 MQ，由消费端异步完成订单状态流转
     *
     * @param params 支付宝 POST 过来的全部通知参数
     * @return 是否受理成功（成功返回 true，controller 输出纯文本 success）
     */
    boolean handleAlipayNotify(java.util.Map<String, String> params);

    /**
     * MQ 消费端入口：处理已验签的支付通知，完成支付记录/订单的状态流转
     * 全部使用前置状态条件更新，天然幂等
     *
     * @param outTradeNo  商户订单号（格式 orderType-orderId）
     * @param tradeNo     支付宝交易流水号
     * @param tradeStatus 交易状态 TRADE_SUCCESS / TRADE_FINISHED
     * @param totalAmount 通知中的支付金额（元），需与本地记录比对防伪造
     */
    void processPaidNotify(String outTradeNo, String tradeNo, String tradeStatus, String totalAmount);

    /**
     * 退款（已支付 -> 退款中 -> 已退款，回补余额；商品订单同时回补库存）
     *
     * @param orderId   订单id
     * @param orderType 订单类型
     * @return 退款结果
     */
    Result refund(Long orderId, Integer orderType);

    /**
     * 查询订单的支付记录
     *
     * @param orderId   订单id
     * @param orderType 订单类型
     * @return 支付记录
     */
    Result queryRecord(Long orderId, Integer orderType);

    /**
     * 查询当前用户余额
     *
     * @return 余额（单位分）
     */
    Result queryBalance();

}
