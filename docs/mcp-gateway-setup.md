# EDI 工具与远程 MySQL 网关配置

2026-10-06 已将旧本地联调网关的 EDI 工具注册到远程 MySQL `193.112.200.12:13306/ai_mcp_gateway_v2`。现有 `gateway_001` 员工查询工具保留，新增独立的 `edi_test`。

## 服务与 EDI 页面配置

当前 EDI 服务使用 8091，网关使用 18091。网关数据库在远程；网关 Java 服务仍运行在本机。

进入网关项目，一条命令启动后端和管理页面：

```bash
cd ../ai-mcp-gateway
bash scripts/dev.sh
```

网关目前已启动，不要同时再启动第二个实例。使用 IDEA 启动网关时，Program arguments 设置为：

```text
--server.address=127.0.0.1 --server.port=18091 --server.servlet.context-path=/api-gateway --spring.profiles.active=dev --redis.sdk.config.enabled=false
```

网关 dev 默认端口为18091，管理页面使用18093，EDI使用8091。脚本会构建并等待前后端就绪；修改代码后执行 `bash scripts/dev.sh restart`。管理界面入口为 `http://127.0.0.1:18093/admin.html#dashboard`。

EDI 页面「AI 配置 → Agent 工具」已保存以下配置：

- 启用 MCP 网关。
- 基础地址：`http://127.0.0.1:18091/api-gateway`。
- Gateway ID：`edi_test`。
- 协议版本：`2024-11-05`。
- 凭据：已加密保存。保持留空可保留已有凭据；重新填写时从本机 `data/backups/migration-20261006/gateway-api-key` 读取，不要提交 Git。

本次生成的凭据有效期为 30 天，到期需通过网关鉴权管理重新签发并更新 EDI 页面。点击「测试并读取工具」可检查连接、鉴权和工具列表。

## 注册内容与新增工具方式

`edi_search_order` 转发到 `POST http://127.0.0.1:8091/api/admin/ai/tools/order`。参数：`order` 为必填订单号字符串，`partner` 为可选伙伴编码字符串。

`edi_search_order_logs` 转发到 `POST http://127.0.0.1:8091/api/admin/ai/tools/order-logs`。参数：`order` 为订单号字符串，`start`、`end` 为 Unix 毫秒时间戳数值。它调用受控 OpenObserve 适配器；日志工具注册成功不代表 OpenObserve 已配置。需在 EDI 的日志连接配置中填写 OpenObserve 地址、组织、流和只读凭据。

工具定义保存在 `mcp_gateway_tool`，HTTP 地址、方法和超时保存在 `mcp_protocol_http`，参数映射保存在 `mcp_protocol_mapping`，网关和凭据分别保存在 `mcp_gateway` 与 `mcp_gateway_auth`。本次通过 JDBC 事务新增 1 个网关、2 个工具、2 条 HTTP 配置、5 条请求映射及 1 条凭据。

以后新增工具：先实现或确认下游业务接口，再通过网关管理功能保存 HTTP 协议配置与参数映射，最后通过 `/api-gateway/admin/save_gateway_tool_config` 注册工具及关联的 protocol ID，然后验证 MCP `tools/list` 和 `tools/call`。只有数据库中的工具名称不能产生实际业务功能。

EDI 当前 MCP 客户端只允许 `edi_search_order` 与 `edi_search_order_logs`。新增其他工具还需要在 EDI 客户端代码中显式加入允许范围并接入调用逻辑。

转发地址中的 `127.0.0.1` 指网关进程所在机器。将网关部署到其他机器或容器时，需改为该网关能访问到的 EDI 地址；同时修改 EDI 页面中的网关基础地址。EDI 客户端要求非本机地址使用 HTTPS。

## 本次验证

两个工具均通过远程库配置被 MCP `tools/list` 发现。订单工具实际鉴权调用成功，返回已有订单；日志工具实际转发成功，本次测试时间范围内返回 `NO_EVIDENCE`（没有匹配日志）。OpenObserve 未配置时则会返回 `NOT_CONFIGURED`。

迁移日志和旧网关 H2 备份位于 `data/backups/migration-20261006/`，其中可能包含配置与凭据，应仅本机保管。
