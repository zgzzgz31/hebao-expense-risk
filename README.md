# Hebao · 企业级智能报销与多模态反舞弊风控平台

基于 **Java 21 + Spring Boot 3.4 + Vue 3 + MySQL 8.0 + Redis 7 + MongoDB 7 + RabbitMQ 3.13 + MinIO**，融合 **DeepSeek 多模态大模型（VLM）** 与 **Prometheus + Grafana** 可观测体系构建的企业级智能费控与反舞弊审核平台。

---

## 1. 系统总体架构与技术边界

```mermaid
flowchart LR
    User["Vue 3 工作台 (Pinia + Element Plus + ECharts 6 + Ticket SSE)"] -->|REST / 一次性Ticket SSE + 双Token轮换| API["Spring Boot 3.4 (Java 21 虚拟线程)"]
    API -->|业务事务 + 生成列复合索引 + 付款批次 + Outbox| MySQL["MySQL 8.0 (Flyway V1~V7)"]
    API -->|ZSET滑动限流 + tokenVersion吊销 + Pub/Sub跨实例SSE| Redis["Redis 7"]
    API -->|发票影像 / PDFBox 电子归档凭证 / publicEndpoint签名| MinIO["MinIO 对象存储"]
    API -->|Outbox乐观抢占 + Confirm闭环 + 指数退避重试 + DLQ| RabbitMQ["RabbitMQ 3.13"]
    RabbitMQ -->|并行虚拟线程识票 + R001~R014 + SpEL AST缓存| API
    API -->|PDFBox双栏坐标直提 / 无CoT多模态识图 / AI副驾驶| LLM["DeepSeek 多模态 API"]
    API -->|原始识票报文 / 风控快照 / 配置审计日志| MongoDB["MongoDB 7"]
    API -->|/actuator/prometheus 分位直方图| Prom["Prometheus + Grafana 大屏"]
```

### 各技术栈与中间件核心职责
- **Java 21 & Spring Boot 3.4**：全局开启虚拟线程（`spring.threads.virtual.enabled=true`）；多发票并行解析采用 `Executors.newVirtualThreadPerTaskExecutor()` 并跨线程透传 MDC `traceId`；两阶段短路风控引擎使用 `sealed interface RiskRule` 建模；所有外部 LLM HTTP、MinIO 上传与 PDFBox 凭证渲染均剥离出数据库 `FOR UPDATE` 行锁事务，根除连接池饥饿。
- **MySQL 8.0 + Flyway（V1–V7）**：严格 `ddl-auto: validate` 校验；承载报销主单（`expense_claim`）、多明细差旅聚合（`claim_item`）、发票防伪与**持久化生成列复合索引**（`invoice`: `(occupy_flag, effective_seller_tax_no, effective_date)` 及 `(normalized_no, occupy_flag)` / `(file_sha256, occupy_flag)` 双重唯一占用约束）、个人电子票夹（`invoice_wallet`）、财务批量付款批次（`payment_batch`）、部门预算行级悲观锁 `SELECT ... FOR UPDATE` + 配置 `@Version` 乐观锁 + 跨月自动继承额度（`department_budget`）、动态审批流（`approval_flow_rule`）、SpEL 自定义规则（`custom_risk_rule`）及事务发件箱（`outbox_event`）；批量审批与批量打款按 `(departmentId, claimId)` 全局升序加锁预防跨表死锁。
- **Redis 7**：
  - **Lua `ZSET` 真滑动窗口限流**（`ZREMRANGEBYSCORE + ZCARD + ZADD + PEXPIRE`，彻底消除固定窗口临界双倍突发流量）；
  - Lua 原子分布式锁、驾驶舱 15s 聚合短缓存、动态风控规则缓存及**按文件 SHA-256 隔离的跨场景识票缓存**（票夹/预填单识票后正式提单零重复 Token 消耗）；
  - 当日单号序列自增（Key 缺失时自动从 MySQL `MAX(claim_no)` 原子自愈回填，免疫 Redis 重启冲突）；
  - **双令牌与 `tokenVersion` 秒级全端吊销**（30 分钟短效 AccessToken + 7 天单次轮换 RefreshToken；停用账号、改密或重置密码递增 `tokenVersion` 即刻作废全端存量令牌；`username + clientIp` 维度登录锁定防恶意锁号 DoS）；
  - **30s 一次性 SSE 票据（`GETDEL`）+ Redis Pub/Sub 跨实例实时广播**，支持后端无状态水平扩展。
- **RabbitMQ 3.13 + Transactional Outbox**：业务事务同库写入 `outbox_event`，通过 `PENDING -> SENDING` 乐观抢占租约 + `afterCommit` 快路径 + 分布式锁定时补偿 + Correlated Publisher Confirms 保障可靠投递；消费端采用 `PROCESSING -> DONE` 两阶段 Redis 幂等锁，瞬态异常释放锁并触发 Spring Retry（`1s / 2s / 4s` 指数退避），耗尽后进入 `q.recognize.dlq` 并记录失败审计与财务兜底告警，支持白名单原路由键在线重放。
- **MongoDB 7**：三大非结构化审计集合——`invoice_recognition`（识票模型原始报文、失败留痕与耗时）、`risk_audit_snapshot`（每次风控触发时的阈值配置快照、各规则耗时与票面事实）、`system_audit_log`（管理员变更规则/预算/账号的前后对比快照），非财务/管理员角色查询自动执行税号与敏感字段脱敏。
- **MinIO + PDFBox 3**：上传前内存计算 SHA-256 查重并校验 JPEG/PNG/PDF 魔数（Magic Bytes）；支持 `ETag` 流式预览与独立 `publicEndpoint` 5 分钟预签名直链；数电票 PDF 采用 **`PDFTextStripperByArea` 左右半区双栏坐标提取**（兼容个人抬头与企业双栏版式）+ 数字签名/`%%EOF` 增量修改防伪评分，可疑 PDF 自动升级 VLM 视觉交叉复核；打款事务提交后异步渲染电子归档凭证 PDF（内置 CJK 字体内存缓存与非 BMP/Emoji 字符安全过滤）；孤儿文件定时清理自动豁免电子票夹与历史 `invoice` 审计原件。
- **Vue 3 + ECharts 6**：路由级懒加载与精细化 Vendor 分包（`vue-vendor` / `ep-deps` / `element-plus` / `echarts-vendor`），ECharts Tooltip 严格 HTML 转义防 DOM XSS，内置 401 并发单飞（Single-Flight）无感刷新与一次性 Ticket SSE 自动重连。

---

## 2. 报销单全生命周期状态机

```mermaid
stateDiagram-v2
    [*] --> RECOGNIZING: 提交申报 (冻结部门预算 / 绑定票夹 / 写 Outbox)
    RECOGNIZING --> PENDING_MANAGER: 混合识票完成 & 风控 PASS
    RECOGNIZING --> PENDING_FINANCE: 命中 MANUAL 规则 / 超预算 / 审批流要求 / 识票异常兜底
    RECOGNIZING --> REJECTED: 命中 REJECT 红线 (释放预算 & 自动退回票夹)
    RECOGNIZING --> CANCELLED: 申请人主动撤回 (释放预算 & 退回票夹)
    PENDING_FINANCE --> PENDING_MANAGER: 财务核验修订/清空误识字段 & 重算风控通过
    PENDING_FINANCE --> REJECTED: 财务核验驳回
    PENDING_FINANCE --> CANCELLED: 申请人撤回
    PENDING_MANAGER --> CANCELLED: 一级未审前申请人主动撤回 (释放预算 & 退回票夹)
    PENDING_MANAGER --> PENDING_MANAGER: 一级主管通过 & 命中大额/超预算升级二级总监
    PENDING_MANAGER --> APPROVED: 终审通过 (支持零风险有序加锁批量审批 / 核销部门预算)
    PENDING_MANAGER --> REJECTED: 主管/总监驳回 (支持一键复制修改重提)
    APPROVED --> PAID: 财务单笔或批量付款批次入账 (事务后生成 PDF 归档凭证 & 导出防注入银行代发 CSV)
```

---

## 3. R001–R014 反舞弊风控矩阵与动态 SpEL 沙箱引擎

| 规则编码 | 规则名称 | 默认等级 | 核心检测逻辑 |
| :--- | :--- | :--- | :--- |
| `R001` | 重复报销拦截 | `REJECT` | 单内/跨单标准化发票号（`代码#号码`）与文件 SHA-256 双重唯一索引防重 |
| `R002` | 购方抬头与税号校验 | `REJECT` | 核对发票购方名称及纳税人识别号与企业主体配置是否一致 |
| `R003` | 缺票金额校验 | `REJECT` | 申报总金额不得高于关联发票价税合计之和 |
| `R004` | 费用标准限额控制 | `MANUAL` / `REJECT` | 支持多明细（`claim_item`）逐项类目限额与组合总额双重核算，超标分级转人工或驳回 |
| `R005` | 连号发票异常检测 | `MANUAL` | 基于生成列复合索引毫秒级检索同销方税号短期相邻连号发票（单内 + 跨单占用库） |
| `R006` | 票面要素完整性 | `MANUAL` | 购方抬头、发票号码、开票日期或价税合计任一缺失时转财务人工补录核验 |
| `R007` | 高频报销行为监控 | `MANUAL` | 员工在滚动时间窗内提交频次超过阈值触发人工复核 |
| `R008` | 大额单据与发票预警 | `MANUAL` | 单张发票或整单金额达到大额阈值转人工复核并联动总监二级审批 |
| `R009` | 发票开票日期异常 | `MANUAL` | 拦截未来日期开票或距今超过最大有效天数（默认 180 天）的跨期陈旧票 |
| `R010` | 价税勾稽数学校验 | `MANUAL` | 校验 `|不含税金额 + 税额 - 价税合计| <= 0.02` 元 |
| `R011` | AI 语义合规审查 | `MANUAL` | 行锁事务外调用 DeepSeek 结合费用类目、事由与有效销方名称识别行业错配及敏感词 |
| `R012` | 票面防伪与篡改检测 | `MANUAL` / `REJECT` | PDF 数字签名/`%%EOF` 增量篡改检测 + VLM 视觉评估交叉复核（≥80 分驳回，50–79 分转人工） |
| `R013` | 短周期拆单避限检测 | `MANUAL` | 识别近 7 天同类目连续多笔低于单笔限额、但累计超出标准 120% 的拆单规避行为 |
| `R014` | 周末/节假日异常消费 | `MANUAL` | 监控周六/周日非工作日开具的办公/招待类或大额（≥300 元）非差旅发票 |
| `CUSTOM_*` | SpEL 沙箱动态规则 | `MANUAL` / `REJECT` | `SimpleEvaluationContext` 安全沙箱（拦截字符串放大/正则 DoS）+ 本地 AST 编译缓存 + AI 生成与试跑 |

---

## 4. 实测性能优化与压测基准报告（Benchmarks）

以下数据均在本地真实运行环境（`Java 21.0.7 + MySQL 8.0.46 + Redis 7 + MongoDB 7 + RabbitMQ 3.13 + MinIO`，数据集规模：**5,049 笔报销单 / 5,045 张发票**）下通过 Docker `grafana/k6`（脚本：`ops/loadtest.js`，峰值 **30 并发 VU**，持续 60s 混合读写监控负载）与真实 `deepseek-flash` 接口采集：

### 1) 核心查询下推与高并发 k6 压测对比（5,049 笔单据 / 峰值 30 VUs）

| 观测维度 | 优化前（`findAll()` 内存全表聚合） | 优化后（SQL 聚合下推 + 15s 分级缓存 + 锁外 I/O） | 优化收益 |
| :--- | :--- | :--- | :--- |
| **60s 压测完成请求总数** | `919` 次（并发升至 12 VU 时触发 GC 抖动连接中断） | **`23,034` 次**（平稳扛住 30 VU 峰值全程无 5xx） | **有效吞吐总量提升 `25.1x`** |
| **系统吞吐量（QPS）** | 崩溃前峰值 `~70.7 req/s` | **`266.83 req/s`**（60s 压测窗口内达 **`~383.9 req/s`**） | **吞吐量提升 `3.77x ~ 5.43x`** |
| **全局 HTTP 响应延迟** | `P95 = 275.17 ms` / `P99 = 327.40 ms` | **`avg = 25.56 ms` / `P95 = 69.01 ms` / `P99 = 98.74 ms`** | **P95 下降 `74.9%`，P99 下降 `69.8%`** |
| **经营驾驶舱 `/api/stats/dashboard`** | `avg = 371.38 ms` / **`P99 = 4,160.04 ms`** | **`avg = 21.87 ms` / `P95 = 40.81 ms` / `P99 = 228.71 ms`** | **平均耗时下降 `94.1%`（快 `17.0x`）** |
| **反舞弊关联图谱 `/api/stats/risk-graph`** | `avg = 311.17 ms` / **`P99 = 4,279.32 ms`** | **`avg = 18.87 ms` / `P95 = 38.74 ms` / `P99 = 61.77 ms`** | **P99 尾延迟下降 `98.6%`（快 `69.3x`）** |
| **报销单分页 `/api/claims/page`** | 12 VU 后服务不可用 | **`avg = 50.78 ms` / `P95 = 90.09 ms` / `P99 = 123.64 ms`** | **30 并发稳定 `< 100 ms` P95** |
| **服务端 5xx 错误率** | `98.85%`（连接拒绝） | **`0.00%` 服务端 5xx**（仅 `0.02%` Windows Docker NAT 端口超时） | **消除高并发 OOM / 雪崩隐患** |

### 2) MySQL `R005` 连号检测复合索引重构（`EXPLAIN` 实测，5,045 张发票）
- **优化前**：`WHERE occupy_flag = 1 AND COALESCE(confirmed_seller_tax_no, recognized_seller_tax_no) = ? AND COALESCE(confirmed_date, recognized_date) >= ?`
  - `EXPLAIN` 结果：`type = ref`，`key = idx_invoice_occupy_seller`，**`key_len = 2`**，`Extra = Using where` —— `COALESCE` 函数阻断最左前缀，复合索引后两列完全失效，退化为扫描全部占用态发票。
- **优化后**：通过 Flyway `V7` 引入 `STORED` 生成列并建立 `idx_invoice_occupy_eff_seller (occupy_flag, effective_seller_tax_no, effective_date)`
  - `EXPLAIN` 结果：**`type = range`**，`key = idx_invoice_occupy_eff_seller`，**`key_len = 137`**，**`rows = 1`**，`Extra = Using index condition` —— 三列复合索引全命中并触发 ICP 索引条件下推。

### 3) `deepseek-flash` 多模态推理思维链（CoT）治理实测
- **优化前**：模型默认开启深度推理，单张发票提取 `24` 个 JSON 输出 Token 额外消耗 **`546` 个 `reasoning_tokens`（无效开销占比 `95.8%`）**，耗时 **`2,470 ms`**，复杂票面易触及 `max_tokens` 导致空响应。
- **优化后**：针对结构化提取与语义分类请求显式注入 `"thinking": {"type": "disabled"}`，`reasoning_tokens` 降至 **`0`**（**输出 Token 降低 `95%+`**），真实票据 PNG 端到端 VLM 识图延迟降至 **`955 ms`**。

---

## 5. 快速启动指南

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

### 5) 自动化测试与 k6 并发压测（隔离测试库 `hebao_test`，零污染在线数据）
```bash
cd backend && mvn test
cd frontend && npm run build
docker run --rm --add-host=host.docker.internal:host-gateway -v "${PWD}/ops:/ops:ro" grafana/k6:latest run -e BASE_URL=http://host.docker.internal:8080 /ops/loadtest.js
```

---

## 6. 默认演示账号（初始密码均为 `Test123456`）

> 启动时自动幂等校验并补齐演示单据（`BXDEMO001`–`BXDEMO018`）的 **MinIO 逼真电子发票 PNG 样张** 与 **MongoDB 识票/风控审计快照**；登录 `admin` 后亦可在「风控与管理中心」右上角点击 **「一键初始化演示数据」**。

| 账号 | 角色 | 核心权限与体验入口 |
| :--- | :--- | :--- |
| `employee` | 员工 | 电子票夹传票、AI 预识别自动填单、单笔/多明细申报、一级未审前撤回、驳回修改重提、脱敏凭证下载 |
| `manager` | 直属主管 | 本部门经营与风控驾驶舱、一级审批工作台（零风险单据有序加锁批量审批）、AI 审单副驾驶 |
| `director` | 部门总监 | 大额/超预算/策略触发的二级复核审批及历史已审单据追踪、本部门经营驾驶舱 |
| `finance` | 财务审核 | 票面全字段核验/清空误识值与风控重算、全公司财务生命周期台账/CSV导出、单笔/批量付款批次与重试 |
| `admin` | 系统管理员 | 全局 ECharts 6 驾驶舱与团伙关联图谱、R001–R014 与 SpEL 规则、审批流、预算、Outbox/DLQ 治理与审计日志 |
