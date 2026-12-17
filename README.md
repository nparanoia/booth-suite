# Booth Suite

[![CI](https://github.com/nparanoia/booth-suite/actions/workflows/ci.yml/badge.svg)](https://github.com/nparanoia/booth-suite/actions/workflows/ci.yml)

自营电商全链路系统，基于 Spring Cloud 与 Vue 3 构建，集成多模型智能客服 Agent，覆盖商品导购、秒杀下单、交易一致性保障、RBAC 店主后台与智能售后闭环。

本地 Docker Compose 即可一键联调；默认内置账号与测试参数仅用于本机演示。

<table>
  <tr>
    <td align="center" width="50%">
      <img src="assets/home-demo.webp" alt="Storefront live walkthrough" /><br />
      <sub><b>商城前台动态演示</b> · 分类悬浮导航 / 轮播 / 货架与详情 · <a href="assets/home-demo.mp4">高清 MP4</a></sub>
    </td>
    <td align="center" width="50%">
      <img src="assets/support.png" alt="Support chat with RAG sources and confirm card" /><br />
      <sub><b>智能客服</b> · 政策来源溯源 / 写操作二次确认卡</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="assets/admin.png" alt="Admin dashboard" /><br />
      <sub><b>运营管理台</b> · 今日店况 / 成交趋势 / 订单状态分布</sub>
    </td>
    <td align="center" width="50%">
      <img src="assets/ops.png" alt="Agent operations console" /><br />
      <sub><b>客服运营台</b> · 指标统计 / 对话取证 / 知识库 / 核销</sub>
    </td>
  </tr>
</table>

## 系统架构

```mermaid
flowchart LR
  Web["booth-web (会员商城 / 店主后台)"] -->|"/gw/*"| Gw["booth-gateway (Sa-Token + Sentinel 限流)"]
  Web -->|"/agent/* (SSE)"| Agent["booth-agent (Spring AI + 受控工具循环)"]

  Gw --> User["booth-user"]
  Gw --> Product["booth-product"]
  Gw --> Trade["booth-trade"]
  Gw -.->|"可选 profile: search"| Search["booth-search"]

  Agent -->|"透传会员 Bearer Token"| Gw
  Agent --> Pg["PostgreSQL (pgvector + pg_trgm)"]
  Agent --> AgentRedis["Redis (会话 / 确认票 / 跨实例 SSE 取消)"]
  Agent -.->|"多模型容灾; 异常自动降级规则引擎"| Llm["OpenAI 兼容 LLM / Embedding"]

  User & Product & Trade --> CloudInfra["MySQL 8 / Redis 7 / RabbitMQ / Nacos 3"]
  Product -.->|"binlog 增量同步"| CanalEs["Canal + Elasticsearch"]
```

## 核心工程设计

### 1. 交易底座（`booth-cloud`）

- **下单一致性与逆序补偿**：一次性防重 Token（Redis `getAndDelete` 原子消费）+ 实时算价 + 锁优惠券 + 扣积分 + 条件更新防超卖锁库存（`stock - lock_stock >= n`）；任意远程步骤或本地落库失败按相反顺序补偿，并配孤儿锁、优惠券、积分定时对账任务。
- **本地消息表（Transactional Outbox）**：订单超时延迟消息、支付/关单/收货事件与业务表同事务落库，注册 `afterCommit` 投递；结合 RabbitMQ Publisher Confirm / Mandatory Return 回调与 CAS 抢占 + 指数退避重试，超过重试上限进入人工告警终态，已确认记录支持定时归档清理（`booth.outbox.retention-days`）。
- **秒杀限流与对账闭环**：Redis Lua 脚本原子扣减库存、校验单人限购及 Redis `TIME` 时间窗；MQ 异步落单，支持 `CompletableFuture` Confirm 快速判退、抢购放弃标记（`abort`）与反向归还令牌；网关秒杀与登录均配可配置限流，并附带 `POST /trade/admin/seckill/skus/{id}/reconcile` 四方对账接口（核对 `redisSold` / `dbSold` / `dbReserved` / `openOrderQuantity`）。
- **退款闭环与支付对账**：关单后到账标记 `REFUND_REQUIRED` 并支持管理后台原路退款，售后退货收货完成联动渠道原路退款（含部分退款幂等累加校验）。
- **多级缓存与搜索增量同步**：商品详情使用 Caffeine 本地缓存 + Redis 两级缓存，短 TTL 库存/销量快照单飞防击穿、Redis 异常自动降级查库，空值缓存防穿透、随机 TTL 防雪崩，Redis Pub/Sub 广播清理多实例本地缓存；Flyway `V2` + `V3` 内置 4 品牌、7 分类、8 款上架商品与 17 个多规格 SKU；可选通过 Canal 增量同步变更至 Elasticsearch（按时间戳版本防乱序覆盖）。
- **基础安全与权限**：网关统一入口，会员/管理员使用 Sa-Token 隔离鉴权并支持后台 RBAC；内部 `/inner/**` 接口做请求签名校验。

### 2. 智能客服 Agent（`booth-agent`）

- **写操作确认卡与通道隔离**：`prepare_return` / `prepare_cancel` / `prepare_change_address` 仅校验订单归属、状态并处理多明细选品，生成一次性 `ticketId` 确认卡；真正修改商城只通过 `POST /app/chat/confirm`（点击确认卡按钮触发，不经过大模型），并对否定句（如「先别取消」）和资格疑问句（如「能退货吗」）做意图防护。
- **写操作幂等日志（`write_action_log`）与核销兜底**：基于一次性 `ticketId` 与 `(order_sn, action)` 进行中部分唯一索引防止并发重复建单；写准备工具不自动超时重试；确认阶段超时或异常均进入 `NEED_RECONCILE`，再次确认先查证商城真实状态再决定是否重放，同时支持运营后台人工核销（`/app/ops/reconcile`）与 `writeCircuitOpen` 写熔断。
- **多模型容灾切换与受控工具循环**：支持配置多套 OpenAI 兼容模型渠道（如 DeepSeek、智谱 GLM 等）并在会话请求或运营后台动态切换（`/app/chat/models`、`/app/ops/model`），上游异常时按故障链自动容灾回退规则引擎；`ToolExecutor` 基于工具声明 `jsonSchema()` 自动剥离未声明参数及空白/空值可选参数，配工具白名单、单轮步数上限、同参数熔断（`SAME_ARGS`）与有界线程池超时隔离，支持真逐 token SSE 推送与 Redis Pub/Sub 跨实例中断取消，`UntrustedText` 隔离工具回传与知识片段。
- **混合检索知识库与取证留痕**：内置 10 篇政策文档 / 33 切片语料，基于 PostgreSQL `pgvector` + `pg_trgm` 三元组相似 + 短语命中进行 RRF（`k=60`）三路融合检索，支持 `embedder_name` 向量空间隔离、独立 Embedding 渠道（自动兼容省略 `dimensions` 并截断归一化至 256 维）、有效期过滤与越界实体一致性拒答；运营指标采用 Redis Hash + `HINCRBY` 原子日桶计数，对话与工具轨迹双写 `chat_transcript` 与 `confirm_audit`（含定时保留清理）。

### 3. 前端商城与店主后台（`booth-web`）与 CI

- **会员端**：首页轮播与特色导购条、悬浮分类菜单、骨架屏加载、商品多规格详情（含优惠差价标识）、购物车、结算、秒杀、领券、订单与个人中心；内置精简悬浮入口，支持从订单详情带单进入智能客服，聊天流内置模型选择器、安全 Markdown 渲染、政策来源溯源与二次确认卡交互。
- **店主后台**：今日店况看板、商品与分类品牌管理、订单发货与原路退款、会员管理、售后处理、营销与秒杀配置、RBAC 角色权限管理，以及客服助手运营台（指标概览、对话取证查询、时效知识库维护与 `NEED_RECONCILE` 人工核销）。
- **持续集成**：[`.github/workflows/ci.yml`](.github/workflows/ci.yml) 覆盖 `booth-cloud`（13 模块单测）、`booth-agent`（Maven + `pgvector/pgvector:pg16` 服务容器）与 `booth-web`（ESLint + Vitest + TypeScript 构建）。

## 环境要求

- Java >= 17、Maven 3.9+
- Node.js >= 20
- Docker Desktop（Compose）

## 启动

### 1. booth-cloud

```powershell
cd booth-cloud
powershell -File deploy\gen-env.ps1
mvn -DskipTests package
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --build
```

### 2. booth-web

```bash
cd booth-web
npm install
npm run dev
```

### 3. booth-agent（可选）

```bash
cd booth-agent
cp .env.example .env
mvn -DskipTests package
docker compose up -d --build
```

## 项目结构

```text
booth-cloud/                 # 交易底座（Spring Cloud）
├── booth-gateway/           # API 网关
├── booth-user/              # 会员 / 管理员 / RBAC
├── booth-product/           # 商品、多级缓存与库存对账
├── booth-trade/             # 订单、本地消息表、秒杀、Mock 支付与售后
├── booth-search/            # Elasticsearch + Canal 增量同步（可选）
├── booth-common/            # 公共组件
├── booth-api/               # API 契约与内部签名
└── deploy/                  # 部署与观测配置

booth-agent/                 # 智能客服
└── .../agent/
    ├── chat/                # 对话入口（含 SSE 与确认/放弃/模型目录接口）
    ├── confirm/             # 确认票生命周期与参数指纹
    ├── intent/              # 意图路由与否定/疑问防护
    ├── llm/                 # Spring AI 工具循环、多渠道容灾与规则降级
    ├── tool/                # Schema 校验清洗、白名单、共享线程池与执行控制
    ├── knowledge/           # pgvector + pg_trgm 混合检索与 RRF 排序
    ├── write/               # 写操作幂等日志（write_action_log）、查证与熔断
    ├── session/             # 会话上下文与结构化记忆摘要
    └── store/               # 透传会员令牌调用商城网关

booth-web/                   # 会员端 + 店主后台（Vue 3）
└── src/
    ├── api/                 # 接口与 SSE 流封装
    ├── views/               # 前台页面与 RBAC 管理后台视图
    ├── components/          # 公共组件
    ├── stores/              # Pinia 状态管理
    ├── utils/               # 格式化、SSE 解析与安全 Markdown 净化
    └── router/              # 路由与权限守卫
```

## 技术栈

| 类别 | 技术 |
|------|------|
| 前端 | Vue 3、TypeScript、Vite、Pinia、Vue Router、Axios、DOMPurify |
| 后端框架 | Spring Boot 3、Spring Cloud、Spring Cloud Alibaba（Nacos） |
| 认证与数据访问 | Sa-Token、MyBatis-Plus、Flyway |
| 中间件 | MySQL、Redis、RabbitMQ、Canal（可选） |
| 智能客服 | Spring AI（多渠道 OpenAI 兼容）、PostgreSQL（pgvector + pg_trgm）、SSE |
| 可选组件 | Elasticsearch、Prometheus、Grafana、Zipkin |
| 构建与交付 | Maven、npm、Docker Compose |

## 模块与安全文档

| 文档 | 说明 |
|------|------|
| [`booth-cloud/README.md`](booth-cloud/README.md) | 交易底座模块与启动说明 |
| [`booth-agent/README.md`](booth-agent/README.md) | 智能客服接口与模型/Embedding 配置说明 |
| [`booth-web/README.md`](booth-web/README.md) | 会员端与店主后台功能及运行说明 |
| [`SECURITY.md`](SECURITY.md) | 安全基线与生产收口清单 |
| [`.github/workflows/ci.yml`](.github/workflows/ci.yml) | 三端持续集成配置 |

## License

[MIT](LICENSE)
