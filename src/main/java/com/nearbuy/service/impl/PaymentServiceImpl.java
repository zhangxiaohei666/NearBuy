package com.nearbuy.service.impl;

import cn.hutool.core.util.IdUtil;
import cn.hutool.json.JSONUtil;
import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.internal.util.AlipaySignature;
import com.alipay.api.request.AlipayTradeCloseRequest;
import com.alipay.api.request.AlipayTradePagePayRequest;
import com.alipay.api.request.AlipayTradeQueryRequest;
import com.alipay.api.request.AlipayTradeRefundRequest;
import com.alipay.api.response.AlipayTradeCloseResponse;
import com.alipay.api.response.AlipayTradePagePayResponse;
import com.alipay.api.response.AlipayTradeQueryResponse;
import com.alipay.api.response.AlipayTradeRefundResponse;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.nearbuy.config.AlipayConfig;
import com.nearbuy.config.RabbitMQConfig;
import com.nearbuy.dto.Result;
import com.nearbuy.entity.OrderItem;
import com.nearbuy.entity.PaymentRecord;
import com.nearbuy.entity.ProductOrder;
import com.nearbuy.entity.UserAccount;
import com.nearbuy.entity.Voucher;
import com.nearbuy.entity.VoucherOrder;
import com.nearbuy.mapper.OrderItemMapper;
import com.nearbuy.mapper.PaymentRecordMapper;
import com.nearbuy.mapper.UserAccountMapper;
import com.nearbuy.mapper.VoucherMapper;
import com.nearbuy.mapper.VoucherOrderMapper;
import com.nearbuy.service.IPaymentService;
import com.nearbuy.service.IProductOrderService;
import com.nearbuy.service.IProductService;
import com.nearbuy.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 统一支付服务实现类
 *
 * 核心安全设计：
 * 1. 余额支付先条件更新订单 1->2，成功后才扣钱，防止"钱扣了订单已被关单"
 * 2. 扣余额用 WHERE balance >= 金额 条件更新，数据库层面防透支
 * 3. 所有状态流转带前置状态条件，天然幂等，并发回调只有一个能成功
 * 4. uk_order(order_id, order_type) 唯一索引兜底防重复支付记录
 * 5. 真实支付宝链路：下单调 alipay.trade.page.pay；异步通知验签后投 MQ 异步处理；
 *    回调只认 TRADE_SUCCESS/TRADE_FINISHED，金额与本地记录比对防伪造
 * 6. 切换支付渠道前先查/关支付宝侧交易：已付款按已支付推进并拒绝余额支付，
 *    未付款先关闭交易再复用，杜绝"支付宝已扣+余额再扣"双花
 */
@Slf4j
@Service
public class PaymentServiceImpl implements IPaymentService {

    /** 订单类型：券订单 */
    private static final int ORDER_TYPE_VOUCHER = 1;
    /** 订单类型：商品订单 */
    private static final int ORDER_TYPE_PRODUCT = 2;

    /** 支付宝回调受理成功应答（纯文本，非 JSON） */
    private static final String ALIPAY_NOTIFY_SUCCESS = "success";

    @Resource
    private PaymentRecordMapper paymentRecordMapper;

    @Resource
    private UserAccountMapper userAccountMapper;

    @Resource
    private VoucherOrderMapper voucherOrderMapper;

    @Resource
    private VoucherMapper voucherMapper;

    @Resource
    private OrderItemMapper orderItemMapper;

    @Resource
    private IProductOrderService productOrderService;

    @Resource
    private IProductService productService;

    @Resource
    private AlipayClient alipayClient;

    @Resource
    private AlipayConfig alipayConfig;

    @Resource
    private RabbitTemplate rabbitTemplate;

    @Override
    @Transactional
    public Result payByBalance(Long orderId, Integer orderType) {
        if (!isValidOrderType(orderType)) {
            return Result.fail("订单类型错误");
        }
        Long userId = UserHolder.getUser().getId();

        // 1. 校验订单归属与可支付状态，金额以服务端为准
        Long payValue = getPayValue(orderId, orderType, userId);
        if (payValue == null) {
            return Result.fail("订单不存在或不可支付");
        }

        // 1.5 已有支付记录：已支付/已退款拒绝；第三方支付进行中(status=0)允许切换为余额支付，
        //     条件复用该记录，避免撞唯一索引把用户卡住
        PaymentRecord exist = getRecord(orderId, orderType);
        if (exist != null) {
            if (exist.getStatus() == 1) {
                return Result.fail("订单状态已变更，无需支付");
            }
            if (exist.getStatus() == 2) {
                return Result.fail("订单已退款，不可再次支付");
            }
            // 1.5.1 真实支付宝待支付记录（tradeNo 为空）复用前处理，防"支付宝已扣+余额再扣"双花：
            //       a) 先查交易状态：已付款则按已支付推进记录/订单，拒绝余额支付（回调未达也不影响）；
            //       b) 未付款则先关闭支付宝侧交易再复用，防止用户后续在支付宝完成付款；
            //       mock 记录（tradeNo 以 MOCK- 开头）无真实资金，跳过校验直接复用
            if (exist.getPayType() == 2 && exist.getTradeNo() == null) {
                AlipayTradeQueryResponse query = queryAlipayTrade(exist.getOrderType() + "-" + exist.getOrderId());
                if (query == null) {
                    return Result.fail("支付状态确认中，请稍后重试");
                }
                if ("TRADE_SUCCESS".equals(query.getTradeStatus()) || "TRADE_FINISHED".equals(query.getTradeStatus())) {
                    // 支付宝侧已真实付款：写入流水号并推进订单，不扣余额
                    int paidRows = paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                            .eq(PaymentRecord::getId, exist.getId())
                            .eq(PaymentRecord::getStatus, 0)
                            .set(PaymentRecord::getTradeNo, query.getTradeNo())
                            .set(PaymentRecord::getStatus, 1)
                            .set(PaymentRecord::getPayTime, LocalDateTime.now()));
                    if (paidRows > 0 && !updateOrderPaid(orderId, orderType)) {
                        Integer status = getOrderStatus(orderId, orderType);
                        if (status == null || status != 2) {
                            // 订单已超时关闭：钱已到账，原路退回
                            refundAlipayTrade(exist, query.getTradeNo(), "订单已关闭自动退款");
                            paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                                    .eq(PaymentRecord::getId, exist.getId())
                                    .set(PaymentRecord::getStatus, 2));
                            log.warn("余额支付切换时发现支付宝已付款但订单已关闭，已发起原路退款，orderId: {}", orderId);
                            return Result.fail("订单已关闭，款项将原路退回");
                        }
                    }
                    return Result.fail("该订单已在支付宝完成支付，无需重复支付");
                }
                // 未付款：先关闭支付宝侧交易，关闭成功才允许复用为余额支付
                if (!closeAlipayTrade(exist.getOrderType() + "-" + exist.getOrderId())) {
                    return Result.fail("原支付渠道确认中，请稍后重试");
                }
            }
            int rows = paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                    .eq(PaymentRecord::getId, exist.getId())
                    .eq(PaymentRecord::getStatus, 0)
                    .set(PaymentRecord::getPayType, 1)
                    .set(PaymentRecord::getTradeNo, null)
                    .set(PaymentRecord::getStatus, 1)
                    .set(PaymentRecord::getPayTime, LocalDateTime.now()));
            if (rows == 0) {
                return Result.fail("存在进行中的支付，请勿重复发起");
            }
        }

        // 2. 先条件更新订单 未支付->已支付，失败（已支付/已关单）则不扣钱。
        //    此处必须抛异常而非return：return不会触发事务回滚，上面复用的支付记录会被错误提交为已支付
        if (!updateOrderPaid(orderId, orderType)) {
            throw new RuntimeException("订单状态已变更，无需支付");
        }

        // 3. 条件扣余额，余额不足抛异常回滚订单状态
        if (!changeBalance(userId, -payValue)) {
            throw new RuntimeException("余额不足");
        }

        // 4. 落支付记录（复用时记录已就绪），唯一索引兜底防重复
        if (exist == null) {
            saveRecord(orderId, orderType, userId, 1, payValue, null, 1);
        }
        log.info("余额支付成功，orderId: {}, orderType: {}, payValue: {}", orderId, orderType, payValue);
        return Result.ok();
    }

    @Override
    public Result mockThirdPartyPay(Long orderId, Integer orderType, Integer payType) {
        if (!isValidOrderType(orderType)) {
            return Result.fail("订单类型错误");
        }
        if (payType == null || payType < 2 || payType > 3) {
            return Result.fail("支付方式错误");
        }
        Long userId = UserHolder.getUser().getId();
        Long payValue = getPayValue(orderId, orderType, userId);
        if (payValue == null) {
            return Result.fail("订单不存在或不可支付");
        }

        // 重复发起支付：已有记录则复用（status=0 返回原收银台，status=1/2 拒绝）
        PaymentRecord exist = getRecord(orderId, orderType);
        if (exist != null) {
            if (exist.getStatus() == 1) {
                return Result.fail("订单已支付");
            }
            if (exist.getStatus() == 2) {
                return Result.fail("订单已退款，不可再次支付");
            }
            // 切换支付渠道（如支付宝改微信）：条件更新 payType，失败说明记录被并发推进，直接返回现状
            if (!exist.getPayType().equals(payType)) {
                paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getId, exist.getId())
                        .eq(PaymentRecord::getStatus, 0)
                        .set(PaymentRecord::getPayType, payType));
                exist.setPayType(payType);
            }
            return buildCashier(exist);
        }

        // 创建待支付记录，生成模拟流水号
        PaymentRecord record = new PaymentRecord();
        record.setOrderId(orderId);
        record.setOrderType(orderType);
        record.setUserId(userId);
        record.setPayType(payType);
        record.setPayValue(payValue);
        record.setTradeNo("MOCK-" + IdUtil.fastSimpleUUID());
        record.setStatus(0);
        try {
            paymentRecordMapper.insert(record);
        } catch (DuplicateKeyException e) {
            // 并发首次请求输给了另一个线程，幂等返回已有记录
            return buildCashier(getRecord(orderId, orderType));
        }
        log.info("模拟第三方支付下单，orderId: {}, tradeNo: {}", orderId, record.getTradeNo());
        return buildCashier(record);
    }

    @Override
    @Transactional
    public Result mockCallback(Long orderId, Integer orderType, String tradeNo) {
        // 注意：回调接口不经过登录拦截器，此方法内不能使用 UserHolder
        if (!isValidOrderType(orderType)) {
            return Result.fail("订单类型错误");
        }
        PaymentRecord record = getRecord(orderId, orderType);
        if (record == null) {
            return Result.fail("支付记录不存在");
        }
        if (record.getStatus() == 1) {
            // 重复回调，幂等成功（包括已切换为余额支付完成的订单）
            return Result.ok();
        }
        if (record.getStatus() == 2) {
            // 已退款的记录不能当作支付成功
            return Result.fail("支付记录已退款");
        }
        // 先状态后流水号：切换余额支付后 tradeNo 为空，流水号比较需防 NPE
        if (record.getTradeNo() == null || !record.getTradeNo().equals(tradeNo)) {
            return Result.fail("支付流水号不匹配");
        }

        // 条件更新支付记录 0->1，并发重复回调只有一个成功
        int rows = paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                .eq(PaymentRecord::getId, record.getId())
                .eq(PaymentRecord::getStatus, 0)
                .set(PaymentRecord::getStatus, 1)
                .set(PaymentRecord::getPayTime, LocalDateTime.now()));
        if (rows == 0) {
            return Result.ok();
        }

        // 更新订单为已支付
        if (!updateOrderPaid(orderId, orderType)) {
            Integer status = getOrderStatus(orderId, orderType);
            if (status != null && status == 2) {
                // 订单已是已支付，幂等成功
                return Result.ok();
            }
            // 钱已收到但订单已超时关闭：自动退款到余额，避免款项卡死无法退回
            changeBalance(record.getUserId(), record.getPayValue());
            paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                    .eq(PaymentRecord::getId, record.getId())
                    .set(PaymentRecord::getStatus, 2));
            log.warn("支付回调成功但订单已关闭，自动退款到余额，orderId: {}", orderId);
            return Result.fail("订单已关闭，款项已自动退回余额");
        }
        log.info("模拟支付回调处理成功，orderId: {}, tradeNo: {}", orderId, tradeNo);
        return Result.ok();
    }

    @Override
    public Result alipayPay(Long orderId, Integer orderType, String subject) {
        if (!isValidOrderType(orderType)) {
            return Result.fail("订单类型错误");
        }
        Long userId = UserHolder.getUser().getId();
        Long payValue = getPayValue(orderId, orderType, userId);
        if (payValue == null) {
            return Result.fail("订单不存在或不可支付");
        }

        // 已有支付记录：已支付/已退款拒绝；待支付直接重拉表单（同一 out_trade_no 可重复下单）
        PaymentRecord exist = getRecord(orderId, orderType);
        if (exist != null) {
            if (exist.getStatus() == 1) {
                return Result.fail("订单已支付");
            }
            if (exist.getStatus() == 2) {
                return Result.fail("订单已退款，不可再次支付");
            }
            return buildAlipayForm(exist, subject);
        }

        // 首次发起：落待支付记录，唯一索引兜底防并发重复
        PaymentRecord record = new PaymentRecord();
        record.setOrderId(orderId);
        record.setOrderType(orderType);
        record.setUserId(userId);
        record.setPayType(2);
        record.setPayValue(payValue);
        record.setStatus(0);
        try {
            paymentRecordMapper.insert(record);
        } catch (DuplicateKeyException e) {
            // 并发首次请求输给了另一个线程，幂等重拉表单
            return buildAlipayForm(getRecord(orderId, orderType), subject);
        }
        log.info("支付宝下单成功，orderId: {}, payValue: {}分", orderId, payValue);
        return buildAlipayForm(record, subject);
    }

    /**
     * 调支付宝统一下单（电脑网站支付 alipay.trade.page.pay），返回唤起表单 HTML
     * out_trade_no 编码规则：orderType-orderId，回调时反解定位订单
     * 注意：trade_no 不在下单响应中，由支付宝异步通知带回
     */
    private Result buildAlipayForm(PaymentRecord record, String subject) {
        AlipayTradePagePayRequest request = new AlipayTradePagePayRequest();
        request.setNotifyUrl(alipayConfig.getNotifyUrl());
        request.setReturnUrl(alipayConfig.getReturnUrl());
        Map<String, Object> bizContent = new HashMap<>();
        bizContent.put("out_trade_no", record.getOrderType() + "-" + record.getOrderId());
        bizContent.put("total_amount", toYuan(record.getPayValue()));
        bizContent.put("subject", subject == null || subject.isEmpty()
                ? "NearBuy订单-" + record.getOrderId() : subject);
        bizContent.put("product_code", "FAST_INSTANT_TRADE_PAY");
        request.setBizContent(JSONUtil.toJsonStr(bizContent));
        try {
            AlipayTradePagePayResponse response = alipayClient.pageExecute(request);
            if (!response.isSuccess()) {
                log.error("支付宝下单失败，orderId: {}, code: {}, msg: {}",
                        record.getOrderId(), response.getCode(), response.getSubMsg());
                return Result.fail("支付宝下单失败：" + response.getSubMsg());
            }
            Map<String, Object> data = new HashMap<>();
            data.put("payForm", response.getBody());
            data.put("orderId", record.getOrderId());
            data.put("orderType", record.getOrderType());
            return Result.ok(data);
        } catch (Exception e) {
            log.error("支付宝下单异常，orderId: {}", record.getOrderId(), e);
            return Result.fail("支付宝下单异常，请稍后重试");
        }
    }

    @Override
    public boolean handleAlipayNotify(Map<String, String> params) {
        // 1. RSA2 验签：防伪造的核心，签名不过直接拒绝
        try {
            if (!AlipaySignature.rsaCheckV1(params, alipayConfig.getAlipayPublicKey(),
                    "UTF-8", alipayConfig.getSignType())) {
                log.error("支付宝回调验签失败，params: {}", params);
                System.out.println("验签失败");
                return false;
            }
        } catch (AlipayApiException e) {
            log.error("支付宝回调验签异常", e);
            return false;
        }
        // 2. app_id 校验：防止拿别的应用的通知来顶账
        if (!alipayConfig.getAppId().equals(params.get("app_id"))) {
            log.error("支付宝回调 app_id 不匹配: {}", params.get("app_id"));
            return false;
        }
        // 只处理支付成功类通知，WAIT_BUYER_PAY 等中间状态直接受理不做业务
        String tradeStatus = params.get("trade_status");
        if (!"TRADE_SUCCESS".equals(tradeStatus) && !"TRADE_FINISHED".equals(tradeStatus)) {
            return true;
        }
        // 3. 快进快出：投 MQ 异步处理，避免业务耗时导致支付宝判定超时重推；
        //    投递失败返回 false 让支付宝按重推策略再通知
        Map<String, String> msg = new HashMap<>();
        msg.put("outTradeNo", params.get("out_trade_no"));
        msg.put("tradeNo", params.get("trade_no"));
        msg.put("tradeStatus", tradeStatus);
        msg.put("totalAmount", params.get("total_amount"));
        try {
            rabbitTemplate.convertAndSend(RabbitMQConfig.PAY_CALLBACK_EXCHANGE,
                    RabbitMQConfig.PAY_CALLBACK_ROUTING_KEY, JSONUtil.toJsonStr(msg));
            log.info("支付宝回调已投递MQ，outTradeNo: {}, tradeNo: {}", msg.get("outTradeNo"), msg.get("tradeNo"));
            return true;
        } catch (Exception e) {
            log.error("支付宝回调投递MQ失败，outTradeNo: {}", msg.get("outTradeNo"), e);
            return false;
        }
    }

    @Override
    @Transactional
    public void processPaidNotify(String outTradeNo, String tradeNo, String tradeStatus, String totalAmount) {
        // 1. 反解商户订单号（orderType-orderId）
        String[] parts = outTradeNo == null ? null : outTradeNo.split("-");
        if (parts == null || parts.length != 2) {
            log.error("回调 out_trade_no 格式非法: {}", outTradeNo);
            return;
        }
        Integer orderType;
        Long orderId;
        try {
            orderType = Integer.parseInt(parts[0]);
            orderId = Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            log.error("回调 out_trade_no 解析失败: {}", outTradeNo);
            return;
        }
        if (!isValidOrderType(orderType)) {
            log.error("回调订单类型非法: {}", outTradeNo);
            return;
        }

        PaymentRecord record = getRecord(orderId, orderType);
        if (record == null) {
            log.error("回调找不到支付记录，outTradeNo: {}", outTradeNo);
            return;
        }
        // 2. 金额比对（元），防伪造与串单
        if (!toYuan(record.getPayValue()).equals(totalAmount)) {
            log.error("回调金额不匹配，本地: {}分，回调: {}元，outTradeNo: {}",
                    record.getPayValue(), totalAmount, outTradeNo);
            return;
        }
        if (record.getStatus() == 1) {
            // 重复通知，幂等：确保订单状态已推进即可
            updateOrderPaid(orderId, orderType);
            return;
        }
        if (record.getStatus() == 2) {
            log.warn("回调到达时记录已退款，忽略，outTradeNo: {}", outTradeNo);
            return;
        }

        // 3. 条件更新支付记录 0->1（写入真实流水号与通知时间），并发只有一个成功
        int rows = paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                .eq(PaymentRecord::getId, record.getId())
                .eq(PaymentRecord::getStatus, 0)
                .set(PaymentRecord::getTradeNo, tradeNo)
                .set(PaymentRecord::getStatus, 1)
                .set(PaymentRecord::getPayTime, LocalDateTime.now())
                .set(PaymentRecord::getNotifyTime, LocalDateTime.now()));
        if (rows == 0) {
            return;
        }

        // 4. 更新订单为已支付；失败说明订单已被关单，钱已收到，走支付宝退款 API 原路退回
        if (!updateOrderPaid(orderId, orderType)) {
            Integer status = getOrderStatus(orderId, orderType);
            if (status != null && status == 2) {
                return;
            }
            refundAlipayTrade(record, tradeNo, "订单已关闭自动退款");
            paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                    .eq(PaymentRecord::getId, record.getId())
                    .set(PaymentRecord::getStatus, 2));
            log.warn("支付回调成功但订单已关闭，已发起支付宝原路退款，orderId: {}", orderId);
            return;
        }
        log.info("支付宝支付处理成功，orderId: {}, tradeNo: {}", orderId, tradeNo);
    }

    @Override
    @Transactional
    public Result refund(Long orderId, Integer orderType) {
        if (!isValidOrderType(orderType)) {
            return Result.fail("订单类型错误");
        }
        Long userId = UserHolder.getUser().getId();
        PaymentRecord record = getRecord(orderId, orderType);
        if (record == null || !record.getUserId().equals(userId)) {
            return Result.fail("支付记录不存在");
        }
        if (record.getStatus() == 2) {
            return Result.fail("订单已退款");
        }
        if (record.getStatus() != 1) {
            return Result.fail("订单未支付，无法退款");
        }

        // 1. 订单 已支付->退款中（条件更新，防并发重复退款）
        boolean started = orderType == ORDER_TYPE_PRODUCT
                ? productOrderService.startRefund(orderId)
                : voucherChangeStatus(orderId, 2, 5);
        if (!started) {
            return Result.fail("订单状态已变更，无法退款");
        }

        // 2. 支付宝支付走退款 API 原路退回（失败需回滚订单状态）；余额支付退回余额
        if (record.getPayType() != null && record.getPayType() == 2) {
            if (!refundAlipayTrade(record, null, "用户申请退款")) {
                revertRefund(orderId, orderType);
                return Result.fail("支付宝退款失败，请稍后重试");
            }
        } else {
            changeBalance(userId, record.getPayValue());
        }

        // 3. 支付记录 已支付->已退款
        paymentRecordMapper.update(null, new LambdaUpdateWrapper<PaymentRecord>()
                .eq(PaymentRecord::getId, record.getId())
                .eq(PaymentRecord::getStatus, 1)
                .set(PaymentRecord::getStatus, 2));

        // 4. 商品订单回补库存并完成退款流转；券订单直接完成退款流转
        if (orderType == ORDER_TYPE_PRODUCT) {
            restoreProductStock(orderId);
            productOrderService.refundSuccess(orderId);
        } else {
            voucherChangeStatus(orderId, 5, 6);
        }
        log.info("退款成功，orderId: {}, orderType: {}, payValue: {}", orderId, orderType, record.getPayValue());
        return Result.ok();
    }

    @Override
    public Result queryRecord(Long orderId, Integer orderType) {
        if (!isValidOrderType(orderType)) {
            return Result.fail("订单类型错误");
        }
        Long userId = UserHolder.getUser().getId();
        PaymentRecord record = getRecord(orderId, orderType);
        if (record == null || !record.getUserId().equals(userId)) {
            return Result.fail("支付记录不存在");
        }
        return Result.ok(record);
    }

    @Override
    public Result queryBalance() {
        Long userId = UserHolder.getUser().getId();
        UserAccount account = userAccountMapper.selectById(userId);
        return Result.ok(account == null ? 0L : account.getBalance());
    }

    // ==================== 私有方法 ====================

    /**
     * 订单类型入口校验，只允许 1券订单 / 2商品订单，防止脏参数落入分支
     */
    private boolean isValidOrderType(Integer orderType) {
        return orderType != null
                && (orderType == ORDER_TYPE_VOUCHER || orderType == ORDER_TYPE_PRODUCT);
    }

    /**
     * 校验订单归属当前用户且处于未支付状态，返回应付金额（服务端取价）
     */
    private Long getPayValue(Long orderId, Integer orderType, Long userId) {
        if (orderType == ORDER_TYPE_PRODUCT) {
            ProductOrder order = productOrderService.getById(orderId);
            if (order == null || !order.getUserId().equals(userId) || order.getStatus() != 1) {
                return null;
            }
            return order.getTotalAmount();
        }
        VoucherOrder vo = voucherOrderMapper.selectById(orderId);
        if (vo == null || !vo.getUserId().equals(userId)
                || vo.getStatus() == null || vo.getStatus() != 1) {
            return null;
        }
        Voucher voucher = voucherMapper.selectById(vo.getVoucherId());
        return voucher == null ? null : voucher.getPayValue();
    }

    /**
     * 条件更新订单 未支付->已支付（商品订单/券订单统一入口）
     */
    private boolean updateOrderPaid(Long orderId, Integer orderType) {
        if (orderType == ORDER_TYPE_PRODUCT) {
            return productOrderService.paySuccess(orderId);
        }
        return voucherOrderMapper.update(null, new LambdaUpdateWrapper<VoucherOrder>()
                .eq(VoucherOrder::getId, orderId)
                .eq(VoucherOrder::getStatus, 1)
                .set(VoucherOrder::getStatus, 2)
                .set(VoucherOrder::getPayTime, LocalDateTime.now())) > 0;
    }

    /**
     * 券订单状态条件流转（退款用）
     */
    private boolean voucherChangeStatus(Long orderId, int from, int to) {
        LambdaUpdateWrapper<VoucherOrder> wrapper = new LambdaUpdateWrapper<VoucherOrder>()
                .eq(VoucherOrder::getId, orderId)
                .eq(VoucherOrder::getStatus, from)
                .set(VoucherOrder::getStatus, to);
        if (to == 6) {
            wrapper.set(VoucherOrder::getRefundTime, LocalDateTime.now());
        }
        return voucherOrderMapper.update(null, wrapper) > 0;
    }

    /**
     * 余额增减（扣减时带 balance >= 金额 条件防透支）
     * UserAccount 只声明 id+balance 两字段，UPDATE 只触碰 balance 列
     */
    private boolean changeBalance(Long userId, long delta) {
        LambdaUpdateWrapper<UserAccount> wrapper = new LambdaUpdateWrapper<UserAccount>()
                .eq(UserAccount::getId, userId);
        if (delta < 0) {
            wrapper.setSql("balance = balance - " + (-delta))
                    .ge(UserAccount::getBalance, -delta);
        } else {
            wrapper.setSql("balance = balance + " + delta);
        }
        return userAccountMapper.update(null, wrapper) > 0;
    }

    /**
     * 调支付宝退款 API（原路退回用户支付宝账户）
     * out_request_no 标识本次退款请求，重复请求同一 out_request_no 幂等返回
     */
    private boolean refundAlipayTrade(PaymentRecord record, String tradeNo, String reason) {
        AlipayTradeRefundRequest request = new AlipayTradeRefundRequest();
        Map<String, Object> bizContent = new HashMap<>();
        bizContent.put("trade_no", tradeNo != null ? tradeNo : record.getTradeNo());
        bizContent.put("refund_amount", toYuan(record.getPayValue()));
        bizContent.put("refund_reason", reason);
        bizContent.put("out_request_no", "REFUND-" + record.getId());
        request.setBizContent(JSONUtil.toJsonStr(bizContent));
        try {
            AlipayTradeRefundResponse response = alipayClient.execute(request);
            if (response.isSuccess()) {
                log.info("支付宝退款成功，recordId: {}, tradeNo: {}", record.getId(), record.getTradeNo());
                return true;
            }
            log.error("支付宝退款失败，recordId: {}, code: {}, msg: {}",
                    record.getId(), response.getCode(), response.getSubMsg());
            return false;
        } catch (Exception e) {
            log.error("支付宝退款异常，recordId: {}", record.getId(), e);
            return false;
        }
    }

    /**
     * 退款失败时回滚订单状态 退款中(5)->已支付(2)
     */
    private void revertRefund(Long orderId, Integer orderType) {
        if (orderType == ORDER_TYPE_PRODUCT) {
            productOrderService.update(null, new LambdaUpdateWrapper<ProductOrder>()
                    .eq(ProductOrder::getId, orderId)
                    .eq(ProductOrder::getStatus, 5)
                    .set(ProductOrder::getStatus, 2));
        } else {
            voucherChangeStatus(orderId, 5, 2);
        }
    }

    /**
     * 查询支付宝交易状态（alipay.trade.query），失败返回 null
     * 仅在"复用第三方待支付记录切换余额支付"前调用，作为双扣的最后一道防线
     */
    private AlipayTradeQueryResponse queryAlipayTrade(String outTradeNo) {
        AlipayTradeQueryRequest request = new AlipayTradeQueryRequest();
        Map<String, Object> bizContent = new HashMap<>();
        bizContent.put("out_trade_no", outTradeNo);
        request.setBizContent(JSONUtil.toJsonStr(bizContent));
        try {
            AlipayTradeQueryResponse response = alipayClient.execute(request);
            if (response.isSuccess()) {
                return response;
            }
            log.error("支付宝交易查询失败，outTradeNo: {}, code: {}, msg: {}",
                    outTradeNo, response.getCode(), response.getSubMsg());
            return null;
        } catch (Exception e) {
            log.error("支付宝交易查询异常，outTradeNo: {}", outTradeNo, e);
            return null;
        }
    }

    /**
     * 关闭支付宝交易（alipay.trade.close），成功返回 true
     * 切换支付渠道前撤销未完成的支付宝交易，防止用户后续在支付宝完成付款造成双扣
     */
    private boolean closeAlipayTrade(String outTradeNo) {
        AlipayTradeCloseRequest request = new AlipayTradeCloseRequest();
        Map<String, Object> bizContent = new HashMap<>();
        bizContent.put("out_trade_no", outTradeNo);
        request.setBizContent(JSONUtil.toJsonStr(bizContent));
        try {
            AlipayTradeCloseResponse response = alipayClient.execute(request);
            if (response.isSuccess()) {
                log.info("支付宝交易已关闭，outTradeNo: {}", outTradeNo);
                return true;
            }
            log.error("支付宝交易关闭失败，outTradeNo: {}, code: {}, msg: {}",
                    outTradeNo, response.getCode(), response.getSubMsg());
            return false;
        } catch (Exception e) {
            log.error("支付宝交易关闭异常，outTradeNo: {}", outTradeNo, e);
            return false;
        }
    }

    /**
     * 分转元：支付宝金额格式为"元、两位小数、String"
     */
    private String toYuan(long cent) {
        return BigDecimal.valueOf(cent)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
                .toPlainString();
    }

    /**
     * 写入支付记录（唯一索引兜底，重复插入视为重复支付并回滚事务）
     */
    private void saveRecord(Long orderId, Integer orderType, Long userId,
                            int payType, Long payValue, String tradeNo, int status) {
        PaymentRecord record = new PaymentRecord();
        record.setOrderId(orderId);
        record.setOrderType(orderType);
        record.setUserId(userId);
        record.setPayType(payType);
        record.setPayValue(payValue);
        record.setTradeNo(tradeNo);
        record.setStatus(status);
        if (status == 1) {
            record.setPayTime(LocalDateTime.now());
        }
        try {
            paymentRecordMapper.insert(record);
        } catch (DuplicateKeyException e) {
            throw new RuntimeException("订单已存在支付记录，请勿重复支付");
        }
    }

    /**
     * 商品订单退款时按明细回补库存
     */
    private void restoreProductStock(Long orderId) {
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, orderId));
        for (OrderItem item : items) {
            productService.restoreStock(item.getProductId(), item.getQuantity());
        }
    }

    private PaymentRecord getRecord(Long orderId, Integer orderType) {
        return paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecord>()
                .eq(PaymentRecord::getOrderId, orderId)
                .eq(PaymentRecord::getOrderType, orderType));
    }

    private Integer getOrderStatus(Long orderId, Integer orderType) {
        if (orderType == ORDER_TYPE_PRODUCT) {
            ProductOrder order = productOrderService.getById(orderId);
            return order == null ? null : order.getStatus();
        }
        VoucherOrder vo = voucherOrderMapper.selectById(orderId);
        return vo == null ? null : vo.getStatus();
    }

    /**
     * 组装模拟收银台返回数据
     */
    private Result buildCashier(PaymentRecord record) {
        Map<String, Object> cashier = new HashMap<>();
        cashier.put("tradeNo", record.getTradeNo());
        cashier.put("payValue", record.getPayValue());
        cashier.put("payType", record.getPayType());
        cashier.put("orderId", record.getOrderId());
        cashier.put("orderType", record.getOrderType());
        cashier.put("callbackUrl", "/payment/mock/callback?orderId=" + record.getOrderId()
                + "&orderType=" + record.getOrderType()
                + "&tradeNo=" + record.getTradeNo());
        return Result.ok(cashier);
    }

}
