# Hebao · 企业级智能报销与多模态反舞弊风控平台

基于 **Java 21 + Spring Boot 3.4 + Vue 3 + MySQL 8.0 + Redis 7 + MongoDB 7 + RabbitMQ 3.13 + MinIO**，融合 **DeepSeek 多模态大模型（VLM）** 与 **Prometheus + Grafana** 可观测体系构建的企业级智能费控与反舞弊审核平台。

---

## 1. 系统总体架构与技术边界

```mermaid
flowchart LR
    User["Vue 3 工作台 (Pinia + Element Plus + ECharts 6 + 跨标签会话同步 + Ticket SSE)"] -->|REST / 一次性Ticket SSE + 双Token轮换宽限窗| API["Spring Boot 3.4 (Java 21 虚拟线程)"]
    API -->|业务事务 + 生成列复合索引 + 付款批次 + Outbox| MySQL["MySQL 8.0 (Flyway V1~V7)"]
    API -->|ZSET滑动限流 + Lua 6位单号 + tokenVersion吊销 + Pub/Sub跨角色SSE| Redis["Redis 7"]
    API -->|发票影像 / PDFBox 多页折行归档凭证 / publicEndpoint签名| MinIO["MinIO 对象存储"]
    API -->|有界虚拟线程PostCommit + Outbox抢占 + Confirm闭环 + 指数退避 + DLQ| RabbitMQ["RabbitMQ 3.13"]
    RabbitMQ -->|并行虚拟线程识票 + R001~R014 + SpEL AST白名单沙箱| API
    API -->|PDFBox双栏直提 / 签章ByteRange防伪 / 提示词边界隔离| LLM["DeepSeek 多模态 API"]
    API -->|原始识票报文 / 风控快照 / 配置审计日志 (TTL自动治理)| MongoDB["MongoDB 7"]
    API -->|/actuator/prometheus 分位直方图 + 定时内存Gauge| Prom["Prometheus + Grafana 大屏"]
```

### 各技术栈与中间件核心职责
- **Java 21 & Spring Boot 3.4**：全局开启虚拟线程（`spring.threads.virtual.enabled=true`）；`afterCommit()` 内的 `Outbox` 快路径投递与电子归档凭证生成统一提交至**独立有界虚拟线程后置执行器（`PostCommitExecutor`）**，确保外层 HikariCP 数据库连接先归还，彻底消除高并发 `afterCommit + REQUIRES_NEW` 连接池自死锁；单请求内缓存 `CurrentUser.require()` 消除重复查库；外部 LLM HTTP、MinIO 上传与 PDFBox 渲染均剥离出数据库行锁事务。
- **MySQL 8.0 + Flyway（V1–V7）**：严格 `ddl-auto: validate` 校验；承载报销主单（`expense_claim`）、多明细差旅聚合（`claim_item`）、发票防伪与**持久化生成列复合索引**（`invoice`: `(occupy_flag, effective_seller_tax_no, effective_date)` 及 `(normalized_no, occupy_flag)` / `(file_sha256, occupy_flag)` 双重唯一占用约束）、个人电子票夹（`invoice_wallet`）、财务批量付款批次（`payment_batch`，批量预取消除 1+N 并支持后端分页）、部门预算行级悲观锁 `SELECT ... FOR UPDATE` + 标量 `exists` 预检杜绝 Hibernate 一级缓存旧 `@Version` 409 冲突、动态审批流（`approval_flow_rule`，多明细先按单明细优先级短路再跨明细聚合）、SpEL 自定义规则（`custom_risk_rule`）及事务发件箱（`outbox_event`，定时分批归档清理已投递历史事件）；孤儿文件清理采用单条 `NOT EXISTS` SQL 下推。
- **Redis 7**：
  - **Lua `ZSET` 真滑动窗口限流**：覆盖提单及 `pre-recognize` / `ai-copilot` / `ai-report` / `ai-generate` 全量消耗大模型额度的接口；
  - **Lua 原子 6 位单号自增**（`BX + yyyyMMdd + 6位序列`，单日支撑 999,999 单，键缺失时原子回填 MySQL 存量最大序号并统一设置 48h TTL）；
  - Lua 原子分布式锁、驾驶舱与反舞弊图谱共享 15s 短缓存、动态风控规则缓存及按文件 SHA-256 隔离的跨场景识票缓存；
  - **双令牌与 `tokenVersion` 秒级全端吊销**：30 分钟短效 AccessToken + 7 天单次轮换 RefreshToken（内置 **8s 宽限窗口**防多标签并发 401 互踢，登出/停用/改密立即失效）；`username.toLowerCase() + 受信任代理校验 IP` 维度登录锁定；
  - **30s 一次性 SSE 票据（`GETDEL`）+ Redis Pub/Sub 跨实例跨角色队列实时广播**，单用户活跃连接上限保护与 `computeIfPresent` 原子清理。
- **RabbitMQ 3.13 + Transactional Outbox**：业务事务同库写入 `outbox_event`，经有界虚拟线程快路径 + 分布式锁定时补偿 + Correlated Publisher Confirms 可靠投递；消费端采用 `PROCESSING -> DONE` 两阶段 Redis 幂等锁、指数退避重试与死信队列原路由重放；`retryRecognition` 事务内推进 `updatedAt`，延迟超时消费者自动忽略旧超时消息防误杀。
- **MongoDB 7**：三大非结构化审计集合——`invoice_recognition`（180 天 TTL）、`risk_audit_snapshot`（180 天 TTL）、`system_audit_log`（365 天 TTL），所有审计写操作均具备异常降级告警保护，杜绝 MySQL 已提交却因审计库抖动返回 500；非财务/管理员查询自动脱敏税号与短/长银行流水号。
- **MinIO + PDFBox 3**：上传前内存计算 SHA-256 查重并校验 JPEG/PNG/PDF 魔数；数电票 PDF 采用 **`PDFTextStripperByArea` 左右半区双栏坐标提取** + 严格 `/Sig` 签章 `ByteRange` 连续性与覆盖完整性防伪校验 + PNG 渲染最大像素缩放上限与并发 `Semaphore` 防 OOM；电子归档凭证支持**按真实字体宽度自动折行与跨页自动分页**、操作人批量预取、脱敏凭证纯内存流返回，且打款 `PAID` 时强制失效并覆盖刷新 `APPROVED` 阶段旧凭证。
- **Vue 3 + ECharts 6**：路由级懒加载与精细化 Vendor 分包，`stores/auth.js` 监听 `storage` 事件实现跨标签页无感刷新与登出同步；财务工作台按激活 Tab 懒加载并对接后端分页；审批台与财务台实时响应跨角色 SSE 队列刷新事件；AI 徽标动态对齐后端真实模型名。

---

## 2. 系统实机高清截图集（HD Screenshots）

> 以下全部截图均采集自真实运行环境（`Java 21 + MySQL 8 + Redis 7 + MongoDB 7 + RabbitMQ + MinIO + DeepSeek VLM + Prometheus + Grafana`，2160px Retina 高清实拍，零模拟静态图）。

### 经营与反舞弊风控驾驶舱 · 关系关联图谱
| 企业经营与风控驾驶舱（ECharts 6 趋势 / 预算 / 漏斗） | 反舞弊关联图谱（员工—共用销方网络与异常洞察） |
| :---: | :---: |
| ![经营与风控驾驶舱](docs/screenshots/01-dashboard-overview.png) | ![反舞弊关联图谱](docs/screenshots/02-risk-graph.png) |

### 个人电子票夹 · AI 智能识票自动填单
| 个人电子票夹（自动识票验重与一键勾选） | AI 预识别自动填单（SHA-256 跨场景缓存复用） |
| :---: | :---: |
| ![个人电子票夹](docs/screenshots/03-wallet-ai-prefill.png) | ![AI 预识别自动填单](docs/screenshots/04-new-claim-ai-prefill.png) |

### 报销单详情：发票原件预览 · 票面核验（含销方税号）· AI 审单副驾驶 · 风控结论
![报销单详情与 AI 审单副驾驶](docs/screenshots/05-claim-detail-copilot.png)

### 财务核验与批量付款工作台 · 风控规则矩阵与 SpEL 沙箱
| 财务审核台（待核验 / 批量打款归档 / 银行代发分页） | 风控规则矩阵（R001–R014 与 R006 锁定）+ SpEL 沙箱 |
| :---: | :---: |
| ![财务审核与批量付款工作台](docs/screenshots/06-finance-workbench.png) | ![管理后台风控规则与 SpEL 沙箱](docs/screenshots/07-admin-risk-rules.png) |

### Transactional Outbox / DLQ 可靠性治理 · Prometheus + Grafana 实时可观测大盘
| Transactional Outbox 投递监控与 RabbitMQ DLQ 死信重放 | Prometheus + Grafana 8 面板实时可观测大盘（含 P95 分位曲线） |
| :---: | :---: |
| ![Outbox 与死信队列治理](docs/screenshots/08-admin-outbox-dlq.png) | ![Grafana 实时可观测大盘](docs/screenshots/09-grafana-observability.png) |

---

## 3. 报销单全生命周期状态机

```mermaid
stateDiagram-v2
    [*] --> RECOGNIZING: 提交申报 (校验先于防抖 / 冻结部门预算 / 写 Outbox)
    RECOGNIZING --> PENDING_MANAGER: 混合识票完成 & 风控 PASS (SSE 广播主管待办)
    RECOGNIZING --> PENDING_FINANCE: 命中 MANUAL / 超预算 / 审批流 / 异常兜底 (SSE 广播财务)
    RECOGNIZING --> REJECTED: 命中 REJECT 红线 (释放预算 & 退回票夹)
    RECOGNIZING --> CANCELLED: 申请人主动撤回 (释放预算 & 退回票夹)
    PENDING_FINANCE --> PENDING_MANAGER: 财务核验修订/清空误识字段 & 重算风控通过
    PENDING_FINANCE --> REJECTED: 财务核验驳回
    PENDING_FINANCE --> CANCELLED: 申请人撤回
    PENDING_MANAGER --> CANCELLED: 一级未审前申请人主动撤回 (释放预算 & 退回票夹)
    PENDING_MANAGER --> PENDING_MANAGER: 一级主管通过 & 命中大额/超预算升级二级总监
    PENDING_MANAGER --> APPROVED: 终审通过 (有序加锁批量审批 / 核销预算 / SSE 广播财务)
    PENDING_MANAGER --> REJECTED: 主管/总监驳回 (支持一键复制修改重提)
    APPROVED --> PAID: 单笔或批量付款入账 (强制刷新 PAID 归档凭证 & 导出防注入银行代发 CSV)
```

---

## 4. R001–R014 反舞弊风控矩阵与动态 SpEL AST 沙箱引擎

| 规则编码 | 规则名称 | 默认等级 | 核心检测逻辑 |
| :--- | :--- | :--- | :--- |
| `R001` | 重复报销拦截（锁定） | `REJECT` | 单内/跨单标准化发票号（`代码#号码`）与文件 SHA-256 双重唯一索引防重 |
| `R002` | 购方抬头与税号校验（锁定） | `REJECT` | 核对发票购方名称及纳税人识别号与企业主体配置是否一致 |
| `R003` | 缺票金额校验（锁定） | `REJECT` | 申报总金额不得高于关联发票价税合计之和 |
| `R004` | 费用标准限额控制 | `MANUAL` / `REJECT` | 支持多明细（`claim_item`）逐项类目限额与组合总额双重核算，超标分级转人工或驳回 |
| `R005` | 连号发票异常检测 | `MANUAL` | 基于生成列复合索引毫秒级检索同销方税号短期相邻连号发票（单内 + 跨单占用库） |
| `R006` | 票面要素完整性（锁定） | `MANUAL` | 购方抬头、企业购方税号、发票号码、开票日期或价税合计任一缺失时强制转财务核验 |
| `R007` | 高频报销行为监控 | `MANUAL` | 员工在滚动时间窗内提交频次超过阈值触发人工复核 |
| `R008` | 大额单据与发票预警 | `MANUAL` | 单张发票或整单金额达到大额阈值转人工复核并联动总监二级审批 |
| `R009` | 发票开票日期异常 | `MANUAL` | 拦截未来日期开票或距今超过最大有效天数（默认 180 天）的跨期陈旧票 |
| `R010` | 价税勾稽数学校验 | `MANUAL` | 校验 `|不含税金额 + 税额 - 价税合计| <= 0.02` 元 |
| `R011` | AI 语义合规审查 | `MANUAL` | 行锁事务外调用 DeepSeek（带 `<data>` 提示词边界隔离）结合类目、事由与有效销方识别行业错配及敏感词 |
| `R012` | 票面防伪与篡改检测 | `MANUAL` / `REJECT` | PDF 签章 `ByteRange` 完整性 / 空 `/Sig` / `%%EOF` 增量篡改检测 + VLM 视觉交叉复核（≥80 分驳回，50–79 分转人工） |
| `R013` | 短周期拆单避限检测 | `MANUAL` | 按 `claim_item` 类目聚合识别近 7 天同类目连续多笔低于限额、累计超标准 120% 的拆单行为（含多明细非主类目） |
| `R014` | 周末/节假日异常消费 | `MANUAL` | 监控周六/周日非工作日开具的办公/招待类或大额（≥300 元）非差旅发票 |
| `CUSTOM_*` | SpEL AST 白名单动态规则 | `MANUAL` / `REJECT` | 遍历编译后 `SpelNode` AST 白名单（拦截原生 `OperatorMatches` ReDoS、`T(...)`、`new`、`repeat` 等，不误伤字符串字面量；`dryRun` 不污染编译缓存） |

---

## 5. 实测性能优化与纯业务读写混合压测报告（Benchmarks）

以下数据均在本地真实运行环境（`Java 21.0.7 + MySQL 8.0.46 + Redis 7 + MongoDB 7 + RabbitMQ 3.13 + MinIO`，数据集规模：**5,049 笔报销单 / 5,045 张发票 / 20 个并发压测写账号**）下通过一键可复现脚本 `ops/run-benchmark.ps1` + Docker `grafana/k6`（脚本：`ops/loadtest.js`，**彻底剔除 `/actuator/health` 稀释**，峰值 **30 并发 VU**，持续 60s **100% 纯业务读写混合负载**）实测采集：

### 1) 纯业务读写混合 k6 压测对比（5,049 笔单据 / 峰值 30 VUs / 0 健康探针稀释）

| 观测维度 | 早期全表加载基线（`findAll()` 内存聚合） | 当前版本（SQL 聚合下推 + 分级缓存 + 有界虚拟线程后置 + 事务外冷月预初始化） | 实测收益 |
| :--- | :--- | :--- | :--- |
| **60s 纯业务请求总数 / 吞吐量** | `919` 次（12 VU 触发 GC 抖动连接中断） | **`25,034` 次** · **`406.99 req/s`**（`30,947 / 30,947` 校验全通过） | **纯业务吞吐提升 `27.2x`** |
| **全局 HTTP 响应延迟（纯业务）** | `P95 = 275.17 ms` / `P99 = 327.40 ms` | **`avg = 25.34 ms` / `P95 = 64.40 ms` / `P99 = 89.31 ms`** | **P95 下降 `76.6%`，全程无长尾雪崩** |
| **经营驾驶舱 `/api/stats/dashboard`** | `avg = 371.38 ms` / `P99 = 4,160.04 ms` | **`avg = 15.73 ms` / `P95 = 28.42 ms`** | **平均耗时下降 `95.8%`（快 `23.6x`）** |
| **反舞弊关联图谱 `/api/stats/risk-graph`** | `avg = 311.17 ms` / `P99 = 4,279.32 ms` | **`avg = 14.27 ms` / `P95 = 26.99 ms`** | **与驾驶舱共享短缓存，快 `21.8x`** |
| **报销单分页 `/api/claims/page`** | 12 VU 后不可用 | **`avg = 43.38 ms` / `P95 = 75.60 ms`** | **30 并发稳定 `< 80 ms` P95** |
| **财务分页台账与付款批次（消除 1+N）** | 全表无分页 + 批次 1+N | **`avg = 32.11 ms` / `P95 = 65.67 ms`** | **后端分页 + 批量预取，稳定低延迟** |
| **电子票夹与消息通知分页** | 无分页全量拉取 | **票夹 `P95 = 26.38 ms` / 通知分页 `P95 = 25.30 ms`** | **稳定 `< 30 ms` P95** |
| **真实写接口：上传 PDF + 提单写事务 + 通知已读** | — | **`240` 次写事务 `100% 200 OK`**（上传 `P95 = 135.99 ms` / 提单 `P95 = 128.51 ms`） | **0 乐观锁 409、0 连接池/InnoDB 死锁** |
| **HTTP 错误率（含 4xx/5xx）** | `98.85%`（连接拒绝） | **`0.00%`（`0 / 25,034`）** | **高并发读写混合零失败** |

> 压测可一键复现与自动无痕清数：`powershell -ExecutionPolicy Bypass -File ops/run-benchmark.ps1`（自动注入 `BXK6*` 5,000 笔基准单与 20 个临时写账号，执行 60s Docker k6 后自动清理 MySQL / MongoDB / Redis / MinIO 全部压测数据与临时文件，恢复在线业务库零污染状态）。

### 2) MySQL `R005` 连号检测复合索引重构（`EXPLAIN` 实测，5,045 张发票）
- **优化前**：`WHERE occupy_flag = 1 AND COALESCE(confirmed_seller_tax_no, recognized_seller_tax_no) = ? AND COALESCE(confirmed_date, recognized_date) >= ?`
  - `EXPLAIN` 结果：`type = ref`，`key = idx_invoice_occupy_seller`，**`key_len = 2`**，`Extra = Using where` —— `COALESCE` 函数阻断最左前缀，退化为扫描全部占用态发票。
- **优化后**：通过 Flyway `V7` 引入 `STORED` 生成列并建立 `idx_invoice_occupy_eff_seller (occupy_flag, effective_seller_tax_no, effective_date)`
  - `EXPLAIN` 结果：**`type = range`**，`key = idx_invoice_occupy_eff_seller`，**`key_len = 137`**，**`rows = 1`**，`Extra = Using index condition` —— 三列复合索引全命中并触发 ICP 索引条件下推。

### 3) `deepseek-flash` 多模态推理思维链（CoT）治理实测
- **优化前**：模型默认开启深度推理，单张发票提取 `24` 个 JSON 输出 Token 额外消耗 **`546` 个 `reasoning_tokens`（无效开销占比 `95.8%`）**，耗时 **`2,470 ms`**，复杂票面易触及 `max_tokens` 导致空响应。
- **优化后**：针对结构化提取与语义分类请求显式注入 `"thinking": {"type": "disabled"}`，`reasoning_tokens` 降至 **`0`**（**输出 Token 降低 `95%+`**），真实票据 PNG 端到端 VLM 识图延迟降至 **`955 ms`**。

---

## 6. 快速启动指南

### 1) 启动基础设施与 Prometheus + Grafana 可观测栈
```bash
docker compose up -d
# 同时启动 Prometheus (9090) + 预置 8 面板分位直方图大盘的 Grafana (3000, 默认 admin/admin)
docker compose --profile observability up -d
```

### 2) 配置 DeepSeek 多模态密钥（可选，未配置时自动降级为 PDF 双栏直提 + 模拟引擎）
复制 `backend/src/main/resources/application-local.yml.example` 为 `backend/src/main/resources/application-local.yml`（已被 `.gitignore` 严格排除），填入密钥：
```yaml
hebao:
  recognition:
    api-key: YOUR_DEEPSEEK_API_KEY
    base-url: https://api.deepseek.com/v1
    model: deepseek-flash
```

### 3) 本地启动后端与前端
```bash
# 启动后端（启用 local profile 接入实时多模态 AI）
cd backend
mvn spring-boot:run -Dspring-boot.run.profiles=local

# 启动前端（http://localhost:5173）
cd frontend
npm install
npm run dev
```

### 4) 全栈 Docker 一键容器化部署
```bash
docker compose --profile full --profile observability up -d --build
```

### 5) 自动化测试与一键可复现 k6 混合压测（隔离测试库 `hebao_test`，零污染在线数据）
```bash
cd backend && mvn test
cd frontend && npm run build
# 一键造数（5,000 笔基准单 + 20 写账号）-> Docker k6 纯业务读写压测 -> 自动无痕清数
powershell -ExecutionPolicy Bypass -File ops/run-benchmark.ps1
```

---

## 7. 默认演示账号（初始密码均为 `Test123456`）

> 启动时自动幂等校验并补齐演示单据（`BXDEMO001`–`BXDEMO018`）的 **MinIO 逼真电子发票 PNG 样张** 与 **MongoDB 识票/风控审计快照**；登录 `admin` 后亦可在「风控与管理中心」右上角点击 **「一键填充企业演示数据」**。

| 账号 | 角色 | 核心权限与体验入口 |
| :--- | :--- | :--- |
| `employee` | 员工 | 电子票夹传票、AI 预识别自动填单、单笔/多明细申报、一级未审前撤回、驳回修改重提、脱敏凭证下载 |
| `manager` | 直属主管 | 本部门经营与风控驾驶舱、一级审批工作台（零风险单据有序加锁批量审批 + 实时 SSE 队列刷新）、AI 审单副驾驶 |
| `director` | 部门总监 | 大额/超预算/策略触发的二级复核审批及历史已审单据追踪、**全公司经营与风控驾驶舱**（顶层审批节点） |
| `finance` | 财务审核 | 票面全字段核验/清空误识值与风控重算、全公司财务生命周期分页台账/CSV导出、单笔/批量付款批次（分页 + 重试 + 强制刷新归档凭证） |
| `admin` | 系统管理员 | 全局 ECharts 6 驾驶舱与团伙关联图谱、R001–R014（含 R006 锁定）与 SpEL AST 沙箱规则、审批流、预算、Outbox/DLQ 治理与审计日志 |
