# booth-agent

挂载于 `booth-cloud` 的智能客服服务：支持查单、政策问答，以及退货 / 取消待付款 / 改地址确认卡办理能力。

写操作在工具层核对归属与状态后生成一次性 `ticketId` 确认卡，必须由用户在确认卡点击确认（`POST /app/chat/confirm`）后才通过 `write_action_log` 幂等日志提交商城网关，具备写熔断、部分唯一索引并发防重与超时查证能力。Web 主路径使用 SSE：`POST /app/chat/stream`。

## 启动

先启动 `booth-cloud` 网关（默认 `8080`）。

```bash
cd booth-agent
cp .env.example .env   # 按需修改
mvn -DskipTests package
docker compose up -d --build
```

- Agent: `http://localhost:8091`
- PG (pgvector): `5433`
- Redis: `6380`

网关地址默认 `host.docker.internal:8080`，可通过环境变量覆盖。

本机直接运行 jar：

```bash
powershell -File scripts\up-deps.ps1
java -jar target\booth-agent-1.0.0-SNAPSHOT.jar
```

## 接口

| Endpoint | 说明 |
|----------|------|
| `POST /app/chat` | 同步对话（降级） |
| `POST /app/chat/stream` | SSE 真流式对话（Web 主路径） |
| `POST /app/chat/cancel` | 取消生成（支持跨实例 Redis Pub/Sub 广播） |
| `POST /app/chat/confirm` | 确认卡提交写操作（不经过大模型） |
| `POST /app/chat/confirm/discard` | 取消并销毁确认卡 |
| `GET /app/ops/summary` | 运营摘要（管理员 Token） |
| `GET /app/ops/chats` | 对话与工具轨迹取证查询（管理员 Token） |
| `GET / POST / DELETE /app/ops/knowledge` | 时效知识库增删查（管理员 Token） |
| `GET /app/ops/reconcile` | 待人工核销写操作列表（管理员 Token） |
| `POST /app/ops/reconcile/{id}/resolve` | `NEED_RECONCILE` 写操作人工核销（管理员 Token） |

工具白名单：`query_order`、`list_returns`、`prepare_return`、`prepare_cancel`、`prepare_change_address`、`transfer_human`、`search_policy`；`IntentRouter` 对否定句与资格疑问句做写操作防护，`UntrustedText` 对工具回传、知识片段与摘要做提示词隔离。

未配置模型密钥或上游异常时自动降级规则引擎与内置 256 维 n-gram 向量；配置 OpenAI 兼容密钥后可由模型选工具（支持标准与版本化地址如 `/v4`），并支持通过 `BOOTH_AGENT_EMBEDDING_PROVIDER`、`OPENAI_EMBEDDING_BASE_URL`、`OPENAI_EMBEDDING_API_KEY` 独立配置语义 Embedding 渠道。

政策知识库内置 `classpath:knowledge/*.md` 共 10 篇文档 / 33 个切片，采用 pgvector 向量 + 短语 RRF（`k=60`）混合检索、支持 `embedder_name` 向量空间隔离与 `valid_from` / `valid_to` 有效期过滤。

Swagger 默认关闭：`BOOTH_SWAGGER_ENABLED=true` 可开启。

## 测试与评测

```bash
# 全量单测与集成测试（需 PG + pgvector 5433）
mvn test

# 离线确定性回归（40 条分层评测集 → target/golden-metrics.json）
mvn -Dtest=GoldenMetricsReportTest test

# 真实模型与语义 Embedding 联调评测（需在 .env 配置密钥 → target/live-metrics.json）
mvn -Dtest=LiveFiveMetricsReportTest test
```

## Security

详见 [SECURITY.md](SECURITY.md)。

## License

[MIT](LICENSE)
