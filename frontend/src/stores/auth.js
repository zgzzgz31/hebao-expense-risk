import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { getMe, getSystemInfo, login as loginApi, logoutApi } from '../api'

function readStoredUser() {
  try {
    const raw = localStorage.getItem('userProfile')
    return raw ? JSON.parse(raw) : null
  } catch {
    return null
  }
}

export const useAuthStore = defineStore('auth', () => {
  const token = ref(localStorage.getItem('token') || '')
  const refreshToken = ref(localStorage.getItem('refreshToken') || '')
  const user = ref(readStoredUser())
  const systemInfo = ref({
    recognitionMode: 'mock',
    recognitionModel: 'mock-extractor',
    companyName: '星澜科技'
  })

  const isAuthenticated = computed(() => Boolean(token.value))
  const role = computed(() => user.value?.role || localStorage.getItem('role') || '')
  const displayName = computed(() => user.value?.displayName || localStorage.getItem('displayName') || '')
  const canSubmit = computed(() => {
    if (user.value && typeof user.value.canSubmit === 'boolean') {
      return user.value.canSubmit
    }
    return localStorage.getItem('canSubmit') === 'true'
  })

  function persistUser(data) {
    user.value = data
    localStorage.setItem('userProfile', JSON.stringify(data))
    localStorage.setItem('displayName', data.displayName || '')
    localStorage.setItem('role', data.role || '')
    localStorage.setItem('canSubmit', String(Boolean(data.canSubmit)))
  }

  async function login(username, password) {
    const res = await loginApi(username, password)
    const data = res.data.data
    token.value = data.token
    refreshToken.value = data.refreshToken || ''
    localStorage.setItem('token', data.token)
    if (data.refreshToken) {
      localStorage.setItem('refreshToken', data.refreshToken)
    }
    persistUser({
      id: data.id,
      username: data.username,
      displayName: data.displayName,
      role: data.role,
      departmentName: data.departmentName || '',
      canSubmit: data.canSubmit
    })
    return data
  }

  async function fetchMe() {
    if (!token.value) return null
    const res = await getMe()
    persistUser(res.data.data)
    return res.data.data
  }

  async function fetchSystemInfo() {
    try {
      const res = await getSystemInfo()
      systemInfo.value = res.data.data
    } catch {
      // ignore
    }
  }

  async function logout() {
    try {
      if (token.value) {
        await logoutApi(refreshToken.value || localStorage.getItem('refreshToken'))
      }
    } catch {
      // ignore logout error
    } finally {
      token.value = ''
      refreshToken.value = ''
      user.value = null
      localStorage.removeItem('token')
      localStorage.removeItem('refreshToken')
      localStorage.removeItem('userProfile')
      localStorage.removeItem('displayName')
      localStorage.removeItem('role')
      localStorage.removeItem('canSubmit')
    }
  }

  function syncTokens(newToken, newRefreshToken) {
    token.value = newToken || ''
    if (newRefreshToken !== undefined) {
      refreshToken.value = newRefreshToken || ''
    }
  }

  if (typeof window !== 'undefined') {
    window.addEventListener('hebao:token-refreshed', (event) => {
      syncTokens(event.detail?.token, event.detail?.refreshToken)
    })
    window.addEventListener('storage', (event) => {
      if (event.key === 'token' || event.key === null) {
        const nextToken = localStorage.getItem('token') || ''
        if (!nextToken) {
          token.value = ''
          refreshToken.value = ''
          user.value = null
          window.dispatchEvent(new CustomEvent('hebao:auth-logged-out'))
          if (window.location.pathname !== '/login') {
            window.location.href = '/login'
          }
          return
        }
        if (nextToken !== token.value) {
          const nextRefresh = localStorage.getItem('refreshToken') || ''
          syncTokens(nextToken, nextRefresh)
          user.value = readStoredUser()
          window.dispatchEvent(
            new CustomEvent('hebao:token-refreshed', {
              detail: { token: nextToken, refreshToken: nextRefresh }
            })
          )
        }
      } else if (event.key === 'refreshToken') {
        refreshToken.value = event.newValue || ''
      } else if (event.key === 'userProfile') {
        user.value = readStoredUser()
      }
    })
  }

  return {
    token,
    refreshToken,
    user,
    systemInfo,
    isAuthenticated,
    role,
    displayName,
    canSubmit,
    login,
    fetchMe,
    fetchSystemInfo,
    logout,
    syncTokens
  }
})
