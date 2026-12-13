<div align="center">

# Hebao · 禾保

### 企业级智能报销与多模态反舞弊风控审核平台

*Enterprise Intelligent Expense Reimbursement & Multimodal Anti-Fraud Risk Control Platform*

<p>
  <a href="https://github.com/zgzzgz31/hebao-expense-risk/actions/workflows/ci.yml">
    <img src="https://github.com/zgzzgz31/hebao-expense-risk/actions/workflows/ci.yml/badge.svg" alt="Hebao CI">
  </a>
  <img src="https://img.shields.io/badge/Java-21%20Virtual%20Threads-orange?logo=openjdk&logoColor=white" alt="Java 21">
  <img src="https://img.shields.io/badge/Spring%20Boot-3.4.5-6DB33F?logo=springboot&logoColor=white" alt="Spring Boot 3.4">
  <img src="https://img.shields.io/badge/Vue-3%20%2B%20ECharts%206-4FC08D?logo=vuedotjs&logoColor=white" alt="Vue 3">
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-MIT-blue.svg" alt="MIT License">
  </a>
</p>

<p>
  <img src="https://img.shields.io/badge/MySQL-8.0-4479A1?logo=mysql&logoColor=white" alt="MySQL 8.0">
  <img src="https://img.shields.io/badge/Redis-7-DC382D?logo=redis&logoColor=white" alt="Redis 7">
  <img src="https://img.shields.io/badge/MongoDB-7-47A248?logo=mongodb&logoColor=white" alt="MongoDB 7">
  <img src="https://img.shields.io/badge/RabbitMQ-3.13-FF6600?logo=rabbitmq&logoColor=white" alt="RabbitMQ 3.13">
  <img src="https://img.shields.io/badge/MinIO-Object%20Storage-C72E49?logo=minio&logoColor=white" alt="MinIO">
  <img src="https://img.shields.io/badge/AI-DeepSeek%20VLM-5B6EF5" alt="DeepSeek VLM">
  <img src="https://img.shields.io/badge/Observability-Prometheus%20%2B%20Grafana-E6522C?logo=prometheus&logoColor=white" alt="Prometheus and Grafana">
</p>

<p>
  <a href="#highlights">✨ 核心亮点</a> &nbsp;·&nbsp;
  <a href="#screenshots">🖼️ 实机预览</a> &nbsp;·&nbsp;
  <a href="#architecture">🏗️ 系统架构</a> &nbsp;·&nbsp;
  <a href="#risk-matrix">🛡️ 风控矩阵</a> &nbsp;·&nbsp;
  <a href="#benchmarks">🚀 压测基准</a> &nbsp;·&nbsp;
  <a href="#structure">📂 目录结构</a> &nbsp;·&nbsp;
  <a href="#quickstart">⚡ 快速启动</a> &nbsp;·&nbsp;
  <a href="#accounts">🔑 演示账号</a>
</p>

<br/>

<img src="docs/screenshots/01-dashboard-overview.png" alt="Hebao 企业经营与反舞弊风控驾驶舱" width="100%"/>

</div>

---

<a id="highlights"></a>
## ✨ 核心亮点

**Hebao（禾保）** 面向企业费控、财务审计与反舞弊审核场景，完整覆盖 **电子票夹 → 多模态 AI 预填单 → 两阶段风控引擎 → 财务核验 → 多级审批 → 批量打款与电子归档 → 经营驾驶舱与反舞弊关系图谱** 的全生命周期闭环。

| 核心压测 QPS（纯业务读写混合） | 全局 HTTP 响应延迟（30 并发 VU） | 多模态 VLM 推理成本治理 | 自动化测试与容灾验收 |
| :---: | :---: | :---: | :---: |
| **`406.99 req/s`**<br/>60s 完成 `25,034` 请求 · `0.00%` 错率 | **`P95 64.40 ms`**<br/>驾驶舱均值 `15.73 ms`（提速 `23.6x`） | **输出 Token 降低 `95%+`**<br/>关闭冗余 CoT · 识图延迟降至 `955 ms` | **`61 / 61` 隔离测试全绿**<br/>含双标签 E2E 与 Mongo 断网容灾 |

- **多模态混合识票与成本治理**：采用 **PDFBox 双栏坐标分区直提 → DeepSeek VLM 视觉降级** 混合管线，前置 Magic Bytes 校验与 SHA-256 跨场景 Redis 缓存；针对推理模型默认开启思维链（CoT）导致的延迟与 Token 浪费，显式关闭冗余推理态并结合 Java 21 虚拟线程多票并行解析。
- **高可靠异步驱动与死锁免疫**：基于 **MySQL Transactional Outbox + 有界虚拟线程后置执行器（`PostCommitExecutor`）+ Publisher Confirms** 彻底消除 `afterCommit + REQUIRES_NEW` 连接池自死锁；消费端支持两阶段幂等锁、指数退避重试与死信队列（DLQ）白名单原路由重放。
- **两阶段反舞弊风控与 SpEL AST 白名单沙箱**：使用 Java 21 `sealed interface` 建模 `R001–R014` 短路风控矩阵，覆盖双唯一索引防重、`STORED` 生成列复合索引加速连号检测、多明细逐项限额、PDF `/Sig` `ByteRange` 防伪及 VLM 篡改评分；内置 **SpEL `SpelNode` AST 白名单沙箱** 根除 ReDoS 与反射注入风险。
- **无状态高可用安全架构**：**Lua `ZSET` 真滑动窗口限流** 护航高频与大模型接口；30min AccessToken + 7d RefreshToken（内置 **Lua 原子 8s 多标签宽限窗** 与 `tokenVersion` 秒级全端吊销）；**30s 一次性 Ticket + Redis Pub/Sub** 实现无状态跨实例跨角色 SSE 实时队列刷新。
- **全链路异构审计与可观测闭环**：MySQL 承接资金/预算强事务，MongoDB 归档三大非结构化审计集合（180/365 天 TTL 自动治理 + 断网 2.5s 快速降级），内置 **Prometheus 分位直方图 + 8 面板 Grafana 大盘** 与一键可复现纯业务 k6 压测套件。

---

<a id="screenshots"></a>
## 🖼️ 实机高清截图集

> 全部截图采集自真实在线运行环境（`Java 21 + MySQL 8 + Redis 7 + MongoDB 7 + RabbitMQ + MinIO + DeepSeek VLM + Prometheus + Grafana`，2160px Retina 实拍，零静态模拟图）。

<table>
  <tr>
    <td width="50%" align="center">
      <img src="docs/screenshots/02-risk-graph.png" alt="反舞弊关联图谱"/><br/>
      <sub><b>反舞弊关联图谱</b>：员工—共用销方力导向网络与异常团伙洞察</sub>
    </td>
    <td width="50%" align="center">
      <img src="docs/screenshots/06-finance-workbench.png" alt="财务审核与批量付款工作台"/><br/>
      <sub><b>财务审核与批量打款台</b>：后端分页台账、批次归档与防注入 CSV 导出</sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="docs/screenshots/03-wallet-ai-prefill.png" alt="个人电子票夹"/><br/>
      <sub><b>个人电子票夹</b>：上传即识票验重、状态流转绑定与驳回自动退回</sub>
    </td>
    <td width="50%" align="center">
      <img src="docs/screenshots/04-new-claim-ai-prefill.png" alt="AI 预识别自动填单"/><br/>
      <sub><b>AI 预识别自动填单</b>：SHA-256 跨场景缓存复用，支持多明细差旅聚合</sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="docs/screenshots/05-claim-detail-copilot.png" alt="报销单详情与 AI 审单副驾驶"/><br/>
      <sub><b>报销单详情与 AI 副驾驶</b>：发票原件预览、销方税号核验与结构化审单建议</sub>
    </td>
    <td width="50%" align="center">
      <img src="docs/screenshots/07-admin-risk-rules.png" alt="风控规则矩阵与 SpEL 沙箱"/><br/>
      <sub><b>风控规则与 SpEL 沙箱</b>：R001–R014 策略编排（R006 锁定）与自然语言生成规则</sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="docs/screenshots/08-admin-outbox-dlq.png" alt="Outbox 投递监控与 DLQ 治理"/><br/>
      <sub><b>Outbox 与 DLQ 治理</b>：本地消息表状态追踪与死信队列在线自愈重放</sub>
    </td>
    <td width="50%" align="center">
      <img src="docs/screenshots/09-grafana-observability.png" alt="Prometheus + Grafana 监控大盘"/><br/>
      <sub><b>Prometheus + Grafana 大盘</b>：8 面板实时 QPS、HTTP P95/P99 分位与识票耗时</sub>
    </td>
  </tr>
</table>

---

<a id="architecture"></a>
## 🏗️ 系统架构与技术边界

```mermaid
flowchart LR
    subgraph Client["前端与接入层"]
        Web["Vue 3 工作台 · ECharts 6 · 跨标签会话同步"]
    end

    subgraph Core["Spring Boot 3.4 · Java 21 虚拟线程"]
        API["REST API · 双Token宽限轮换 · 一次性Ticket SSE"]
        Risk["两阶段风控引擎 R001-R014 · SpEL AST白名单沙箱"]
        Post["PostCommitExecutor 有界虚拟线程后置执行器"]
    end

    subgraph Storage["多模持久化与缓存层"]
        MySQL[("MySQL 8.0 · Flyway V1-V7 · 生成列复合索引")]
        Redis[("Redis 7 · ZSET滑动限流 · Lua单号 · PubSub")]
        Mongo[("MongoDB 7 · 异构审计日志 · TTL治理")]
        MinIO[("MinIO · 发票影像 · PDFBox多页归档凭证")]
    end

    subgraph AsyncAI["异步驱动 · 多模态 AI · 可观测"]
        MQ["RabbitMQ 3.13 · Confirm闭环 · 指数退避 · DLQ"]
        LLM["DeepSeek VLM · 无CoT结构化提取 · AI副驾驶"]
        Obs["Prometheus + Grafana · P95分位直方图大盘"]
    end

    Web -->|"REST / 一次性Ticket SSE"| API
    API -->|"业务事务 / Outbox落库"| MySQL
    API -->|"限流 / 吊销 / 缓存 / SSE广播"| Redis
    API -->|"SHA-256查重 / 预签名直链"| MinIO
    API -->|"afterCommit 异步触发"| Post
    Post -->|"乐观抢占 / Publisher Confirm"| MQ
    MQ -->|"并行虚拟线程识票"| Risk
    Risk -->|"PDF双栏直提 / VLM降级复核"| LLM
    Risk -->|"识票报文 / 风控快照"| Mongo
    Risk -->|"风控落库 / 状态流转"| MySQL
    API -.->|"/actuator/prometheus"| Obs
```

### 核心技术栈与中间件职责划分

| 技术组件 | 版本 | 核心职责与高阶工程实现 |
| :--- | :--- | :--- |
| **Java / Spring Boot** | `21` / `3.4.5` | 全局开启虚拟线程；`PostCommitExecutor` 有界虚拟线程解耦 `afterCommit` 防 HikariCP 连接池自死锁；单请求缓存 `CurrentUser.require()`；外部 LLM/MinIO/PDF I/O 全量剥离行锁事务 |
| **MySQL + Flyway** | `8.0` / `V1–V7` | `ddl-auto: validate` 强校验；`invoice` 持久化 `STORED` 生成列复合索引 + 双重唯一占用索引；部门预算事务外标量行锁冷月预初始化 + `(departmentId, claimId)` 全局有序加锁防死锁；孤儿文件单条 `NOT EXISTS` 下推；Outbox 历史事件定期归档 |
| **Redis** | `7` | **Lua `ZSET` 真滑动窗口限流**（保护提单与全量 AI 额度接口）；**Lua 原子 6 位单号自增**（键缺失自动回填 MySQL 序号）；SHA-256 跨场景识票缓存；驾驶舱/图谱共享 15s 缓存；**Lua 原子 8s RefreshToken 宽限窗** + `tokenVersion` 秒级吊销；**30s 一次性 SSE Ticket + Pub/Sub 跨角色广播** |
| **RabbitMQ** | `3.13` | 配合本地消息表实现 `PENDING → SENDING` 乐观抢占与 Correlated Publisher Confirms；`TTL + DLX` 120s 识票超时兜底与 24h 财务催办；消费端 `PROCESSING → DONE` 两阶段幂等锁、指数退避重试与 DLQ 白名单原路由重放 |
| **MongoDB** | `7` | 承载 `invoice_recognition`（180d TTL）、`risk_audit_snapshot`（180d TTL）、`system_audit_log`（365d TTL）三大异构审计集合；异常降级告警 + `2.5s` 超时快速失败保护，非财务/管理员查询自动脱敏 |
| **MinIO + PDFBox** | `2024` / `3.x` | Magic Bytes 校验 + SHA-256 查重 + `publicEndpoint` 预签名直链；**`PDFTextStripperByArea` 左右半区双栏数电票直提** + `/Sig` `ByteRange` 纯十六进制完整性防伪；多页自动折行电子归档 PDF（`PAID` 强制覆盖刷新）与非 BMP 字符安全过滤 |
| **Vue 3 + ECharts** | `3.5` / `6.1` | 路由懒加载与 Vendor 分包；401 单飞刷新 + `storage` 跨标签会话/登出同步；审批台/财务台实时 SSE 队列刷新与按 Tab 懒加载；全量 Tooltip HTML 转义防 DOM XSS |
| **Prometheus + Grafana** | `v2.55` / `11.3` | 开启 HTTP & 识票分位直方图（`P50 / P95 / P99`）；定时内存 `AtomicLong` Gauge 替代采集期直查 `COUNT(*)`；预置 8 面板自动装配看板与自定义 `MinioHealthIndicator` |

<details>
<summary><b>🔄 点击展开：报销单全生命周期状态机（Mermaid State Diagram）</b></summary>

```mermaid
stateDiagram-v2
    [*] --> RECOGNIZING: 提交申报 · 校验先于防抖 · 冻结预算 · 写Outbox
    RECOGNIZING --> PENDING_MANAGER: 混合识票完成且风控通过 · SSE广播主管
    RECOGNIZING --> PENDING_FINANCE: 命中MANUAL规则或超预算或异常兜底 · SSE广播财务
    RECOGNIZING --> REJECTED: 命中REJECT红线 · 释放预算并退回票夹
    RECOGNIZING --> CANCELLED: 申请人主动撤回 · 释放预算并退回票夹
    PENDING_FINANCE --> PENDING_MANAGER: 财务核验修订并重算通过
    PENDING_FINANCE --> REJECTED: 财务核验驳回
    PENDING_FINANCE --> CANCELLED: 申请人撤回
    PENDING_MANAGER --> CANCELLED: 一级未审前主动撤回
    PENDING_MANAGER --> PENDING_MANAGER: 一级主管通过并触发二级总监复核
    PENDING_MANAGER --> APPROVED: 终审通过 · 有序加锁批量审批并核销预算
    PENDING_MANAGER --> REJECTED: 主管或总监驳回 · 支持一键修改重提
    APPROVED --> PAID: 单笔或批量打款入账 · 强制刷新PAID归档凭证
```

</details>

---

<a id="risk-matrix"></a>
## 🛡️ 反舞弊风控矩阵与 SpEL 沙箱

| 规则编码 | 规则名称 | 默认等级 | 核心检测逻辑 |
| :--- | :--- | :---: | :--- |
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
| `R012` | 票面防伪与篡改检测 | `MANUAL` / `REJECT` | PDF 签章 `ByteRange` 纯十六进制空洞完整性 / 空 `/Sig` / `%%EOF` 篡改检测 + VLM 视觉交叉复核 |
| `R013` | 短周期拆单避限检测 | `MANUAL` | 按 `claim_item` 类目聚合识别近 7 天同类目连续多笔低于限额、累计超标准 120% 的拆单行为 |
| `R014` | 周末/节假日异常消费 | `MANUAL` | 监控周六/周日非工作日开具的办公/招待类或大额（≥300 元）非差旅发票 |
| `CUSTOM_*` | SpEL AST 白名单动态规则 | `MANUAL` / `REJECT` | 遍历编译后 `SpelNode` AST 白名单（拦截原生 `OperatorMatches` ReDoS、`T(...)`、`new`、`repeat` 等，不误伤字面量） |

---

<a id="benchmarks"></a>
## 🚀 实测性能与压测基准

> 采集环境：`Java 21.0.7 + MySQL 8.0.46 + Redis 7 + MongoDB 7 + RabbitMQ 3.13 + MinIO`，数据集规模：**5,049 笔报销单 / 5,045 张发票 / 20 个并发压测写账号**；使用一键脚本 [`ops/run-benchmark.ps1`](ops/run-benchmark.ps1) + Docker `grafana/k6`（[`ops/loadtest.js`](ops/loadtest.js)），**0 健康探针稀释**，峰值 **30 VU** 持续 60s **100% 纯业务读写混合负载**。

### 1. 纯业务读写混合 k6 压测对比（5,049 单 / 30 VU）

| 观测维度 | 早期全表加载基线（`findAll()` 内存聚合） | 当前版本（SQL 下推 + 分级缓存 + `PostCommitExecutor` + 冷月无死锁锁序） | 实测收益 |
| :--- | :--- | :--- | :--- |
| **60s 纯业务请求总量 / 吞吐** | `919` 次（12 VU 触发 GC 抖动断连） | **`25,034` 次 · `406.99 req/s`**（`30,947 / 30,947` 断言全过） | **纯业务吞吐提升 `27.2x`** |
| **全局 HTTP 响应延迟** | `P95 = 275.17 ms` / `P99 = 327.40 ms` | **`avg = 25.34 ms` / `P95 = 64.40 ms` / `P99 = 89.31 ms`** | **P95 下降 `76.6%`** |
| **经营驾驶舱 `/api/stats/dashboard`** | `avg = 371.38 ms` / `P99 = 4,160.04 ms` | **`avg = 15.73 ms` / `P95 = 28.42 ms`** | **均值提速 `23.6x`** |
| **反舞弊图谱 `/api/stats/risk-graph`** | `avg = 311.17 ms` / `P99 = 4,279.32 ms` | **`avg = 14.27 ms` / `P95 = 26.99 ms`** | **均值提速 `21.8x`** |
| **报销单 / 财务分页 / 票夹与通知** | 12 VU 后不可用 / 全表无分页 | **单据 `P95 75.6ms` · 财务 `65.7ms` · 票夹 `26.4ms` · 通知 `25.3ms`** | **全链路稳定 `< 80 ms`** |
| **真实写事务（上传 + 提单 + 已读）** | — | **`240` 次写事务 `100% 200 OK`**（上传 `P95 136.0ms` / 提单 `128.5ms`） | **0 乐观锁 409 · 0 死锁** |
| **HTTP 错误率（含 4xx/5xx）** | `98.85%`（连接拒绝） | **`0.00%`（`0 / 25,034`）** | **高并发读写零失败** |

### 2. MySQL `R005` 索引重构与 `deepseek-flash` 推理成本治理

| 优化专题 | 优化前实测 | 优化后实测 | 量化收益 |
| :--- | :--- | :--- | :--- |
| **MySQL `R005` 连号检测（`EXPLAIN`）** | `COALESCE` 阻断索引：`type=ref`, `key_len=2`, 扫全量占用发票 | Flyway `V7` `STORED` 生成列复合索引：**`type=range`, `key_len=137`, `rows=1`, `Using index condition`** | **三列全命中 + ICP 下推** |
| **`deepseek-flash` 识图 CoT 治理** | 默认开启思考：输出 24 Token JSON 消耗 `546 reasoning_tokens`，耗时 `2,470 ms` | 显式注入 `"thinking": {"type": "disabled"}`：**`0 reasoning_tokens`**，真实 PNG 识图 **`955 ms`** | **输出 Token 降低 `95%+`，提速 `2.6x`** |

---

<a id="structure"></a>
## 📂 项目目录结构

```text
hebao-expense-risk/
├── .github/workflows/ci.yml        # GitHub Actions CI（Java 21 隔离集成测试 + Vue 3 生产构建）
├── backend/                        # Spring Boot 3.4 + Java 21 后端工程
│   ├── Dockerfile                  # 多阶段构建（含 TrueType wqy-zenhei CJK 字体）
│   └── src/main/java/com/hebao/
│       ├── admin/                  # 驾驶舱聚合、审批流、部门预算、DLQ 治理、演示数据引擎
│       ├── auth/                   # 双 Token + 8s 宽限轮换、tokenVersion 吊销、登录防爆破
│       ├── claim/                  # 报销单、多明细、财务审核、批量打款、Lua 6 位单号
│       ├── common/                 # ZSET 滑动限流、Lua 分布式锁、指标治理、脱敏工具、异常映射
│       ├── config/                 # Security、RabbitMQ、Redis Pub/Sub、MinIO、PostCommitExecutor
│       ├── file/                   # MinIO 存储、多页 PDFBox 电子归档凭证、NOT EXISTS 孤儿清理
│       ├── notify/                 # 一次性 Ticket SSE、跨实例跨角色广播、站内分页通知
│       ├── outbox/                 # Transactional Outbox 本地消息表、乐观抢占与定时归档
│       ├── recognition/            # PDF 双栏直提与防伪、DeepSeek VLM 无 CoT 识票、SHA-256 缓存
│       ├── risk/                   # R001–R014 两阶段风控引擎、SpEL AST 白名单沙箱、AI 审单助手
│       └── wallet/                 # 个人电子票夹全生命周期联动
├── frontend/                       # Vue 3 + Vite 6 + Element Plus + ECharts 6 前端工程
│   ├── nginx.conf                  # 生产反向代理（SSE 长连接与 VLM 90s 读超时调优）
│   └── src/views/                  # 驾驶舱、票夹、AI 填单、单据详情、审批台、财务台、管理中心
├── ops/                            # 可观测栈与一键可复现 k6 压测脚本
│   ├── grafana/                    # 自动装配 Prometheus 数据源与 8 面板大盘 JSON
│   ├── loadtest.js                 # 纯业务读写混合 k6 脚本
│   └── run-benchmark.ps1           # 一键 5,000 单造数 -> k6 压测 -> 全中间件无痕清数
├── docs/screenshots/               # 9 张 2160px Retina 实机高清截图
└── docker-compose.yml              # 基础设施 + observability + full 全栈编排
```

---

<a id="quickstart"></a>
## ⚡ 快速启动

> [!TIP]
> 本地运行只需启动 Docker 基础设施，前后端支持热重载开发；如需纯容器一键体验，直接使用 `--profile full` 即可。

### 1. 启动中间件与可观测栈（MySQL / Redis / MongoDB / RabbitMQ / MinIO / Prometheus / Grafana）
```bash
docker compose --profile observability up -d
```

### 2. 配置 DeepSeek 多模态密钥（可选）
> [!NOTE]
> 未配置密钥时系统自动运行在 **PDF 双栏直提 + 模拟多模态引擎** 模式，所有核心流程与演示数据均可完整体验。

复制 [`backend/src/main/resources/application-local.yml.example`](backend/src/main/resources/application-local.yml.example) 为 `backend/src/main/resources/application-local.yml`（已被 `.gitignore` 严格排除，严禁提交密钥）：
```yaml
hebao:
  recognition:
    api-key: YOUR_DEEPSEEK_API_KEY
    base-url: https://api.deepseek.com/v1
    model: deepseek-flash
```

### 3. 启动后端与前端
```bash
# 启动后端（端口 8080，使用 local profile 接入实时 DeepSeek VLM）
cd backend
mvn spring-boot:run -Dspring-boot.run.profiles=local

# 启动前端（端口 5173）
cd frontend
npm install
npm run dev
```

<details>
<summary><b>🐳 全栈 Docker 一键部署 · 隔离测试 · 一键压测复现命令</b></summary>

```bash
# 1) 全栈容器化一键启动（前端 80 / 后端 8080 / Prometheus 9090 / Grafana 3000）
docker compose --profile full --profile observability up -d --build

# 2) 运行后端 61 项隔离测试（自动使用 hebao_test 库与独立 Redis/RabbitMQ vhost，零污染在线库）
cd backend && mvn -B test

# 3) 前端生产构建
cd frontend && npm run build

# 4) Windows PowerShell 一键复现 5,000 单纯业务读写混合 k6 压测并自动无痕清数
powershell -ExecutionPolicy Bypass -File ops/run-benchmark.ps1
```

</details>

---

<a id="accounts"></a>
## 🔑 默认演示账号

> 后端启动时自动幂等补齐 `BXDEMO001`–`BXDEMO018` 演示单据的 **MinIO 逼真电子发票 PNG 样张** 与 **MongoDB 识票/风控审计快照**；所有演示账号初始密码均为 **`Test123456`**，Grafana 默认账号密码为 **`admin` / `admin`**（`http://localhost:3000/d/hebao-overview`）。

| 账号 | 角色 | 核心权限与推荐体验路径 |
| :--- | :---: | :--- |
| `employee` | 员工 | 电子票夹传票、AI 预识别自动填单、多明细差旅申报、一级未审前撤回、驳回修改重提、脱敏 PDF 凭证下载 |
| `manager` | 直属主管 | 本部门经营驾驶舱、一级审批台（零风险有序加锁批量审批 + SSE 实时队列刷新）、AI 审单副驾驶 |
| `director` | 部门总监 | 大额/超预算/策略触发的二级复核审批与已审单据追踪、全公司经营与风控驾驶舱 |
| `finance` | 财务审核 | 票面全字段核验/清空误识值与风控重算、全公司财务分页台账与 CSV 导出、批量付款批次与归档凭证刷新 |
| `admin` | 系统管理员 | 全局 ECharts 6 驾驶舱与反舞弊关联图谱、R001–R014 与 SpEL AST 沙箱、审批流、预算、Outbox/DLQ 治理与审计日志 |

---

## 📄 License

本项目基于 [MIT License](LICENSE) 开源，欢迎 Star、Fork 与交流讨论。
