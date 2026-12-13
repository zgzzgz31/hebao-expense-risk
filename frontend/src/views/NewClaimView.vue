<template>
  <div class="new-claim-wrap">
    <div class="page-card">
      <div class="section-title">
        <span>填写报销申报信息</span>
        <div class="head-right">
          <el-radio-group v-model="mode" size="small">
            <el-radio-button value="single">单笔申报</el-radio-button>
            <el-radio-button value="multi">多明细差旅聚合</el-radio-button>
          </el-radio-group>
          <el-button @click="router.push('/claims')">返回报销中心</el-button>
        </div>
      </div>

      <el-alert
        v-if="auth.systemInfo.recognitionMode === 'live'"
        type="success"
        :closable="false"
        style="margin-bottom: 20px"
        :title="`已接入实时多模态识票与 PDF 混合引擎（${auth.systemInfo.recognitionModel}）`"
        description="支持自动直提数电票 PDF 文本，或使用 DeepSeek 多模态模型实时识别 JPG / PNG / 扫描件发票内容，并同步触发 R011 AI 语义合规审查。"
      />
      <el-alert
        v-else
        type="info"
        :closable="false"
        style="margin-bottom: 20px"
        title="智能混合识票引擎已就绪"
        description="上传标准数电票 PDF 可直接零成本精准解析票面；上传其他图片或扫描件将由模拟引擎提取 88.00 元（事由含「转人工」且金额填 230.00 可触发人工核验；含「烟酒」「礼品卡」触发 R011/C002 语义预警）。"
      />

      <el-form label-width="115px" class="claim-form" novalidate @submit.prevent="submit">
        <template v-if="mode === 'single'">
          <el-form-item label="费用类型" required>
            <el-select v-model="expenseTypeId" placeholder="请选择费用类型" style="width: 100%">
              <el-option
                v-for="type in types"
                :key="type.id"
                :label="`${type.name}（标准限额 ¥${formatMoney(type.limitAmount)}）`"
                :value="type.id"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="报销金额 (元)" required>
            <el-input-number
              v-model="claimAmount"
              :min="0.01"
              :max="9999999999.99"
              :precision="2"
              :step="0.01"
              :controls="false"
              align="left"
              placeholder="请输入报销金额"
              style="width: 220px"
            >
              <template #prefix>¥</template>
            </el-input-number>
            <span v-if="selectedType && claimAmount > Number(selectedType.limitAmount)" class="warn-hint">
              已超过「{{ selectedType.name }}」标准限额 ¥{{ formatMoney(selectedType.limitAmount) }}
            </span>
          </el-form-item>
        </template>

        <template v-else>
          <el-form-item label="费用明细清单" required>
            <div class="items-box">
              <div v-for="(item, idx) in items" :key="idx" class="item-row">
                <el-select v-model="item.expenseTypeId" placeholder="类型" style="width: 130px">
                  <el-option v-for="t in types" :key="t.id" :label="t.name" :value="t.id" />
                </el-select>
                <el-input-number
                  v-model="item.amount"
                  :min="0.01"
                  :max="9999999999.99"
                  :precision="2"
                  :step="0.01"
                  :controls="false"
                  align="left"
                  placeholder="金额"
                  size="small"
                  style="width: 130px"
                >
                  <template #prefix>¥</template>
                </el-input-number>
                <el-date-picker
                  v-model="item.occurredDate"
                  type="date"
                  value-format="YYYY-MM-DD"
                  placeholder="发生日期"
                  size="small"
                  style="width: 140px"
                />
                <el-input v-model="item.description" placeholder="明细说明" size="small" style="flex: 1" />
                <el-button link type="danger" :disabled="items.length <= 1" @click="removeItem(idx)">删除</el-button>
              </div>
              <div class="items-footer">
                <el-button size="small" plain @click="addItem">+ 添加费用明细</el-button>
                <span class="num">聚合总金额：<b>¥ {{ formatMoney(multiSum) }}</b></span>
              </div>
            </div>
          </el-form-item>
        </template>

        <el-form-item label="报销事由" required>
          <el-input
            v-model="reason"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-word-limit
            placeholder="请详细说明报销事由（至少 10 个字）"
          />
        </el-form-item>

        <el-form-item label="上传发票附件" required>
          <div class="upload-toolbar">
            <el-button
              size="small"
              type="primary"
              plain
              :loading="preRecognizing"
              :disabled="attachments.length === 0"
              @click="runAiPreFill"
            >
              AI 一键识票并自动填单
            </el-button>
            <el-button size="small" plain @click="router.push('/wallet')">从我的电子票夹挑选</el-button>
            <span class="toolbar-tip">预识别结果自动按 SHA-256 缓存，提交后免重复调大模型</span>
          </div>

          <div class="upload-box" @click="triggerPick">
            <input
              ref="fileInput"
              type="file"
              accept=".jpg,.jpeg,.png,.pdf"
              multiple
              style="display: none"
              @change="onFiles"
            />
            <div class="upload-title">点击选择发票文件（支持 JPG / PNG / PDF）</div>
            <div class="upload-sub">单次最多上传 5 份发票，单个文件不超过 10MB，上传后自动校验文件真实签名</div>
          </div>

          <div v-if="attachments.length > 0" class="file-list">
            <div v-for="(att, idx) in attachments" :key="`${att.name}-${idx}`" class="file-card">
              <div class="file-row">
                <span class="file-name">
                  <el-tag v-if="att.fromWallet" size="small" type="success" effect="plain" style="margin-right: 6px">票夹</el-tag>
                  {{ att.name }}
                </span>
                <span v-if="att.size" class="file-size num">{{ formatBytes(att.size) }}</span>
                <el-tag v-if="att.recognized" size="small" type="success" effect="light">
                  已识票 ¥{{ formatMoney(att.recognized.total) }}
                  <span v-if="att.recognized.cached"> · 缓存命中</span>
                </el-tag>
                <el-button
                  v-else-if="att.localFile"
                  link
                  type="primary"
                  size="small"
                  :loading="att.recognizing"
                  @click.stop="recognizeSingle(att)"
                >
                  AI 预识别
                </el-button>
                <el-button link type="danger" size="small" @click.stop="removeFile(idx)">移除</el-button>
              </div>
              <div v-if="att.recognized" class="recog-meta">
                <span>销方：{{ att.recognized.sellerName || '—' }}</span>
                <span>号码：{{ att.recognized.invoiceNumber || '—' }}</span>
                <span>日期：{{ att.recognized.invoiceDate || '—' }}</span>
                <el-tag
                  v-if="att.recognized.tamperRiskScore >= 50"
                  size="small"
                  :type="att.recognized.tamperRiskScore >= 80 ? 'danger' : 'warning'"
                >
                  防伪风险 {{ att.recognized.tamperRiskScore }}分
                </el-tag>
                <div v-if="att.recognized.duplicateWarning" class="dup-warn">
                  {{ att.recognized.duplicateWarning }}
                </div>
              </div>
            </div>
          </div>
        </el-form-item>

        <el-form-item>
          <el-button type="primary" size="large" native-type="submit" :loading="loading">
            提交报销单并启动智能风控
          </el-button>
        </el-form-item>

        <p v-if="error" class="error">{{ error }}</p>
      </el-form>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { createClaim, listExpenseTypes, preRecognizeFile, uploadFile } from '../api'
import { useAuthStore } from '../stores/auth'
import { formatBytes, formatMoney } from '../utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const mode = ref('single')
const types = ref([])
const expenseTypeId = ref(null)
const reason = ref('')
const claimAmount = ref(88)
const items = reactive([
  { expenseTypeId: null, amount: 50, occurredDate: '', description: '' },
  { expenseTypeId: null, amount: 38, occurredDate: '', description: '' }
])
const attachments = ref([])
const preRecognizing = ref(false)
const fileInput = ref(null)
const loading = ref(false)
const error = ref('')
const idempotencyKey = ref(
  typeof crypto !== 'undefined' && crypto.randomUUID
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
)

const selectedType = computed(() => types.value.find((t) => t.id === expenseTypeId.value) || null)
const multiSum = computed(() => items.reduce((acc, item) => acc + Number(item.amount || 0), 0))

onMounted(async () => {
  if (!auth.canSubmit) {
    await router.replace('/claims')
    return
  }
  const response = await listExpenseTypes()
  types.value = response.data.data || []
  if (types.value.length > 0) {
    items.forEach((it, i) => {
      if (!it.expenseTypeId) it.expenseTypeId = types.value[i % types.value.length].id
    })
  }
  loadWalletDraftIfAny()
  loadResubmitDraftIfAny()
})

function loadResubmitDraftIfAny() {
  if (route.query.from !== 'resubmit') return
  const raw = sessionStorage.getItem('hebao:resubmit-draft')
  if (!raw) return
  sessionStorage.removeItem('hebao:resubmit-draft')
  try {
    const draft = JSON.parse(raw)
    if (draft.expenseTypeId) {
      expenseTypeId.value = draft.expenseTypeId
    }
    if (draft.claimAmount && Number(draft.claimAmount) > 0) {
      claimAmount.value = Number(Number(draft.claimAmount).toFixed(2))
    }
    if (draft.reason) {
      reason.value = draft.reason
    }
    if (Array.isArray(draft.items) && draft.items.length > 1) {
      mode.value = 'multi'
      items.splice(0, items.length, ...draft.items)
    }
    ElMessage.info('已带入原单申报信息，请重新上传或从电子票夹选择合规发票后提交')
  } catch {
    // ignore invalid draft
  }
}

function loadWalletDraftIfAny() {
  if (route.query.from !== 'wallet') return
  const raw = sessionStorage.getItem('hebao:wallet-draft')
  if (!raw) return
  sessionStorage.removeItem('hebao:wallet-draft')
  try {
    const draft = JSON.parse(raw)
    if (!Array.isArray(draft) || draft.length === 0) return
    attachments.value = draft.slice(0, 5).map((d) => ({
      fileId: d.fileId,
      name: d.originalName,
      size: 0,
      fromWallet: true,
      recognizing: false,
      recognized: {
        fileId: d.fileId,
        total: d.total,
        sellerName: d.sellerName,
        invoiceDate: d.invoiceDate,
        invoiceNumber: d.invoiceNumber,
        suggestedExpenseTypeId: d.suggestedExpenseTypeId,
        suggestedExpenseTypeName: d.suggestedExpenseTypeName,
        tamperRiskScore: d.tamperRiskScore || 0,
        tamperNotes: d.tamperNotes || null,
        cached: true
      }
    }))
    applyRecognizedToForm(true)
    ElMessage.success(`已从电子票夹自动导入 ${attachments.value.length} 张发票并预填报销信息`)
  } catch {
    // ignore bad draft
  }
}

function addItem() {
  items.push({
    expenseTypeId: types.value[0]?.id || null,
    amount: 50,
    occurredDate: '',
    description: ''
  })
}

function removeItem(idx) {
  if (items.length > 1) items.splice(idx, 1)
}

function triggerPick() {
  fileInput.value?.click()
}

function onFiles(event) {
  const picked = Array.from(event.target.files || [])
  const remaining = Math.max(0, 5 - attachments.value.length)
  picked.slice(0, remaining).forEach((file) => {
    attachments.value.push({
      localFile: file,
      fileId: null,
      name: file.name,
      size: file.size,
      fromWallet: false,
      recognizing: false,
      recognized: null
    })
  })
  event.target.value = ''
}

function removeFile(idx) {
  attachments.value.splice(idx, 1)
}

async function recognizeSingle(att) {
  if (!att.localFile || att.recognizing) return
  att.recognizing = true
  try {
    const res = await preRecognizeFile(att.localFile)
    const data = res.data.data
    att.fileId = data.fileId
    att.recognized = data
    applyRecognizedToForm(false)
    if (data.duplicateWarning) {
      ElMessage.warning(data.duplicateWarning)
    } else {
      ElMessage.success(`识票完成（${data.sourceMode}${data.cached ? ' · 缓存' : ''}），已自动回填金额与推荐类目`)
    }
  } catch (err) {
    ElMessage.error(err.response?.data?.message || 'AI 预识别失败')
  } finally {
    att.recognizing = false
  }
}

async function runAiPreFill() {
  if (attachments.value.length === 0) return
  preRecognizing.value = true
  try {
    for (const att of attachments.value) {
      if (!att.recognized && att.localFile) {
        att.recognizing = true
        try {
          const res = await preRecognizeFile(att.localFile)
          att.fileId = res.data.data.fileId
          att.recognized = res.data.data
        } finally {
          att.recognizing = false
        }
      }
    }
    applyRecognizedToForm(true)
    ElMessage.success('AI 识票自动填单完成，可直接核对后提交')
  } catch (err) {
    ElMessage.error(err.response?.data?.message || 'AI 一键识票失败')
  } finally {
    preRecognizing.value = false
  }
}

function applyRecognizedToForm(overwriteReason) {
  const list = attachments.value.map((a) => a.recognized).filter(Boolean)
  if (list.length === 0) return
  const sum = list.reduce((acc, r) => acc + Number(r.total || 0), 0)
  if (sum > 0) {
    claimAmount.value = Number(sum.toFixed(2))
  }
  const firstTypeId = list.find((r) => r.suggestedExpenseTypeId)?.suggestedExpenseTypeId
  if (firstTypeId) {
    expenseTypeId.value = firstTypeId
  }
  if (mode.value === 'multi') {
    items.splice(
      0,
      items.length,
      ...list.map((r) => ({
        expenseTypeId: r.suggestedExpenseTypeId || types.value[0]?.id || null,
        amount: Number(r.total || 0) > 0 ? Number(Number(r.total).toFixed(2)) : 0.01,
        occurredDate: r.invoiceDate || '',
        description: r.sellerName ? `${r.sellerName} 消费` : ''
      }))
    )
  }
  const firstReason = list.find((r) => r.suggestedReason)?.suggestedReason
  if (firstReason && (overwriteReason || !reason.value.trim())) {
    reason.value = firstReason
  } else if ((overwriteReason || !reason.value.trim()) && list.length > 0) {
    const sellers = [...new Set(list.map((r) => r.sellerName).filter(Boolean))].join('、')
    reason.value = `使用电子票夹 ${list.length} 张发票发起报销${sellers ? `（涉及销方：${sellers}）` : ''}，合计金额 ¥${sum.toFixed(2)}，用于日常业务开展。`
  }
}

async function submit() {
  error.value = ''
  if (reason.value.trim().length < 10 || attachments.value.length === 0) {
    error.value = '请填写至少 10 个字的事由，并上传 1 到 5 份发票文件'
    return
  }

  let primaryTypeId = expenseTypeId.value
  let totalAmount = claimAmount.value
  let payloadItems = null

  if (mode.value === 'single') {
    if (!primaryTypeId || totalAmount === null || totalAmount === undefined || Number(totalAmount) < 0.01) {
      error.value = '请选择费用类型并填写大于 0 的报销金额'
      return
    }
  } else {
    if (items.some((i) => !i.expenseTypeId || i.amount === null || i.amount === undefined || Number(i.amount) < 0.01)) {
      error.value = '请完整填写每一行费用明细的类型和大于 0 的金额'
      return
    }
    primaryTypeId = items[0].expenseTypeId
    totalAmount = multiSum.value
    payloadItems = items.map((i) => ({
      expenseTypeId: i.expenseTypeId,
      amount: Number(i.amount).toFixed(2),
      description: i.description?.trim() || null,
      occurredDate: i.occurredDate || null
    }))
  }

  loading.value = true
  try {
    const fileIds = []
    for (const att of attachments.value) {
      if (att.fileId) {
        fileIds.push(att.fileId)
      } else if (att.localFile) {
        const uploaded = await uploadFile(att.localFile)
        att.fileId = uploaded.data.data.id
        fileIds.push(att.fileId)
      }
    }
    const created = await createClaim({
      expenseTypeId: primaryTypeId,
      reason: reason.value.trim(),
      claimAmount: Number(totalAmount).toFixed(2),
      fileIds,
      idempotencyKey: idempotencyKey.value,
      items: payloadItems
    })
    ElMessage.success(`报销单 ${created.data.data.claimNo} 已提交`)
    await router.push('/claims/' + created.data.data.id)
  } catch (exception) {
    error.value = exception.response?.data?.message || '提交失败'
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.new-claim-wrap {
  max-width: 860px;
}

.head-right {
  display: flex;
  gap: 12px;
  align-items: center;
}

.claim-form {
  margin-top: 8px;
}

.items-box {
  width: 100%;
  border: 1px solid var(--border-color);
  border-radius: 10px;
  padding: 12px;
  background: #f8fafc;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.item-row {
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
}

.items-footer {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding-top: 8px;
  border-top: 1px dashed var(--border-color);
}

.warn-hint {
  margin-left: 12px;
  font-size: 12px;
  color: #d97706;
}

.upload-box {
  width: 100%;
  border: 1.5px dashed #cbd5e1;
  border-radius: 10px;
  padding: 24px;
  text-align: center;
  background: #f8fafc;
  cursor: pointer;
  transition: border-color 0.2s ease, background 0.2s ease;
}

.upload-box:hover {
  border-color: #2563eb;
  background: #eff6ff;
}

.upload-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--text-primary);
}

.upload-sub {
  font-size: 12px;
  color: var(--text-muted);
  margin-top: 4px;
}

.file-list {
  width: 100%;
  margin-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.upload-toolbar {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
  flex-wrap: wrap;
}

.toolbar-tip {
  font-size: 12px;
  color: var(--text-muted);
}

.file-card {
  border: 1px solid var(--border-color);
  border-radius: 8px;
  background: #ffffff;
  overflow: hidden;
}

.file-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 12px;
}

.recog-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: center;
  padding: 6px 12px 8px;
  background: #f8fafc;
  border-top: 1px dashed var(--border-color);
  font-size: 12px;
  color: var(--text-secondary);
}

.dup-warn {
  width: 100%;
  color: #dc2626;
  font-weight: 500;
}

.file-name {
  flex: 1;
  font-size: 13px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.file-size {
  font-size: 12px;
  color: var(--text-muted);
}

.error {
  color: #dc2626;
  font-size: 13px;
  margin-left: 115px;
}
</style>
