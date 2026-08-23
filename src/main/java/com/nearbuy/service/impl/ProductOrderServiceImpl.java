package com.nearbuy.service.impl;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.nearbuy.dto.OrderCreateDTO;
import com.nearbuy.dto.Result;
import com.nearbuy.entity.OrderItem;
import com.nearbuy.entity.Product;
import com.nearbuy.entity.ProductOrder;
import com.nearbuy.mapper.OrderItemMapper;
import com.nearbuy.mapper.ProductOrderMapper;
import com.nearbuy.mq.OrderClosePublisher;
import com.nearbuy.service.IProductOrderService;
import com.nearbuy.service.IProductService;
import com.nearbuy.utils.RedisConstants;
import com.nearbuy.utils.RedisIdWorker;
import com.nearbuy.utils.SystemConstants;
import com.nearbuy.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 商品订单服务实现类
 *
 * 状态机：1未支付 -> 2已支付 -> 3已送达
 *                 -> 4已取消（仅未支付可取消）
 *         2已支付 -> 5退款中 -> 6已退款
 */
@Slf4j
@Service
public class ProductOrderServiceImpl extends ServiceImpl<ProductOrderMapper, ProductOrder> implements IProductOrderService {

    @Resource
    private IProductService productService;

    @Resource
    private OrderItemMapper orderItemMapper;

    @Resource
    private RedisIdWorker redisIdWorker;

    @Resource
    private OrderClosePublisher orderClosePublisher;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /** 幂等token原子消费脚本：比对成功才删除，避免并发重复提交双双通过 */
    private static final DefaultRedisScript<Long> CONSUME_TOKEN_SCRIPT;

    static {
        CONSUME_TOKEN_SCRIPT = new DefaultRedisScript<>();
        CONSUME_TOKEN_SCRIPT.setLocation(new ClassPathResource("consume_order_token.lua"));
        CONSUME_TOKEN_SCRIPT.setResultType(Long.class);
    }

    @Override
    public Result getOrderToken() {
        Long userId = UserHolder.getUser().getId();
        String token = IdUtil.fastSimpleUUID();
        // key=token，value=领取者userId：每个结算页独立一份，多开页面互不覆盖，消费时校验归属
        stringRedisTemplate.opsForValue().set(
                RedisConstants.ORDER_TOKEN_KEY + token, String.valueOf(userId),
                RedisConstants.ORDER_TOKEN_TTL, TimeUnit.MINUTES);
        return Result.ok(token);
    }

    @Override
    @Transactional
    public Result createOrder(OrderCreateDTO dto) {
        Long userId = UserHolder.getUser().getId();

        // 1. 参数校验（放在消费token之前，参数不合法不吃掉用户的下单凭证）
        if (dto == null || CollUtil.isEmpty(dto.getItems())) {
            return Result.fail("请选择商品");
        }
        if (StrUtil.isBlank(dto.getAddress())) {
            return Result.fail("请填写配送地址");
        }
        if (StrUtil.isBlank(dto.getContactPhone())) {
            return Result.fail("请填写联系电话");
        }

        // 2. 幂等校验：Lua 原子消费token，并发重复提交只有一个能过（token 在结算页加载时领取）
        if (StrUtil.isBlank(dto.getToken())) {
            return Result.fail("缺少下单凭证，请重新进入结算页");
        }
        Long consumed = stringRedisTemplate.execute(CONSUME_TOKEN_SCRIPT,
                Collections.singletonList(RedisConstants.ORDER_TOKEN_KEY + dto.getToken()),
                String.valueOf(userId));
        if (consumed == null || consumed == 0) {
            return Result.fail("请勿重复提交订单");
        }

        // 3. 逐个校验商品、扣库存、生成价格快照（金额以服务端为准，防前端改价）
        long totalAmount = 0L;
        Long shopId = null;
        List<OrderItem> orderItems = new ArrayList<>();
        for (OrderCreateDTO.OrderItemDTO item : dto.getItems()) {
            if (item.getProductId() == null || item.getQuantity() == null || item.getQuantity() <= 0) {
                throw new RuntimeException("订单参数错误");
            }
            Product product = productService.getById(item.getProductId());
            if (product == null || product.getStatus() != 1) {
                throw new RuntimeException("商品不存在或已下架");
            }
            // 一单一店约束
            if (shopId == null) {
                shopId = product.getShopId();
            } else if (!shopId.equals(product.getShopId())) {
                throw new RuntimeException("同一订单只能购买同一店铺的商品");
            }
            // 条件扣库存，失败抛异常回滚整个事务（包括前面已扣的商品）
            if (!productService.deductStock(product.getId(), item.getQuantity())) {
                throw new RuntimeException("商品「" + product.getName() + "」库存不足");
            }
            totalAmount += product.getPrice() * item.getQuantity();

            OrderItem orderItem = new OrderItem();
            orderItem.setProductId(product.getId());
            orderItem.setProductName(product.getName());
            orderItem.setPrice(product.getPrice());
            orderItem.setQuantity(item.getQuantity());
            orderItems.add(orderItem);
        }

        // 4. 生成订单（RedisIdWorker 生成全局唯一id）
        ProductOrder order = new ProductOrder();
        order.setId(redisIdWorker.setId("order"));
        order.setUserId(userId);
        order.setShopId(shopId);
        order.setTotalAmount(totalAmount);
        order.setStatus(1);
        order.setAddress(dto.getAddress());
        order.setContactPhone(dto.getContactPhone());
        order.setRemark(dto.getRemark());
        save(order);

        // 5. 保存订单明细
        for (OrderItem orderItem : orderItems) {
            orderItem.setOrderId(order.getId());
            orderItemMapper.insert(orderItem);
        }

        // 6. 发送关单延时消息，15分钟未支付自动关闭（发布器内部在事务提交后发送，失败只记日志不阻断下单）
        orderClosePublisher.sendCloseDelayMessage(order.getId(), 2);

        log.info("商品订单创建成功，orderId: {}, userId: {}, totalAmount: {}", order.getId(), userId, totalAmount);
        return Result.ok(order.getId());
    }

    @Override
    @Transactional
    public Result cancelOrder(Long orderId) {
        ProductOrder order = getOwnOrder(orderId);
        if (order == null) {
            return Result.fail("订单不存在");
        }
        // 条件更新：只有未支付订单可取消，防止"已支付却被取消"
        boolean updated = lambdaUpdate()
                .eq(ProductOrder::getId, orderId)
                .eq(ProductOrder::getStatus, 1)
                .set(ProductOrder::getStatus, 4)
                .update();
        if (!updated) {
            return Result.fail("订单状态已变更，无法取消");
        }
        // 回补库存
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, orderId));
        for (OrderItem item : items) {
            productService.restoreStock(item.getProductId(), item.getQuantity());
        }
        log.info("商品订单已取消，orderId: {}", orderId);
        return Result.ok();
    }

    @Override
    public Result deliverOrder(Long orderId) {
        ProductOrder order = getOwnOrder(orderId);
        if (order == null) {
            return Result.fail("订单不存在");
        }
        boolean updated = lambdaUpdate()
                .eq(ProductOrder::getId, orderId)
                .eq(ProductOrder::getStatus, 2)
                .set(ProductOrder::getStatus, 3)
                .set(ProductOrder::getDeliverTime, LocalDateTime.now())
                .update();
        if (!updated) {
            return Result.fail("订单未支付，无法确认送达");
        }
        return Result.ok();
    }

    @Override
    public Result queryMyOrders(Integer status, Integer current) {
        Long userId = UserHolder.getUser().getId();
        Page<ProductOrder> page = lambdaQuery()
                .eq(ProductOrder::getUserId, userId)
                .eq(status != null, ProductOrder::getStatus, status)
                .orderByDesc(ProductOrder::getCreateTime)
                .page(new Page<>(current, SystemConstants.DEFAULT_PAGE_SIZE));
        return Result.ok(page.getRecords(), page.getTotal());
    }

    @Override
    public Result queryOrderDetail(Long orderId) {
        ProductOrder order = getOwnOrder(orderId);
        if (order == null) {
            return Result.fail("订单不存在");
        }
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, orderId));
        order.setItems(items);
        return Result.ok(order);
    }

    @Override
    public boolean paySuccess(Long orderId) {
        return lambdaUpdate()
                .eq(ProductOrder::getId, orderId)
                .eq(ProductOrder::getStatus, 1)
                .set(ProductOrder::getStatus, 2)
                .set(ProductOrder::getPayTime, LocalDateTime.now())
                .update();
    }

    @Override
    public boolean startRefund(Long orderId) {
        return lambdaUpdate()
                .eq(ProductOrder::getId, orderId)
                .eq(ProductOrder::getStatus, 2)
                .set(ProductOrder::getStatus, 5)
                .update();
    }

    @Override
    public boolean refundSuccess(Long orderId) {
        return lambdaUpdate()
                .eq(ProductOrder::getId, orderId)
                .eq(ProductOrder::getStatus, 5)
                .set(ProductOrder::getStatus, 6)
                .set(ProductOrder::getRefundTime, LocalDateTime.now())
                .update();
    }

    @Override
    @Transactional
    public boolean closeIfUnpaid(Long orderId) {
        // 条件更新：只有未支付订单会被关闭，已支付/已取消的直接跳过
        boolean updated = lambdaUpdate()
                .eq(ProductOrder::getId, orderId)
                .eq(ProductOrder::getStatus, 1)
                .set(ProductOrder::getStatus, 4)
                .update();
        if (!updated) {
            return false;
        }
        // 回补库存
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, orderId));
        for (OrderItem item : items) {
            productService.restoreStock(item.getProductId(), item.getQuantity());
        }
        log.info("商品订单超时关闭，orderId: {}", orderId);
        return true;
    }

    /**
     * 查询属于当前登录用户的订单，不属于本人视为不存在
     */
    private ProductOrder getOwnOrder(Long orderId) {
        Long userId = UserHolder.getUser().getId();
        ProductOrder order = getById(orderId);
        if (order == null || !order.getUserId().equals(userId)) {
            return null;
        }
        return order;
    }

}
