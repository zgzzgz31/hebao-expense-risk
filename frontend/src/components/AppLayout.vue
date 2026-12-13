<template>
  <div class="layout">
    <aside class="sidebar">
      <div class="brand" @click="router.push('/claims')">
        <svg class="brand-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <path d="M12 2L3 7v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V7l-9-5z" />
          <path d="M9 12l2 2 4-4" />
        </svg>
        <div>
          <div class="brand-title">智核报销</div>
          <div class="brand-sub">Hebao Risk Platform</div>
        </div>
      </div>

      <nav class="nav-list">
        <router-link
          v-if="['ADMIN', 'FINANCE', 'MANAGER'].includes(auth.role)"
          to="/dashboard"
          class="nav-item"
          active-class="active"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <rect x="3" y="3" width="7" height="9" rx="1.5" />
            <rect x="14" y="3" width="7" height="5" rx="1.5" />
            <rect x="14" y="12" width="7" height="9" rx="1.5" />
            <rect x="3" y="16" width="7" height="5" rx="1.5" />
          </svg>
          <span>风控驾驶舱</span>
        </router-link>

        <router-link to="/claims" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <rect x="3" y="4" width="18" height="16" rx="2" />
            <path d="M7 9h10M7 13h6M7 17h4" />
          </svg>
          <span>报销中心</span>
        </router-link>

        <router-link v-if="auth.canSubmit" to="/claims/new" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <circle cx="12" cy="12" r="9" />
            <path d="M12 8v8M8 12h8" />
          </svg>
          <span>新建报销</span>
        </router-link>

        <router-link v-if="auth.canSubmit" to="/wallet" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <rect x="2" y="5" width="20" height="14" rx="2" />
            <path d="M16 12h4M2 9h20" />
          </svg>
          <span>我的电子票夹</span>
        </router-link>

        <router-link v-if="auth.role === 'FINANCE'" to="/finance" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <path d="M9 11l3 3L22 4" />
            <path d="M21 12v7a2 2 0 01-2 2H5a2 2 0 01-2-2V5a2 2 0 012-2h11" />
          </svg>
          <span>财务审核台</span>
        </router-link>

        <router-link v-if="auth.role === 'MANAGER'" to="/approvals" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <path d="M16 21v-2a4 4 0 00-4-4H5a4 4 0 00-4 4v2" />
            <circle cx="8.5" cy="7" r="4" />
            <path d="M17 11l2 2 4-4" />
          </svg>
          <span>审批工作台</span>
        </router-link>

        <router-link v-if="auth.role === 'ADMIN'" to="/admin" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <path d="M3 3v18h18" />
            <path d="M18 17V9M13 17V5M8 17v-3" />
          </svg>
          <span>风控与管理中心</span>
        </router-link>

        <router-link to="/notices" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <path d="M18 8a6 6 0 00-12 0c0 7-3 9-3 9h18s-3-2-3-9" />
            <path d="M13.73 21a2 2 0 01-3.46 0" />
          </svg>
          <span>消息通知</span>
          <span v-if="notice.unreadCount > 0" class="badge num">{{ notice.unreadCount }}</span>
        </router-link>
      </nav>

      <div class="sidebar-footer">
        <div class="env-pill">
          <span class="dot" :class="auth.systemInfo.recognitionMode === 'live' ? 'live' : 'mock'" />
          <span>{{ auth.systemInfo.recognitionMode === 'live' ? 'AI + PDF 混合识票' : 'PDF直提 + 模拟识票' }}</span>
        </div>
        <div class="company-text">{{ auth.systemInfo.companyName }}</div>
      </div>
    </aside>

    <div class="main-wrap">
      <header class="topbar">
        <div class="topbar-left">
          <h1 class="page-title">{{ route.meta.title || '企业智能报销与风控审核平台' }}</h1>
        </div>
        <div class="topbar-right">
          <el-tag size="small" :type="sseConnected ? 'success' : 'info'" effect="plain">
            {{ sseConnected ? '实时推送在线' : '推送重连中' }}
          </el-tag>

          <el-badge :value="notice.unreadCount" :hidden="notice.unreadCount === 0" :max="99">
            <el-button circle size="small" @click="router.push('/notices')" title="消息通知">
              <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M18 8a6 6 0 00-12 0c0 7-3 9-3 9h18s-3-2-3-9" />
                <path d="M13.73 21a2 2 0 01-3.46 0" />
              </svg>
            </el-button>
          </el-badge>

          <el-dropdown trigger="click" @command="onUserCommand">
            <div class="user-trigger">
              <div class="avatar">{{ (auth.displayName || 'U').slice(0, 1) }}</div>
              <div class="user-meta">
                <div class="user-name">{{ auth.displayName }}</div>
                <div class="user-role">{{ ROLE_META[auth.role] || auth.role }}</div>
              </div>
            </div>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="password">修改密码</el-dropdown-item>
                <el-dropdown-item divided command="logout">安全退出</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </header>

      <main class="content">
        <router-view />
      </main>
    </div>

    <el-dialog v-model="pwdDialog" title="修改登录密码" width="420px">
      <el-form label-width="88px">
        <el-form-item label="当前密码">
          <el-input v-model="pwdForm.oldPassword" type="password" show-password />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input v-model="pwdForm.newPassword" type="password" show-password placeholder="至少 6 位字符" />
        </el-form-item>
        <el-form-item label="确认新密码">
          <el-input v-model="pwdForm.confirmPassword" type="password" show-password />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="pwdDialog = false">取消</el-button>
        <el-button type="primary" :loading="pwdLoading" @click="submitPassword">确认修改</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import { changePassword, createSseTicket } from '../api'
import { useAuthStore } from '../stores/auth'
import { useNoticeStore } from '../stores/notice'
import { ROLE_META } from '../utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const notice = useNoticeStore()

const pwdDialog = ref(false)
const pwdLoading = ref(false)
const pwdForm = reactive({ oldPassword: '', newPassword: '', confirmPassword: '' })
const sseConnected = ref(false)

let noticeTimer
let eventSource = null
let reconnectTimer = null
let retryDelay = 2000
let disposed = false
let sseConnectSeq = 0

async function connectSse() {
  const latestToken = auth.token || localStorage.getItem('token') || ''
  if (disposed || !latestToken) return
  const seq = ++sseConnectSeq
  if (eventSource) {
    eventSource.close()
    eventSource = null
  }
  let ticket = ''
  try {
    const res = await createSseTicket()
    ticket = res.data?.data?.ticket || ''
  } catch {
    sseConnected.value = false
    scheduleReconnect()
    return
  }
  if (disposed || seq !== sseConnectSeq || !ticket) return

  const url = `/api/events/stream?ticket=${encodeURIComponent(ticket)}`
  const es = new EventSource(url)
  eventSource = es

  es.addEventListener('CONNECTED', () => {
    sseConnected.value = true
    retryDelay = 2000
  })

  es.addEventListener('PING', () => {
    sseConnected.value = true
  })

  es.addEventListener('NOTIFICATION', (event) => {
    notice.refresh()
    try {
      const payload = JSON.parse(event.data)
      window.dispatchEvent(new CustomEvent('hebao:notification-received', { detail: payload }))
      ElNotification({
        title: '新业务通知',
        message: payload.title || '您有一条新的报销处理通知',
        type: 'info',
        duration: 4500
      })
    } catch {
      // ignore
    }
  })

  es.addEventListener('CLAIM_UPDATED', (event) => {
    try {
      const payload = JSON.parse(event.data)
      window.dispatchEvent(new CustomEvent('hebao:claim-updated', { detail: payload }))
    } catch {
      // ignore
    }
  })

  es.onerror = () => {
    sseConnected.value = false
    es.close()
    scheduleReconnect()
  }
}

function scheduleReconnect() {
  if (!disposed && (auth.token || localStorage.getItem('token'))) {
    clearTimeout(reconnectTimer)
    reconnectTimer = setTimeout(() => {
      retryDelay = Math.min(30000, retryDelay * 2)
      connectSse()
    }, retryDelay)
  }
}

function onTokenRefreshed() {
  retryDelay = 2000
  connectSse()
}

function onAuthLoggedOut() {
  sseConnected.value = false
  clearTimeout(reconnectTimer)
  if (eventSource) {
    eventSource.close()
    eventSource = null
  }
  notice.reset()
}

onMounted(async () => {
  window.addEventListener('hebao:token-refreshed', onTokenRefreshed)
  window.addEventListener('hebao:auth-logged-out', onAuthLoggedOut)
  await Promise.all([auth.fetchSystemInfo(), auth.fetchMe().catch(() => null), notice.refresh()])
  connectSse()
  noticeTimer = setInterval(() => {
    notice.refresh()
  }, 60000)
})

onUnmounted(() => {
  disposed = true
  window.removeEventListener('hebao:token-refreshed', onTokenRefreshed)
  window.removeEventListener('hebao:auth-logged-out', onAuthLoggedOut)
  clearInterval(noticeTimer)
  clearTimeout(reconnectTimer)
  if (eventSource) {
    eventSource.close()
  }
})

async function onUserCommand(cmd) {
  if (cmd === 'password') {
    pwdForm.oldPassword = ''
    pwdForm.newPassword = ''
    pwdForm.confirmPassword = ''
    pwdDialog.value = true
  } else if (cmd === 'logout') {
    if (eventSource) eventSource.close()
    await auth.logout()
    notice.reset()
    await router.push('/login')
  }
}

async function submitPassword() {
  if (!pwdForm.oldPassword || pwdForm.newPassword.length < 6) {
    ElMessage.warning('请输入当前密码和至少 6 位新密码')
    return
  }
  if (pwdForm.newPassword !== pwdForm.confirmPassword) {
    ElMessage.warning('两次输入的新密码不一致')
    return
  }
  pwdLoading.value = true
  try {
    await changePassword(pwdForm.oldPassword, pwdForm.newPassword)
    pwdDialog.value = false
    if (eventSource) {
      eventSource.close()
      eventSource = null
    }
    await auth.logout()
    notice.reset()
    ElMessage.success('密码修改成功，已吊销所有历史会话，请重新登录')
    await router.push('/login')
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '修改失败')
  } finally {
    pwdLoading.value = false
  }
}
</script>

<style scoped>
.layout {
  display: flex;
  min-height: 100vh;
}

.sidebar {
  width: 236px;
  background: var(--bg-sidebar);
  color: #e2e8f0;
  display: flex;
  flex-direction: column;
  padding: 20px 14px;
  flex-shrink: 0;
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 4px 10px 22px;
  cursor: pointer;
}

.brand-icon {
  width: 32px;
  height: 32px;
  color: #60a5fa;
  flex-shrink: 0;
}

.brand-title {
  font-size: 16px;
  font-weight: 700;
  color: #ffffff;
  letter-spacing: 0.4px;
}

.brand-sub {
  font-size: 11px;
  color: #94a3b8;
}

.nav-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  flex: 1;
}

.nav-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 8px;
  color: #cbd5e1;
  text-decoration: none;
  font-size: 14px;
  font-weight: 500;
  transition: background 0.15s ease, color 0.15s ease;
}

.nav-item svg {
  width: 18px;
  height: 18px;
  flex-shrink: 0;
}

.nav-item:hover {
  background: var(--bg-sidebar-hover);
  color: #ffffff;
}

.nav-item.active {
  background: #2563eb;
  color: #ffffff;
}

.badge {
  margin-left: auto;
  background: #ef4444;
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
  padding: 1px 7px;
  border-radius: 999px;
}

.sidebar-footer {
  border-top: 1px solid #1e293b;
  padding-top: 14px;
  padding-left: 8px;
  font-size: 12px;
}

.env-pill {
  display: flex;
  align-items: center;
  gap: 8px;
  color: #cbd5e1;
  margin-bottom: 4px;
}

.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
}

.dot.live {
  background: #22c55e;
}

.dot.mock {
  background: #38bdf8;
}

.company-text {
  color: #64748b;
  font-size: 11px;
}

.main-wrap {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.topbar {
  height: 60px;
  background: #ffffff;
  border-bottom: 1px solid var(--border-color);
  padding: 0 24px;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.page-title {
  margin: 0;
  font-size: 17px;
  font-weight: 600;
  color: var(--text-primary);
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 16px;
}

.user-trigger {
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
  padding: 4px 8px;
  border-radius: 8px;
}

.user-trigger:hover {
  background: #f1f5f9;
}

.avatar {
  width: 32px;
  height: 32px;
  border-radius: 50%;
  background: #2563eb;
  color: #ffffff;
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 600;
  font-size: 13px;
}

.user-meta {
  line-height: 1.2;
}

.user-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-primary);
}

.user-role {
  font-size: 11px;
  color: var(--text-muted);
}

.content {
  padding: 22px 24px;
  flex: 1;
}
</style>
