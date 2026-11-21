# 本机 EDI 公网联调：安装、启动、停止

适用于你的 Mac：后端端口 **8091**，公网通过代理端口 **18092** 接入。后端按平时方式启动即可；前端不需要单独为隧道启动。

## 1. 安装工具（第一次做）

打开 Mac「终端」，执行：

```bash
brew install cloudflared nginx
```

如果提示 `brew: command not found`，先按 [Homebrew 官网](https://brew.sh/zh-cn/)安装 Homebrew，完成官网提示的 PATH 设置，再执行上面的命令。已安装工具可跳过。

## 2. 确认后端已启动

打开：

```text
http://127.0.0.1:8091/#/partners
```

能正常看到伙伴配置，再继续。你已经重启后端，不需要重复启动。

## 3. 启动本地代理

在第一个终端执行：

```bash
cd /Users/xuling/ytproject/aiproject/ai-edi
nginx -t -c "$PWD/docs/as2-interop/nginx-as2-tunnel.conf"
nginx -c "$PWD/docs/as2-interop/nginx-as2-tunnel.conf" -g 'daemon off;'
```

看到 `test is successful` 表示配置检查通过。最后一条命令持续运行，保持窗口打开。

代理配置项目已提供，无需自己编写：只把 AS2 接收请求转发到后端，避免公开整个管理后台。

如果提示 `Address already in use`，说明 18092 已被占用；用下面命令检查，确认是此前的 AS2 代理时直接复用：

```bash
lsof -nP -iTCP:18092 -sTCP:LISTEN
```

## 4. 启动 cloudflared

**再打开一个终端窗口**，执行：

```bash
cloudflared tunnel --url http://127.0.0.1:18092
```

日志会给出一个这样的公网地址：

```text
https://本次生成的名称.trycloudflare.com
```

复制日志中本次生成的地址，保持这个终端运行。这里使用临时隧道，无需登录 Cloudflare，也无需购买域名。[官方说明](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/)

## 5. 更新双方配置并测试

伙伴页「本方 · 提供给知行之桥」里有「重启 Cloudflare 并更新对外地址」。开发配置已开启本机隧道控制时，点一次会检查 18092 代理、重启指向该端口的临时隧道，并把新的 `https://…trycloudflare.com` 写入对外访问地址。接收 URL 仍需复制到知行之桥；公钥不用更换。该按钮只在本机管理接口可用，生产配置默认关闭。

手工填写时：

1. 在本方 EDI 的本方身份/接收配置中，将「对外访问地址」设为刚复制的 `https://…trycloudflare.com`，保存。
2. 系统自动生成完整接收 URL：`https://…trycloudflare.com/api/as2/receive`。
3. 在知行之桥的 AS2 端口，将发送到本方的接收 URL 更新为这个**完整 URL**，保存。
4. 从知行之桥发送测试报文，在本方「通信事件与报文记录」查看接收记录；850 订单再到「订单同步」查看处理结果。

本方 AS2 ID 和公钥证书不变时，不需要重新生成或上传。联调期间保持后端、代理、cloudflared 运行，电脑不要睡眠。

## 6. 不用时怎么停

等当前报文及 MDN 返回后：

1. 在运行 **cloudflared** 的终端按 **Ctrl+C**，关闭公网入口。
2. 在另一个终端执行下面命令，停止本次代理：

```bash
cd /Users/xuling/ytproject/aiproject/ai-edi
nginx -c "$PWD/docs/as2-interop/nginx-as2-tunnel.conf" -s quit
```

后端可以继续运行，不需要删除订单、伙伴或证书。

## 7. 下次怎么重新开

**不用重新安装。** 按第 2 → 3 → 4 → 5 步操作即可。

**每次重新启动临时隧道，会生成新地址，必须同步更新本方对外访问地址和知行之桥接收 URL。** 旧地址不能继续使用，之前的 `UnknownHostException` 就需要先检查是否仍在使用旧域名。

## 常见问题

- **502**：先确认后端 8091 和代理 18092 都已启动。
- **Connection timed out**：检查隧道窗口是否仍运行，以及知行之桥是否填了本次完整接收 URL。
- **UnknownHostException**：重新核对本次生成的域名，别使用上次的临时地址。

安装命令依据 [Cloudflare macOS 安装说明](https://developers.cloudflare.com/tunnel/downloads/)。此方案用于临时联调；需要长期固定地址时再配置正式隧道。

## 855 Webhook 接入

代理配置现已支持 `POST /api/webhooks/partners/伙伴编码/order855`，携带伙伴专用Bearer令牌，正文上限256KiB。已有代理运行时先 `nginx -t -c "$PWD/docs/as2-interop/nginx-as2-tunnel.conf"`，再执行同配置的 `nginx -s reload`。内部系统填写当前隧道域名加上述完整路径，管理页面仍不公开。接收启用、令牌和发送方式按 [855操作文档](order855.md) 配置。

## 856 Webhook 接入

代理示例支持 `POST /api/webhooks/partners/伙伴编码/order856`，Bearer令牌与855独立，正文最大256KiB。公网使用前按既有流程检查并加载代理配置，再填入内部系统完整URL。此次开发只更新代理示例，不自动修改正在运行的公网代理。856工作流的接收及发送配置见 [856文档](order856.md)。


## 997回传502排查（2026-10-08）

隧道在线且GET接收地址返回403，不能证明AS2的POST已转发到后端：GET可能只被Nginx的方法限制拦截。

本次502来自运行中的旧Nginx配置仍指向8092，而当前EDI监听8091。实际主进程使用`/tmp/edi-as2-nginx.conf`，不是仓库配置；临时文件已丢失，因此直接用仓库配置执行`nginx -s reload`没有找到正确PID。已恢复旧主进程的AS2专用配置，将上游修正为8091并重载，公网域名不变。

遇到相同问题，先查看`/tmp/edi-as2-nginx-error.log`中的`upstream`，并通过`lsof -nP -iTCP:18092 -sTCP:LISTEN`找到代理进程，用`ps -p 主进程PID -o args=`核实真实`-c`配置路径。不要仅因为18092已有监听就复用过期配置；实际运行配置必须与8091后端一致。若旧临时配置丢失，应恢复它并向已核实的AS2代理主进程发送HUP，或停止该代理后按本文从仓库配置重新启动。

修复后可以用不含AS2身份的诊断POST验证转发（不会创建EDI业务任务）：

```bash
curl -i --request POST 'https://当前隧道域名/api/as2/receive' \
  --header 'Content-Type: application/edi-x12' \
  --data-binary 'AS2 routing diagnostic - not an EDI document'
```

返回HTTP400和`AS2 身份请求头缺失或重复`，说明请求已经到达EDI接收器；这个诊断不是有效AS2报文，也不代表997已接收。修复入口后，在知行之桥重新发送失败的997，原846无需重发。
