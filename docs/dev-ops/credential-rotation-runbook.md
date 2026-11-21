# AUD-P0-003 历史 Git 数据库凭据轮换手册

状态：FIXED（手册与仓库侧扫描，2026-10-28）。**不是** RELEASE_VERIFIED。  
执行人：DBA / 运维。本仓库 Agent **不得**登录目标库、不得改密、不得改防火墙、不得在工单或聊天中复述口令。

本文件是阶段 0 第 003 项的可执行清单。签核栏填完并附无口令截图后，才能把 `docs/architecture-audit/12-issue-register.md` 中本 Issue 标为 RELEASE_VERIFIED。

---

## 0. 硬约束

1. 工单、聊天、截图、本手册回填栏里只允许出现：commit、LITERAL / injection、长度、是否含公网 IP、成功/失败。禁止出现口令或用户名取值。
2. 需要看历史取值时，在堡垒机隔离终端执行 `git show <commit>:ai-edi-app/src/main/resources/application-dev.yml`，看完关闭，不要拷贝输出。
3. **默认不 rewrite Git 历史**。已 clone 无法回收；关闭本 Issue 靠轮换 + 网络收紧，不靠 `filter-branch`。
4. 轮换失败时使用密钥系统里的**新**候选。禁止回退到任何 Git 历史 LITERAL。
5. 本 Issue 不轮换 AS2 伙伴证书。若发现密钥库口令也曾入库，另开安全工单，仍不在聊天中展示取值。

---

## 1. 已核实的泄漏时间线（值已脱敏）

对象文件：`ai-edi-app/src/main/resources/application-dev.yml`。  
分类命令只输出 LITERAL / injection / 长度 / JDBC 是否含 `193.112.200.12` 与 `useSSL=false`，不打印取值。

| 提交 | 日期 | username | password | JDBC |
| --- | --- | --- | --- | --- |
| `7e01f0f`、`9829762` | 2026-09-30 | injection | injection | 无该公网 IP；`useSSL=false`（当时为占位/H2 阶段） |
| `84890f0` | 2026-10-02 | LITERAL len=8 | LITERAL len=10 | 公网 IP `193.112.200.12:13306` + `useSSL=false`（泄漏起点） |
| `c8f8596` | 2026-10-06 | LITERAL len=8 | LITERAL len=10 | 同上 |
| `b1a373d` | 2026-10-10 | injection | injection | 仍为该公网 IP + `useSSL=false`（一次注入修复） |
| `96f7ef2` | 2026-10-12 | LITERAL len=8 | LITERAL len=10 | 同上（修复被回滚） |
| `2ac6550`（当前功能分支 HEAD） | 2026-10-23 | LITERAL len=8 | LITERAL len=10 | 同上 |
| `260a601`（`main` / `origin/main`） | 当前远程默认分支 | LITERAL len=8 | LITERAL len=10 | 同上 |

含泄漏提交的本地/远程分支（至少）：`feat/mcp-tool-auto-register`、`origin/feat/mcp-tool-auto-register`、`main`、`origin/main`、`codex/code-review`、`codex/agent-runtime-p5-delivery`。视为所有曾 clone 过这些分支的开发机、CI、fork 都拿过同一把 LITERAL。

---

## 2. 三层现状（关闭条件对照）

| 层 | 扫描 `python3 scripts/check-database-secrets.py` | username / password | 默认 JDBC |
| --- | --- | --- | --- |
| 当前工作区（未提交） | **0 findings，exit 0** | injection `${SPRING_DATASOURCE_*}`（无默认值） | 仍默认 `193.112.200.12:13306` 且 `useSSL=false`，但已包在 `${SPRING_DATASOURCE_URL:...}` 内，可用环境变量覆盖 |
| 本分支 HEAD `2ac6550` | **1 finding，exit 1**（`application-dev.yml:19`） | LITERAL | 公网 IP，未注入 |
| `origin/main` `260a601` | 该提交不含本扫描脚本；凭据分类为 LITERAL | LITERAL | 公网 IP，未注入 |

因此：

- 「工作区已注入」**不能**代替「HEAD 已注入」。合入前单独授权提交（计划 H8）。
- 「HEAD 已注入」**不能**代替「服务器已轮换」。轮换是本手册第 4 节，Agent 不执行。
- `application-prod.yml` 在 HEAD 已是 `${DB_USERNAME}` / `${DB_PASSWORD}` / `${DB_URL}`。生产进程若仍用历史 LITERAL，来源是环境或密钥系统，不是 prod yml。
- 本地 compose `docs/dev-ops/docker-compose-environment.yml` 的 `MYSQL_ROOT_PASSWORD` 已是 injection（`${MYSQL_ROOT_PASSWORD:?...}`）。该文件把宿主 `13306` 映射到容器 3306，只用于本机实验，不是公网那台主机的证据。

其它仓库侧：

- `.gitignore` 已有 `.env*` 且放行 `.env.example`，`.env.local` 不会被跟踪。
- `scripts/ci.sh` 与未提交的 `.github/workflows/ci.yml` 都跑口令扫描。Gitee Go 是否已配同一命令：**NOT_ASSESSED**。
- `docs/performance/2026-10-23-production-readiness-report.md` 仍引用过该 LITERAL。视为泄漏物证，合入时不要把取值再抄进新文档；本手册不复述。
- 匿名访问 `https://gitee.com/aiden2/ai_edi` 返回 403，不能据此断定仓库公有或私有。远程为 `git@gitee.com:aiden2/ai_edi.git`。按「所有有权限的 clone 都已泄漏」处理。

---

## 3. 泄漏面（运维必须盘点，本手册不取证连接）

1. Git 远程（Gitee `aiden2/ai_edi`）、所有 fork、镜像、开发者本地 clone、CI 缓存与构建日志。
2. 默认 JDBC 指向的公网主机 `193.112.200.12:13306`，参数 `useSSL=false`。即便口令已注入，**端口暴露仍在**。
3. 同一 LITERAL 是否复用于生产库、phpMyAdmin、其它环境、个人电脑上的 GUI 客户端：**未知，必须当作已泄露。**
4. 应用主机、备份、密钥拷贝、聊天记录、10-23 报告纸质/PDF 导出。

禁止对本手册第 3.2 条的主机做端口探测或登录。是否仍对公网开放，由运维在堡垒机侧查看安全组/防火墙后回填第 6 节。

---

## 4. 操作步骤（运维执行）

在变更窗口执行。每一步完成后在第 6 节打勾。不要把口令写入工单。

### 4.1 盘点

列出用过该历史库账号（LITERAL 用户 len=8）的：应用主机、开发机、CI secret、备份作业、phpMyAdmin、隧道。只写主机名与用途。

### 4.2 密钥系统中生成新口令

在公司密钥系统（或同等密管）生成新口令，授予新应用用户。不要沿用 Git 历史值，不要把新口令写入 Git、`.env.example`、工单。

建议（由 DBA 按现网规范裁剪，以下为意图不是可粘贴生产脚本）：

- 新建专用应用用户，最小权限（业务库 DML + 必要 SELECT；无 SUPER / FILE / GRANT）。
- 或修改原用户口令。若选择改密，先滚动应用再废旧口令。
- 旧用户改为只读审计，至多保留 24h，然后删除或锁定。

应用侧只通过环境变量接收：

- 开发 / 本机：`SPRING_DATASOURCE_USERNAME`、`SPRING_DATASOURCE_PASSWORD`、可选 `SPRING_DATASOURCE_URL`（写入已 gitignore 的 `.env.local`，权限 0600）。
- 生产容器：`DB_USERNAME`、`DB_PASSWORD`、`DB_URL`（`docs/dev-ops/app/start.sh` 缺一即退出）。生产 `SPRING_PROFILES_ACTIVE=prod`。

JDBC 新 URL 必须 `useSSL=true`（或公司等价 TLS），且主机名为内网/VIP，不得再指向公网 IP 作为默认值。

### 4.3 滚动重启应用

按实例替换环境变量并重启。确认新连接来自允许网段。旧客户端会在改密后立即失败，这是期望行为。

### 4.4 网络

- `13306`（及真实 MySQL 端口）不对公网。仅 VPN / 堡垒机 / 应用安全组。
- 开发默认 URL 里的公网 IP 视为过期；生产禁止依赖 `application-dev.yml` 的默认 JDBC。
- 弃用 `useSSL=false`。

### 4.5 验证（无口令截图）

在工单附截图，马赛克掉命令行里的用户名与口令：

| # | 动作 | 期望 |
| --- | --- | --- |
| V1 | 办公网用**旧**口令连接 | 失败 |
| V2 | 公网用**旧**口令连接 | 失败（连接被拒或认证失败均可，记录哪一种） |
| V3 | 允许网段用**新**口令连接 | 成功 |
| V4 | 公网用**新**口令连接 | 失败 |
| V5 | 应用健康检查 / 一次只读查询 | 成功且进程环境来自密钥系统 |

### 4.6 仓库（需单独授权提交，本手册不替你 commit）

工作区已把 `application-dev.yml` 的 username/password 改为 injection。合入后在干净 clone 上：

```bash
python3 scripts/check-database-secrets.py
python3 scripts/test-database-secret-scan.py
```

期望：扫描 exit 0；单测 OK。  
HEAD 在合入前仍是 LITERAL（已实测 exit 1），合入是 10-23 P0-1 的收口，不是新功能。

CI：确认 Gitee Go（或镜像 GitHub Actions）跑 `scripts/ci.sh` 或至少跑口令扫描。扫描失败即阻断合并。

不要 rewrite `84890f0` 以后的历史。

### 4.7 证书 / AS2

默认不轮换伙伴证书。若盘点发现 `EDI_AS2_KEYSTORE_PASSWORD` 也曾进 Git，停止本手册的「完成」勾选，另开安全工单。

---

## 5. Agent 已做 / 明确未做

已做（2026-10-28，开发机，未连目标库）：

- 按提交分类 `application-dev.yml` 历史（见第 1 节）。
- 工作区扫描 0 findings；HEAD 扫描 1 finding。
- `scripts/test-database-secret-scan.py` 3 tests OK。
- 写出本手册；回填阶段 0 台账。

未做：

- 未读取、打印、粘贴任何口令取值到聊天。
- 未连接 `193.112.200.12` 或任何生产 MySQL。
- 未改防火墙、未改密、未重启应用。
- 未 `git commit` / `git push`（H8 需单独授权）。
- 未 rewrite 历史。
- 未把本 Issue 标为 RELEASE_VERIFIED。

---

## 6. 运维签核（RELEASE_VERIFIED 准入）

复制到工单填写。全部 YES 才允许把 AUD-P0-003 标 RELEASE_VERIFIED。

| # | 声明 | YES / NO | 执行人 | 日期 | 证据位置（无口令） |
| --- | --- | --- | --- | --- | --- |
| S1 | 已盘点使用过该历史账号的主机 / CI / 备份 |  |  |  |  |
| S2 | 新口令来自密钥系统，不是 Git 历史值 |  |  |  |  |
| S3 | 应用已滚动到新环境变量 |  |  |  |  |
| S4 | 旧口令从办公网连接失败 |  |  |  |  |
| S5 | 旧口令从公网连接失败 |  |  |  |  |
| S6 | 新口令仅允许网段成功 |  |  |  |  |
| S7 | `13306`（及真实库端口）不对公网 |  |  |  |  |
| S8 | JDBC 已弃用 `useSSL=false` |  |  |  |  |
| S9 | 旧用户只读审计 ≤24h 后已删除或锁定 |  |  |  |  |
| S10 | 授权提交后 HEAD 扫描 exit 0 |  |  |  |  |
| S11 | Gitee/CI 已跑口令扫描且失败即阻断 |  |  |  |  |

签核人：____________________  日期：__________
