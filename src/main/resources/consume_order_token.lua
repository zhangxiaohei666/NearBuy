-- 下单幂等token原子消费：key=token，value=领取者userId
-- value 与当前登录者一致才删除并返回1，否则返回0（token不存在/已消费/属于他人）
-- Lua 保证"比对+删除"整体原子，并发重复提交只有一个能成功
if redis.call('get', KEYS[1]) == ARGV[1] then
    return redis.call('del', KEYS[1])
end
return 0
