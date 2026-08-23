# MySQL 面试复习（后端实习生专用）

> 本文档只包含三部分：
> - **第一部分**：作为后端实习生，MySQL 面试的重点复习策略与优先级
> - **第二部分**：MySQL 八大知识板块（结合 NearBuy 项目实例）
> - **第三部分**：面试官可能会问到的 MySQL 高频问题与标准答案
>
> 项目核心表速查：tb_user、tb_shop、tb_product、tb_product_order、tb_order_item、tb_payment_record、tb_voucher_order
> 关键索引：idx_user_status(user_id,status)、uk_order(order_id,order_type)、uk_user_voucher(user_id,voucher_id)、idx_shop_status(shop_id,status)、uniqe_key_phone(phone)

---

# 第一部分：实习面试重点复习指南

## 1.1 实习面试的考察逻辑

实习面试不会要求你做过亿级流量，考察的是三件事：
1. **基础是否扎实**：SQL 语法、索引、事务这些课本知识能不能说对；
2. **是否理解原理**：背结论不算数，追问一层"为什么"能不能接住；
3. **能否结合项目**：能把知识点挂到自己写过的代码上，就是加分项。

## 1.2 优先级分层（按投入产出比排序）

| 优先级 | 板块 | 原因 |
|---|---|---|
| ★★★ 必须脱稿 | 第四板块·索引 | 出现率第一，B+树、最左前缀、覆盖索引、索引失效几乎必问 |
| ★★★ 必须脱稿 | 第五板块·事务与锁 | 隔离级别、MVCC、行锁，是区分"背没背书"的分水岭 |
| ★★★ 必须脱稿 | 第二板块·项目实战 SQL | 条件 UPDATE 防超卖/防重复，你的项目最强素材 |
| ★★ 熟练复述 | 第三板块·架构底层 | SQL 执行流程、页、Buffer Pool、WAL，决定深度评价 |
| ★★ 熟练复述 | 第七板块·调优流程 | "慢 SQL 怎么排查"是最高频的过程题 |
| ★★ 熟练复述 | 第八板块·表设计题 | "设计订单表"类设计题，项目素材直接用 |
| ★ 了解即可 | 第一板块·CRUD 语法 | 太基础不会单独问，但答错会致命 |
| ★ 了解即可 | 第六板块·日志与高可用 | 进阶追问用，答出三大日志和主从复制即达标 |

## 1.3 复习方法

1. **先背结论再补原理**：每个知识点先记一句"背诵版"，再理解推导过程；
2. **项目挂钩练习**：每个板块都练一句"我项目里就是这么用的"（文档里已给出）；
3. **出声自测**：对着第三部分的问题列表自问自答，讲不顺的就是漏洞；
4. **缝合句式**：把实现挂到原理上，如"条件 UPDATE 能防并发，底层是 InnoDB 的行级排他锁把请求串行化"。

---

# 第二部分：MySQL 八大知识板块

## 板块一：基础增删改查（★）

### 1. SELECT

```sql
-- 项目：查上架商品
SELECT id, shop_id, name, price, stock FROM tb_product WHERE id = 1 AND status = 1;

-- 项目：分页查我的订单
SELECT * FROM tb_product_order
WHERE user_id = 1010 AND status = 1
ORDER BY create_time DESC
LIMIT 0, 5;   -- (页码-1)*每页条数, 每页条数
```

要点：
- 业务过滤放在 WHERE 里，不要查出来在 Java 里过滤（浪费 IO）；
- 金额用 bigint 存"分"，不用 DECIMAL/DOUBLE，避免浮点精度误差；
- **深分页问题**：`LIMIT 100000, 5` 要先扫 100005 行再丢弃。优化：延迟关联（先查主键再回表）或游标分页（`WHERE id > 上页最大id LIMIT 5`）。

### 2. INSERT

- 批量 VALUES 一次插多行比循环单条快（一次网络往返+一次事务提交）；
- 省略的列走默认值（如 `create_time DEFAULT CURRENT_TIMESTAMP`）；
- 撞唯一索引抛 DuplicateKeyException——项目用它做幂等兜底（uk_order、uk_user_voucher）。

### 3. UPDATE（项目的灵魂语句）

```sql
-- 条件扣库存防超卖
UPDATE tb_product SET stock = stock - 2 WHERE id = 1 AND status = 1 AND stock >= 2;
-- 状态机条件更新（支付/取消/关单/退款通用）
UPDATE tb_product_order SET status = 2, pay_time = NOW() WHERE id = 123 AND status = 1;
-- 条件扣余额防透支
UPDATE tb_user SET balance = balance - 2800 WHERE id = 1010 AND balance >= 2800;
```

核心原理：判断条件和修改在**同一条 UPDATE 内原子执行**，InnoDB 对命中行加排他锁，并发请求串行化，影响行数 0/1 决定成败。无需先查后改（两步之间有并发窗口）。

### 4. DELETE

项目刻意不用业务 DELETE：取消订单是 status=4，不删数据。
理由：保留审计痕迹、支撑对账分析、消息重投时能查到记录做幂等判断。清理走 DBA 归档，不走业务 DELETE。

---

## 板块二：多表查询（★★）

### 1. 项目的表关系

```
tb_user 1 ── N tb_product_order（user_id）
tb_shop 1 ── N tb_product（shop_id）
tb_product_order 1 ── N tb_order_item（order_id）
tb_payment_record ──> 订单（order_id + order_type：1券订单/2商品订单）
```

### 2. JOIN 写法

```sql
-- 订单详情：订单 + 明细
SELECT o.id, o.total_amount, o.status, i.product_name, i.price, i.quantity
FROM tb_product_order o
INNER JOIN tb_order_item i ON o.id = i.order_id
WHERE o.id = 123;

-- 支付对账：LEFT JOIN（未支付订单无记录也要显示）
SELECT o.id, o.total_amount, p.pay_value, p.status
FROM tb_product_order o
LEFT JOIN tb_payment_record p ON p.order_id = o.id AND p.order_type = 2
WHERE o.user_id = 1010;
```

- INNER JOIN：两边都有才出现；LEFT JOIN：左表全保留，右表无匹配补 NULL；
- RIGHT JOIN 语义等价于调换表序的 LEFT JOIN，团队规范一般只用 LEFT JOIN。

### 3. 追问：项目里为什么常"查两次"而不是 JOIN？

订单详情实际是两条 SQL（先查主表再查明细），原因：
1. 分页友好：主表 LIMIT 后再查明细，避免 JOIN 行数膨胀导致分页错位；
2. ORM 映射简单：MyBatis-Plus 单表 CRUD 足够；
3. 可扩展：将来分库后两条独立查询天然适配，JOIN 拆不动。

话术：JOIN 适合报表/对账类聚合查询；在线业务的详情接口更常用"主查询 + 按 IN(id) 批量查子表"。

### 4. 聚合查询

```sql
-- 各店铺销售额（仅已支付/已送达）
SELECT shop_id, SUM(total_amount) AS gmv, COUNT(*) AS cnt
FROM tb_product_order WHERE status IN (2, 3)
GROUP BY shop_id ORDER BY gmv DESC;
```

- WHERE 在分组前过滤行，HAVING 在分组后过滤组；
- GROUP BY 的列必须在 SELECT 中或在聚合函数里（only_full_group_by 模式）。

---

## 板块三：MySQL 架构与底层（★★）

### 1. 一条 SQL 的执行旅程（必背）

```
客户端 → 连接器（TCP握手、验证账号）
       → 分析器（词法/语法解析）
       → 优化器（选索引、决定JOIN顺序）
       → 执行器（校验权限，调存储引擎接口执行）
```

MySQL 8.0 已移除查询缓存：任何 UPDATE 都让该表全部缓存失效，写多读少场景命中率极低。项目缓存自己在 Redis 层做，粒度细、可控。

### 2. InnoDB vs MyISAM（必问）

| 维度 | InnoDB（项目全部使用） | MyISAM |
|---|---|---|
| 事务 | 支持 | 不支持 |
| 锁粒度 | 行锁 | 表锁 |
| 崩溃恢复 | redo log 支持 | 不支持 |
| 索引结构 | 聚簇索引（数据即索引） | 非聚簇 |
| count(*) | 需扫描 | 保存行数可直接返回 |

### 3. 数据存储结构：页 + B+树

- InnoDB 最小 IO 单位是 **16KB 的页**，行数据按主键顺序存叶子页，页间双向链表 → 范围查询高效的根源；
- **聚簇索引**：主键索引叶子节点直接存整行，一表仅一个；
- **二级索引**（如 idx_user_status）：叶子存"索引列值+主键值"，查到主键后**回表**再查聚簇索引；
- 无显式主键时 InnoDB 选唯一非空索引，再没有用隐藏 6 字节 ROW_ID。

### 4. Buffer Pool 与 WAL

- 更新先改 Buffer Pool 内存页（脏页），后台异步刷盘；
- 修改前先写 redo log（Write-Ahead Logging，顺序写，快）；
- 崩溃后按 redo log 重放恢复 → InnoDB 崩溃安全。

### 5. 字段类型设计（细节加分）

| 项目用法 | 为什么 |
|---|---|
| 金额 bigint 存分 | 无浮点误差 |
| 状态 tinyint UNSIGNED | 1 字节够存，比 int 省空间 |
| 订单主键 bigint 全局 id（RedisIdWorker） | 不暴露业务量、适配分库分表；内部流水表用自增 |
| utf8mb4 | MySQL 的 utf8 最多 3 字节存不了 emoji |
| varchar(20) 存电话 | 字符串语义，不参与运算 |
| timestamp 自动维护 | DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP |

---

## 板块四：索引（★★★ 重中之重）

### 1. 为什么用 B+树（背诵版）

> 矮胖（3~4 层存千万行，IO 少）、叶子链表（范围查询和 ORDER BY 顺序扫）、非叶只存键（单页扇出大，树更矮）。

对比：哈希不支持范围查询；红黑树高度 O(log2N) 千万行约 24 层 IO；B 树非叶也存数据导致扇出小、树更高。

### 2. 项目索引逐个分析

**① idx_user_status(user_id, status) —— 最左前缀**

```sql
SELECT * FROM tb_product_order WHERE user_id = 1010 ORDER BY create_time DESC LIMIT 5;
```

最左前缀法则：(a,b) 可服务 a、a+b 的查询，服务不了单独 b。user_id 在前是因为"我的订单"永远先按用户过滤。

**② uk_order(order_id, order_type) —— 唯一索引做幂等兜底**

一笔订单只允许一条支付记录；并发插入必有一个抛 DuplicateKeyException。唯一索引 + 代码捕获 = 数据库级幂等。

**③ uk_user_voucher(user_id, voucher_id) —— 秒杀一人一单**

MQ 可能重复投递，唯一索引是最终防线。

**④ 回表演示**

```sql
SELECT * FROM tb_product_order WHERE user_id = 1010;  -- 走二级索引，回表取整行
SELECT id FROM tb_product_order WHERE user_id = 1010; -- 覆盖索引，免回表
```

### 3. 覆盖索引与索引下推

- 覆盖索引：查询列全在索引里，免回表，优化手段第一名；
- 索引下推（ICP，5.6+）：联合索引中不满足最左的列在存储引擎层先过滤再回表，减少回表次数。

### 4. 索引失效清单（必背）

1. 索引列用函数/运算：`WHERE YEAR(create_time)=2026` ✗（改范围写法）；
2. 隐式类型转换：varchar 列传数字；
3. `LIKE '%xx'` 前缀模糊；
4. OR 一侧无索引；
5. 违反最左前缀；
6. `!=`、`NOT IN` 视数据分布，优化器可能弃用索引。

### 5. EXPLAIN 实战

```sql
EXPLAIN SELECT * FROM tb_product_order WHERE user_id = 1010 AND status = 1;
```

四列重点：
- type：const > eq_ref > ref > range > index > ALL（见到 ALL 警惕全表扫描）；
- key：实际用的索引（期望 idx_user_status）；
- rows：预估扫描行数；
- Extra：Using index=覆盖索引（好），Using filesort=额外排序（可优化）。

---

## 板块五：事务与锁（★★★ 项目的并发核心）

### 1. ACID 靠什么实现

| 特性 | 机制 |
|---|---|
| 原子性 A | undo log：每条修改有反向记录，回滚时重放 |
| 持久性 D | redo log：WAL 先写日志，崩溃可重放 |
| 隔离性 I | 锁 + MVCC |
| 一致性 C | 前三者共同保证的最终结果 |

### 2. 隔离级别

| 级别 | 脏读 | 不可重复读 | 幻读 |
|---|---|---|---|
| RU 读未提交 | 有 | 有 | 有 |
| RC 读已提交 | 无 | 有 | 有 |
| **RR 可重复读（默认）** | 无 | 无 | InnoDB 大部分场景解决 |
| Serializable | 无 | 无 | 无 |

### 3. MVCC 三件套

隐藏字段（trx_id、roll_pointer）+ undo log 版本链 + ReadView。
- RC：每次 SELECT 生成新 ReadView（能看到别人新提交的数据）；
- RR：只在事务第一次 SELECT 生成一次。

ReadView 判定规则（背诵版，追问一层就够）：ReadView 生成时快照"活跃事务列表 m_ids"。
- 版本 trx_id 等于自己 → 可见（自己事务改的）；
- trx_id < m_ids 中最小值 → 该事务已提交，可见；
- trx_id 在 m_ids 中 → 该事务未提交，不可见，沿 undo 版本链找更早版本；
- 其余（不在列表、小于最大值）→ 已提交，可见。

### 4. RR 如何解决幻读（必问）

- 快照读（普通 SELECT）：靠 MVCC，事务开始时的 ReadView 看不到后来插入的行；
- 当前读（UPDATE/SELECT FOR UPDATE）：靠间隙锁锁住范围，别人无法在间隙插入。

### 5. 三种行锁（追问必杀）

| 锁 | 范围 | 例（索引有 10、20、30） |
|---|---|---|
| 记录锁 Record | 单条索引记录 | 锁 id=20 这一行 |
| 间隙锁 Gap | 两记录之间空隙，不含记录 | 锁 (10,20)，防插入 15 |
| 临键锁 Next-Key | 记录+前间隙，左开右闭 | 锁 (10,20] |

RR 加锁规则：默认 Next-Key；等值命中唯一索引退化为记录锁；等值未命中/范围查询延伸为间隙锁。

项目挂钩：扣库存 `UPDATE ... WHERE id=1` 等值命中主键，只加记录锁，1000 并发只争抢这一行，不波及其他商品。

追问：RC 没有间隙锁——RC 靠每次新建 ReadView 解决一致性，去掉间隙锁并发更好、死锁更少，这是大厂常调成 RC 的权衡。

### 6. 行锁的触发条件与加锁分析（必问，补短板）

**一句话结论：当前读（修改/显式加锁）+ WHERE 命中索引 → 行锁；无索引可用 → 锁全表所有记录。**

**① 哪些语句会加锁（当前读 vs 快照读）**

| 语句 | 加锁？ | 说明 |
|---|---|---|
| UPDATE / DELETE | ✅ | 当前读，对扫描到的记录加 X 锁 |
| SELECT ... FOR UPDATE / LOCK IN SHARE MODE | ✅ | 显式当前读，加 X 锁 / S 锁 |
| 普通 SELECT | ❌ | 快照读，走 MVCC 不加锁 |
| INSERT | ⚠️ | 唯一索引冲突检测时对已存在记录加 S 锁 |

**② 锁的范围由"定位方式"决定，不是"条件字段都有索引"**

| WHERE 场景 | 加锁结果 |
|---|---|
| 主键/唯一索引等值，记录存在 | 记录锁，锁 1 行 |
| 普通索引等值/范围 | 锁该索引命中的所有记录，并回表锁对应聚簇索引记录（双锁） |
| 等值未命中 / 范围查询（RR） | 间隙锁/临键锁，锁住区间与空隙，防幻读插入 |
| 完全无索引可用 | 全表扫描聚簇索引，对每一行加记录锁 → 效果等同锁表（机制仍是记录锁，并非 MySQL 表锁） |

误区纠正：不是"WHERE 条件字段都是索引才触发"，而是"能否通过索引定位记录"。
`UPDATE tb_product SET stock=stock-2 WHERE id=1 AND status=1 AND stock>=2` 只有 id 是主键，
status/stock 只是定位后的过滤条件，照样只锁 id=1 这一行。

**③ 加锁分析实战（用项目 SQL 练）**

```sql
UPDATE tb_product SET stock = stock - 2 WHERE id = 1 AND status = 1 AND stock >= 2;
-- id 主键等值命中 → record lock，只锁 id=1 一行，其他商品并发不受影响

UPDATE tb_product_order SET status = 2 WHERE id = 123 AND status = 1;
-- id 主键等值命中 → record lock，状态机条件更新也是行锁

UPDATE tb_product SET stock = stock - 2 WHERE status = 1;  -- 反例：status 无索引
-- 全表扫描，每一行都加记录锁，所有商品的扣库存都被阻塞 → 等同锁表
```

**④ 锁的释放时机（高频追问）**

行锁不是语句结束就释放，而是**事务提交/回滚才释放**（autocommit=1 的单条语句除外）。
所以 @Transactional 的 createOrder 里，扣库存的锁会持有到"插订单+插明细"全部完成，
这正是长事务阻塞他人的根源。

**⑤ 悲观锁 vs 乐观锁（项目定位）**

| 方案 | 实现 | 对比 |
|---|---|---|
| 悲观锁 | SELECT ... FOR UPDATE 先加锁，再查再改 | 并发绝对安全，但语句多、锁从 SELECT 起持有到事务结束、易死锁 |
| 乐观锁 | 版本号 / 条件更新（CAS） | 冲突时失败或重试；项目用"数据库层 CAS"：判断+修改一条 UPDATE 原子完成 |

项目刻意不用 SELECT FOR UPDATE：它虽无并发窗口，但要"先加锁→查→判断→改"多条语句，
锁持有更久；条件 UPDATE 一条语句完成"判断+修改"，锁只在执行瞬间加、持有更短。

### 7. 项目事务实战

- createOrder 的 @Transactional：扣库存→插订单→插明细，任一步失败整体回滚；
- 失败要**抛异常**而不是 return：return 不触发回滚，会留下"订单已支付但钱没扣"的脏状态；
- 发 MQ 消息放在事务提交后（afterCommit）：防事务回滚残留孤儿消息；
- 行锁防超卖：并发执行同一条条件 UPDATE，行锁串行化，影响行数 0/1 判定成败；
- 不用 SELECT FOR UPDATE：条件 UPDATE 一条语句完成"判断+修改"，无并发窗口；
- 长事务危害：undo 堆积、锁持有久阻塞他人、主从延迟；项目事务控制在一次下单/一次支付粒度。

---

## 板块六：日志与高可用（★ 进阶追问）

### 1. 三大日志

| 日志 | 层级 | 作用 |
|---|---|---|
| redo log | InnoDB 引擎层 | 崩溃恢复（物理日志），循环写固定大小 |
| undo log | InnoDB 引擎层 | 事务回滚 + MVCC 版本链 |
| binlog | Server 层 | 归档、主从复制、误删恢复（逻辑日志），追加写 |

### 2. 两阶段提交（必问）

先写 redo log（prepare）→ 写 binlog → redo log（commit）。
崩溃恢复时 binlog 完整则提交、否则回滚，保证两份日志一致，避免主从不一致。

### 3. 主从复制

```
主库写 binlog → 从库 IO 线程拉取写 relay log → SQL 线程重放 → 读写分离
```

- 读多写少的店铺/商品数据适合读写分离（项目的演进方向）；
- 主从延迟导致"下单后立刻查不到"：关键读走主库，或容忍延迟。

### 4. 分库分表

- 触发：单表约 500 万行 / 2GB，或写入 QPS 打满单机；
- 订单表按 **user_id 分片**："我的订单"天然落一个分片，避免跨分片聚合；
- 分片后问题：跨分片分页、全局 id（项目 RedisIdWorker 生成的分布式 id 天然适配，自增 id 反而不行）、跨分片事务；
- 冷数据按时间归档到离线库，在线库只留近 N 个月。

---

## 板块七：SQL 调优实战流程（★★ 过程题必考）

### 1. 标准排查六步（按顺序讲）

```
① 定位：开慢查询日志 slow_query_log（long_query_time=1s）捞出慢 SQL
② 分析：EXPLAIN 看执行计划（type=ALL？key=NULL？rows 大？filesort？）
③ 诊断：对号入座找病因（没走索引/回表多/深分页/锁等待）
④ 优化：加索引、覆盖索引、改写 SQL、拆分查询
⑤ 验证：再 EXPLAIN 对比 type/key/rows 改善
⑥ 观察：灰度上线后看慢日志是否消失
```

补充手段：SHOW PROCESSLIST 看锁等待（State 列）；SHOW ENGINE INNODB STATUS 看死锁日志。

### 2. 病因药方对照

| 症状 | 病因 | 药方 |
|---|---|---|
| type=ALL | 无可用索引 | 按 WHERE/ORDER BY 列建索引 |
| 走索引但 rows 大 | 条件太宽/区分度低 | 扩联合索引列 |
| Using filesort | 排序列不在索引 | 排序列入索引或减少排序数据 |
| 回表多（SELECT *） | 二级索引查整行 | 覆盖索引，只查索引列 |
| LIMIT 100000,5 慢 | 深分页 | 延迟关联或游标分页 |
| 并发下部分请求卡住 | 锁等待/长事务 | 缩小事务粒度、固定加锁顺序 |

### 3. 优化顺序口诀

> 先量化（慢日志）再动手（EXPLAIN）；优化顺序：**SQL 改写 > 索引设计 > 表结构 > 架构（缓存/分库分表）**。
> 项目实例：商品详情直接走 Redis 缓存+逻辑过期，不打数据库——能不打数据库就不打，是最高级的优化。

---

## 板块八：表设计题（★★ 项目主场题）

### 1. 三范式与反范式

- 1NF：列不可再分；2NF：非主键列完全依赖主键；3NF：非主键列不传递依赖其他非主键列（订单表不存 shop_name，它依赖 shop_id）。
- **反范式实战理由（项目最强素材）**：tb_order_item 存 product_name/price 快照，违反 3NF 但故意的——商品会改名涨价，订单必须冻结下单时刻的数据，用冗余换历史数据不可变。

### 2. 设计题框架：设计一个订单系统

**第一步：拆表**

```
tb_product_order（主表）—— 一单一行：金额、状态、收货信息、时间轴
tb_order_item（明细表）—— 一单多行：每个商品一行（快照+数量）
tb_payment_record（支付表）—— 钱账分离：独立记录支付/退款流水
```

理由：1:N 拆法主表不随行数膨胀；支付独立便于对账（一单可能多次支付尝试/部分退款）；order_type 让两种订单共用统一收银台。

**第二步：定字段类型**——金额 bigint 存分；状态 tinyint 状态机；timestamp 自动维护。

**第三步：按查询场景定索引（"索引怎么来的"）**

| 查询场景 | 索引 |
|---|---|
| 我的订单（按状态筛选） | idx_user_status(user_id, status) |
| 商家看本店订单 | idx_shop_id(shop_id) |
| 订单详情查明细 | idx_order_id(order_id) |
| 防重复支付 | uk_order(order_id, order_type) 唯一 |
| 秒杀一人一单 | uk_user_voucher(user_id, voucher_id) 唯一 |

**第四步：防并发**——条件 UPDATE 防超卖、状态机前置条件、唯一索引兜底、延时队列关单。

### 3. 主键选型

| 方案 | 优点 | 缺点 | 项目选择 |
|---|---|---|---|
| AUTO_INCREMENT | 简单、页利用率高 | 暴露业务量、分库冲突 | 内部流水表（支付记录） |
| UUID | 全局唯一 | 无序页分裂、占 36 字节 | 不作主键（只用作 Redis token） |
| 雪花/Redis 全局 id | 趋势递增+全局唯一 | 依赖发号器 | 对外订单（RedisIdWorker） |

---

# 第三部分：面试官可能问到的 MySQL 问题

## A. 基础 SQL 类

**Q1：深分页 LIMIT 100000,10 为什么慢，怎么优化？**
> 要先扫 100010 行再丢弃前 100000 行。优化：①延迟关联——先子查询拿主键再 JOIN 回表；②游标分页——记住上页最大 id，`WHERE id > ? LIMIT 10`，配合主键索引。

**Q2：count(*)、count(1)、count(列) 的区别？**
> 前两者等价统计行数（含 NULL 行）；count(列) 不统计该列为 NULL 的行。InnoDB 会选择最小的二级索引来计数，三者性能差异极小。

**Q3：为什么不用 double 存金额？**
> 浮点有精度误差（0.1+0.2≠0.3），资金必须整数运算。项目全部 bigint 存"分"，展示时除以 100。

**Q4：先 SELECT 判断再 UPDATE 有什么问题？**
> 两步之间有并发窗口。必须一条 UPDATE 原子完成判断+修改，项目扣库存、扣余额都是这个写法，靠行锁串行化。

## B. 多表查询类

**Q5：INNER JOIN 和 LEFT JOIN 的区别？**
> INNER 只保留两表都匹配的行；LEFT 保留左表全部行，右表无匹配补 NULL。对账查"含未支付订单"用 LEFT。

**Q6：什么时候用 JOIN，什么时候分开查？**
> 报表/对账类一次性聚合用 JOIN；在线业务详情接口用"主查询+IN 批量查子表"：分页友好、映射简单、将来分库可拆。

**Q7：WHERE 和 HAVING 的区别？**
> WHERE 在分组前过滤行（不能用聚合函数），HAVING 在分组后过滤组（可用聚合函数）。

## C. 架构底层类

**Q8：一条 SQL 语句的完整执行流程？**
> 连接器→分析器→优化器→执行器→存储引擎；执行时先写 undo，再更新 Buffer Pool 内存页，再写 redo(prepare)→binlog→redo(commit)。

**Q9：MySQL 8.0 为什么删除查询缓存？**
> 任何一条 UPDATE 让该表全部缓存失效，写多场景命中率极低，维护成本反高。应用层自己在 Redis 做缓存粒度更细。

**Q10：InnoDB 和 MyISAM 的区别，怎么选？**
> 事务、行锁、崩溃恢复、聚簇索引四点 InnoDB 完胜，业务系统一律 InnoDB；MyISAM 只在纯读且要 count 秒回的历史场景有优势。

**Q11：为什么推荐自增主键/趋势递增主键？**
> InnoDB 数据按主键顺序存放，递增插入追加在页尾，页利用率高；随机主键（UUID）导致页分裂和碎片。对外业务担心自增暴露量，用趋势递增的雪花/Redis 全局 id 折中。

**Q12：数据是存在磁盘还是内存？**
> 持久化在磁盘的表空间文件；读写经过 Buffer Pool 内存缓冲，修改先改内存脏页，redo log 保证宕机不丢，后台异步刷盘。

## D. 索引类（最高频）

**Q13：为什么索引用 B+树而不是 B 树/红黑树/哈希？**
> B+树非叶只存键，单页扇出大、树矮（千万行 3~4 层），IO 少；叶子链表支持范围查询和排序；哈希只支持等值；红黑树二叉太高（约 24 层 IO）。

**Q14：什么是回表？怎么避免？**
> 二级索引查到主键后再查聚簇索引取整行叫回表。避免：覆盖索引（只查索引包含的列），或把常用列加进联合索引。

**Q15：联合索引的最左前缀原则？**
> 索引 (a,b,c) 按 a、a+b、a+b+c 排序，查询必须从最左列连续匹配。单独查 b/c 用不上；a=1 AND c=3 只有 a 部分命中。

**Q16：哪些情况索引会失效？**
> 索引列函数运算、隐式类型转换、LIKE 左模糊、OR 一侧无索引、违反最左前缀、!=/NOT IN 视分布。最终由优化器成本估算决定。

**Q17：一张表建很多索引好不好？**
> 不好。索引占空间，且每次 INSERT/UPDATE 要同步维护所有索引，写性能下降。原则：按真实高频查询建，一般单表不超 5~6 个。

**Q18：EXPLAIN 重点看什么？**
> type（目标至少 range，忌 ALL）、key（是否走预期索引）、rows（扫描行数）、Extra（Using index 好、Using filesort 要警惕）。

**Q19：前缀索引是什么？**
> 对长字符串取前 N 个字符建索引，省空间；代价是无法用于覆盖索引和 ORDER BY。适合区分度足够的前缀（如 URL、手机号前几位不行）。

## E. 事务与锁类（分水岭）

**Q20：事务的 ACID 分别靠什么实现？**
> A-undo log 回滚；D-redo log WAL 重放；I-锁+MVCC；C-前三者共同保证。

**Q21：四种隔离级别，默认哪个？**
> RU/RC/RR/Serializable，MySQL 默认 RR。RR 解决不可重复读，InnoDB 通过 MVCC+间隙锁基本解决幻读。

**Q22：MVCC 的原理？**
> 每行有隐藏列 trx_id 和 roll_pointer 指向 undo 版本链；事务读时生成 ReadView（活跃事务列表），按可见性规则沿版本链找第一个可见版本。RC 每次读建视图，RR 只在第一次读建。

**Q23：当前读和快照读的区别？**
> 快照读是普通 SELECT，读 MVCC 历史版本不加锁；当前读是 UPDATE/DELETE/INSERT/SELECT FOR UPDATE/LOCK IN SHARE MODE，读最新数据并加锁。

**Q24：RR 怎么解决幻读？**
> 快照读靠 MVCC 看不到新插入的行；当前读靠间隙锁锁住范围阻止插入。

**Q25：记录锁、间隙锁、临键锁的区别？**
> 记录锁锁单行；间隙锁锁两记录间空隙防插入；临键锁=记录+前间隙（左开右闭）。RR 默认 Next-Key，等值命中唯一索引退化为记录锁。RC 没有间隙锁。

**Q26：什么情况会死锁？怎么避免？**
> 两个事务以不同顺序交叉持有并等待对方的锁。避免：固定加锁顺序、缩短事务、单行粒度操作；InnoDB 有死锁检测会回滚代价小的事务。

**Q27：@Transactional 什么时候失效？**
> 方法非 public、自调用（绕过代理）、异常被 catch 吞掉、抛的是受检异常但没配置 rollbackFor、数据库引擎不支持事务。项目教训：业务失败必须抛异常，return 不回滚。

## F. 日志与高可用类

**Q28：redo log 和 binlog 的区别？**
> redo 是 InnoDB 引擎层物理日志（某页某偏移改成什么），循环写，用于崩溃恢复；binlog 是 Server 层逻辑日志（语句/行变更），追加写，用于主从复制和数据恢复。

**Q29：为什么需要两阶段提交？**
> 保证 redo 和 binlog 一致。prepare→binlog→commit；崩溃恢复时 binlog 完整就提交，否则回滚，防止主从数据不一致。

**Q30：主从复制原理？主从延迟怎么解决？**
> 主库 binlog→从库 IO 线程写 relay log→SQL 线程重放。延迟解决：关键读走主库、并行复制、半同步复制、业务容忍+重试读主。

**Q31：单表多大数据量考虑分表？订单表怎么分？**
> 约 500 万行/2GB。订单按 user_id 分片，"我的订单"落单分片；全局 id 用雪花/Redis 发号器（自增 id 会冲突）；冷数据按时间归档。

## G. 调优与场景类

**Q32：线上有个 SQL 很慢，你怎么排查？**
> 六步：慢日志定位→EXPLAIN 分析→对病因（缺索引/回表/深分页/锁等待）→优化（索引/覆盖/改写）→再 EXPLAIN 验证→上线观察。

**Q33：UPDATE 很慢可能是什么原因？**
> 缺索引导致全表扫描锁定大量行；大事务长时间持锁；唯一索引冲突；批量过大。项目对策：条件更新命中主键、单订单小事务。

**Q34：让你设计订单表，你怎么做？**
> 四步：拆表（主表+明细+支付，1:N 拆分、钱账分离）→ 定类型（金额 bigint 分、状态 tinyint 状态机）→ 按查询定索引（我的订单 idx_user_status、防重复 uk_order）→ 防并发（条件更新+唯一索引兜底）。

**Q35：订单为什么要存价格快照（反范式）？**
> 商品会改价改名下架，订单必须冻结下单时刻的商品名和单价，否则历史订单展示和对账失真。用空间冗余换数据不可变。

**Q36：你的项目怎么防超卖/防重复支付？**
> 防超卖：`UPDATE stock=stock-? WHERE stock>=?` 行锁原子扣减，影响行数判成败，失败事务回滚；防重复支付：订单条件更新 `WHERE status=1` 单赢者闸门 + uk_order 唯一索引兜底，扣款在闸门之后。

## H. 锁与并发场景类（补短板新增）

**Q37：什么情况下会触发行锁？什么情况会锁全表？**
> 触发条件：当前读（UPDATE/DELETE/SELECT FOR UPDATE）+ WHERE 能命中索引 → 只锁命中的索引记录（行锁）。
> 锁全表：WHERE 无索引可用 → 全表扫描聚簇索引，对每一行加记录锁，效果等同锁表（机制仍是记录锁）。
> 关键不是"条件字段都是索引"，而是"能否通过索引定位"；普通 SELECT 是快照读不加锁。

**Q38：悲观锁和乐观锁的区别？项目用哪种？**
> 悲观锁：SELECT FOR UPDATE 先加锁再操作，并发绝对安全，但锁持有久、语句多、易死锁；
> 乐观锁：版本号或条件更新（CAS），冲突时失败/重试，适合读多写少。
> 项目用"数据库层乐观锁"：`UPDATE stock=stock-? WHERE stock>=?` 判断+修改一条 UPDATE 原子完成，返回行数 0/1 判成败。

**Q39：锁什么时候释放？为什么长事务危险？**
> 事务提交/回滚时释放（autocommit 单条语句除外）。长事务：锁持有久阻塞他人、undo log 堆积、主从延迟放大。
> 项目事务粒度：一次下单/一次支付，不包远程调用、不发 MQ（消息在事务提交后发）。

---

# 附：考前速记卡

1. B+树：矮胖少 IO、叶子链表范围快、非叶只存键扇出大。
2. 回表/覆盖/最左前缀：二级索引拿主键再查聚簇=回表；查询列全在索引=覆盖；联合索引从最左连续匹配。
3. 索引失效：函数、隐式转换、左模糊、OR、违最左、!=/NOT IN。
4. MVCC：隐藏列+undo版本链+ReadView；RC 每次读建视图，RR 首次读建一次。
5. RR 幻读：快照读靠 MVCC，当前读靠间隙锁。
6. 三种行锁：记录/间隙/临键；唯一索引等值命中退化为记录锁。
7. ACID：A-undo、D-redo、I-锁+MVCC、C-前三者。
8. 两阶段提交：redo(prepare)→binlog→redo(commit)，保主从一致。
9. 慢 SQL 六步：慢日志→EXPLAIN→找病因→优化→验证→观察。
10. 优化顺序：SQL 改写 > 索引 > 表结构 > 架构（缓存/分库分表）。
11. 反范式：订单快照冻结下单时刻价格名称。
12. 主键选型：对外业务全局 id，内部流水自增。
13. 防超卖：条件 UPDATE 行锁原子扣减。
14. 幂等：条件更新 + 唯一索引兜底。
15. 事务失效：自调用、吞异常、受检异常未配 rollbackFor。
16. 分库分表：500 万行/2GB 触发，订单按 user_id 分片。
17. 行锁触发：当前读+索引定位锁记录；无索引锁全表所有行（等同锁表，机制是记录锁）。
18. 悲观锁 SELECT FOR UPDATE 锁持有久；条件 UPDATE 一条语句 CAS，项目用后者。
19. 锁释放：事务提交/回滚才释放；长事务=锁持有久+undo 堆积+主从延迟。
