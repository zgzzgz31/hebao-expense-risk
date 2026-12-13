<template>
  <div class="page-card">
    <div class="section-title">
      <span>待我审批的报销单（{{ claims.length }}）</span>
      <div class="head-actions">
        <el-button
          v-if="zeroRiskClaims.length > 0"
          size="small"
          plain
          @click="selectZeroRisk"
        >
          勾选风控零风险单据 ({{ zeroRiskClaims.length }})
        </el-button>
        <el-button
          type="primary"
          size="small"
          :disabled="selected.length === 0"
          :loading="batchLoading"
          @click="doBatchApprove"
        >
          一键批量审批通过 ({{ selected.length }})
        </el-button>
        <el-button size="small" @click="load">刷新列表</el-button>
      </div>
    </div>

    <el-table
      v-if="claims.length > 0"
      ref="tableRef"
      v-loading="loading"
      :data="claims"
      stripe
      @selection-change="onSelectionChange"
    >
      <el-table-column type="selection" width="46" />
      <el-table-column prop="claimNo" label="报销单号" width="155" />
      <el-table-column label="申请人 / 部门" min-width="150">
        <template #default="{ row }">{{ row.applicantName }} · {{ row.departmentName }}</template>
      </el-table-column>
      <el-table-column prop="expenseTypeName" label="费用类型" width="100" />
      <el-table-column label="报销金额" width="130" align="right">
        <template #default="{ row }"><b class="num">¥ {{ formatMoney(row.claimAmount) }}</b></template>
      </el-table-column>
      <el-table-column label="审批节点" width="145">
        <template #default="{ row }">
          <el-tag size="small" :type="row.approvalStage >= 2 ? 'warning' : 'primary'">
            {{ row.approvalStage >= 2 ? '二级总监复核' : '一级主管审批' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="风控评级" width="145">
        <template #default="{ row }">
          <el-tag size="small" :type="RISK_META[row.highestRiskLevel || 'PASS']?.type || 'info'">
            {{ RISK_META[row.highestRiskLevel || 'PASS']?.label }}
          </el-tag>
          <span v-if="row.riskScore > 0" class="num" style="margin-left: 6px">{{ row.riskScore }}分</span>
        </template>
      </el-table-column>
      <el-table-column label="提交时间" width="170">
        <template #default="{ row }"><span class="num">{{ formatDateTime(row.submittedAt) }}</span></template>
      </el-table-column>
      <el-table-column label="操作" width="100" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="router.push('/claims/' + row.id)">进入审批</el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-else description="当前没有待你审批的报销单" />
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { approvalQueue, batchApproveClaims } from '../api'
import { formatDateTime, formatMoney, RISK_META } from '../utils/format'

const router = useRouter()
const claims = ref([])
const selected = ref([])
const tableRef = ref(null)
const loading = ref(false)
const batchLoading = ref(false)

const zeroRiskClaims = computed(() =>
  claims.value.filter((c) => !c.riskScore && (!c.highestRiskLevel || c.highestRiskLevel === 'PASS'))
)

function onSelectionChange(rows) {
  selected.value = rows
}

function selectZeroRisk() {
  if (!tableRef.value) return
  tableRef.value.clearSelection()
  zeroRiskClaims.value.forEach((row) => {
    tableRef.value.toggleRowSelection(row, true)
  })
}

async function doBatchApprove() {
  if (selected.value.length === 0) return
  batchLoading.value = true
  try {
    const res = await batchApproveClaims(selected.value.map((r) => r.id))
    const { approvedCount = 0, escalatedCount = 0 } = res.data.data || {}
    ElMessage.success(
      escalatedCount > 0
        ? `批量审批完成：直接通过 ${approvedCount} 笔，升级总监复核 ${escalatedCount} 笔`
        : `已批量审批通过 ${approvedCount} 笔报销单`
    )
    selected.value = []
    await load()
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '批量审批失败')
  } finally {
    batchLoading.value = false
  }
}

async function load() {
  loading.value = true
  try {
    const response = await approvalQueue()
    claims.value = response.data.data || []
  } finally {
    loading.value = false
  }
}

let reloadTimer = null

function scheduleReload() {
  clearTimeout(reloadTimer)
  reloadTimer = setTimeout(() => {
    load()
  }, 250)
}

onMounted(() => {
  load()
  window.addEventListener('hebao:claim-updated', scheduleReload)
})

onUnmounted(() => {
  clearTimeout(reloadTimer)
  window.removeEventListener('hebao:claim-updated', scheduleReload)
})
</script>

<style scoped>
.head-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
</style>
