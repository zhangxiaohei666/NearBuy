local voucherStock = KEYS[1]--库存key
local voucherOrder = KEYS[2]--订单key
local userId = ARGV[1]--用户id
local voucherId = ARGV[2]--优惠券id
local orderId = ARGV[3]--订单id

-- 获取库存值
local stock = redis.call('get', voucherStock)
-- 判断库存是否存在，如果不存在或小于等于0则返回库存不足
if stock == false or tonumber(stock) <= 0 then
    return 1
    --1 - 库存不足
end

if redis.call('sismember', voucherOrder, userId) == 1 then
return 2
    --2 - 重复购买
end

redis.call('incrby', voucherStock, -1)
redis.call('sadd', voucherOrder , userId)
--0 - 抢购成功

--发送消息到队列中
redis.call('xadd', 'stream.order', '*', 'userId', userId, 'voucherId', voucherId, 'id', orderId)

return 0