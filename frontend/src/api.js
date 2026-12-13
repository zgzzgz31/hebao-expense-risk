import axios from 'axios'

const http = axios.create({ baseURL: '/' })
let refreshingPromise = null

function clearAuthStorage() {
  localStorage.removeItem('token')
  localStorage.removeItem('refreshToken')
  localStorage.removeItem('userProfile')
  localStorage.removeItem('displayName')
  localStorage.removeItem('role')
  localStorage.removeItem('canSubmit')
}

async function silentRefreshToken() {
  const refreshToken = localStorage.getItem('refreshToken')
  if (!refreshToken) {
    throw new Error('NO_REFRESH_TOKEN')
  }
  if (!refreshingPromise) {
    refreshingPromise = axios
      .post('/api/auth/refresh', { refreshToken })
      .then((res) => {
        const data = res.data?.data
        if (!data?.token) {
          throw new Error('INVALID_REFRESH_RESPONSE')
        }
        if (data.refreshToken) {
          localStorage.setItem('refreshToken', data.refreshToken)
        }
        localStorage.setItem('token', data.token)
        window.dispatchEvent(
          new CustomEvent('hebao:token-refreshed', {
            detail: { token: data.token, refreshToken: data.refreshToken || '' }
          })
        )
        return data.token
      })
      .finally(() => {
        refreshingPromise = null
      })
  }
  return refreshingPromise
}

http.interceptors.request.use((config) => {
  const token = localStorage.getItem('token')
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

http.interceptors.response.use(
  (response) => response,
  async (error) => {
    const status = error.response?.status
    const original = error.config || {}
    const url = original.url || ''
    if (
      status === 401 &&
      !original._retried &&
      !url.includes('/api/auth/login') &&
      !url.includes('/api/auth/refresh') &&
      !url.includes('/api/auth/logout')
    ) {
      const failedAuthHeader = original.headers?.Authorization || ''
      const latestToken = localStorage.getItem('token') || ''
      if (latestToken && failedAuthHeader && failedAuthHeader !== `Bearer ${latestToken}`) {
        original._retried = true
        original.headers = original.headers || {}
        original.headers.Authorization = `Bearer ${latestToken}`
        return http(original)
      }
      const hasRefresh = Boolean(localStorage.getItem('refreshToken'))
      if (hasRefresh) {
        try {
          original._retried = true
          const newToken = await silentRefreshToken()
          original.headers = original.headers || {}
          original.headers.Authorization = `Bearer ${newToken}`
          return http(original)
        } catch {
          // 若并发标签页已写入更新后的有效 Token，则直接复用重试，绝不误清兄弟标签页会话
          const latestAfterFail = localStorage.getItem('token') || ''
          if (latestAfterFail && failedAuthHeader && failedAuthHeader !== `Bearer ${latestAfterFail}`) {
            original.headers = original.headers || {}
            original.headers.Authorization = `Bearer ${latestAfterFail}`
            return http(original)
          }
        }
      }
      clearAuthStorage()
      if (window.location.pathname !== '/login') {
        window.location.href = '/login'
      }
    }
    return Promise.reject(error)
  }
)

export function getSystemInfo() {
  return http.get('/api/system/info')
}

export function login(username, password) {
  return http.post('/api/auth/login', { username, password })
}

export function logoutApi(refreshToken) {
  return http.post('/api/auth/logout', refreshToken ? { refreshToken } : {})
}

export function refreshTokenApi(refreshToken) {
  return http.post('/api/auth/refresh', { refreshToken })
}

export function getMe() {
  return http.get('/api/auth/me')
}

export function changePassword(oldPassword, newPassword) {
  return http.post('/api/auth/change-password', { oldPassword, newPassword })
}

export function listClaims() {
  return http.get('/api/claims')
}

export function pageClaims(params) {
  return http.get('/api/claims/page', { params })
}

export function exportClaimsCsv(params) {
  return http.get('/api/claims/export', { params, responseType: 'blob' })
}

export function listExpenseTypes() {
  return http.get('/api/expense-types')
}

export function uploadFile(file) {
  const form = new FormData()
  form.append('file', file)
  return http.post('/api/files', form)
}

export function createClaim(payload) {
  return http.post('/api/claims', payload)
}

export function getClaim(id) {
  return http.get(`/api/claims/${id}`)
}

export function invoiceFile(claimId, invoiceId) {
  return http.get(`/api/claims/${claimId}/invoices/${invoiceId}/file`, { responseType: 'blob' })
}

export function invoicePresignedUrl(claimId, invoiceId) {
  return http.get(`/api/claims/${claimId}/invoices/${invoiceId}/presigned-url`)
}

export function claimRecognitions(id) {
  return http.get(`/api/claims/${id}/recognitions`)
}

export function claimAuditSnapshots(id) {
  return http.get(`/api/claims/${id}/audit-snapshots`)
}

export function retryRecognition(id) {
  return http.post(`/api/claims/${id}/retry-recognition`)
}

export function financeQueue() {
  return http.get('/api/finance/claims')
}

export function financePayouts() {
  return http.get('/api/finance/payouts')
}

export function financeHistory(params) {
  return http.get('/api/finance/history', { params })
}

export function confirmClaim(id, invoices) {
  return http.post(`/api/finance/claims/${id}/confirm`, { invoices })
}

export function rejectByFinance(id, reason) {
  return http.post(`/api/finance/claims/${id}/reject`, { reason })
}

export function payClaim(id, paymentRef) {
  return http.post(`/api/finance/claims/${id}/pay`, { paymentRef })
}

export function approvalQueue() {
  return http.get('/api/approvals')
}

export function approveClaim(id) {
  return http.post(`/api/approvals/${id}/approve`)
}

export function batchApproveClaims(claimIds) {
  return http.post('/api/approvals/batch-approve', { claimIds })
}

export function rejectByManager(id, reason) {
  return http.post(`/api/approvals/${id}/reject`, { reason })
}

export function cancelClaim(id) {
  return http.post(`/api/claims/${id}/cancel`)
}

export function listNotifications(params) {
  return http.get('/api/notifications', { params })
}

export function unreadNotificationCount() {
  return http.get('/api/notifications/unread-count')
}

export function readNotification(id) {
  return http.post(`/api/notifications/${id}/read`)
}

export function readAllNotifications() {
  return http.post('/api/notifications/read-all')
}

export function adminStats() {
  return http.get('/api/stats/overview')
}

export function adminCompany() {
  return http.get('/api/settings/company')
}

export function saveCompany(body) {
  return http.put('/api/settings/company', body)
}

export function adminExpenseTypes() {
  return http.get('/api/admin/expense-types')
}

export function createExpenseType(body) {
  return http.post('/api/expense-types', body)
}

export function saveExpenseType(id, body) {
  return http.put(`/api/expense-types/${id}`, body)
}

export function adminRules() {
  return http.get('/api/settings/rules')
}

export function saveRule(code, body) {
  return http.put(`/api/settings/rules/${code}`, body)
}

export function adminBudgets(month) {
  return http.get('/api/admin/budgets', { params: { month } })
}

export function saveBudget(body) {
  return http.put('/api/admin/budgets', body)
}

export function adminAuditLogs(params) {
  return http.get('/api/admin/audit-logs', { params })
}

export function adminMqStatus() {
  return http.get('/api/admin/mq-status')
}

export function listUsers() {
  return http.get('/api/users')
}

export function listDepartments() {
  return http.get('/api/departments')
}

export function createUser(body) {
  return http.post('/api/users', body)
}

export function updateUserStatus(id, enabled) {
  return http.put(`/api/users/${id}/status`, { enabled })
}

export function resetUserPassword(id) {
  return http.post(`/api/users/${id}/reset-password`)
}

export function downloadVoucher(id) {
  return http.get(`/api/claims/${id}/voucher`, { responseType: 'blob' })
}

export function adminCustomRules() {
  return http.get('/api/admin/custom-rules')
}

export function createCustomRule(body) {
  return http.post('/api/admin/custom-rules', body)
}

export function updateCustomRule(id, body) {
  return http.put(`/api/admin/custom-rules/${id}`, body)
}

export function deleteCustomRule(id) {
  return http.delete(`/api/admin/custom-rules/${id}`)
}

export function testCustomRule(body) {
  return http.post('/api/admin/custom-rules/test', body)
}

export function adminApprovalFlows() {
  return http.get('/api/admin/approval-flows')
}

export function createApprovalFlow(body) {
  return http.post('/api/admin/approval-flows', body)
}

export function updateApprovalFlow(id, body) {
  return http.put(`/api/admin/approval-flows/${id}`, body)
}

export function deleteApprovalFlow(id) {
  return http.delete(`/api/admin/approval-flows/${id}`)
}

export function adminOutbox() {
  return http.get('/api/admin/outbox')
}

export function retryOutbox(id) {
  return http.post(`/api/admin/outbox/${id}/retry`)
}

export function adminDlq() {
  return http.get('/api/admin/mq/dlq')
}

export function replayDlq() {
  return http.post('/api/admin/mq/dlq/replay-all')
}

export function purgeDlq() {
  return http.post('/api/admin/mq/dlq/purge')
}

export function aiGenerateCustomRule(prompt) {
  return http.post('/api/admin/custom-rules/ai-generate', { prompt })
}

export function aiMonthlyReport() {
  return http.post('/api/admin/ai-report')
}

export function seedDemoData() {
  return http.post('/api/admin/seed-demo')
}

export function preRecognizeFile(file) {
  const form = new FormData()
  form.append('file', file)
  return http.post('/api/files/pre-recognize', form)
}

export function aiClaimCopilot(id) {
  return http.post(`/api/claims/${id}/ai-copilot`)
}

export function listWallet(status) {
  return http.get('/api/wallet', { params: status ? { status } : {} })
}

export function uploadWallet(file) {
  const form = new FormData()
  form.append('file', file)
  return http.post('/api/wallet/upload', form)
}

export function walletFile(id) {
  return http.get(`/api/wallet/${id}/file`, { responseType: 'blob' })
}

export function deleteWalletItem(id) {
  return http.delete(`/api/wallet/${id}`)
}

export function listPaymentBatches(params) {
  return http.get('/api/finance/payments/batches', { params })
}

export function createPaymentBatch(body) {
  return http.post('/api/finance/payments/batch', body)
}

export function retryPaymentBatch(id, bankRef) {
  return http.post(`/api/finance/payments/batches/${id}/retry`, bankRef ? { bankRef } : {})
}

export function exportPaymentBatchCsv(id) {
  return http.get(`/api/finance/payments/batches/${id}/export`, { responseType: 'blob' })
}

export function getDashboardStats() {
  return http.get('/api/stats/dashboard')
}

export function getRiskGraph() {
  return http.get('/api/stats/risk-graph')
}

export function createSseTicket() {
  return http.post('/api/events/ticket')
}
