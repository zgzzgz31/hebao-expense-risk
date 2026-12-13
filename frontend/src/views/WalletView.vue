<template>
  <div class="wallet-wrap">
    <div class="page-card">
      <div class="section-title">
        <div>
          <span>我的电子票夹</span>
          <span class="sub-tip">随手上传发票自动识票验重，报销时一键勾选发起申报（免重复识票扣费）</span>
        </div>
        <div class="head-actions">
          <input
            ref="fileInput"
            type="file"
            accept=".jpg,.jpeg,.png,.pdf"
            style="display: none"
            @change="onFilePicked"
          />
          <el-button type="primary" :loading="uploading" @click="triggerUpload">
            + 上传发票入票夹（自动识票）
          </el-button>
          <el-button
            type="success"
            :disabled="selected.length === 0"
            @click="startClaimFromWallet"
          >
            一键发起报销（已选 {{ selected.length }} 张 · ¥{{ formatMoney(selectedSum) }}）
          </el-button>
        </div>
      </div>

      <el-tabs v-model="statusFilter" @tab-change="load">
        <el-tab-pane label="全部票据" name="" />
        <el-tab-pane label="可用待报销" name="AVAILABLE" />
        <el-tab-pane label="已关联报销单" name="USED" />
      </el-tabs>

      <el-table
        ref="tableRef"
        v-loading="loading"
        :data="items"
        stripe
        @selection-change="onSelectionChange"
      >
        <el-table-column type="selection" width="46" :selectable="isSelectable" />
        <el-table-column prop="originalName" label="发票文件" min-width="160" show-overflow-tooltip />
        <el-table-column label="发票号码 / 日期" min-width="165">
          <template #default="{ row }">
            <div class="num">{{ row.invoiceNumber || '未识别号码' }}</div>
            <div class="muted">{{ row.invoiceDate || '—' }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="sellerName" label="销方名称" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ row.sellerName || '—' }}</template>
        </el-table-column>
        <el-table-column label="推荐类目" width="100">
          <template #default="{ row }">
            <el-tag v-if="row.suggestedExpenseTypeName" size="small" effect="plain">
              {{ row.suggestedExpenseTypeName }}
            </el-tag>
            <span v-else>—</span>
          </template>
        </el-table-column>
        <el-table-column label="价税合计" width="118" align="right">
          <template #default="{ row }">
            <b class="num">¥ {{ formatMoney(row.total) }}</b>
          </template>
        </el-table-column>
        <el-table-column label="防伪评估" width="115">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="row.tamperRiskScore >= 80 ? 'danger' : row.tamperRiskScore >= 50 ? 'warning' : 'success'"
            >
              {{ row.tamperRiskScore >= 50 ? `异常 ${row.tamperRiskScore}分` : '正常' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="135">
          <template #default="{ row }">
            <el-tag v-if="row.status === 'AVAILABLE'" size="small" type="success">可用待报销</el-tag>
            <el-button v-else link type="primary" size="small" @click="router.push('/claims/' + row.claimId)">
              已关联 {{ row.claimNo || `#${row.claimId}` }}
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="125" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="preview(row)">预览</el-button>
            <el-button
              v-if="row.status === 'AVAILABLE'"
              link
              type="danger"
              size="small"
              @click="remove(row)"
            >
              删除
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog
      v-model="previewDialog"
      :title="previewItem?.originalName || '发票原件预览'"
      width="680px"
      @closed="revokePreviewUrl"
    >
      <div v-if="previewItem" class="preview-wrap">
        <img
          v-if="previewUrl && previewItem.contentType !== 'application/pdf'"
          :src="previewUrl"
          alt="发票预览"
          class="preview-img"
        />
        <iframe v-else-if="previewUrl" :src="previewUrl" title="PDF预览" class="preview-frame" />
        <el-descriptions :column="2" border size="small" style="margin-top: 14px">
          <el-descriptions-item label="发票号码">{{ previewItem.invoiceNumber || '—' }}</el-descriptions-item>
          <el-descriptions-item label="开票日期">{{ previewItem.invoiceDate || '—' }}</el-descriptions-item>
          <el-descriptions-item label="销方名称">{{ previewItem.sellerName || '—' }}</el-descriptions-item>
          <el-descriptions-item label="价税合计">¥ {{ formatMoney(previewItem.total) }}</el-descriptions-item>
          <el-descriptions-item label="购方抬头">{{ previewItem.buyerName || '—' }}</el-descriptions-item>
          <el-descriptions-item label="识别引擎">{{ previewItem.sourceMode || '—' }}</el-descriptions-item>
          <el-descriptions-item v-if="previewItem.tamperNotes" label="视觉防伪提示" :span="2">
            {{ previewItem.tamperNotes }}
          </el-descriptions-item>
        </el-descriptions>
      </div>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { deleteWalletItem, listWallet, uploadWallet, walletFile } from '../api'
import { useAuthStore } from '../stores/auth'
import { formatMoney } from '../utils/format'

const router = useRouter()
const auth = useAuthStore()
const loading = ref(false)
const uploading = ref(false)
const statusFilter = ref('')
const items = ref([])
const selected = ref([])
const tableRef = ref(null)
const fileInput = ref(null)
let syncingSelection = false

const previewDialog = ref(false)
const previewItem = ref(null)
const previewUrl = ref('')

const selectedSum = computed(() =>
  selected.value.reduce((acc, item) => acc + Number(item.total || 0), 0)
)

function isSelectable(row) {
  return row.status === 'AVAILABLE'
}

function onSelectionChange(rows) {
  if (syncingSelection) return
  if (rows.length > 5) {
    ElMessage.warning('单笔报销单最多关联 5 张发票')
    syncingSelection = true
    try {
      const allowed = rows.slice(0, 5)
      rows.slice(5).forEach((extra) => {
        tableRef.value?.toggleRowSelection(extra, false)
      })
      selected.value = allowed
    } finally {
      syncingSelection = false
    }
  } else {
    selected.value = rows
  }
}

function revokePreviewUrl() {
  if (previewUrl.value) {
    URL.revokeObjectURL(previewUrl.value)
    previewUrl.value = ''
  }
}

async function load() {
  loading.value = true
  try {
    const res = await listWallet(statusFilter.value)
    items.value = res.data.data || []
  } finally {
    loading.value = false
  }
}

function triggerUpload() {
  fileInput.value?.click()
}

async function onFilePicked(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  uploading.value = true
  try {
    const res = await uploadWallet(file)
    const created = res.data.data
    if (created.duplicateWarning) {
      ElMessage.warning(created.duplicateWarning)
    } else {
      ElMessage.success(`已入票夹并自动识别金额 ¥${formatMoney(created.total)}（${created.sourceMode}）`)
    }
    await load()
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '上传入票夹失败')
  } finally {
    uploading.value = false
  }
}

async function preview(row) {
  if (previewUrl.value) {
    URL.revokeObjectURL(previewUrl.value)
    previewUrl.value = ''
  }
  previewItem.value = row
  previewDialog.value = true
  try {
    const res = await walletFile(row.id)
    previewUrl.value = URL.createObjectURL(res.data)
  } catch {
    ElMessage.error('加载发票原件失败')
  }
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(`确认从票夹移除「${row.originalName}」？`, '删除票夹发票', { type: 'warning' })
    await deleteWalletItem(row.id)
    ElMessage.success('已移除')
    await load()
  } catch (err) {
    if (err !== 'cancel') {
      ElMessage.error(err?.response?.data?.message || '删除失败')
    }
  }
}

function startClaimFromWallet() {
  if (selected.value.length === 0) return
  const draft = selected.value.slice(0, 5).map((item) => ({
    walletId: item.id,
    fileId: item.uploadedFileId,
    originalName: item.originalName,
    total: item.total,
    sellerName: item.sellerName,
    invoiceDate: item.invoiceDate,
    invoiceNumber: item.invoiceNumber,
    suggestedExpenseTypeId: item.suggestedExpenseTypeId,
    suggestedExpenseTypeName: item.suggestedExpenseTypeName,
    tamperRiskScore: item.tamperRiskScore,
    tamperNotes: item.tamperNotes,
    sourceMode: item.sourceMode
  }))
  sessionStorage.setItem('hebao:wallet-draft', JSON.stringify(draft))
  router.push('/claims/new?from=wallet')
}

onMounted(() => {
  if (!auth.canSubmit) {
    router.replace('/claims')
    return
  }
  load()
})

onUnmounted(() => {
  revokePreviewUrl()
})
</script>

<style scoped>
.sub-tip {
  font-size: 12px;
  font-weight: 400;
  color: var(--text-muted);
  margin-left: 10px;
}

.head-actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
}

.muted {
  font-size: 12px;
  color: var(--text-muted);
}

.preview-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
}

.preview-img {
  max-width: 100%;
  max-height: 360px;
  border-radius: 8px;
  border: 1px solid var(--border-color);
}

.preview-frame {
  width: 100%;
  height: 360px;
  border: 1px solid var(--border-color);
  border-radius: 8px;
}
</style>
