package com.nearbuy.controller;

import com.nearbuy.dto.Result;
import com.nearbuy.service.IPaymentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import java.util.Map;

/**
 * 统一支付控制器（券订单 orderType=1 与商品订单 orderType=2 共用）
 */
@Slf4j
@RestController
@RequestMapping("/payment")
public class PaymentController {

    @Resource
    public IPaymentService paymentService;

    /**
     * 余额支付
     * @param orderId 订单id
     * @param orderType 订单类型 1券订单 2商品订单
     * @return 支付结果
     */
    @PostMapping("/pay")
    public Result payByBalance(
            @RequestParam("orderId") Long orderId,
            @RequestParam(value = "orderType", defaultValue = "2") Integer orderType) {
        try {
            return paymentService.payByBalance(orderId, orderType);
        } catch (RuntimeException e) {
            // 余额不足等在事务内抛出以回滚订单状态，这里转成友好提示
            return Result.fail(e.getMessage());
        }
    }

    /**
     * 模拟第三方支付下单（返回模拟收银台信息，含 tradeNo 和回调地址）
     * @param orderId 订单id
     * @param orderType 订单类型
     * @param payType 支付方式 2支付宝 3微信
     * @return 模拟收银台信息
     */
    @PostMapping("/mock/pay")
    public Result mockThirdPartyPay(
            @RequestParam("orderId") Long orderId,
            @RequestParam(value = "orderType", defaultValue = "2") Integer orderType,
            @RequestParam("payType") Integer payType) {
        return paymentService.mockThirdPartyPay(orderId, orderType, payType);
    }

    /**
     * 模拟支付回调（模拟网关通知支付成功，需在拦截器中放行）
     * 安全说明：mock 阶段靠 tradeNo 随机 UUID 防伪造；接真实支付时此接口必须改为
     * 验签方案（签名校验 + 金额比对），且回调参数不走 URL，避免 tradeNo 泄露到日志
     * @param orderId 订单id
     * @param orderType 订单类型
     * @param tradeNo 支付流水号
     * @return 回调处理结果
     */
    @PostMapping("/mock/callback")
    public Result mockCallback(
            @RequestParam("orderId") Long orderId,
            @RequestParam(value = "orderType", defaultValue = "2") Integer orderType,
            @RequestParam("tradeNo") String tradeNo) {
        return paymentService.mockCallback(orderId, orderType, tradeNo);
    }

    /**
     * 真实支付宝下单（电脑网站支付）
     * 返回支付宝唤起表单 HTML（payForm），前端渲染到页面并自动提交即跳转支付宝收银台
     * @param orderId 订单id
     * @param orderType 订单类型
     * @param subject 订单标题（展示在支付宝收银台，可选）
     * @return 唤起表单 HTML
     */
    @PostMapping("/alipay/pay")
    public Result alipayPay(
            @RequestParam("orderId") Long orderId,
            @RequestParam(value = "orderType", defaultValue = "2") Integer orderType,
            @RequestParam(value = "subject", required = false) String subject) {
        return paymentService.alipayPay(orderId, orderType, subject);
    }

    /**
     * 支付宝异步通知（notify_url，服务器到服务器，需在拦截器中放行）
     * 安全说明：验签 + app_id/金额校验在 Service 内完成；只受理不阻塞，
     * 验签通过后投 MQ 异步处理订单状态。支付宝要求应答纯文本 success，否则按策略重推
     * @param params 支付宝 POST 的全部通知参数
     * @return success / fail
     */
    @PostMapping("/alipay/notify")
    public String alipayNotify(@RequestParam Map<String, String> params, HttpServletRequest request) {
        log.info("alipay notify -> paramNames: {}, contentType: {}, queryString: {}",
                request.getParameterMap().keySet(), request.getContentType(), request.getQueryString());
        boolean accepted = paymentService.handleAlipayNotify(params);
        return accepted ? "success" : "fail";
    }

    /**
     * 退款（回补余额；商品订单同时回补库存）
     * @param orderId 订单id
     * @param orderType 订单类型
     * @return 退款结果
     */
    @PostMapping("/refund")
    public Result refund(
            @RequestParam("orderId") Long orderId,
            @RequestParam(value = "orderType", defaultValue = "2") Integer orderType) {
        return paymentService.refund(orderId, orderType);
    }

    /**
     * 查询订单的支付记录
     * @param orderId 订单id
     * @param orderType 订单类型
     * @return 支付记录
     */
    @GetMapping("/record")
    public Result queryRecord(
            @RequestParam("orderId") Long orderId,
            @RequestParam(value = "orderType", defaultValue = "2") Integer orderType) {
        return paymentService.queryRecord(orderId, orderType);
    }

    /**
     * 查询当前用户余额
     * @return 余额（单位分）
     */
    @GetMapping("/balance")
    public Result queryBalance() {
        return paymentService.queryBalance();
    }

}
