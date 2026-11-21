# 内部系统调用工作流 Webhook

## 配置入口

1. 启动EDI：项目根目录运行 `bash scripts/dev.sh start`，打开 `http://127.0.0.1:8091/#/flows`。
2. 选择交易伙伴和855/856工作流，保存、校验并发布包含Webhook的链路。点击已发布的Webhook节点进入配置。
3. 设置启用、自动发送、鉴权与IP白名单。自动发送关闭时接收仍保存记录，之后在订单记录中确认发送。
4. 填写内部系统可以访问的EDI服务器地址，例如 `https://edi.example.com` 或 `http://192.168.1.10:8091`。可包含代理路径前缀。该地址用于生成调用说明，不会自动配置DNS、代理或开放公网端口。
5. 需要鉴权时点击「生成令牌」→「复制令牌」，保存到内部系统的安全配置，再点击「保存Webhook配置」。生成但未保存不会改变当前令牌。令牌仅保存SHA-256哈希，管理API不返回明文；保存新令牌后旧令牌失效。
6. 保存后复制URL和调用示例。关闭鉴权时省略Authorization头。IP限制开启时至少填写一条允许的IP或CIDR，例如 `192.168.1.20`、`192.168.1.0/24`、`2001:db8::/64`。填写EDI收到请求时的内部系统出口IP；IP与令牌限制可同时启用。

配置按交易伙伴+工作流编号+节点ID独立保存在 `edi_workflow_webhook`，不存入交易伙伴AS2/X12设置。当前已实现的855、856执行器各支持一个Webhook入口；850使用AS2接收，尚未实现业务执行器的工作流无法启用Webhook。发布更换入口节点ID后，新节点需要重新保存配置，不会继承旧节点的IP限制开关或凭据；旧节点URL停止接收。

## 请求契约

- 方法：`POST`，格式：`Content-Type: application/json`，请求体最大256KiB。
- URL：`{EDI访问地址}/api/webhooks/partners/{partner}/workflows/{workflow}/nodes/{nodeId}`。以配置页面生成的实际URL为准。
- 鉴权开启：`Authorization: Bearer <Webhook令牌>`；管理令牌不作为Webhook令牌使用。
- 855请求体：订单确认 `OrderConfirmation`；856请求体：发货 `ASN`。
- `202`：通知已保存，并非已向伙伴发送或对方业务接受。查看订单模块的订单确认或856发货记录，检查回传和MDN状态。
- `401`：令牌缺失/错误，或Webhook/工作流未启用。
- `403`：来源IP不在白名单。
- `404`：节点不属于当前已发布入口，或没有对应业务执行器。
- `409`：同一业务幂等编号提交不同内容；不会覆盖旧记录。
- `413`：请求超过256KiB；`400`：请求JSON或映射无效。

将 [856 JSON](samples/order856/asn.json) 保存为 `asn.json`。将下方地址、伙伴、节点与令牌替换成配置页面的实际值：

```bash
curl --request POST 'https://edi.example.com/api/webhooks/partners/UI_TEST/workflows/856/nodes/WEBHOOK' \
  --header 'Content-Type: application/json' \
  --header 'Authorization: Bearer <WEBHOOK_TOKEN>' \
  --data-binary @asn.json
```

855使用其独立的URL、令牌及OrderConfirmation JSON。855旧地址 `/api/webhooks/partners/{partner}/order855`、856旧地址 `/api/webhooks/partners/{partner}/order856` 保留兼容，它们执行当前入口节点同样的鉴权与IP检查。已有令牌首次保存新节点设置时保持有效，不需要从数据库取明文。

## 代理与IP识别

直接调用EDI时按TCP连接对端IP检查，默认不信任客户端自带 `X-Forwarded-For`。通过受控Nginx代理时：

1. Nginx入口应正确设置真实来源IP，直接连接场景可使用 `proxy_set_header X-Forwarded-For $remote_addr;`。多层代理/隧道需要各层正确验证并传递来源，不能直接信任外部提交的IP。
2. 在EDI环境配置 `EDI_WEBHOOK_TRUSTED_PROXIES=127.0.0.1,::1`（按实际代理对端填写，可用CIDR），再重启。仅从这些TCP对端收到的转发头会被使用，算法从右向左跳过可信代理，取最近的非可信来源。
3. 保持 `server.forward-headers-strategy=none`，避免在本模块检查前被其他组件改写连接IP。
4. IP白名单填业务调用方出口IP，不能将代理IP当成所有调用方的身份。Nginx示例文件已包括新节点URL的POST转发规则，修改模板不会自动改变正在运行的代理。

开发环境默认自动建表。生产关闭自动建表时先执行 [workflow-webhook.sql](../dev-ops/mysql/sql/workflow-webhook.sql)。配置页面只生成请求说明，实际网络连通和代理路由仍由部署地址决定。
