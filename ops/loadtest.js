import http from 'k6/http'
import { check, sleep } from 'k6'
import { Trend } from 'k6/metrics'

const claimsPageTrend = new Trend('hebao_claims_page_ms')
const walletListTrend = new Trend('hebao_wallet_list_ms')
const dashboardTrend = new Trend('hebao_dashboard_ms')
const riskGraphTrend = new Trend('hebao_risk_graph_ms')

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
    hebao_dashboard_ms: ['p(95)<500']
  }
}

const BASE = __ENV.BASE_URL || 'http://localhost:8080'
const THINK_TIME = __ENV.THINK_TIME !== undefined ? Number(__ENV.THINK_TIME) : 0.05

function loginAs(username) {
  const res = http.post(
    `${BASE}/api/auth/login`,
    JSON.stringify({ username, password: 'Test123456' }),
    { headers: { 'Content-Type': 'application/json' } }
  )
  check(res, { [`login ${username} 200`]: (r) => r.status === 200 })
  return res.json('data.token')
}

export function setup() {
  return {
    empToken: loginAs('employee'),
    adminToken: loginAs('admin')
  }
}

export default function (data) {
  const empHeaders = { Authorization: `Bearer ${data.empToken}` }
  const adminHeaders = { Authorization: `Bearer ${data.adminToken}` }

  // 1. 员工高频分页查询报销单
  const listRes = http.get(`${BASE}/api/claims/page?page=0&size=10`, { headers: empHeaders })
  claimsPageTrend.add(listRes.timings.duration)
  check(listRes, {
    'claims page 200': (r) => r.status === 200,
    'claims has traceId': (r) => r.status === 200 && Boolean(r.json('traceId'))
  })

  // 2. 员工查询个人电子票夹
  const walletRes = http.get(`${BASE}/api/wallet?status=AVAILABLE`, { headers: empHeaders })
  walletListTrend.add(walletRes.timings.duration)
  check(walletRes, { 'wallet 200': (r) => r.status === 200 })

  // 3. 管理层抽样访问经营驾驶舱与反舞弊关联图谱（每 3 次迭代触发 1 次）
  if (__ITER % 3 === 0) {
    const dashRes = http.get(`${BASE}/api/stats/dashboard`, { headers: adminHeaders })
    dashboardTrend.add(dashRes.timings.duration)
    check(dashRes, { 'dashboard 200': (r) => r.status === 200 })

    const graphRes = http.get(`${BASE}/api/stats/risk-graph`, { headers: adminHeaders })
    riskGraphTrend.add(graphRes.timings.duration)
    check(graphRes, { 'risk-graph 200': (r) => r.status === 200 })
  }

  // 4. 健康探针
  const healthRes = http.get(`${BASE}/actuator/health`)
  check(healthRes, { 'health 200': (r) => r.status === 200 })

  if (THINK_TIME > 0) {
    sleep(THINK_TIME)
  }
}
