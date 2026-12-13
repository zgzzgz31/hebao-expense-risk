<template>
  <div v-loading="loading" class="dash-wrap">
    <div class="dash-header">
      <div>
        <h2 class="dash-title">企业经营与智能风控驾驶舱</h2>
        <p class="dash-sub">实时聚合近 6 个月费用趋势、部门预算执行、风控规则命中与员工-销方反舞弊关联图谱</p>
      </div>
      <div class="dash-actions">
        <el-button @click="load">刷新数据</el-button>
        <el-button v-if="auth.role === 'ADMIN'" type="primary" plain @click="router.push('/admin')">
          风控与管理中心
        </el-button>
      </div>
    </div>

    <div v-if="data" class="kpi-grid">
      <div class="kpi-card">
        <div class="kpi-label">累计报销单量</div>
        <div class="kpi-value num">{{ data.totalClaims }} <span class="kpi-unit">笔</span></div>
        <div class="kpi-foot">已拦截 / 人工复核 {{ data.interceptedCount }} 笔</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">已批复 / 打款总额</div>
        <div class="kpi-value num primary">¥ {{ formatMoney(data.totalApprovedAmount) }}</div>
        <div class="kpi-foot">已入账打款 {{ data.paidCount }} 笔 · ¥{{ formatMoney(data.paidAmount) }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">智能风控直通率</div>
        <div class="kpi-value num success">{{ data.autoPassRate }}%</div>
        <div class="kpi-foot">零人工介入自动通过率</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">平均部门预算使用率</div>
        <div class="kpi-value num" :class="data.avgBudgetUsagePercent >= 85 ? 'danger' : 'warn'">
          {{ data.avgBudgetUsagePercent }}%
        </div>
        <div class="kpi-foot">含已核销与审批冻结中预算</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">反舞弊洞察告警</div>
        <div class="kpi-value num" :class="(data.riskGraph?.suspiciousClusters?.length || 0) > 0 ? 'danger' : 'success'">
          {{ data.riskGraph?.suspiciousClusters?.length || 0 }} <span class="kpi-unit">项</span>
        </div>
        <div class="kpi-foot">共用销方 / 拆单避限 / 票面防伪</div>
      </div>
    </div>

    <div class="chart-grid-2">
      <div class="page-card chart-card">
        <div class="card-head">
          <span>近 6 个月报销金额与单量趋势</span>
          <el-tag size="small" effect="plain">柱状 + 折线双轴</el-tag>
        </div>
        <div ref="trendRef" class="chart-box" />
      </div>

      <div class="page-card chart-card">
        <div class="card-head">
          <span>已批复费用类目占比</span>
          <el-tag size="small" effect="plain" type="success">费用结构</el-tag>
        </div>
        <div ref="pieRef" class="chart-box" />
      </div>

      <div class="page-card chart-card">
        <div class="card-head">
          <span>部门月度预算燃烧对比</span>
          <el-tag size="small" effect="plain" type="warning">已核销 vs 冻结 vs 可用</el-tag>
        </div>
        <div ref="budgetRef" class="chart-box" />
      </div>

      <div class="page-card chart-card">
        <div class="card-head">
          <span>风控转化漏斗与规则命中 Top</span>
          <el-radio-group v-model="riskChartMode" size="small" @change="renderRiskChart">
            <el-radio-button value="rules">高发规则</el-radio-button>
            <el-radio-button value="funnel">审核漏斗</el-radio-button>
          </el-radio-group>
        </div>
        <div ref="riskRef" class="chart-box" />
      </div>
    </div>

    <div class="graph-section">
      <div class="page-card graph-card">
        <div class="card-head">
          <span>反舞弊关联网络图谱（员工 ↔ 销方开票关系）</span>
          <div class="legend-inline">
            <span class="leg"><i class="dot emp" />员工</span>
            <span class="leg"><i class="dot seller" />正常销方</span>
            <span class="leg"><i class="dot high" />高风险共用/异常销方</span>
          </div>
        </div>
        <div v-if="hasGraphData" ref="graphRef" class="graph-box" />
        <el-empty v-else description="暂无发票开票关联数据，提交报销单或初始化演示数据后自动生成图谱" />
      </div>

      <div class="page-card insight-card">
        <div class="card-head">
          <span>AI 与图谱反舞弊风险洞察</span>
          <el-tag size="small" type="danger" effect="plain">实时分析</el-tag>
        </div>
        <div v-if="insights.length > 0" class="insight-list">
          <div v-for="(item, idx) in insights" :key="idx" class="insight-item" :class="item.severity.toLowerCase()">
            <div class="insight-top">
              <el-tag size="small" :type="item.severity === 'HIGH' ? 'danger' : 'warning'">
                {{ INSIGHT_TYPE_LABEL[item.type] || item.type }}
              </el-tag>
              <b>{{ item.title }}</b>
            </div>
            <p class="insight-desc">{{ item.detail }}</p>
          </div>
        </div>
        <el-empty v-else description="当前未发现异常共用销方、拆单避限或视觉伪造聚集" />
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import * as echarts from 'echarts/core'
import { BarChart, FunnelChart, GraphChart, LineChart, PieChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TitleComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { getDashboardStats } from '../api'
import { useAuthStore } from '../stores/auth'
import { formatMoney, RULE_META } from '../utils/format'

echarts.use([
  BarChart,
  LineChart,
  PieChart,
  FunnelChart,
  GraphChart,
  TooltipComponent,
  LegendComponent,
  GridComponent,
  TitleComponent,
  CanvasRenderer
])

const INSIGHT_TYPE_LABEL = {
  SHARED_SELLER: '共用销方',
  SPLIT_CLAIM: '拆单避限',
  TAMPER: '票面防伪'
}

const router = useRouter()
const auth = useAuthStore()

const loading = ref(false)
const data = ref(null)
const riskChartMode = ref('rules')

const trendRef = ref(null)
const pieRef = ref(null)
const budgetRef = ref(null)
const riskRef = ref(null)
const graphRef = ref(null)

let trendChart = null
let pieChart = null
let budgetChart = null
let riskChart = null
let graphChart = null

const hasGraphData = computed(() => (data.value?.riskGraph?.nodes?.length || 0) > 0)
const insights = computed(() => data.value?.riskGraph?.suspiciousClusters || [])

function ensureChart(elRef, existing) {
  if (!elRef.value) return null
  if (existing && !existing.isDisposed() && existing.getDom() === elRef.value) return existing
  if (existing && !existing.isDisposed()) existing.dispose()
  return echarts.init(elRef.value)
}

function renderAllCharts() {
  if (!data.value) return
  renderTrend()
  renderPie()
  renderBudget()
  renderRiskChart()
  renderGraph()
}

function renderTrend() {
  trendChart = ensureChart(trendRef, trendChart)
  if (!trendChart) return
  const points = data.value.monthlyTrend || []
  trendChart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { bottom: 0, textStyle: { fontSize: 12 } },
    grid: { left: 52, right: 48, top: 20, bottom: 38 },
    xAxis: { type: 'category', data: points.map((p) => p.month) },
    yAxis: [
      { type: 'value', name: '金额(元)', splitLine: { lineStyle: { color: '#eef2f6' } } },
      { type: 'value', name: '单量', minInterval: 1, splitLine: { show: false } }
    ],
    series: [
      {
        name: '申报总额',
        type: 'bar',
        barMaxWidth: 26,
        itemStyle: { color: '#3b82f6', borderRadius: [5, 5, 0, 0] },
        data: points.map((p) => Number(p.amount || 0))
      },
      {
        name: '批复金额',
        type: 'bar',
        barMaxWidth: 26,
        itemStyle: { color: '#10b981', borderRadius: [5, 5, 0, 0] },
        data: points.map((p) => Number(p.approvedAmount || 0))
      },
      {
        name: '单量',
        type: 'line',
        yAxisIndex: 1,
        smooth: true,
        itemStyle: { color: '#f59e0b' },
        data: points.map((p) => Number(p.count || 0))
      }
    ]
  })
}

function renderPie() {
  pieChart = ensureChart(pieRef, pieChart)
  if (!pieChart) return
  const map = data.value.byExpenseType || {}
  const entries = Object.entries(map).map(([name, val]) => ({ name, value: Number(val || 0) }))
  pieChart.setOption({
    tooltip: {
      trigger: 'item',
      formatter: (p) => `${escapeHtml(p.name)}<br/>¥${escapeHtml(formatMoney(p.value))} (${Number(p.percent || 0)}%)`
    },
    legend: { bottom: 0, textStyle: { fontSize: 12 } },
    color: ['#2563eb', '#10b981', '#f59e0b', '#8b5cf6', '#ec4899', '#06b6d4'],
    series: [
      {
        type: 'pie',
        radius: ['42%', '70%'],
        center: ['50%', '44%'],
        avoidLabelOverlap: true,
        itemStyle: { borderRadius: 6, borderColor: '#fff', borderWidth: 2 },
        label: { formatter: '{b}\n{d}%' },
        data: entries.length > 0 ? entries : [{ name: '暂无已批复数据', value: 0 }]
      }
    ]
  })
}

function renderBudget() {
  budgetChart = ensureChart(budgetRef, budgetChart)
  if (!budgetChart) return
  const list = data.value.departmentBudgets || []
  budgetChart.setOption({
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      formatter: (items) => {
        const arr = Array.isArray(items) ? items : [items]
        const head = escapeHtml(arr[0]?.axisValueLabel || arr[0]?.name || '')
        const lines = arr.map((it) => `${it.marker || ''}${escapeHtml(it.seriesName)}：¥${escapeHtml(formatMoney(it.value))}`)
        return [head, ...lines].join('<br/>')
      }
    },
    legend: { bottom: 0, textStyle: { fontSize: 12 } },
    grid: { left: 74, right: 24, top: 16, bottom: 38 },
    xAxis: { type: 'value', splitLine: { lineStyle: { color: '#eef2f6' } } },
    yAxis: { type: 'category', data: list.map((b) => b.departmentName) },
    series: [
      {
        name: '已核销',
        type: 'bar',
        stack: 'total',
        barMaxWidth: 22,
        itemStyle: { color: '#2563eb' },
        data: list.map((b) => Number(b.spentAmount || 0))
      },
      {
        name: '冻结中',
        type: 'bar',
        stack: 'total',
        itemStyle: { color: '#f59e0b' },
        data: list.map((b) => Number(b.frozenAmount || 0))
      },
      {
        name: '剩余可用',
        type: 'bar',
        stack: 'total',
        itemStyle: { color: '#cbd5e1', borderRadius: [0, 4, 4, 0] },
        data: list.map((b) => Math.max(0, Number(b.availableAmount || 0)))
      }
    ]
  })
}

function renderRiskChart() {
  riskChart = ensureChart(riskRef, riskChart)
  if (!riskChart || !data.value) return
  if (riskChartMode.value === 'rules') {
    const entries = Object.entries(data.value.byRule || {}).sort((a, b) => Number(b[1]) - Number(a[1])).slice(0, 8)
    riskChart.setOption(
      {
        tooltip: {
          trigger: 'axis',
          axisPointer: { type: 'shadow' },
          formatter: (items) => {
            const it = Array.isArray(items) ? items[0] : items
            return `${escapeHtml(it?.name || '')}<br/>命中次数：<b>${Number(it?.value || 0)}</b>`
          }
        },
        grid: { left: 158, right: 26, top: 16, bottom: 26 },
        xAxis: { type: 'value', minInterval: 1, splitLine: { lineStyle: { color: '#eef2f6' } } },
        yAxis: {
          type: 'category',
          inverse: true,
          data: entries.map(([code]) => `${code} ${RULE_META[code]?.name?.slice(0, 10) || '动态规则'}`)
        },
        series: [
          {
            name: '命中次数',
            type: 'bar',
            barMaxWidth: 20,
            itemStyle: { color: '#ef4444', borderRadius: [0, 5, 5, 0] },
            data: entries.map(([, cnt]) => Number(cnt || 0))
          }
        ]
      },
      true
    )
  } else {
    const f = data.value.riskFunnel || {}
    riskChart.setOption(
      {
        tooltip: { trigger: 'item', formatter: '{b}: {c} 笔' },
        color: ['#3b82f6', '#10b981', '#f59e0b', '#6366f1', '#14b8a6', '#ef4444'],
        series: [
          {
            type: 'funnel',
            left: '12%',
            top: 12,
            bottom: 12,
            width: '76%',
            sort: 'none',
            label: { show: true, position: 'inside', formatter: '{b} ({c})' },
            data: [
              { value: f.total || 0, name: '累计提交' },
              { value: f.autoPass || 0, name: '风控直通' },
              { value: f.manualReview || 0, name: '转人工核验' },
              { value: f.approved || 0, name: '审批通过' },
              { value: f.paid || 0, name: '已打款归档' },
              { value: f.rejected || 0, name: '风控/人工驳回' }
            ]
          }
        ]
      },
      true
    )
  }
}

function escapeHtml(raw) {
  if (raw === null || raw === undefined) return ''
  return String(raw)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

function renderGraph() {
  if (!hasGraphData.value) return
  graphChart = ensureChart(graphRef, graphChart)
  if (!graphChart) return
  const g = data.value.riskGraph
  graphChart.setOption({
    tooltip: {
      formatter(params) {
        if (params.dataType === 'node') {
          return `<b>${escapeHtml(params.data.name)}</b><br/>${escapeHtml(params.data.detail || '')}`
        }
        return `开票关联：<b>${Number(params.data.invoiceCount || 0)}</b> 次<br/>累计金额：¥${escapeHtml(formatMoney(params.data.value))}`
      }
    },
    series: [
      {
        type: 'graph',
        layout: 'force',
        roam: true,
        draggable: true,
        zoom: 0.9,
        center: ['50%', '50%'],
        label: {
          show: true,
          position: 'right',
          fontSize: 11,
          formatter: (p) => (p.name.length > 10 ? p.name.slice(0, 10) + '…' : p.name)
        },
        categories: [
          { name: '员工', itemStyle: { color: '#2563eb' } },
          { name: '正常销方', itemStyle: { color: '#10b981' } },
          { name: '高风险销方', itemStyle: { color: '#ef4444' } }
        ],
        force: {
          repulsion: 240,
          gravity: 0.16,
          edgeLength: [68, 118]
        },
        nodes: g.nodes.map((n) => ({
          id: n.id,
          name: n.name,
          category: n.category,
          symbolSize: n.symbolSize,
          value: Number(n.value || 0),
          detail: n.detail
        })),
        links: g.links.map((l) => ({
          source: l.source,
          target: l.target,
          value: Number(l.value || 0),
          invoiceCount: l.invoiceCount,
          lineStyle: {
            color: l.suspicious ? '#ef4444' : '#94a3b8',
            width: Math.min(5, 1 + l.invoiceCount * 0.8),
            curveness: 0.14
          }
        })),
        emphasis: { focus: 'adjacency' }
      }
    ]
  })
}

async function load() {
  loading.value = true
  try {
    const res = await getDashboardStats()
    data.value = res.data.data
    await nextTick()
    renderAllCharts()
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '加载驾驶舱数据失败')
  } finally {
    loading.value = false
  }
}

function handleResize() {
  trendChart?.resize()
  pieChart?.resize()
  budgetChart?.resize()
  riskChart?.resize()
  graphChart?.resize()
}

onMounted(() => {
  load()
  window.addEventListener('resize', handleResize)
})

onUnmounted(() => {
  window.removeEventListener('resize', handleResize)
  trendChart?.dispose()
  pieChart?.dispose()
  budgetChart?.dispose()
  riskChart?.dispose()
  graphChart?.dispose()
})
</script>

<style scoped>
.dash-wrap {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.dash-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}

.dash-title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--text-primary);
}

.dash-sub {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--text-muted);
}

.dash-actions {
  display: flex;
  gap: 10px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 14px;
}

.kpi-card {
  background: #ffffff;
  border: 1px solid var(--border-color);
  border-radius: 12px;
  padding: 16px 18px;
}

.kpi-label {
  font-size: 12px;
  color: var(--text-muted);
}

.kpi-value {
  font-size: 24px;
  font-weight: 700;
  margin: 6px 0 4px;
  color: var(--text-primary);
}

.kpi-value.primary {
  color: #2563eb;
}

.kpi-value.success {
  color: #16a34a;
}

.kpi-value.warn {
  color: #d97706;
}

.kpi-value.danger {
  color: #dc2626;
}

.kpi-unit {
  font-size: 13px;
  font-weight: 500;
  color: var(--text-muted);
}

.kpi-foot {
  font-size: 12px;
  color: var(--text-secondary);
}

.chart-grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.chart-card {
  padding: 16px 18px;
}

.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
  font-size: 14px;
  font-weight: 600;
}

.chart-box {
  height: 280px;
  width: 100%;
}

.graph-section {
  display: grid;
  grid-template-columns: 1.55fr 1fr;
  gap: 16px;
}

.graph-box {
  height: 380px;
  width: 100%;
}

.legend-inline {
  display: flex;
  gap: 12px;
  font-size: 12px;
  font-weight: 400;
  color: var(--text-secondary);
}

.leg {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  display: inline-block;
}

.dot.emp {
  background: #2563eb;
}

.dot.seller {
  background: #10b981;
}

.dot.high {
  background: #ef4444;
}

.insight-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 380px;
  overflow-y: auto;
}

.insight-item {
  border-radius: 10px;
  padding: 12px 14px;
  border: 1px solid var(--border-color);
  background: #f8fafc;
}

.insight-item.high {
  background: #fef2f2;
  border-color: #fecaca;
}

.insight-item.medium {
  background: #fffbeb;
  border-color: #fde68a;
}

.insight-top {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.insight-desc {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.55;
  color: var(--text-secondary);
}

@media (max-width: 1200px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .chart-grid-2,
  .graph-section {
    grid-template-columns: 1fr;
  }
}
</style>
