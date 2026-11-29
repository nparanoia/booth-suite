# booth-cloud

自营电商交易底座：基于 Spring Cloud 提供 API 网关、用户、商品与交易服务，并支持可选的搜索与观测组件。

## 模块

| 模块 | 端口 | 职责 |
|------|------|------|
| booth-gateway | 8080 | API 网关 |
| booth-user | 8081 | 会员 / 管理员 / RBAC |
| booth-product | 8082 | 商品与库存 |
| booth-trade | 8083 | 订单 / Mock 支付 / 售后 |
| booth-search | 8084 | Elasticsearch（profile `search`） |

## 启动

```powershell
cd booth-cloud
powershell -File deploy\gen-env.ps1
mvn -DskipTests package
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --build
```

`gen-env` 会生成 `deploy/.env`（已 gitignore）。请确认 Nacos token 非空。

```text
# search
docker compose -f deploy/docker-compose.yml --env-file deploy/.env --profile search up -d

# observability
docker compose -f deploy/docker-compose.yml --env-file deploy/.env --profile obs up -d
```

默认库名：`booth_user` / `booth_product` / `booth_trade`。容器名 `booth-*`。

## 说明

- 管理员：`admin` / `admin123`（仅本地）
- 商品种子：Flyway `V2` + `V3` 多品类演示目录（4 品牌、7 分类、8 款上架商品、17 个多规格 SKU）
- 支付与退款：Mock 支付并预留渠道扩展接口；支持关单后到账 `REFUND_REQUIRED` 标记与管理后台/售后收货联动原路退款
- 交易一致性：下单逆序补偿 + 孤儿锁对账；本地消息表 + Publisher Confirm 指数退避重投；秒杀 Lua 预扣 + MQ 异步落单 + 四方对账修复
- 缓存与搜索：商品详情 Caffeine + Redis 两级缓存、短 TTL 库存快照单飞与广播失效；可选 Canal + Elasticsearch 按时间戳版本增量同步
- 安全与限流：网关统一 Sa-Token 鉴权与 RBAC，网关秒杀与登录均配可配置限流；客服写操作由 `booth-agent` 确认卡触发并回调本仓网关，订单归属与状态校验由本仓完成

## 测试与压测

```bash
# 13 个模块单元测试
mvn test
```

- 秒杀并发与一致性压测：[`perf/seckill.js`](perf/seckill.js)（`k6` 脚本，支持单用户与 `USERS_FILE` 多用户 Token 池；压测后待 `booth.seckill.order` 队列排空，可调用 `POST /trade/admin/seckill/skus/{id}/reconcile` 核验 `redisSold` / `dbSold` / `dbReserved` / `openOrderQuantity` 四方一致）
- JMeter 压测计划：[`perf/order.jmx`](perf/order.jmx)（并发锁库存下单）、[`perf/seckill.jmx`](perf/seckill.jmx)（秒杀链路）

## Security

详见 [SECURITY.md](SECURITY.md)。默认关闭 API 文档与多余 Actuator；`gen-env` 可为本机打开 Mock / 文档。

## License

[MIT](LICENSE)
