import http from 'k6/http'
import { check, sleep } from 'k6'
import { Counter, Trend } from 'k6/metrics'

// 纯业务读写混合压测脚本（彻底剔除 /actuator/health 稀释，覆盖真实分页查询、驾驶舱聚合、文件上传与报销提单写事务）
const claimsPageTrend = new Trend('hebao_claims_page_ms')
const walletListTrend = new Trend('hebao_wallet_list_ms')
const financePageTrend = new Trend('hebao_finance_page_ms')
const noticePageTrend = new Trend('hebao_notice_page_ms')
const dashboardTrend = new Trend('hebao_dashboard_ms')
const riskGraphTrend = new Trend('hebao_risk_graph_ms')
const writeUploadTrend = new Trend('hebao_write_upload_ms')
const writeSubmitTrend = new Trend('hebao_write_submit_ms')
const writeTotalCounter = new Counter('hebao_write_ops_total')

const samplePdfBytes = open('/ops/sample-digital-invoice.pdf', 'b')

export const options = {
  stages: [
    { duration: '15s', target: 12 },
    { duration: '30s', target: 30 },
    { duration: '15s', target: 0 }
  ],
  thresholds: {
    http_req_duration: ['p(95)<500', 'p(99)<900'],
    http_req_failed: ['rate<0.01'],
    hebao_claims_page_ms: ['p(95)<350'],
    hebao_dashboard_ms: ['p(95)<500'],
    hebao_write_submit_ms: ['p(95)<800']
  }
}

const BASE = __ENV.BASE_URL || 'http://localhost:8080'
const THINK_TIME = __ENV.THINK_TIME !== undefined ? Number(__ENV.THINK_TIME) : 0.05
const WRITE_ENABLED = __ENV.WRITE_ENABLED !== 'false'
const WRITE_USER_COUNT = Number(__ENV.WRITE_USER_COUNT || 20)

let lastWriteEpochMs = 0

function loginAs(username, xffIp) {
  const headers = { 'Content-Type': 'application/json' }
  if (xffIp) {
    headers['X-Forwarded-For'] = xffIp
  }
  const res = http.post(
    `${BASE}/api/auth/login`,
    JSON.stringify({ username, password: 'Test123456' }),
    { headers }
  )
  if (res.status === 200) {
    return res.json('data.token')
  }
  return null
}

function appendPdfUniqueComment(baseBuf, tag) {
  const base = new Uint8Array(baseBuf)
  const suffixStr = `\n% ${tag}\n`
  const out = new Uint8Array(base.length + suffixStr.length)
  out.set(base, 0)
  for (let i = 0; i < suffixStr.length; i++) {
    out[base.length + i] = suffixStr.charCodeAt(i) & 0x7f
  }
  return out.buffer
}

export function setup() {
  const empToken = loginAs('employee', '10.66.0.1')
  const finToken = loginAs('finance', '10.66.0.2')
  const adminToken = loginAs('admin', '10.66.0.3')
  check({ status: empToken ? 200 : 500 }, { 'login employee 200': (r) => r.status === 200 })
  check({ status: finToken ? 200 : 500 }, { 'login finance 200': (r) => r.status === 200 })
  check({ status: adminToken ? 200 : 500 }, { 'login admin 200': (r) => r.status === 200 })

  const benchEmpTokens = []
  if (WRITE_ENABLED) {
    for (let i = 1; i <= WRITE_USER_COUNT; i++) {
      const uname = `k6_emp_${String(i).padStart(2, '0')}`
      const tok = loginAs(uname, `10.66.1.${i}`)
      if (tok) {
        benchEmpTokens.push(tok)
      }
    }
  }
  return { empToken, finToken, adminToken, benchEmpTokens }
}

export default function (data) {
  const vuIdx = (__VU - 1)
  const writeToken =
    data.benchEmpTokens && data.benchEmpTokens.length > 0
      ? data.benchEmpTokens[vuIdx % data.benchEmpTokens.length]
      : data.empToken
  const empHeaders = { Authorization: `Bearer ${writeToken}` }
  const finHeaders = { Authorization: `Bearer ${data.finToken}` }
  const adminHeaders = { Authorization: `Bearer ${data.adminToken}` }

  // 1. 员工高频分页查询报销单（纯业务 MySQL 分页）
  const listRes = http.get(`${BASE}/api/claims/page?page=0&size=10`, { headers: empHeaders })
  claimsPageTrend.add(listRes.timings.duration)
  check(listRes, {
    'claims page 200': (r) => r.status === 200,
    'claims has traceId': (r) => r.status === 200 && Boolean(r.json('traceId'))
  })

  // 2. 员工查询电子票夹
  const walletRes = http.get(`${BASE}/api/wallet?status=AVAILABLE`, { headers: empHeaders })
  walletListTrend.add(walletRes.timings.duration)
  check(walletRes, { 'wallet 200': (r) => r.status === 200 })

  // 3. 分页消息通知与财务后端分页台账（每 2 次迭代触发 1 次）
  if (__ITER % 2 === 0) {
    const noticeRes = http.get(`${BASE}/api/notifications?page=0&size=10`, { headers: empHeaders })
    noticePageTrend.add(noticeRes.timings.duration)
    check(noticeRes, { 'notifications page 200': (r) => r.status === 200 })

    const histRes = http.get(`${BASE}/api/finance/history?page=0&size=10`, { headers: finHeaders })
    financePageTrend.add(histRes.timings.duration)
    check(histRes, { 'finance history page 200': (r) => r.status === 200 })

    const batchRes = http.get(`${BASE}/api/finance/payments/batches?page=0&size=10`, { headers: finHeaders })
    financePageTrend.add(batchRes.timings.duration)
    check(batchRes, { 'finance batches page 200': (r) => r.status === 200 })
  }

  // 4. 管理层抽样访问经营驾驶舱与反舞弊关联图谱（每 3 次迭代触发 1 次）
  if (__ITER % 3 === 0) {
    const dashRes = http.get(`${BASE}/api/stats/dashboard`, { headers: adminHeaders })
    dashboardTrend.add(dashRes.timings.duration)
    check(dashRes, { 'dashboard 200': (r) => r.status === 200 })

    const graphRes = http.get(`${BASE}/api/stats/risk-graph`, { headers: adminHeaders })
    riskGraphTrend.add(graphRes.timings.duration)
    check(graphRes, { 'risk-graph 200': (r) => r.status === 200 })
  }

  // 5. 真实写接口混合负载：每个压测账号遵守 10s 防抖窗口（每 ~12s 执行一次真实上传 + 提单写事务 + Outbox 投递 + SpEL 试跑）
  const nowMs = Date.now()
  if (
    WRITE_ENABLED &&
    data.benchEmpTokens &&
    data.benchEmpTokens.length > 0 &&
    vuIdx < data.benchEmpTokens.length &&
    nowMs - lastWriteEpochMs > 11500
  ) {
    lastWriteEpochMs = nowMs
    const uniquePdf = appendPdfUniqueComment(samplePdfBytes, `k6-vu${__VU}-it${__ITER}-${nowMs}`)
    const uploadRes = http.post(
      `${BASE}/api/files`,
      { file: http.file(uniquePdf, `k6-bench-${__VU}-${__ITER}.pdf`, 'application/pdf') },
      { headers: empHeaders }
    )
    writeUploadTrend.add(uploadRes.timings.duration)
    const uploadOk = check(uploadRes, { 'write upload 200': (r) => r.status === 200 })
    if (uploadOk) {
      writeTotalCounter.add(1)
      const fileId = uploadRes.json('data.id')
      const submitRes = http.post(
        `${BASE}/api/claims`,
        JSON.stringify({
          expenseTypeId: 2,
          reason: '[K6_BENCH] 混合读写压测真实提单礼品卡本地风控校验',
          claimAmount: 88.0,
          fileIds: [fileId]
        }),
        { headers: { ...empHeaders, 'Content-Type': 'application/json' } }
      )
      writeSubmitTrend.add(submitRes.timings.duration)
      if (check(submitRes, { 'write submit claim 200': (r) => r.status === 200 })) {
        writeTotalCounter.add(1)
      }
    }

    // 真实写接口：标记通知已读
    const readAllRes = http.post(`${BASE}/api/notifications/read-all`, null, { headers: empHeaders })
    if (check(readAllRes, { 'write read-all 200': (r) => r.status === 200 })) {
      writeTotalCounter.add(1)
    }
  }

  if (THINK_TIME > 0) {
    sleep(THINK_TIME)
  }
}
