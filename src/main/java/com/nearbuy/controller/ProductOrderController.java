package com.nearbuy.controller;

import com.nearbuy.dto.OrderCreateDTO;
import com.nearbuy.dto.Result;
import com.nearbuy.service.IProductOrderService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * 商品订单控制器
 */
@RestController
@RequestMapping("/product-order")
public class ProductOrderController {

    @Resource
    public IProductOrderService productOrderService;

    /**
     * 领取下单幂等token（前端进结算页时调用一次，提交订单时携带，防重复下单）
     * @return token
     */
    @GetMapping("/token")
    public Result getOrderToken() {
        return productOrderService.getOrderToken();
    }

    /**
     * 下单（扣库存、生成价格快照，金额以服务端为准）
     * @param dto 下单请求，需携带进结算页时领取的token
     * @return 订单id
     */
    @PostMapping("/create")
    public Result createOrder(@RequestBody OrderCreateDTO dto) {
        try {
            return productOrderService.createOrder(dto);
        } catch (RuntimeException e) {
            // 库存不足等业务异常在事务内抛出以触发回滚，这里转成友好提示
            return Result.fail(e.getMessage());
        }
    }

    /**
     * 取消订单（仅未支付可取消，成功后回补库存）
     * @param orderId 订单id
     * @return 操作结果
     */
    @PostMapping("/cancel/{orderId}")
    public Result cancelOrder(@PathVariable("orderId") Long orderId) {
        return productOrderService.cancelOrder(orderId);
    }

    /**
     * 确认送达（演示用，已支付 -> 已送达）
     * @param orderId 订单id
     * @return 操作结果
     */
    @PostMapping("/deliver/{orderId}")
    public Result deliverOrder(@PathVariable("orderId") Long orderId) {
        return productOrderService.deliverOrder(orderId);
    }

    /**
     * 分页查询我的订单
     * @param status 订单状态，可选
     * @param current 页码
     * @return 订单列表
     */
    @GetMapping("/my")
    public Result queryMyOrders(
            @RequestParam(value = "status", required = false) Integer status,
            @RequestParam(value = "current", defaultValue = "1") Integer current) {
        return productOrderService.queryMyOrders(status, current);
    }

    /**
     * 查询订单详情（含明细）
     * @param orderId 订单id
     * @return 订单详情
     */
    @GetMapping("/{orderId}")
    public Result queryOrderDetail(@PathVariable("orderId") Long orderId) {
        return productOrderService.queryOrderDetail(orderId);
    }

}
