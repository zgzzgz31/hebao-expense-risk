<template>
  <div>
    <div class="kpi-grid">
      <div class="kpi-card">
        <div class="kpi-label">筛选命中单据</div>
        <div class="kpi-value num">{{ total }}</div>
        <div class="kpi-sub">当前权限可见报销单总数</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">本页金额合计</div>
        <div class="kpi-value num">¥ {{ formatMoney(pageSum) }}</div>
        <div class="kpi-sub">含已通过与审核中单据</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">待人工 / 审批</div>
        <div class="kpi-value num">{{ pendingCount }}</div>
        <div class="kpi-sub">本页待财务或主管处理</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">高风险预警</div>
        <div class="kpi-value num">{{ riskyCount }}</div>
        <div class="kpi-sub">本页命中风控规则单据</div>
      </div>
    </div>

    <div class="page-card">
      <div class="toolbar">
        <div class="filters">
          <el-input
            v-model="filters.keyword"
            placeholder="搜索单号或报销事由"
            clearable
            style="width: 210px"
            @keyup.enter="search"
            @clear="search"
          />
          <el-select v-model="filters.status" placeholder="全部状态" clearable style="width: 150px" @change="search">
            <el-option v-for="(meta, code) in STATUS_META" :key="code" :label="meta.label" :value="code" />
          </el-select>
          <el-select v-model="filters.riskLevel" placeholder="全部风险" clearable style="width: 140px" @change="search">
            <el-option label="风控通过" value="PASS" />
            <el-option label="转人工核验" value="MANUAL" />
            <el-option label="高危驳回" value="REJECT" />
          </el-select>
          <el-select v-model="filters.expenseTypeId" placeholder="全部费用类型" clearable style="width: 150px" @change="search">
            <el-option v-for="t in expenseTypes" :key="t.id" :label="t.name" :value="t.id" />
          </el-select>
          <el-button type="primary" plain @click="search">查询</el-button>
          <el-button @click="resetFilters">重置</el-button>
        </div>
        <div class="actions">
          <el-button :loading="exporting" @click="doExport">导出 CSV</el-button>
          <el-button v-if="auth.canSubmit" type="primary" @click="router.push('/claims/new')">新建报销</el-button>
        </div>
      </div>

      <el-table v-loading="loading" :data="items" stripe style="width: 100%">
        <el-table-column prop="claimNo" label="报销单号" min-width="145">
          <template #default="{ row }">
            <span class="num mono">{{ row.claimNo }}</span>
          </template>
        </el-table-column>
        <el-table-column label="申请人 / 部门" min-width="140">
          <template #default="{ row }">
            <div>{{ row.applicantName || '—' }}</div>
            <div class="sub-text">{{ row.departmentName || '' }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="expenseTypeName" label="费用类型" width="100" />
        <el-table-column label="报销金额" width="125" align="right">
          <template #default="{ row }">
            <span class="num money">¥ {{ formatMoney(row.claimAmount) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="风控等级 / 评分" width="150">
          <template #default="{ row }">
            <el-tag size="small" :type="RISK_META[row.highestRiskLevel || 'PASS']?.type || 'info'">
              {{ RISK_META[row.highestRiskLevel || 'PASS']?.label || '—' }}
            </el-tag>
            <span v-if="row.riskScore > 0" class="score-text num">{{ row.riskScore }}分</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="150">
          <template #default="{ row }">
            <el-tag size="small" :type="STATUS_META[row.status]?.type || 'info'" effect="light">
              {{ STATUS_META[row.status]?.label || row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="提交时间" width="170">
          <template #default="{ row }">
            <span class="num sub-text">{{ formatDateTime(row.submittedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="rejectReason" label="处理说明" min-width="180" show-overflow-tooltip />
        <el-table-column label="操作" width="90" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="router.push('/claims/' + row.id)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="total > 0" class="pager">
        <el-pagination
          v-model:current-page="pageNum"
          v-model:page-size="pageSize"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          :total="total"
          @current-change="load"
          @size-change="search"
        />
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { exportClaimsCsv, listExpenseTypes, pageClaims } from '../api'
import { useAuthStore } from '../stores/auth'
import { formatDateTime, formatMoney, RISK_META, STATUS_META } from '../utils/format'

const router = useRouter()
const auth = useAuthStore()

const items = ref([])
const total = ref(0)
const pageNum = ref(1)
const pageSize = ref(10)
const loading = ref(false)
const exporting = ref(false)
const expenseTypes = ref([])

const filters = reactive({
  keyword: '',
  status: '',
  riskLevel: '',
  expenseTypeId: null
})

const pageSum = computed(() =>
  items.value.reduce((acc, item) => acc + Number(item.claimAmount || 0), 0)
)
const pendingCount = computed(() =>
  items.value.filter((i) => ['RECOGNIZING', 'PENDING_FINANCE', 'PENDING_MANAGER'].includes(i.status)).length
)
const riskyCount = computed(() =>
  items.value.filter((i) => i.highestRiskLevel === 'MANUAL' || i.highestRiskLevel === 'REJECT').length
)

let timer

function buildParams() {
  const params = { page: pageNum.value - 1, size: pageSize.value }
  if (filters.keyword.trim()) params.keyword = filters.keyword.trim()
  if (filters.status) params.status = filters.status
  if (filters.riskLevel) params.riskLevel = filters.riskLevel
  if (filters.expenseTypeId) params.expenseTypeId = filters.expenseTypeId
  return params
}

async function load() {
  loading.value = true
  try {
    const res = await pageClaims(buildParams())
    const data = res.data.data
    items.value = data.items || []
    total.value = data.total || 0
  } finally {
    loading.value = false
  }
}

function search() {
  pageNum.value = 1
  load()
}

function resetFilters() {
  filters.keyword = ''
  filters.status = ''
  filters.riskLevel = ''
  filters.expenseTypeId = null
  search()
}

async function doExport() {
  exporting.value = true
  try {
    const res = await exportClaimsCsv(buildParams())
    const url = URL.createObjectURL(res.data)
    const link = document.createElement('a')
    link.href = url
    link.download = 'claims-export.csv'
    document.body.appendChild(link)
    link.click()
    document.body.removeChild(link)
    URL.revokeObjectURL(url)
    ElMessage.success('报表已导出')
  } catch {
    ElMessage.error('导出失败')
  } finally {
    exporting.value = false
  }
}

function onClaimUpdated() {
  load()
}

onMounted(async () => {
  window.addEventListener('hebao:claim-updated', onClaimUpdated)
  const [typesRes] = await Promise.all([listExpenseTypes().catch(() => null), load()])
  if (typesRes) {
    expenseTypes.value = typesRes.data.data || []
  }
  timer = setInterval(() => {
    if (items.value.some((c) => c.status === 'RECOGNIZING')) {
      load()
    }
  }, 5000)
})

onUnmounted(() => {
  clearInterval(timer)
  window.removeEventListener('hebao:claim-updated', onClaimUpdated)
})
</script>

<style scoped>
.toolbar {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.filters,
.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
}

.mono {
  font-weight: 600;
  color: #1e293b;
}

.money {
  font-weight: 600;
}

.sub-text {
  font-size: 12px;
  color: var(--text-muted);
}

.score-text {
  margin-left: 6px;
  font-size: 12px;
  color: var(--text-secondary);
}

.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}
</style>
