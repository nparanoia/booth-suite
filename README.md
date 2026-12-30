# Booth Suite

[![CI](https://github.com/nparanoia/booth-suite/actions/workflows/ci.yml/badge.svg)](https://github.com/nparanoia/booth-suite/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-2563eb.svg)](LICENSE)
![Java](https://img.shields.io/badge/Java-17%2B-ED8B00?logo=openjdk&logoColor=white)
![Spring Cloud](https://img.shields.io/badge/Spring_Cloud-6DB33F?logo=springboot&logoColor=white)
![Spring AI](https://img.shields.io/badge/Spring_AI-059669)
![Vue 3](https://img.shields.io/badge/Vue-3-4FC08D?logo=vuedotjs&logoColor=white)

自营电商全链路系统，基于 Spring Cloud 与 Vue 3 构建，集成多模型智能客服 Agent，覆盖商品导购、秒杀下单、交易一致性保障、RBAC 店主后台与智能售后闭环。

本地 Docker Compose 即可一键联调；默认内置账号与测试参数仅用于本机演示。

## 演示视频

> 完整交互录屏待补充（录制后上传至 GitHub 附件，将生成的 `https://github.com/user-attachments/assets/...` 链接单独一行粘贴到此处，即可直接渲染为可点击播放的原生 HTML5 视频，不占用仓库体积）。

演示流程：**商城前台浏览与秒杀下单** → **订单带单进入智能客服（SSE 流式问答 + 政策溯源）** → **点击写操作二次确认卡直调商城创建售后单** → **店主后台与客服运营台查看对话取证与核销状态**。

<!-- 录制完成后，将下方占位注释替换为单独一行的 GitHub 原生视频 URL：
https://github.com/user-attachments/assets/YOUR_VIDEO_ID
-->

## 系统架构

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/architecture-dark.svg" />
    <source media="(prefers-color-scheme: light)" srcset="assets/architecture-light.svg" />
    <img src="assets/architecture-light.svg" alt="Booth Suite 系统架构图" width="100%" />
  </picture>
</p>

## 核心设计

### 1. 交易底座（`booth-cloud`）

- **下单一致性与逆序补偿**：一次性防重 Token + 实时算价 + 锁优惠券 + 扣积分 + 条件更新防超卖锁库存；远程或本地步骤失败时按逆序补偿，并配孤儿锁、优惠券、积分定时对账任务。
- **本地消息表（Transactional Outbox）**：延迟关单与支付/收货事件同事务落库，事务提交后投递 RabbitMQ；结合 Publisher Confirm / Mandatory Return 回调与 CAS 指数退避重试，超限进入告警终态并支持定时归档清理。
- **秒杀削峰与四方对账**：Redis Lua 原子校验限购、时间窗并预扣库存，MQ 异步落单并支持 `abort` 放弃回补令牌；后台提供 `POST /trade/admin/seckill/skus/{id}/reconcile` 核对 Redis、DB 已售/预占与待关单数量。
- **退款闭环与多级缓存**：关单后到账标记 `REFUND_REQUIRED` 并支持原路退款，退货收货联动渠道退款；商品详情采用 Caffeine + Redis 两级缓存（单飞防击穿、空值防穿透、随机 TTL 防雪崩与 Pub/Sub 广播失效），可选 Canal 增量同步至 Elasticsearch。
- **安全与权限边界**：网关统一入口并配登录/秒杀限流；会员与管理员使用 Sa-Token 隔离鉴权并支持后台 RBAC，内部 `/inner/**` 接口校验请求签名。

### 2. 智能客服 Agent（`booth-agent`）

- **写操作确认卡与通道隔离**：`prepare_return` / `prepare_cancel` / `prepare_change_address` 仅校验订单状态并生成一次性 `ticketId` 确认卡；真实写入只经 `POST /app/chat/confirm`（由确认卡按钮直调，不经过大模型），并对否定句与资格疑问句做意图防护。
- **写操作幂等日志与核销兜底**：基于一次性 `ticketId` 与 `(order_sn, action)` 进行中部分唯一索引防并发重复建单；确认阶段异常进入 `NEED_RECONCILE`，再次确认先查证商城真实状态，同时支持运营后台人工核销与写熔断开关。
- **多模型容灾与受控工具循环**：支持多套 OpenAI 兼容模型渠道动态切换并在异常时自动降级规则引擎；`ToolExecutor` 基于工具 `jsonSchema()` 自动清洗参数，配白名单、步数上限、同参熔断与有界线程池超时隔离，支持逐 token SSE 流式输出、Redis Pub/Sub 跨实例中断及 `UntrustedText` 隔离不可信内容。
- **混合检索知识库与取证留痕**：基于 PostgreSQL `pgvector` + `pg_trgm` 三元组相似 + 短语命中执行 RRF 融合检索，支持 `embedder_name` 向量空间隔离、独立 Embedding 渠道、有效期过滤与越界实体拒答；对话与工具轨迹双写 `chat_transcript` 与 `confirm_audit`。

### 3. 双端 Web 与持续集成（`booth-web` & CI）

- **会员商城**：轮播导购、悬浮分类菜单、多规格商品详情、购物车、结算、秒杀、领券与个人中心；支持从订单详情带单进入智能客服，内置模型切换器、安全 Markdown 渲染、政策来源溯源与二次确认卡交互。
- **店主与客服运营台**：今日店况看板、商品/分类/品牌管理、订单发货与原路退款、售后处理、营销与秒杀配置、RBAC 权限管理，以及客服运营台（指标统计、对话取证查询、时效知识库维护与 `NEED_RECONCILE` 人工核销）。
- **持续集成**：[`.github/workflows/ci.yml`](.github/workflows/ci.yml) 覆盖 `booth-cloud`（13 模块单测）、`booth-agent`（Maven + `pgvector/pgvector:pg16`）与 `booth-web`（ESLint + Vitest + TypeScript 构建）。

## 环境要求

- Java >= 17、Maven 3.9+
- Node.js >= 20
- Docker Desktop（Compose）

## 快速启动

### 1. 交易底座（`booth-cloud`）

Windows PowerShell：

```powershell
cd booth-cloud
powershell -File deploy\gen-env.ps1
mvn -DskipTests package
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --build
```

### 2. 前端应用（`booth-web`）

```bash
cd booth-web
npm install
npm run dev
```

### 3. 智能客服（`booth-agent`，可选）

```bash
cd booth-agent
cp .env.example .env   # PowerShell 可用 Copy-Item .env.example .env
mvn -DskipTests package
docker compose up -d --build
```

## 本地访问入口与演示账号

| 入口 | 默认地址 | 说明 |
|------|----------|------|
| 会员商城 | `http://localhost:5173/` | 注册或登录会员账号后可体验下单、秒杀与智能客服 |
| 店主后台 | `http://localhost:5173/admin` | 默认管理员 `admin` / `admin123`（仅限本地演示） |
| API 网关 | `http://localhost:8080/` | 交易底座统一入口（`booth-web` 开发代理 `/gw`） |
| 智能客服服务 | `http://localhost:8091/` | 对话与 SSE 流式入口（`booth-web` 开发代理 `/agent`） |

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

booth-agent/                 # 智能客服（Spring AI）
└── .../agent/
    ├── chat/                # 对话入口（SSE、确认/放弃与模型目录接口）
    ├── confirm/             # 确认票生命周期与参数指纹
    ├── intent/              # 意图路由与否定/疑问防护
    ├── llm/                 # 工具循环、多渠道容灾与规则降级
    ├── tool/                # Schema 校验清洗、白名单与执行控制
    ├── knowledge/           # pgvector + pg_trgm 混合检索与 RRF 排序
    ├── write/               # 写操作幂等日志、查证与熔断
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
| [`booth-agent/README.md`](booth-agent/README.md) | 智能客服接口与模型 / Embedding 配置说明 |
| [`booth-web/README.md`](booth-web/README.md) | 会员端与店主后台功能及运行说明 |
| [`SECURITY.md`](SECURITY.md) | 安全基线与生产收口清单 |
| [`.github/workflows/ci.yml`](.github/workflows/ci.yml) | 三端持续集成配置 |

## License

[MIT](LICENSE)
