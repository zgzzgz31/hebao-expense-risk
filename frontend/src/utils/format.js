export const STATUS_META = {
  RECOGNIZING: { label: '智能识票中', type: 'info' },
  PENDING_FINANCE: { label: '待财务核验', type: 'warning' },
  PENDING_MANAGER: { label: '待主管审批', type: 'primary' },
  APPROVED: { label: '审批通过·待打款', type: 'success' },
  PAID: { label: '已打款归档', type: 'success' },
  REJECTED: { label: '已驳回', type: 'danger' },
  CANCELLED: { label: '已撤回', type: 'info' }
}

export const RISK_META = {
  REJECT: { label: '高危驳回', type: 'danger' },
  MANUAL: { label: '转人工核验', type: 'warning' },
  PASS: { label: '风控通过', type: 'success' }
}

export const ROLE_META = {
  EMPLOYEE: '员工',
  MANAGER: '主管 / 总监',
  FINANCE: '财务审核',
  ADMIN: '系统管理员'
}

export const ACTION_META = {
  SUBMIT: '提交报销单',
  RECOGNIZED: '自动识票与风控通过',
  AUTO_REJECT: '风控规则自动驳回',
  TO_FINANCE: '风控触发转财务核验',
  FINANCE_CONFIRM: '财务确认票面信息',
  FINANCE_REJECT: '财务核验驳回',
  MANAGER_APPROVE: '审批人同意通过',
  MANAGER_APPROVE_ESCALATE: '主管初审通过，大额升级至总监复核',
  MANAGER_REJECT: '审批人驳回',
  FINANCE_PAY: '财务打款归档',
  FINANCE_BATCH_PAY: '财务批量打款归档',
  CANCEL: '申请人撤回',
  DLQ_REPLAY: '死信队列重放重新识票',
  RECOGNITION_TIMEOUT: '识票超时转财务处理',
  RECOGNITION_FAILED: '识票服务异常转财务处理',
  PROCESS_FAILED: '系统处理异常转财务'
}

export const RULE_META = {
  R001: { name: '重复报销拦截', level: 'REJECT', desc: '校验单内/跨单发票号码与文件 SHA-256 哈希唯一性' },
  R002: { name: '购方抬头与税号校验', level: 'REJECT', desc: '核对发票购方抬头与纳税人识别号是否与企业配置一致' },
  R003: { name: '缺票校验', level: 'REJECT', desc: '报销申报金额不得高于关联发票价税合计总额' },
  R004: { name: '费用标准限额控制', level: 'MANUAL/REJECT', desc: '超过标准但未超浮动比例转财务，超过上限自动驳回' },
  R005: { name: '连号发票异常检测', level: 'MANUAL', desc: '同销方短期内开具相邻号码发票，支持单内与跨单检测' },
  R006: { name: '票面关键字段完整性', level: 'MANUAL', desc: '购方抬头、企业购方税号、发票号码、开票日期或价税合计缺失时转人工核验' },
  R007: { name: '高频报销行为监控', level: 'MANUAL', desc: '滚动周期内报销单提交频次超过阈值转人工复核' },
  R008: { name: '大额单据与发票预警', level: 'MANUAL', desc: '单张发票或整单金额达到大额阈值时触发人工复核与二级审批' },
  R009: { name: '发票开票日期异常', level: 'MANUAL', desc: '拦截未来日期发票或开票距今超过有效天数的超期发票' },
  R010: { name: '价税勾稽数学校验', level: 'MANUAL', desc: '校验不含税金额 + 税额是否等于价税合计（容差 0.02 元）' },
  R011: { name: 'AI 语义合规审查', level: 'MANUAL', desc: '识别事由、费用类型与销方行业语义冲突及敏感消费关键词' },
  R012: { name: '票面视觉防伪篡改检测', level: 'MANUAL/REJECT', desc: '多模态 AI 检测票面 PS 改字、字体异常、翻拍反光与伪造特征' },
  R013: { name: '短周期拆单避限检测', level: 'MANUAL', desc: '识别近 7 天同类目连续多笔低于限额但累计超标 120% 的拆分报销行为' },
  R014: { name: '周末/节假日异常消费', level: 'MANUAL', desc: '监控周末非工作日办公类或大额非差旅类发票开具行为' }
}

export const BUDGET_STATE_META = {
  NONE: { label: '未关联预算', type: 'info' },
  FROZEN: { label: '预算已冻结', type: 'warning' },
  CONSUMED: { label: '预算已核销', type: 'success' },
  RELEASED: { label: '预算已释放', type: 'info' }
}

export function formatMoney(value) {
  if (value === null || value === undefined || value === '') {
    return '0.00'
  }
  const num = Number(value)
  if (Number.isNaN(num)) {
    return String(value)
  }
  return num.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

export function formatDateTime(value) {
  if (!value) {
    return '—'
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return String(value)
  }
  return date.toLocaleString('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false
  })
}

export function formatBytes(bytes) {
  if (!bytes && bytes !== 0) return ''
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}
