import { defineStore } from 'pinia'
import { ref } from 'vue'
import { unreadNotificationCount } from '../api'

export const useNoticeStore = defineStore('notice', () => {
  const unreadCount = ref(0)

  async function refresh() {
    if (!localStorage.getItem('token')) {
      unreadCount.value = 0
      return
    }
    try {
      const res = await unreadNotificationCount()
      unreadCount.value = Number(res.data.data || 0)
    } catch {
      // ignore
    }
  }

  function reset() {
    unreadCount.value = 0
  }

  return { unreadCount, refresh, reset }
})
