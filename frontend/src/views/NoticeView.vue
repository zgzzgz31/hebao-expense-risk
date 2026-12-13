<template>
  <div class="page-card">
    <div class="section-title">
      <div class="left-tools">
        <span>消息通知中心</span>
        <el-radio-group v-model="filterMode" size="small" @change="onFilterChange">
          <el-radio-button value="all">全部 ({{ totalAll }})</el-radio-button>
          <el-radio-button value="unread">未读 ({{ noticeStore.unreadCount }})</el-radio-button>
        </el-radio-group>
      </div>
      <el-button type="primary" plain size="small" :disabled="noticeStore.unreadCount === 0" @click="markAll">
        全部标为已读
      </el-button>
    </div>

    <div v-loading="loading">
      <div v-if="notices.length > 0" class="notice-list">
        <div v-for="notice in notices" :key="notice.id" class="notice-item" :class="{ unread: !notice.read }">
          <div class="notice-body">
            <div class="notice-title">
              <span v-if="!notice.read" class="unread-dot" />
              <span>{{ notice.title }}</span>
            </div>
            <div class="notice-time num">{{ formatDateTime(notice.createdAt) }}</div>
          </div>
          <div class="notice-actions">
            <el-button v-if="!notice.read" size="small" @click="read(notice)">标为已读</el-button>
            <el-button v-if="notice.claimId" link type="primary" @click="router.push('/claims/' + notice.claimId)">
              查看单据
            </el-button>
          </div>
        </div>
      </div>
      <el-empty v-else description="暂无消息通知" />
    </div>

    <div v-if="pager.total > pager.size" class="pager-row">
      <el-pagination
        v-model:current-page="pager.page"
        v-model:page-size="pager.size"
        :total="pager.total"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next"
        @current-change="load"
        @size-change="onSizeChange"
      />
    </div>
  </div>
</template>

<script setup>
import { onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { listNotifications, readAllNotifications, readNotification } from '../api'
import { useNoticeStore } from '../stores/notice'
import { formatDateTime } from '../utils/format'

const router = useRouter()
const noticeStore = useNoticeStore()

const loading = ref(false)
const notices = ref([])
const filterMode = ref('all')
const totalAll = ref(0)
const pager = reactive({ page: 1, size: 20, total: 0 })

async function load() {
  loading.value = true
  try {
    const unreadOnly = filterMode.value === 'unread'
    const res = await listNotifications({
      page: pager.page - 1,
      size: pager.size,
      unreadOnly
    })
    const data = res.data.data
    if (Array.isArray(data)) {
      notices.value = data
      pager.total = data.length
    } else {
      notices.value = data?.items || []
      pager.total = Number(data?.total || 0)
    }
    if (!unreadOnly) {
      totalAll.value = pager.total
    }
    await noticeStore.refresh()
  } finally {
    loading.value = false
  }
}

function onFilterChange() {
  pager.page = 1
  load()
}

function onSizeChange() {
  pager.page = 1
  load()
}

async function read(notice) {
  await readNotification(notice.id)
  await load()
}

async function markAll() {
  await readAllNotifications()
  ElMessage.success('已全部标为已读')
  await load()
}

onMounted(() => {
  load()
  window.addEventListener('hebao:claim-updated', load)
  window.addEventListener('hebao:notification-received', load)
})

onUnmounted(() => {
  window.removeEventListener('hebao:claim-updated', load)
  window.removeEventListener('hebao:notification-received', load)
})
</script>

<style scoped>
.left-tools {
  display: flex;
  align-items: center;
  gap: 14px;
}

.notice-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.notice-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 14px 16px;
  border: 1px solid var(--border-color);
  border-radius: 10px;
  background: #ffffff;
}

.notice-item.unread {
  background: #f8fafc;
  border-color: #bfdbfe;
}

.notice-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  font-weight: 500;
}

.unread-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #2563eb;
  flex-shrink: 0;
}

.notice-time {
  margin-top: 4px;
  font-size: 12px;
  color: var(--text-muted);
}

.notice-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.pager-row {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}
</style>
