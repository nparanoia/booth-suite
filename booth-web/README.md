# booth-web

会员端商城与店主后台，基于 Vue 3、TypeScript 与 Vite。

## 功能

**会员端 `/`**

- 首页轮播导购、特色服务入口、分类悬浮菜单、搜索与多规格商品详情
- 购物车 / 结算 / 秒杀抢购 / 领券中心 / 订单详情与个人中心
- 智能客服（`booth-agent`，支持从订单详情带单进入、可用模型切换、安全 Markdown 渲染、政策来源溯源与确认卡交互）

**店主后台 `/admin`**

- 今日店况概览、商品货架、分类与品牌、订单管理（含关闭后到账待退款与原路退款操作）、会员、售后
- 营销与秒杀活动配置、RBAC 角色与权限管理
- 客服运营摘要、对话取证查询、时效知识库维护与 `NEED_RECONCILE` 写操作人工核销（需管理员登录）

## 启动

先启动 `booth-cloud`（网关 `8080`）。需要客服时再启动 `booth-agent`（`8091`）。

```bash
cd booth-web
npm install
npm run dev
```

- 会员端：`http://localhost:5173/`
- 店主后台：`http://localhost:5173/admin`（`admin` / `admin123`，仅本地）

开发代理见 `vite.config.ts`：`/gw` → `8080`，`/agent` → `8091`。  
环境变量见 `.env.example`。生产反代示例：[`nginx.example.conf`](nginx.example.conf)。

## 测试与构建

```bash
npm run lint
npm run test
npm run build
```

## Security

详见 [SECURITY.md](SECURITY.md)。生产环境请收紧 CSP，并按需升级 Cookie 会话策略。

## License

[MIT](LICENSE)
