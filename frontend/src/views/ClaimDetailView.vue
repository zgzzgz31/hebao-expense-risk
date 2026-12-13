<template>
  <div v-loading="loading">
    <div v-if="claim" class="detail-stack">
      <div class="page-card">
        <div class="header-row">
          <div>
            <div class="claim-head">
              <span class="claim-no num">{{ claim.claimNo }}</span>
              <el-tag :type="STATUS_META[claim.status]?.type || 'info'">
                {{ STATUS_META[claim.status]?.label || claim.status }}
              </el-tag>
              <el-tag :type="RISK_META[claim.highestRiskLevel || 'PASS']?.type || 'info'" effect="plain">
                {{ RISK_META[claim.highestRiskLevel || 'PASS']?.label || '风控通过' }}
                <span v-if="claim.riskScore > 0" class="num"> ({{ claim.riskScore }}分)</span>
              </el-tag>
              <el-tag :type="BUDGET_STATE_META[claim.budgetState || 'NONE']?.type || 'info'" effect="plain">
                {{ BUDGET_STATE_META[claim.budgetState || 'NONE']?.label || claim.budgetState }}
                <span v-if="claim.budgetMonth" class="num"> · {{ claim.budgetMonth }}</span>
              </el-tag>
              <el-tag v-if="claim.status === 'PENDING_MANAGER'" type="info" effect="plain">
                {{ claim.approvalStage >= 2 ? '二级总监复核' : '一级主管审批' }}
                <span v-if="claim.currentApproverName"> · {{ claim.currentApproverName }}</span>
              </el-tag>
            </div>
            <div class="meta-line">
              <span>申请人：<b>{{ claim.applicantName }}</b>（{{ claim.departmentName || '未分配部门' }}）</span>
              <span>主费用类型：<b>{{ claim.expenseTypeName }}</b></span>
              <span>报销总额：<b class="num money">¥ {{ formatMoney(claim.claimAmount) }}</b></span>
              <span class="num">提交于 {{ formatDateTime(claim.submittedAt) }}</span>
            </div>
          </div>
          <div class="head-btns">
            <el-button @click="router.push('/claims')">返回列表</el-button>
            <el-button v-if="claim.voucherReady" type="success" plain :loading="downloadingVoucher" @click="doDownloadVoucher">
              下载电子归档凭证 PDF
            </el-button>
            <el-button v-if="claim.mine && claim.status === 'RECOGNIZING'" type="primary" :loading="retrying" @click="retry">
              重新识别
            </el-button>
            <el-button
              v-if="claim.mine && (claim.status === 'REJECTED' || claim.status === 'CANCELLED')"
              type="primary"
              @click="resubmitFromClaim"
            >
              修改并重新提报
            </el-button>
            <el-button
              v-if="claim.mine && (claim.status === 'RECOGNIZING' || claim.status === 'PENDING_FINANCE' || (claim.status === 'PENDING_MANAGER' && (claim.approvalStage || 1) <= 1))"
              @click="cancel"
            >
              撤回单据
            </el-button>
          </div>
        </div>

        <p class="reason-box"><b>报销事由：</b>{{ claim.reason }}</p>
        <p v-if="claim.semanticSummary" class="semantic-box"><b>R011 AI 语义合规审查：</b>{{ claim.semanticSummary }}</p>
        <p v-if="claim.rejectReason" class="reject-box"><b>处理说明：</b>{{ claim.rejectReason }}</p>
        <p v-if="claim.status === 'PAID'" class="paid-box">
          <b>已打款归档：</b>凭证号 <span class="num">{{ claim.paymentRef }}</span> · 操作人 {{ claim.paidByName }} · {{ formatDateTime(claim.paidAt) }}
        </p>

        <el-steps :active="stepActive" :process-status="stepProcessStatus" finish-status="success" simple style="margin-top: 16px">
          <el-step title="提交与智能识票" />
          <el-step title="财务核验" />
          <el-step title="主管审批" />
          <el-step title="打款归档" />
        </el-steps>
      </div>

      <div v-if="claim.items && claim.items.length > 0" class="page-card">
        <div class="section-title">
          <span>报销费用明细（{{ claim.items.length }} 项）</span>
        </div>
        <el-table :data="claim.items" size="small" stripe>
          <el-table-column prop="expenseTypeName" label="费用类型" width="130" />
          <el-table-column label="金额" width="130" align="right">
            <template #default="{ row }"><span class="num">¥ {{ formatMoney(row.amount) }}</span></template>
          </el-table-column>
          <el-table-column prop="occurredDate" label="发生日期" width="130" />
          <el-table-column prop="description" label="明细说明" />
        </el-table>
      </div>

      <div class="split-grid">
        <div class="page-card">
          <div class="section-title">
            <span>发票原件影像（{{ claim.invoices.length }} 份）</span>
            <div v-if="activeInvoice" class="preview-tools">
              <el-button size="small" @click="zoom = Math.max(0.5, zoom - 0.2)">缩小</el-button>
              <el-button size="small" @click="zoom = Math.min(2.5, zoom + 0.2)">放大</el-button>
              <el-button size="small" @click="rotate = (rotate + 90) % 360">旋转</el-button>
              <el-button size="small" @click="resetPreview">重置</el-button>
              <el-button size="small" type="primary" plain @click="openPresigned(activeInvoice.id)">MinIO 直链</el-button>
            </div>
          </div>

          <el-tabs v-if="claim.invoices.length > 0" v-model="activeInvoiceId">
            <el-tab-pane
              v-for="(inv, idx) in claim.invoices"
              :key="inv.id"
              :label="inv.fileOriginalName || `发票 ${idx + 1}`"
              :name="String(inv.id)"
            />
          </el-tabs>

          <div v-if="activeInvoice" class="preview-stage">
            <img
              v-if="previews[activeInvoice.id] && activeInvoice.contentType !== 'application/pdf'"
              :src="previews[activeInvoice.id]"
              alt="发票原件"
              :style="{ transform: `scale(${zoom}) rotate(${rotate}deg)` }"
            />
            <iframe
              v-else-if="previews[activeInvoice.id]"
              :src="previews[activeInvoice.id]"
              title="发票 PDF 预览"
            />
            <el-empty v-else-if="previewErrors[activeInvoice.id]" description="发票原件暂不可用" />
            <el-empty v-else description="正在加载原件..." />
          </div>
          <el-empty v-else description="暂无发票附件" />
        </div>

        <div class="page-card">
          <div class="section-title">
            <span>票面结构化核验</span>
            <el-tag v-if="activeInvoice?.occupyFlag === 1" size="small" type="success">发票号已占用</el-tag>
          </div>

          <template v-if="claim.canFinanceReview && activeEdit">
            <el-alert
              type="warning"
              :closable="false"
              style="margin-bottom: 14px"
              title="财务核验模式：请核对并修正右侧票面字段，确认后将重跑风控引擎并流转至主管审批"
            />
            <el-form label-width="96px" size="small" class="edit-form">
              <div class="form-2col">
                <el-form-item label="发票代码"><el-input v-model="activeEdit.invoiceCode" /></el-form-item>
                <el-form-item label="发票号码"><el-input v-model="activeEdit.invoiceNumber" /></el-form-item>
                <el-form-item label="开票日期"><el-input v-model="activeEdit.invoiceDate" placeholder="yyyy-MM-dd" /></el-form-item>
                <el-form-item label="购方抬头"><el-input v-model="activeEdit.buyerName" /></el-form-item>
                <el-form-item label="购方税号"><el-input v-model="activeEdit.buyerTaxNo" /></el-form-item>
                <el-form-item label="销方名称"><el-input v-model="activeEdit.sellerName" /></el-form-item>
                <el-form-item label="销方税号"><el-input v-model="activeEdit.sellerTaxNo" /></el-form-item>
                <el-form-item label="不含税金额"><el-input v-model="activeEdit.amount" /></el-form-item>
                <el-form-item label="税额"><el-input v-model="activeEdit.tax" /></el-form-item>
                <el-form-item label="价税合计"><el-input v-model="activeEdit.total" /></el-form-item>
              </div>
            </el-form>
            <div class="action-panel">
              <el-button type="primary" :loading="submitting" @click="confirm">确认全部发票并流转审批</el-button>
              <div class="reject-row">
                <el-input v-model="reason" placeholder="驳回理由（至少 5 个字）" />
                <el-button type="danger" plain :loading="submitting" @click="rejectFinance">驳回单据</el-button>
              </div>
            </div>
          </template>

          <template v-else-if="activeInvoice">
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="发票代码">{{ effectiveVal(activeInvoice, 'confirmedCode', 'recognizedCode') || '—' }}</el-descriptions-item>
              <el-descriptions-item label="发票号码">
                <span>{{ effectiveVal(activeInvoice, 'confirmedNumber', 'recognizedNumber') || '—' }}</span>
                <el-tag
                  v-if="isModified(activeInvoice.recognizedNumber, activeInvoice.confirmedNumber, activeInvoice.confirmed)"
                  size="small"
                  type="warning"
                  style="margin-left: 6px"
                >
                  原识别 {{ activeInvoice.recognizedNumber || '空' }}
                </el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="开票日期">
                <span>{{ effectiveVal(activeInvoice, 'confirmedDate', 'recognizedDate') || '—' }}</span>
                <el-tag
                  v-if="isModified(activeInvoice.recognizedDate, activeInvoice.confirmedDate, activeInvoice.confirmed)"
                  size="small"
                  type="warning"
                  style="margin-left: 6px"
                >
                  原识别 {{ activeInvoice.recognizedDate || '空' }}
                </el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="购方抬头">
                <span>{{ effectiveVal(activeInvoice, 'confirmedBuyerName', 'recognizedBuyerName') || '—' }}</span>
                <el-tag
                  v-if="isModified(activeInvoice.recognizedBuyerName, activeInvoice.confirmedBuyerName, activeInvoice.confirmed)"
                  size="small"
                  type="warning"
                  style="margin-left: 6px"
                >
                  原识别 {{ activeInvoice.recognizedBuyerName || '空' }}
                </el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="购方税号">
                <span>{{ effectiveVal(activeInvoice, 'confirmedBuyerTaxNo', 'recognizedBuyerTaxNo') || '—' }}</span>
                <el-tag v-if="isTaxMasked(effectiveVal(activeInvoice, 'confirmedBuyerTaxNo', 'recognizedBuyerTaxNo'))" size="small" type="info" effect="plain" style="margin-left: 6px">已脱敏</el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="销方名称">{{ effectiveVal(activeInvoice, 'confirmedSellerName', 'recognizedSellerName') || '—' }}</el-descriptions-item>
              <el-descriptions-item label="销方税号" :span="2">
                <span>{{ effectiveVal(activeInvoice, 'confirmedSellerTaxNo', 'recognizedSellerTaxNo') || '—' }}</span>
                <el-tag v-if="isTaxMasked(effectiveVal(activeInvoice, 'confirmedSellerTaxNo', 'recognizedSellerTaxNo'))" size="small" type="info" effect="plain" style="margin-left: 6px">已脱敏</el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="视觉防伪评估" :span="2">
                <el-tag
                  size="small"
                  :type="activeInvoice.tamperRiskScore >= 80 ? 'danger' : activeInvoice.tamperRiskScore >= 50 ? 'warning' : 'success'"
                >
                  {{ activeInvoice.tamperRiskScore >= 50 ? `防伪风险 ${activeInvoice.tamperRiskScore} 分` : `视觉正常 (${activeInvoice.tamperRiskScore || 0}分)` }}
                </el-tag>
                <span v-if="activeInvoice.tamperNotes" style="margin-left: 8px; font-size: 12px; color: #b45309">
                  {{ activeInvoice.tamperNotes }}
                </span>
              </el-descriptions-item>
              <el-descriptions-item label="不含税金额">¥ {{ formatMoney(effectiveVal(activeInvoice, 'confirmedAmount', 'recognizedAmount')) }}</el-descriptions-item>
              <el-descriptions-item label="税额">¥ {{ formatMoney(effectiveVal(activeInvoice, 'confirmedTax', 'recognizedTax')) }}</el-descriptions-item>
              <el-descriptions-item label="价税合计" :span="2">
                <b class="num">¥ {{ formatMoney(effectiveVal(activeInvoice, 'confirmedTotal', 'recognizedTotal')) }}</b>
                <el-tag
                  v-if="isModified(activeInvoice.recognizedTotal, activeInvoice.confirmedTotal, activeInvoice.confirmed)"
                  size="small"
                  type="warning"
                  style="margin-left: 8px"
                >
                  AI 原识别 ¥ {{ formatMoney(activeInvoice.recognizedTotal) }} → 财务修正
                </el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="文件 SHA-256" :span="2">
                <span class="sha num">{{ activeInvoice.sha256 }}</span>
              </el-descriptions-item>
            </el-descriptions>

            <div v-if="claim.canApprove" class="action-panel">
              <el-button type="primary" :loading="submitting" @click="approve">审批通过</el-button>
              <div class="reject-row">
                <el-input v-model="reason" placeholder="驳回理由（至少 5 个字）" />
                <el-button type="danger" plain :loading="submitting" @click="rejectManager">驳回</el-button>
              </div>
            </div>

            <div v-if="claim.canPay" class="action-panel">
              <div class="reject-row">
                <el-input v-model="paymentRef" placeholder="输入银行打款流水/凭证号（3~64位）" />
                <el-button type="success" :loading="submitting" @click="doPay">确认打款归档</el-button>
              </div>
            </div>
          </template>

          <p v-if="actionError" class="error">{{ actionError }}</p>
        </div>
      </div>

      <div class="page-card copilot-card">
        <div class="section-title">
          <div>
            <span>AI 审单副驾驶（Audit Copilot）</span>
            <span class="copilot-sub">综合票面防伪、历史均额、部门预算剩余与命中规则输出辅助审核研判</span>
          </div>
          <el-button type="primary" plain size="small" :loading="copilotLoading" @click="runCopilot">
            {{ copilot ? '重新生成 AI 研判' : '生成 AI 审单建议' }}
          </el-button>
        </div>
        <div v-if="copilot" class="copilot-body">
          <div class="copilot-head">
            <el-tag :type="COPILOT_META[copilot.recommendation]?.type || 'info'" effect="dark">
              {{ COPILOT_META[copilot.recommendation]?.label || copilot.recommendation }}
            </el-tag>
            <span class="num copilot-conf">置信度 {{ copilot.confidence }}%</span>
            <span class="copilot-model">模型：{{ copilot.model }}</span>
          </div>
          <p class="copilot-summary">{{ copilot.summary }}</p>
          <ul v-if="copilot.suspiciousPoints && copilot.suspiciousPoints.length > 0" class="copilot-points">
            <li v-for="(pt, i) in copilot.suspiciousPoints" :key="i">{{ pt }}</li>
          </ul>
          <div class="copilot-comment">
            <span><b>建议审核说明：</b>{{ copilot.suggestedComment }}</span>
            <el-button
              v-if="claim.canFinanceReview || claim.canApprove"
              size="small"
              type="warning"
              plain
              @click="fillSuggestedReason"
            >
              一键填入驳回理由
            </el-button>
          </div>
        </div>
        <div v-else class="copilot-placeholder">
          点击右上角「生成 AI 审单建议」，由 {{ copilotModelLabel }} 结合该员工历史报销均值与部门预算自动输出审核研判。
        </div>
      </div>

      <div class="page-card">
        <el-tabs v-model="bottomTab" @tab-change="onBottomTab">
          <el-tab-pane label="风控规则结论" name="risk">
            <el-table v-if="claim.hits.length > 0" :data="claim.hits">
              <el-table-column prop="ruleCode" label="规则编码" width="100" />
              <el-table-column label="规则名称" width="180">
                <template #default="{ row }">{{ RULE_META[row.ruleCode]?.name || '动态规则 ' + row.ruleCode }}</template>
              </el-table-column>
              <el-table-column label="风险等级" width="120">
                <template #default="{ row }">
                  <el-tag size="small" :type="RISK_META[row.level]?.type || 'info'">
                    {{ RISK_META[row.level]?.label || row.level }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="message" label="命中详情" />
            </el-table>
            <el-empty v-else description="未命中风控风险规则" />
          </el-tab-pane>

          <el-tab-pane label="审批流转时间线" name="ops">
            <el-timeline v-if="claim.operations.length > 0" style="padding-top: 8px">
              <el-timeline-item
                v-for="(op, idx) in claim.operations"
                :key="idx"
                :timestamp="formatDateTime(op.createdAt)"
                placement="top"
              >
                <div class="op-title">
                  <b>{{ ACTION_META[op.action] || op.action }}</b>
                  <span class="op-user"> · 操作人：{{ op.operatorName }}</span>
                </div>
                <div v-if="op.detail" class="op-detail">{{ op.detail }}</div>
              </el-timeline-item>
            </el-timeline>
            <el-empty v-else description="暂无流转记录" />
          </el-tab-pane>

          <el-tab-pane label="MongoDB 全链路审计快照" name="audit">
            <div v-loading="auditLoading">
              <h3 class="audit-sub">风控评估快照（risk_audit_snapshot）</h3>
              <el-table v-if="snapshots.length > 0" :data="snapshots" style="margin-bottom: 18px">
                <el-table-column prop="trigger" label="触发节点" width="150" />
                <el-table-column prop="finalLevel" label="评估结果" width="110" />
                <el-table-column prop="riskScore" label="风险分" width="90" />
                <el-table-column prop="durationMs" label="耗时(ms)" width="95" />
                <el-table-column prop="traceId" label="TraceId" width="160" />
                <el-table-column label="评估时间" width="175">
                  <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
                </el-table-column>
                <el-table-column label="快照详情" type="expand">
                  <template #default="{ row }">
                    <pre class="json-pre">{{ JSON.stringify({ ruleDurationsMs: row.ruleDurationsMs, hits: row.hits, ruleConfigsSnapshot: row.ruleConfigsSnapshot }, null, 2) }}</pre>
                  </template>
                </el-table-column>
              </el-table>
              <el-empty v-else description="暂无风控快照" />

              <h3 class="audit-sub">智能识票原始记录（invoice_recognition）</h3>
              <el-table v-if="recognitions.length > 0" :data="recognitions">
                <el-table-column prop="invoiceId" label="发票ID" width="90" />
                <el-table-column prop="extractorMode" label="识别模式" width="100" />
                <el-table-column prop="modelName" label="模型" width="130" />
                <el-table-column prop="durationMs" label="耗时(ms)" width="95" />
                <el-table-column prop="traceId" label="TraceId" width="160" />
                <el-table-column label="识票时间" width="175">
                  <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
                </el-table-column>
                <el-table-column label="原始报文" type="expand">
                  <template #default="{ row }">
                    <pre class="json-pre">{{ row.rawResponse }}</pre>
                  </template>
                </el-table-column>
              </el-table>
              <el-empty v-else description="暂无识票原始记录" />
            </div>
          </el-tab-pane>
        </el-tabs>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  aiClaimCopilot,
  approveClaim,
  cancelClaim,
  claimAuditSnapshots,
  claimRecognitions,
  confirmClaim,
  downloadVoucher,
  getClaim,
  invoiceFile,
  invoicePresignedUrl,
  payClaim,
  rejectByFinance,
  rejectByManager,
  retryRecognition
} from '../api'
import { useAuthStore } from '../stores/auth'
import { useNoticeStore } from '../stores/notice'
import { ACTION_META, BUDGET_STATE_META, formatDateTime, formatMoney, RISK_META, RULE_META, STATUS_META } from '../utils/format'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const noticeStore = useNoticeStore()
const copilotModelLabel = computed(() =>
  authStore.systemInfo?.recognitionMode === 'live' && authStore.systemInfo?.recognitionModel
    ? authStore.systemInfo.recognitionModel
    : '智能审单引擎'
)

const loading = ref(false)
const submitting = ref(false)
const retrying = ref(false)
const downloadingVoucher = ref(false)
const claim = ref(null)
const previews = ref({})
const previewErrors = ref({})
const activeInvoiceId = ref('')
const editsByInvoice = reactive({})
const zoom = ref(1)
const rotate = ref(0)
const reason = ref('')
const paymentRef = ref('')
const actionError = ref('')
const bottomTab = ref('risk')
const auditLoading = ref(false)
const recognitions = ref([])
const snapshots = ref([])
const copilotLoading = ref(false)
const copilot = ref(null)
let timer

const COPILOT_META = {
  APPROVE: { label: 'AI 建议：同意通过', type: 'success' },
  NEED_INFO: { label: 'AI 建议：重点核查 / 补充材料', type: 'warning' },
  REJECT: { label: 'AI 建议：高风险驳回', type: 'danger' }
}

const activeInvoice = computed(() =>
  claim.value?.invoices?.find((inv) => String(inv.id) === activeInvoiceId.value) || null
)
const activeEdit = computed(() =>
  activeInvoiceId.value ? editsByInvoice[activeInvoiceId.value] || null : null
)

const stepActive = computed(() => {
  const ops = claim.value?.operations || []
  switch (claim.value?.status) {
    case 'RECOGNIZING':
      return 0
    case 'PENDING_FINANCE':
      return 1
    case 'PENDING_MANAGER':
      return 2
    case 'APPROVED':
      return 3
    case 'PAID':
      return 4
    case 'REJECTED':
      if (ops.some((o) => o.action === 'MANAGER_REJECT')) return 2
      if (ops.some((o) => o.action === 'FINANCE_REJECT')) return 1
      return 0
    case 'CANCELLED':
      if (ops.some((o) => o.action === 'FINANCE_CONFIRM' || o.action === 'RECOGNIZED')) return 2
      return ops.some((o) => o.action === 'TO_FINANCE') ? 1 : 0
    default:
      return 0
  }
})

const stepProcessStatus = computed(() => {
  if (claim.value?.status === 'REJECTED') return 'error'
  if (claim.value?.status === 'CANCELLED') return 'wait'
  return 'process'
})

function effectiveVal(inv, confirmedKey, recognizedKey) {
  if (!inv) return null
  if (inv.confirmed) {
    return inv[confirmedKey]
  }
  return inv[confirmedKey] ?? inv[recognizedKey]
}

function isModified(recognized, confirmed, isConfirmed) {
  if (!isConfirmed && (confirmed === null || confirmed === undefined || confirmed === '')) {
    return false
  }
  return String(recognized ?? '') !== String(confirmed ?? '')
}

function isTaxMasked(val) {
  return typeof val === 'string' && val.includes('****')
}

function resetPreview() {
  zoom.value = 1
  rotate.value = 0
}

async function runCopilot() {
  copilotLoading.value = true
  try {
    const res = await aiClaimCopilot(route.params.id)
    copilot.value = res.data.data
    ElMessage.success('AI 审单副驾驶研判完成')
  } catch (err) {
    ElMessage.error(err.response?.data?.message || 'AI 审单副驾驶调用失败')
  } finally {
    copilotLoading.value = false
  }
}

function fillSuggestedReason() {
  if (!copilot.value?.suggestedComment) return
  reason.value = copilot.value.suggestedComment
  ElMessage.success('已填入建议审核/驳回说明')
}

async function load() {
  if (!claim.value) loading.value = true
  try {
    const response = await getClaim(route.params.id)
    claim.value = response.data.data
    if (claim.value.invoices.length > 0) {
      if (!activeInvoiceId.value) {
        activeInvoiceId.value = String(claim.value.invoices[0].id)
      }
      for (const inv of claim.value.invoices) {
        if (!editsByInvoice[inv.id]) {
          editsByInvoice[inv.id] = {
            invoiceId: inv.id,
            invoiceCode: (inv.confirmed ? inv.confirmedCode : inv.recognizedCode) || '',
            invoiceNumber: (inv.confirmed ? inv.confirmedNumber : inv.recognizedNumber) || '',
            invoiceDate: (inv.confirmed ? inv.confirmedDate : inv.recognizedDate) || '',
            sellerName: (inv.confirmed ? inv.confirmedSellerName : inv.recognizedSellerName) || '',
            sellerTaxNo: (inv.confirmed ? inv.confirmedSellerTaxNo : inv.recognizedSellerTaxNo) || '',
            buyerName: (inv.confirmed ? inv.confirmedBuyerName : inv.recognizedBuyerName) || '',
            buyerTaxNo: (inv.confirmed ? inv.confirmedBuyerTaxNo : inv.recognizedBuyerTaxNo) || '',
            amount: (inv.confirmed ? inv.confirmedAmount : inv.recognizedAmount) ?? '',
            tax: (inv.confirmed ? inv.confirmedTax : inv.recognizedTax) ?? '',
            total: (inv.confirmed ? inv.confirmedTotal : inv.recognizedTotal) ?? ''
          }
        }
        if (!previews.value[inv.id] && !previewErrors.value[inv.id]) {
          try {
            const file = await invoiceFile(route.params.id, inv.id)
            previews.value[inv.id] = URL.createObjectURL(file.data)
          } catch {
            previewErrors.value[inv.id] = true
          }
        }
      }
    }
  } finally {
    loading.value = false
  }
}

async function openPresigned(invoiceId) {
  try {
    const res = await invoicePresignedUrl(route.params.id, invoiceId)
    window.open(res.data.data.url, '_blank', 'noopener')
  } catch {
    ElMessage.error('获取签名链接失败')
  }
}

async function doDownloadVoucher() {
  downloadingVoucher.value = true
  try {
    const res = await downloadVoucher(route.params.id)
    const url = URL.createObjectURL(res.data)
    const a = document.createElement('a')
    a.href = url
    a.download = `${claim.value.claimNo}-voucher.pdf`
    document.body.appendChild(a)
    a.click()
    document.body.removeChild(a)
    URL.revokeObjectURL(url)
    ElMessage.success('电子归档凭证 PDF 下载成功')
  } catch {
    ElMessage.error('生成或下载归档凭证失败')
  } finally {
    downloadingVoucher.value = false
  }
}

async function loadAudit() {
  auditLoading.value = true
  try {
    const [recRes, snapRes] = await Promise.all([
      claimRecognitions(route.params.id),
      claimAuditSnapshots(route.params.id)
    ])
    recognitions.value = recRes.data.data || []
    snapshots.value = snapRes.data.data || []
  } finally {
    auditLoading.value = false
  }
}

function onBottomTab(tab) {
  if (tab === 'audit') loadAudit()
}

async function retry() {
  retrying.value = true
  try {
    await retryRecognition(route.params.id)
    ElMessage.success('已重新下发识票任务')
    await load()
  } finally {
    retrying.value = false
  }
}

async function run(action, successMsg) {
  actionError.value = ''
  submitting.value = true
  try {
    await action()
    ElMessage.success(successMsg)
    reason.value = ''
    paymentRef.value = ''
    await Promise.all([load(), noticeStore.refresh()])
    if (bottomTab.value === 'audit') {
      await loadAudit()
    }
  } catch (exception) {
    actionError.value = exception.response?.data?.message || '操作失败'
  } finally {
    submitting.value = false
  }
}

function cancel() {
  return run(() => cancelClaim(route.params.id), '报销单已撤回')
}

function resubmitFromClaim() {
  if (!claim.value) return
  const draft = {
    expenseTypeId: claim.value.expenseTypeId,
    claimAmount: Number(claim.value.claimAmount || 88),
    reason: claim.value.reason || '',
    items: (claim.value.items || []).map((it) => ({
      expenseTypeId: it.expenseTypeId,
      amount: Number(it.amount || 0.01),
      occurredDate: it.occurredDate || '',
      description: it.description || ''
    }))
  }
  sessionStorage.setItem('hebao:resubmit-draft', JSON.stringify(draft))
  router.push('/claims/new?from=resubmit')
}

function confirm() {
  const payload = claim.value.invoices.map((inv) => {
    const edit = editsByInvoice[inv.id]
    return {
      invoiceId: inv.id,
      invoiceCode: edit.invoiceCode?.trim() || null,
      invoiceNumber: edit.invoiceNumber?.trim() || null,
      invoiceDate: edit.invoiceDate?.trim() || null,
      sellerName: edit.sellerName?.trim() || null,
      sellerTaxNo: edit.sellerTaxNo?.trim() || null,
      buyerName: edit.buyerName?.trim() || null,
      buyerTaxNo: edit.buyerTaxNo?.trim() || null,
      amount: edit.amount === '' || edit.amount === null ? null : Number(edit.amount),
      tax: edit.tax === '' || edit.tax === null ? null : Number(edit.tax),
      total: edit.total === '' || edit.total === null ? null : Number(edit.total),
      fullEdit: true
    }
  })
  return run(() => confirmClaim(route.params.id, payload), '已确认票面并提交主管审批')
}

function rejectFinance() {
  return run(() => rejectByFinance(route.params.id, reason.value), '已驳回该报销单')
}

function approve() {
  return run(() => approveClaim(route.params.id), '审批处理成功')
}

function rejectManager() {
  return run(() => rejectByManager(route.params.id, reason.value), '已驳回该报销单')
}

function doPay() {
  return run(() => payClaim(route.params.id, paymentRef.value), '已完成打款归档')
}

function onClaimUpdated(event) {
  if (String(event.detail?.claimId) === String(route.params.id)) {
    load()
  }
}

function resetForRouteChange() {
  Object.values(previews.value).forEach((url) => URL.revokeObjectURL(url))
  previews.value = {}
  previewErrors.value = {}
  Object.keys(editsByInvoice).forEach((k) => delete editsByInvoice[k])
  claim.value = null
  activeInvoiceId.value = ''
  copilot.value = null
  recognitions.value = []
  snapshots.value = []
  actionError.value = ''
  reason.value = ''
  paymentRef.value = ''
  resetPreview()
}

watch(
  () => route.params.id,
  async (newId, oldId) => {
    if (newId && newId !== oldId) {
      resetForRouteChange()
      await load()
      if (bottomTab.value === 'audit') {
        await loadAudit()
      }
    }
  }
)

onMounted(async () => {
  window.addEventListener('hebao:claim-updated', onClaimUpdated)
  await load()
  timer = setInterval(() => {
    if (claim.value && claim.value.status === 'RECOGNIZING') {
      load()
    }
  }, 4000)
})

onUnmounted(() => {
  clearInterval(timer)
  window.removeEventListener('hebao:claim-updated', onClaimUpdated)
  Object.values(previews.value).forEach((url) => URL.revokeObjectURL(url))
})
</script>

<style scoped>
.detail-stack {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.header-row {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  flex-wrap: wrap;
}

.claim-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}

.claim-no {
  font-size: 20px;
  font-weight: 700;
}

.meta-line {
  display: flex;
  flex-wrap: wrap;
  gap: 18px;
  font-size: 13px;
  color: var(--text-secondary);
}

.money {
  color: #0f172a;
}

.reason-box,
.semantic-box,
.reject-box,
.paid-box {
  margin: 10px 0 0;
  font-size: 13px;
  padding: 10px 14px;
  border-radius: 8px;
  background: #f8fafc;
}

.semantic-box {
  background: #eff6ff;
  color: #1e40af;
}

.reject-box {
  background: #fef2f2;
  color: #991b1b;
}

.paid-box {
  background: #f0fdf4;
  color: #166534;
}

.split-grid {
  display: grid;
  grid-template-columns: 1fr 1.15fr;
  gap: 18px;
}

.preview-tools {
  display: flex;
  gap: 6px;
}

.preview-stage {
  min-height: 360px;
  max-height: 460px;
  background: #f1f5f9;
  border-radius: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: auto;
  padding: 12px;
}

.preview-stage img {
  max-width: 100%;
  max-height: 420px;
  transition: transform 0.2s ease;
}

.preview-stage iframe {
  width: 100%;
  height: 420px;
  border: none;
  background: #ffffff;
}

.form-2col {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 0 12px;
}

.sha {
  font-size: 11px;
  color: var(--text-muted);
  word-break: break-all;
}

.action-panel {
  margin-top: 16px;
  padding-top: 16px;
  border-top: 1px dashed var(--border-color);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.reject-row {
  display: flex;
  gap: 10px;
}

.error {
  color: #dc2626;
  font-size: 13px;
  margin-top: 10px;
}

.op-title {
  font-size: 14px;
}

.op-user {
  font-size: 12px;
  color: var(--text-muted);
}

.op-detail {
  font-size: 13px;
  color: var(--text-secondary);
  margin-top: 4px;
}

.audit-sub {
  margin: 4px 0 10px;
  font-size: 14px;
  font-weight: 600;
}

.json-pre {
  background: #0f172a;
  color: #e2e8f0;
  padding: 12px;
  border-radius: 8px;
  font-size: 12px;
  overflow-x: auto;
  margin: 0;
}

.copilot-sub {
  font-size: 12px;
  font-weight: 400;
  color: var(--text-muted);
  margin-left: 10px;
}

.copilot-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.copilot-head {
  display: flex;
  align-items: center;
  gap: 12px;
}

.copilot-conf {
  font-size: 13px;
  font-weight: 600;
  color: #2563eb;
}

.copilot-model {
  font-size: 12px;
  color: var(--text-muted);
}

.copilot-summary {
  margin: 0;
  font-size: 14px;
  line-height: 1.6;
  color: var(--text-primary);
}

.copilot-points {
  margin: 0;
  padding-left: 20px;
  font-size: 13px;
  color: #b45309;
  line-height: 1.6;
}

.copilot-comment {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  border-radius: 8px;
  background: #f8fafc;
  border: 1px dashed var(--border-color);
  font-size: 13px;
  flex-wrap: wrap;
}

.copilot-placeholder {
  font-size: 13px;
  color: var(--text-muted);
}

@media (max-width: 1080px) {
  .split-grid {
    grid-template-columns: 1fr;
  }
}
</style>
