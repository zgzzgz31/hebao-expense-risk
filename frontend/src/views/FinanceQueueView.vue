<template>
  <div class="page-card">
    <el-tabs v-model="tab" @tab-change="loadTab">
      <el-tab-pane :label="`待人工核验 (${queue.length})`" name="queue">
        <el-table v-loading="loading" :data="queue" stripe>
          <el-table-column prop="claimNo" label="报销单号" width="155" />
          <el-table-column label="申请人 / 部门" min-width="140">
            <template #default="{ row }">{{ row.applicantName }} · {{ row.departmentName }}</template>
          </el-table-column>
          <el-table-column prop="expenseTypeName" label="费用类型" width="100" />
          <el-table-column label="金额" width="120" align="right">
            <template #default="{ row }"><span class="num">¥ {{ formatMoney(row.claimAmount) }}</span></template>
          </el-table-column>
          <el-table-column label="风控等级 / 评分" width="150">
            <template #default="{ row }">
              <el-tag size="small" :type="RISK_META[row.highestRiskLevel || 'MANUAL']?.type">
                {{ RISK_META[row.highestRiskLevel || 'MANUAL']?.label }}
              </el-tag>
              <span v-if="row.riskScore > 0" class="num" style="margin-left: 6px">{{ row.riskScore }}分</span>
            </template>
          </el-table-column>
          <el-table-column prop="rejectReason" label="转人工原因" min-width="200" show-overflow-tooltip />
          <el-table-column label="提交时间" width="165">
            <template #default="{ row }"><span class="num">{{ formatDateTime(row.submittedAt) }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="90" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" @click="router.push('/claims/' + row.id)">核验</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane :label="`待打款归档 (${payouts.length})`" name="payouts">
        <div class="batch-bar">
          <span class="batch-info">
            已勾选 <b>{{ selectedPayouts.length }}</b> 笔 · 合计 <b class="num">¥ {{ formatMoney(selectedPayoutSum) }}</b>
          </span>
          <el-button
            type="success"
            size="small"
            :disabled="selectedPayouts.length === 0"
            @click="openBatchDialog"
          >
            一键批量打款并生成付款批次
          </el-button>
        </div>
        <el-table v-loading="loading" :data="payouts" stripe @selection-change="onPayoutSelection">
          <el-table-column type="selection" width="46" />
          <el-table-column prop="claimNo" label="报销单号" width="155" />
          <el-table-column label="申请人 / 部门" min-width="140">
            <template #default="{ row }">{{ row.applicantName }} · {{ row.departmentName }}</template>
          </el-table-column>
          <el-table-column prop="expenseTypeName" label="费用类型" width="100" />
          <el-table-column label="打款金额" width="125" align="right">
            <template #default="{ row }"><b class="num">¥ {{ formatMoney(row.claimAmount) }}</b></template>
          </el-table-column>
          <el-table-column label="提交时间" width="165">
            <template #default="{ row }"><span class="num">{{ formatDateTime(row.submittedAt) }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="150" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" @click="router.push('/claims/' + row.id)">详情</el-button>
              <el-button link type="success" @click="openPay(row)">单笔打款</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane :label="`付款批次与银行代发 (${batches.length})`" name="batches">
        <el-table v-loading="loading" :data="batches" stripe>
          <el-table-column prop="batchNo" label="付款批次号" width="210" />
          <el-table-column label="打款渠道" width="125">
            <template #default="{ row }">{{ CHANNEL_LABEL[row.channel] || row.channel }}</template>
          </el-table-column>
          <el-table-column prop="claimCount" label="笔数" width="70" align="center" />
          <el-table-column label="批次总额" width="130" align="right">
            <template #default="{ row }"><b class="num">¥ {{ formatMoney(row.totalAmount) }}</b></template>
          </el-table-column>
          <el-table-column label="状态" width="105">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'COMPLETED' ? 'success' : row.status === 'FAILED' ? 'danger' : 'warning'">
                {{ row.status === 'COMPLETED' ? '已完成' : row.status === 'FAILED' ? '打款失败' : '处理中' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="bankRef" label="银行回执/流水号" min-width="175" show-overflow-tooltip />
          <el-table-column label="包含报销单" min-width="180" show-overflow-tooltip>
            <template #default="{ row }">{{ (row.claimNos || []).join('、') || '—' }}</template>
          </el-table-column>
          <el-table-column label="创建时间" width="165">
            <template #default="{ row }"><span class="num">{{ formatDateTime(row.createdAt) }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="165" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" size="small" @click="doExportBatch(row)">导出银行CSV</el-button>
              <el-button
                v-if="row.status === 'FAILED'"
                link
                type="warning"
                size="small"
                @click="doRetryBatch(row)"
              >
                重试打款
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="已流转与归档记录" name="history">
        <el-table v-loading="loading" :data="history" stripe>
          <el-table-column prop="claimNo" label="报销单号" width="155" />
          <el-table-column label="申请人 / 部门" min-width="140">
            <template #default="{ row }">{{ row.applicantName }} · {{ row.departmentName }}</template>
          </el-table-column>
          <el-table-column prop="expenseTypeName" label="费用类型" width="100" />
          <el-table-column label="金额" width="120" align="right">
            <template #default="{ row }"><span class="num">¥ {{ formatMoney(row.claimAmount) }}</span></template>
          </el-table-column>
          <el-table-column label="状态" width="145">
            <template #default="{ row }">
              <el-tag size="small" :type="STATUS_META[row.status]?.type || 'info'">
                {{ STATUS_META[row.status]?.label || row.status }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="打款时间" width="170">
            <template #default="{ row }"><span class="num">{{ formatDateTime(row.paidAt) }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="90" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" @click="router.push('/claims/' + row.id)">查看</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="payDialog" title="确认财务打款归档" width="420px">
      <p v-if="payingClaim" style="margin-top: 0">
        报销单 <b>{{ payingClaim.claimNo }}</b> · 金额 <b class="num">¥ {{ formatMoney(payingClaim.claimAmount) }}</b>
      </p>
      <el-input v-model="paymentRef" placeholder="请输入银行打款流水号 / 凭证号（3~64位）" />
      <template #footer>
        <el-button @click="payDialog = false">取消</el-button>
        <el-button type="primary" :loading="payLoading" @click="submitPay">确认打款</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="batchDialog" title="发起批量付款批次" width="480px">
      <p style="margin-top: 0">
        本次共勾选 <b>{{ selectedPayouts.length }}</b> 笔报销单，批量打款总额
        <b class="num">¥ {{ formatMoney(selectedPayoutSum) }}</b>
      </p>
      <el-form label-width="110px" size="small">
        <el-form-item label="打款渠道">
          <el-select v-model="batchForm.channel" style="width: 100%">
            <el-option label="对公银行银企直连" value="CORPORATE_BANK" />
            <el-option label="企业支付宝批量代发" value="ALIPAY_ENT" />
            <el-option label="企业微信财务代发" value="WECHAT_PAY" />
          </el-select>
        </el-form-item>
        <el-form-item label="银行批次流水号">
          <el-input v-model="batchForm.bankRef" placeholder="留空自动生成 BANK-PAY..." />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="batchForm.remark" placeholder="如：12月第一批报销代发" />
        </el-form-item>
        <el-form-item label="模拟失败测试">
          <el-switch v-model="batchForm.simulateFailure" />
          <span style="margin-left: 8px; font-size: 12px; color: #64748b">开启可演示银行回执失败与重试闭环</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="batchDialog = false">取消</el-button>
        <el-button type="primary" :loading="batchLoading" @click="submitBatchPay">执行批量付款</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  createPaymentBatch,
  exportPaymentBatchCsv,
  financeHistory,
  financePayouts,
  financeQueue,
  listPaymentBatches,
  payClaim,
  retryPaymentBatch
} from '../api'
import { formatDateTime, formatMoney, RISK_META, STATUS_META } from '../utils/format'

const CHANNEL_LABEL = {
  CORPORATE_BANK: '银企直连',
  ALIPAY_ENT: '企业支付宝',
  WECHAT_PAY: '企业微信'
}

const router = useRouter()
const tab = ref('queue')
const loading = ref(false)
const queue = ref([])
const payouts = ref([])
const history = ref([])
const batches = ref([])
const selectedPayouts = ref([])

const payDialog = ref(false)
const payLoading = ref(false)
const payingClaim = ref(null)
const paymentRef = ref('')

const batchDialog = ref(false)
const batchLoading = ref(false)
const batchForm = reactive({
  channel: 'CORPORATE_BANK',
  bankRef: '',
  remark: '',
  simulateFailure: false
})

const selectedPayoutSum = computed(() =>
  selectedPayouts.value.reduce((acc, row) => acc + Number(row.claimAmount || 0), 0)
)

function onPayoutSelection(rows) {
  selectedPayouts.value = rows
}

async function loadAll() {
  loading.value = true
  try {
    const [qRes, pRes, hRes, bRes] = await Promise.all([
      financeQueue(),
      financePayouts(),
      financeHistory(),
      listPaymentBatches()
    ])
    queue.value = qRes.data.data || []
    payouts.value = pRes.data.data || []
    history.value = hRes.data.data || []
    batches.value = bRes.data.data || []
  } finally {
    loading.value = false
  }
}

function loadTab() {
  loadAll()
}

function openPay(row) {
  payingClaim.value = row
  paymentRef.value = ''
  payDialog.value = true
}

function openBatchDialog() {
  batchForm.channel = 'CORPORATE_BANK'
  batchForm.bankRef = ''
  batchForm.remark = ''
  batchForm.simulateFailure = false
  batchDialog.value = true
}

async function submitPay() {
  if (!payingClaim.value) return
  payLoading.value = true
  try {
    await payClaim(payingClaim.value.id, paymentRef.value)
    ElMessage.success('打款归档成功')
    payDialog.value = false
    await loadAll()
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '打款失败')
  } finally {
    payLoading.value = false
  }
}

async function submitBatchPay() {
  if (selectedPayouts.value.length === 0) return
  batchLoading.value = true
  try {
    const res = await createPaymentBatch({
      claimIds: selectedPayouts.value.map((r) => r.id),
      channel: batchForm.channel,
      bankRef: batchForm.bankRef || null,
      remark: batchForm.remark || null,
      simulateFailure: batchForm.simulateFailure
    })
    const batch = res.data.data
    if (batch.status === 'FAILED') {
      ElMessage.warning(`批次 ${batch.batchNo} 模拟银行超时失败，可切至「付款批次」重试`)
      tab.value = 'batches'
    } else {
      ElMessage.success(`批次 ${batch.batchNo} 批量打款完成（${batch.claimCount} 笔）`)
    }
    batchDialog.value = false
    selectedPayouts.value = []
    await loadAll()
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '批量付款失败')
  } finally {
    batchLoading.value = false
  }
}

async function doRetryBatch(row) {
  try {
    await retryPaymentBatch(row.id)
    ElMessage.success(`批次 ${row.batchNo} 重试打款成功并已归档`)
    await loadAll()
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '重试打款失败')
  }
}

async function doExportBatch(row) {
  try {
    const res = await exportPaymentBatchCsv(row.id)
    const url = URL.createObjectURL(res.data)
    const a = document.createElement('a')
    a.href = url
    a.download = `${row.batchNo}-bank-disbursement.csv`
    document.body.appendChild(a)
    a.click()
    document.body.removeChild(a)
    URL.revokeObjectURL(url)
    ElMessage.success('银行代发清单 CSV 导出成功')
  } catch {
    ElMessage.error('导出银行代发清单失败')
  }
}

onMounted(() => {
  loadAll()
  window.addEventListener('hebao:claim-updated', loadAll)
})

onUnmounted(() => {
  window.removeEventListener('hebao:claim-updated', loadAll)
})
</script>

<style scoped>
.batch-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
  padding: 10px 14px;
  border-radius: 8px;
  background: #f8fafc;
  border: 1px solid var(--border-color);
}

.batch-info {
  font-size: 13px;
  color: var(--text-secondary);
}
</style>
