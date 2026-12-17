# booth-agent

挂载于 `booth-cloud` 的智能客服服务：支持售前商品导购、查单、政策问答，以及退货 / 取消待付款 / 改地址确认卡办理能力。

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
- PG (`pgvector`): `5433`
- Redis: `6380`

网关地址默认 `host.docker.internal:8080`，可通过环境变量覆盖。

本机直接运行 jar：

```powershell
powershell -File scripts\up-deps.ps1
java -jar target\booth-agent-1.0.0-SNAPSHOT.jar
```

## 接口

| Endpoint | 说明 |
|----------|------|
| `POST /app/chat` | 同步对话（降级） |
| `POST /app/chat/stream` | SSE 真流式对话（Web 主路径） |
| `POST /app/chat/cancel` | 取消生成（支持跨实例 Redis Pub/Sub 广播） |
| `GET /app/chat/models` | 查询可用模型渠道与当前激活模型 |
| `POST /app/chat/confirm` | 确认卡提交写操作（不经过大模型） |
| `POST /app/chat/confirm/discard` | 取消并销毁确认卡 |
| `GET /app/ops/summary` | 运营摘要（管理员 Token） |
| `POST /app/ops/model` | 动态切换默认模型渠道（管理员 Token） |
| `GET /app/ops/chats` | 对话与工具轨迹取证查询（管理员 Token） |
| `GET / POST / DELETE /app/ops/knowledge` | 时效知识库增删查（管理员 Token） |
| `GET /app/ops/reconcile` | 待人工核销写操作列表（管理员 Token） |
| `POST /app/ops/reconcile/{id}/resolve` | `NEED_RECONCILE` 写操作人工核销（管理员 Token） |

- **工具白名单与参数治理**：注册 `query_order`、`list_orders`、`list_returns`、`search_products`、`get_product_detail`、`prepare_return`、`prepare_cancel`、`prepare_change_address`、`transfer_human`、`search_policy`、`calculate` 共 11 个工具；`ToolExecutor` 基于工具 `jsonSchema()` 自动剥离未声明及空值可选参数并执行同参数判重（`SAME_ARGS`），`IntentRouter` 对否定句与资格疑问句做写操作防护，`UntrustedText` 对工具回传、知识片段与摘要做提示词隔离。
- **多模型容灾与降级**：支持同时配置多套 OpenAI 兼容渠道（支持标准与 `/v4` 等版本化路径及思考模式控制），支持请求级指定与异常链自动切换；无密钥或上游异常时自动降级规则引擎与内置 256 维 n-gram 向量。Embedding 支持通过 `BOOTH_AGENT_EMBEDDING_PROVIDER`、`OPENAI_EMBEDDING_BASE_URL`、`OPENAI_EMBEDDING_API_KEY` 独立配置（自动兼容省略 `dimensions` 并截断归一化至 256 维）。
- **混合检索知识库**：内置 `classpath:knowledge/*.md` 共 10 篇政策文档 / 33 切片，基于 `pgvector` 向量 + `pg_trgm` 三元组相似 + 短语命中 RRF（`k=60`）三路融合排序，支持 `embedder_name` 向量空间隔离、`valid_from` / `valid_to` 有效期过滤与越界实体一致性拒答。

Swagger 默认关闭：`BOOTH_SWAGGER_ENABLED=true` 可开启。

## 测试

```bash
# 全量单测与集成测试（需 PG + pgvector 5433）
mvn test
```

## Security

详见 [SECURITY.md](SECURITY.md)。

## License

[MIT](LICENSE)
