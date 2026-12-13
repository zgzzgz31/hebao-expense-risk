<template>
  <div class="page-card">
    <el-tabs v-model="tab" @tab-change="onTab">
      <el-tab-pane label="运营风控大盘" name="dashboard">
        <div class="dash-actions">
          <el-button type="primary" :loading="aiReportLoading" @click="openAiReport">
            生成 AI 费控月报
          </el-button>
          <el-button type="success" plain :loading="seedingDemo" @click="doSeedDemo">
            一键填充企业演示数据
          </el-button>
        </div>

        <div class="kpi-grid">
          <div class="kpi-card">
            <div class="kpi-label">累计报销单数</div>
            <div class="kpi-value num">{{ stats.totalClaims }}</div>
            <div class="kpi-sub">全平台历史总单量</div>
          </div>
          <div class="kpi-card">
            <div class="kpi-label">已批复 / 已打款总额</div>
            <div class="kpi-value num">¥ {{ formatMoney(stats.totalApprovedAmount) }}</div>
            <div class="kpi-sub">含 APPROVED 与 PAID 单据</div>
          </div>
          <div class="kpi-card">
            <div class="kpi-label">风控拦截 (REJECT)</div>
            <div class="kpi-value num">{{ stats.byRisk?.REJECT || 0 }}</div>
            <div class="kpi-sub">自动拦截高危单据</div>
          </div>
          <div class="kpi-card">
            <div class="kpi-label">人工复核 (MANUAL)</div>
            <div class="kpi-value num">{{ stats.byRisk?.MANUAL || 0 }}</div>
            <div class="kpi-sub">转财务核验单据</div>
          </div>
        </div>

        <div class="dash-grid">
          <div class="sub-card">
            <h3>单据状态分布</h3>
            <div v-for="(count, code) in stats.byStatus" :key="code" class="bar-row">
              <span class="bar-label">{{ STATUS_META[code]?.label || code }}</span>
              <div class="bar-track">
                <div class="bar-fill" :style="{ width: pct(count, stats.totalClaims) }" />
              </div>
              <span class="bar-val num">{{ count }}</span>
            </div>
            <el-empty v-if="!Object.keys(stats.byStatus || {}).length" description="暂无数据" />
          </div>

          <div class="sub-card">
            <h3>风控规则命中排行 (R001-R014 & 动态规则)</h3>
            <div v-for="(count, code) in stats.byRule" :key="code" class="bar-row">
              <span class="bar-label">{{ code }} · {{ RULE_META[code]?.name || '动态规则' }}</span>
              <div class="bar-track">
                <div class="bar-fill warn" :style="{ width: pct(count, maxRuleHit) }" />
              </div>
              <span class="bar-val num">{{ count }}</span>
            </div>
            <el-empty v-if="!Object.keys(stats.byRule || {}).length" description="暂无规则命中" />
          </div>

          <div class="sub-card">
            <h3>本月部门预算执行监控（冻结 + 核销）</h3>
            <div v-for="b in stats.departmentBudgets || []" :key="b.departmentId" class="budget-row">
              <div class="budget-head">
                <span><b>{{ b.departmentName }}</b> ({{ b.budgetMonth }})</span>
                <span class="num">
                  已核销 ¥{{ formatMoney(b.spentAmount) }} · 冻结 ¥{{ formatMoney(b.frozenAmount) }} · 余 ¥{{ formatMoney(b.availableAmount) }}
                </span>
              </div>
              <el-progress
                :percentage="Math.min(100, Number((b.usagePercent || 0).toFixed(1)))"
                :status="b.usagePercent >= 100 ? 'exception' : b.usagePercent >= 75 ? 'warning' : ''"
              />
            </div>
          </div>

          <div class="sub-card">
            <h3>RabbitMQ 队列与死信监控</h3>
            <el-table :data="mqQueues" size="small">
              <el-table-column prop="name" label="队列名称" />
              <el-table-column prop="messages" label="堆积消息" width="90" align="right" />
              <el-table-column prop="consumers" label="消费者" width="80" align="right" />
              <el-table-column label="状态" width="80">
                <template #default="{ row }">
                  <el-tag size="small" :type="row.name === 'q.recognize.dlq' && row.messages > 0 ? 'danger' : row.available ? 'success' : 'info'">
                    {{ row.name === 'q.recognize.dlq' && row.messages > 0 ? '告警' : row.available ? '正常' : '离线' }}
                  </el-tag>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane label="风控规则与 SpEL 引擎" name="rules">
        <el-alert
          type="info"
          :closable="false"
          style="margin-bottom: 14px"
          title="R001–R003 与 R006 核心底线规则不可关闭；R011–R014 覆盖 AI 语义合规、视觉防伪、拆单避限与周末消费监控；下方支持 SpEL 沙箱动态扩展规则。"
        />
        <el-table :data="rules" stripe style="margin-bottom: 24px">
          <el-table-column prop="ruleCode" label="编码" width="85" />
          <el-table-column label="规则名称与说明" min-width="250">
            <template #default="{ row }">
              <div><b>{{ RULE_META[row.ruleCode]?.name || row.ruleCode }}</b></div>
              <div class="sub-text">{{ RULE_META[row.ruleCode]?.desc }}</div>
            </template>
          </el-table-column>
          <el-table-column label="阈值参数配置" min-width="250">
            <template #default="{ row }">
              <div v-if="row.ruleCode === 'R004'" class="param-line">
                <span>浮动上限比例：</span>
                <el-input-number v-model="row.manualRatio" :step="0.05" :min="0" :max="5" :precision="2" size="small" />
              </div>
              <div v-else-if="row.ruleCode === 'R005'" class="param-line">
                <span>开票相邻天数：</span>
                <el-input-number v-model="row.serialDays" :min="0" :max="60" size="small" />
              </div>
              <div v-else-if="row.ruleCode === 'R007'" class="param-line">
                <el-input-number v-model="row.frequentDays" :min="1" :max="90" size="small" style="width: 100px" />
                <span>天内超</span>
                <el-input-number v-model="row.frequentCount" :min="1" :max="100" size="small" style="width: 100px" />
                <span>次</span>
              </div>
              <div v-else-if="row.ruleCode === 'R008'" class="param-line">
                <span>大额阈值 (元)：</span>
                <el-input-number v-model="row.largeAmount" :step="500" :min="100" size="small" />
              </div>
              <div v-else-if="row.ruleCode === 'R009'" class="param-line">
                <span>最长有效天数：</span>
                <el-input-number v-model="row.maxInvoiceAgeDays" :min="30" :max="730" size="small" />
              </div>
              <span v-else class="sub-text">内置规则开关控制</span>
            </template>
          </el-table-column>
          <el-table-column label="启用" width="90">
            <template #default="{ row }">
              <el-switch v-model="row.enabled" :disabled="['R001', 'R002', 'R003', 'R006'].includes(row.ruleCode)" />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="100">
            <template #default="{ row }">
              <el-button type="primary" size="small" @click="saveRule(row)">保存</el-button>
            </template>
          </el-table-column>
        </el-table>

        <div class="section-title">
          <span>动态 SpEL 风控规则（沙箱表达式引擎）</span>
          <el-button type="primary" size="small" @click="openCustomRuleModal(null)">+ 新增动态规则</el-button>
        </div>
        <el-table :data="customRules" stripe>
          <el-table-column prop="ruleCode" label="编码" width="90" />
          <el-table-column prop="name" label="规则名称" width="160" />
          <el-table-column prop="expression" label="SpEL 表达式" min-width="260">
            <template #default="{ row }"><code class="code-pill">{{ row.expression }}</code></template>
          </el-table-column>
          <el-table-column label="动作" width="110">
            <template #default="{ row }">
              <el-tag size="small" :type="row.riskLevel === 'REJECT' ? 'danger' : 'warning'">{{ row.riskLevel }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="scoreWeight" label="风险分" width="80" />
          <el-table-column label="启用" width="80">
            <template #default="{ row }">
              <el-tag size="small" :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '是' : '否' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="140">
            <template #default="{ row }">
              <el-button link type="primary" @click="openCustomRuleModal(row)">编辑</el-button>
              <el-button link type="danger" @click="removeCustomRule(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="审批流编排" name="flows">
        <div class="section-title">
          <span>多级审批流策略（按优先级从小到大匹配）</span>
          <el-button type="primary" size="small" @click="openFlowModal(null)">+ 新增审批流策略</el-button>
        </div>
        <el-table :data="approvalFlows" stripe>
          <el-table-column prop="priority" label="优先级" width="80" />
          <el-table-column prop="name" label="策略名称" min-width="180" />
          <el-table-column label="适用部门" width="120">
            <template #default="{ row }">{{ deptName(row.departmentId) }}</template>
          </el-table-column>
          <el-table-column label="适用费用类型" width="130">
            <template #default="{ row }">{{ typeName(row.expenseTypeId) }}</template>
          </el-table-column>
          <el-table-column label="最低金额阈值" width="130" align="right">
            <template #default="{ row }"><span class="num">¥ {{ formatMoney(row.minAmount) }}</span></template>
          </el-table-column>
          <el-table-column label="强制财务核验" width="120">
            <template #default="{ row }">
              <el-tag size="small" :type="row.requireFinanceReview ? 'warning' : 'info'">
                {{ row.requireFinanceReview ? '必审' : '按风控' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="需总监二级复核" width="130">
            <template #default="{ row }">
              <el-tag size="small" :type="row.requireDirector ? 'primary' : 'info'">
                {{ row.requireDirector ? '二级复核' : '一级即可' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="130">
            <template #default="{ row }">
              <el-button link type="primary" @click="openFlowModal(row)">编辑</el-button>
              <el-button link type="danger" @click="removeFlow(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="费用类型与部门预算" name="types">
        <div class="dash-grid">
          <div class="sub-card">
            <h3>费用类型与标准限额</h3>
            <div v-for="type in expenseTypes" :key="type.id" class="inline-row">
              <el-input v-model="type.name" style="width: 120px" />
              <el-input-number v-model="type.limitAmount" :min="1" :precision="2" size="small" />
              <el-switch v-model="type.enabled" />
              <el-button size="small" type="primary" @click="saveType(type)">保存</el-button>
            </div>
            <div class="inline-row" style="margin-top: 14px; padding-top: 12px; border-top: 1px dashed var(--border-color)">
              <el-input v-model="newType.name" placeholder="新增类型名称" style="width: 120px" />
              <el-input-number v-model="newType.limitAmount" :min="1" :precision="2" size="small" />
              <el-button size="small" type="success" @click="addType">新增类型</el-button>
            </div>
          </div>

          <div class="sub-card">
            <h3>部门月度预算配置（{{ budgetMonth }}）</h3>
            <div v-for="b in budgets" :key="b.departmentId" class="inline-row">
              <span style="width: 80px; font-weight: 500">{{ b.departmentName }}</span>
              <el-input-number v-model="b.monthlyLimit" :min="0" :step="5000" :precision="2" size="small" />
              <span class="sub-text num">
                已核销 ¥{{ formatMoney(b.spentAmount) }} · 冻结 ¥{{ formatMoney(b.frozenAmount) }}
              </span>
              <el-button size="small" type="primary" @click="saveDeptBudget(b)">保存</el-button>
            </div>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane label="企业抬头设置" name="company">
        <el-form label-width="120px" style="max-width: 480px">
          <el-form-item label="公司名称"><el-input v-model="company.companyName" /></el-form-item>
          <el-form-item label="报销购方抬头"><el-input v-model="company.buyerName" /></el-form-item>
          <el-form-item label="纳税人识别号"><el-input v-model="company.buyerTaxNo" /></el-form-item>
          <el-form-item>
            <el-button type="primary" @click="saveCompany">保存企业配置</el-button>
          </el-form-item>
        </el-form>
      </el-tab-pane>

      <el-tab-pane label="账号与组织架构" name="users">
        <el-table :data="users" stripe style="margin-bottom: 20px">
          <el-table-column prop="username" label="用户名" width="130" />
          <el-table-column prop="displayName" label="姓名" width="120" />
          <el-table-column label="角色" width="130">
            <template #default="{ row }">{{ ROLE_META[row.role] || row.role }}</template>
          </el-table-column>
          <el-table-column prop="departmentName" label="所属部门" width="120" />
          <el-table-column label="直属主管" width="120">
            <template #default="{ row }">{{ row.managerName || '—' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-switch v-model="row.enabled" @change="(val) => toggleUser(row, val)" />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="130">
            <template #default="{ row }">
              <el-button link type="warning" @click="doResetPwd(row)">重置密码</el-button>
            </template>
          </el-table-column>
        </el-table>

        <div class="sub-card" style="max-width: 520px">
          <h3>新建企业账号</h3>
          <el-form label-width="90px" size="small">
            <el-form-item label="用户名"><el-input v-model="draft.username" /></el-form-item>
            <el-form-item label="姓名"><el-input v-model="draft.displayName" /></el-form-item>
            <el-form-item label="角色">
              <el-select v-model="draft.role" style="width: 100%">
                <el-option label="员工" value="EMPLOYEE" />
                <el-option label="主管 / 总监" value="MANAGER" />
                <el-option label="财务" value="FINANCE" />
                <el-option label="管理员" value="ADMIN" />
              </el-select>
            </el-form-item>
            <el-form-item label="部门">
              <el-select v-model="draft.departmentId" style="width: 100%">
                <el-option v-for="d in departments" :key="d.id" :label="d.name" :value="d.id" />
              </el-select>
            </el-form-item>
            <el-form-item v-if="draft.role === 'EMPLOYEE' || draft.role === 'MANAGER'" label="直属主管">
              <el-select v-model="draft.managerId" clearable placeholder="顶级主管可不选" style="width: 100%">
                <el-option v-for="m in managers" :key="m.id" :label="m.displayName" :value="m.id" />
              </el-select>
            </el-form-item>
            <el-form-item>
              <el-button type="primary" @click="addUser">创建账号（初始密码 Test123456）</el-button>
            </el-form-item>
          </el-form>
        </div>
      </el-tab-pane>

      <el-tab-pane label="消息可靠性 (Outbox & DLQ)" name="reliability">
        <div class="section-title">
          <span>RabbitMQ 死信队列（q.recognize.dlq · {{ dlqMessages.length }} 条待处理）</span>
          <div style="display: flex; gap: 8px">
            <el-button size="small" @click="loadReliability">刷新</el-button>
            <el-button size="small" type="primary" :disabled="dlqMessages.length === 0" @click="doReplayDlq">
              重放全部死信
            </el-button>
            <el-button size="small" type="danger" plain :disabled="dlqMessages.length === 0" @click="doPurgeDlq">
              清空死信队列
            </el-button>
          </div>
        </div>
        <el-table v-if="dlqMessages.length > 0" :data="dlqMessages" size="small" style="margin-bottom: 24px">
          <el-table-column prop="claimId" label="报销单ID" width="100" />
          <el-table-column prop="originRoutingKey" label="原路由键" width="130" />
          <el-table-column prop="exceptionMessage" label="异常原因" min-width="240" show-overflow-tooltip />
          <el-table-column prop="payload" label="原始消息体" min-width="240" show-overflow-tooltip />
        </el-table>
        <el-empty v-else description="死信队列健康，当前无堆积死信消息" style="margin-bottom: 18px" />

        <div class="section-title">
          <span>本地消息表 Outbox 事件投递监控（最近 50 条）</span>
        </div>
        <el-table :data="outboxEvents" size="small" stripe>
          <el-table-column prop="id" label="ID" width="70" />
          <el-table-column prop="aggregateId" label="单据ID" width="85" />
          <el-table-column prop="routingKey" label="路由键" width="140" />
          <el-table-column label="投递状态" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'SENT' ? 'success' : row.status === 'FAILED' ? 'danger' : 'warning'">
                {{ row.status }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="retryCount" label="重试次数" width="85" />
          <el-table-column prop="lastError" label="最近错误" min-width="180" show-overflow-tooltip />
          <el-table-column label="创建时间" width="165">
            <template #default="{ row }"><span class="num">{{ formatDateTime(row.createdAt) }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="90">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :disabled="row.status === 'SENT'"
                @click="doRetryOutbox(row)"
              >
                {{ row.status === 'SENT' ? '已投递' : '重投' }}
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="系统审计日志 (MongoDB)" name="audit">
        <el-table :data="auditLogs" stripe>
          <el-table-column label="时间" width="175">
            <template #default="{ row }"><span class="num">{{ formatDateTime(row.createdAt) }}</span></template>
          </el-table-column>
          <el-table-column prop="operatorName" label="操作人" width="110" />
          <el-table-column prop="module" label="模块" width="120" />
          <el-table-column prop="action" label="动作" width="170" />
          <el-table-column prop="summary" label="变更说明" min-width="220" />
          <el-table-column prop="traceId" label="TraceId" width="160" />
          <el-table-column label="快照" type="expand">
            <template #default="{ row }">
              <pre class="json-pre">{{ JSON.stringify({ before: row.beforeSnapshot, after: row.afterSnapshot }, null, 2) }}</pre>
            </template>
          </el-table-column>
        </el-table>
        <div v-if="auditTotal > 0" class="pager">
          <el-pagination
            v-model:current-page="auditPage"
            :page-size="15"
            layout="total, prev, pager, next"
            :total="auditTotal"
            @current-change="loadAuditLogs"
          />
        </div>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="customRuleDialog" :title="customRuleEditingId ? '编辑动态规则' : '新增 SpEL 动态风控规则'" width="620px">
      <el-form label-width="105px" size="small">
        <el-form-item v-if="!customRuleEditingId" label="AI 辅助生成">
          <div style="display: flex; gap: 8px; width: 100%">
            <el-input
              v-model="aiRulePrompt"
              placeholder="用中文描述风控需求，如：办公类目超过800元且多张发票转人工"
            />
            <el-button type="primary" plain :loading="aiRuleLoading" @click="doAiGenerateRule">
              AI 生成表达式
            </el-button>
          </div>
        </el-form-item>
        <el-form-item label="规则编码">
          <el-input v-model="customRuleForm.ruleCode" :disabled="Boolean(customRuleEditingId)" placeholder="如 C003" />
        </el-form-item>
        <el-form-item label="规则名称"><el-input v-model="customRuleForm.name" /></el-form-item>
        <el-form-item label="SpEL 表达式">
          <el-input
            v-model="customRuleForm.expression"
            type="textarea"
            :rows="2"
            placeholder="可用变量: #claimAmount, #expenseTypeName, #reason, #invoiceCount, #maxInvoiceTotal, #sellerNames"
          />
        </el-form-item>
        <el-form-item label="在线试跑验证">
          <div style="display: flex; gap: 8px; width: 100%; align-items: center; flex-wrap: wrap">
            <el-input-number v-model="testSample.claimAmount" :min="0" placeholder="金额" />
            <el-input v-model="testSample.reason" placeholder="测试事由" style="flex: 1" />
            <el-button @click="runSpelTest">测试表达式</el-button>
            <el-tag v-if="spelTestResult !== null" :type="spelTestResult ? 'warning' : 'success'">
              {{ spelTestResult ? '命中规则' : '未命中' }}
            </el-tag>
          </div>
        </el-form-item>
        <el-form-item label="风险等级">
          <el-select v-model="customRuleForm.riskLevel">
            <el-option label="MANUAL（转人工）" value="MANUAL" />
            <el-option label="REJECT（自动驳回）" value="REJECT" />
          </el-select>
        </el-form-item>
        <el-form-item label="风险分权重"><el-input-number v-model="customRuleForm.scoreWeight" :min="0" :max="100" /></el-form-item>
        <el-form-item label="命中提示模板"><el-input v-model="customRuleForm.messageTemplate" /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="customRuleForm.enabled" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="customRuleDialog = false">取消</el-button>
        <el-button type="primary" @click="submitCustomRule">保存规则</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="flowDialog" :title="flowEditingId ? '编辑审批流策略' : '新增审批流策略'" width="520px">
      <el-form label-width="115px" size="small">
        <el-form-item label="策略名称"><el-input v-model="flowForm.name" /></el-form-item>
        <el-form-item label="适用部门">
          <el-select v-model="flowForm.departmentId" clearable placeholder="全部部门" style="width: 100%">
            <el-option v-for="d in departments" :key="d.id" :label="d.name" :value="d.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="适用费用类型">
          <el-select v-model="flowForm.expenseTypeId" clearable placeholder="全部类型" style="width: 100%">
            <el-option v-for="t in expenseTypes" :key="t.id" :label="t.name" :value="t.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="最低金额阈值"><el-input-number v-model="flowForm.minAmount" :min="0" :step="100" /></el-form-item>
        <el-form-item label="优先级"><el-input-number v-model="flowForm.priority" :min="1" :max="999" /></el-form-item>
        <el-form-item label="强制财务核验"><el-switch v-model="flowForm.requireFinanceReview" /></el-form-item>
        <el-form-item label="需总监二级复核"><el-switch v-model="flowForm.requireDirector" /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="flowForm.enabled" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="flowDialog = false">取消</el-button>
        <el-button type="primary" @click="submitFlow">保存策略</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="aiReportDialog" title="AI 企业费控与风控月度分析简报" width="660px">
      <div v-if="aiReportData" class="report-wrap">
        <div class="report-meta">
          <el-tag size="small" type="success">模型：{{ aiReportData.model }}</el-tag>
          <span class="sub-text num">生成于 {{ formatDateTime(aiReportData.generatedAt) }}</span>
        </div>
        <pre class="report-body">{{ aiReportData.report }}</pre>
      </div>
      <template #footer>
        <el-button type="primary" @click="aiReportDialog = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  adminApprovalFlows,
  adminAuditLogs,
  adminBudgets,
  adminCompany,
  adminCustomRules,
  adminDlq,
  adminExpenseTypes,
  adminMqStatus,
  adminOutbox,
  adminRules,
  adminStats,
  aiGenerateCustomRule,
  aiMonthlyReport,
  createApprovalFlow,
  createCustomRule,
  createExpenseType,
  createUser,
  deleteApprovalFlow,
  deleteCustomRule,
  listDepartments,
  listUsers,
  purgeDlq,
  replayDlq,
  resetUserPassword,
  retryOutbox,
  saveBudget,
  saveCompany as saveCompanyApi,
  saveExpenseType,
  saveRule as saveRuleApi,
  seedDemoData,
  testCustomRule,
  updateApprovalFlow,
  updateCustomRule,
  updateUserStatus
} from '../api'
import { formatDateTime, formatMoney, ROLE_META, RULE_META, STATUS_META } from '../utils/format'

const tab = ref('dashboard')
const stats = reactive({
  byStatus: {},
  byRisk: {},
  byRule: {},
  departmentBudgets: [],
  totalClaims: 0,
  totalApprovedAmount: 0
})
const mqQueues = ref([])
const company = reactive({ companyName: '', buyerName: '', buyerTaxNo: '' })
const expenseTypes = ref([])
const newType = reactive({ name: '', limitAmount: 500 })
const rules = ref([])
const customRules = ref([])
const approvalFlows = ref([])
const outboxEvents = ref([])
const dlqMessages = ref([])
const budgets = ref([])
const budgetMonth = ref('')
const users = ref([])
const departments = ref([])
const draft = reactive({ username: '', displayName: '', role: 'EMPLOYEE', departmentId: null, managerId: null })
const auditLogs = ref([])
const auditTotal = ref(0)
const auditPage = ref(1)

const customRuleDialog = ref(false)
const customRuleEditingId = ref(null)
const customRuleForm = reactive({
  ruleCode: '',
  name: '',
  expression: '#claimAmount >= 1000',
  riskLevel: 'MANUAL',
  messageTemplate: '',
  scoreWeight: 20,
  enabled: true
})
const testSample = reactive({ claimAmount: 1800, reason: '购买烟酒礼盒', invoiceCount: 3 })
const spelTestResult = ref(null)
const aiRulePrompt = ref('')
const aiRuleLoading = ref(false)
const aiReportDialog = ref(false)
const aiReportLoading = ref(false)
const aiReportData = ref(null)
const seedingDemo = ref(false)

const flowDialog = ref(false)
const flowEditingId = ref(null)
const flowForm = reactive({
  name: '',
  departmentId: null,
  expenseTypeId: null,
  minAmount: 0,
  requireDirector: false,
  requireFinanceReview: false,
  priority: 50,
  enabled: true
})

const managers = computed(() => users.value.filter((u) => u.role === 'MANAGER'))
const maxRuleHit = computed(() => Math.max(1, ...Object.values(stats.byRule || {})))

function pct(val, max) {
  if (!max || max <= 0) return '0%'
  return `${Math.min(100, Math.round((Number(val) / Number(max)) * 100))}%`
}

function deptName(id) {
  if (!id) return '全部部门'
  return departments.value.find((d) => d.id === id)?.name || `部门#${id}`
}

function typeName(id) {
  if (!id) return '全部类型'
  return expenseTypes.value.find((t) => t.id === id)?.name || `类型#${id}`
}

async function reload() {
  const [sRes, cRes, tRes, rRes, crRes, flRes, uRes, dRes, bRes, mqRes] = await Promise.all([
    adminStats(),
    adminCompany(),
    adminExpenseTypes(),
    adminRules(),
    adminCustomRules(),
    adminApprovalFlows(),
    listUsers(),
    listDepartments(),
    adminBudgets(),
    adminMqStatus()
  ])
  Object.assign(stats, sRes.data.data)
  Object.assign(company, cRes.data.data)
  expenseTypes.value = (tRes.data.data || []).map((t) => ({ ...t, limitAmount: Number(t.limitAmount) }))
  rules.value = (rRes.data.data || []).map((r) => ({
    ...r,
    manualRatio: r.manualRatio !== null ? Number(r.manualRatio) : null,
    largeAmount: r.largeAmount !== null ? Number(r.largeAmount) : null
  }))
  customRules.value = crRes.data.data || []
  approvalFlows.value = flRes.data.data || []
  users.value = uRes.data.data || []
  departments.value = dRes.data.data || []
  budgets.value = (bRes.data.data || []).map((b) => ({ ...b, monthlyLimit: Number(b.monthlyLimit) }))
  budgetMonth.value = budgets.value[0]?.budgetMonth || ''
  mqQueues.value = mqRes.data.data || []
}

async function loadAuditLogs() {
  const res = await adminAuditLogs({ page: auditPage.value - 1, size: 15 })
  auditLogs.value = res.data.data.items || []
  auditTotal.value = res.data.data.total || 0
}

async function loadReliability() {
  const [oRes, dRes] = await Promise.all([adminOutbox(), adminDlq()])
  outboxEvents.value = oRes.data.data || []
  dlqMessages.value = dRes.data.data || []
}

function onTab(name) {
  if (name === 'audit') loadAuditLogs()
  if (name === 'dashboard') reload()
  if (name === 'reliability') loadReliability()
}

function openCustomRuleModal(row) {
  spelTestResult.value = null
  if (row) {
    customRuleEditingId.value = row.id
    Object.assign(customRuleForm, row)
  } else {
    customRuleEditingId.value = null
    Object.assign(customRuleForm, {
      ruleCode: '',
      name: '',
      expression: '#claimAmount >= 1000',
      riskLevel: 'MANUAL',
      messageTemplate: '',
      scoreWeight: 20,
      enabled: true
    })
  }
  customRuleDialog.value = true
}

async function runSpelTest() {
  try {
    const res = await testCustomRule({
      expression: customRuleForm.expression,
      claimAmount: testSample.claimAmount,
      reason: testSample.reason,
      invoiceCount: testSample.invoiceCount
    })
    spelTestResult.value = res.data.data.matched
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '表达式有误')
  }
}

async function doAiGenerateRule() {
  if (!aiRulePrompt.value.trim()) {
    ElMessage.warning('请先输入中文风控规则描述')
    return
  }
  aiRuleLoading.value = true
  try {
    const res = await aiGenerateCustomRule(aiRulePrompt.value.trim())
    Object.assign(customRuleForm, res.data.data)
    spelTestResult.value = null
    ElMessage.success('已生成 SpEL 规则并填入表单，可点击「测试表达式」验证')
  } catch (err) {
    ElMessage.error(err.response?.data?.message || 'AI 生成失败')
  } finally {
    aiRuleLoading.value = false
  }
}

async function openAiReport() {
  aiReportLoading.value = true
  try {
    const res = await aiMonthlyReport()
    aiReportData.value = res.data.data
    aiReportDialog.value = true
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '生成 AI 月报失败')
  } finally {
    aiReportLoading.value = false
  }
}

async function doSeedDemo() {
  seedingDemo.value = true
  try {
    const res = await seedDemoData()
    const d = res.data.data
    ElMessage.success(`填充完成：新增部门 ${d.createdDepartments} 个，账号 ${d.createdUsers} 个，报销单 ${d.createdClaims} 笔`)
    await reload()
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '填充演示数据失败')
  } finally {
    seedingDemo.value = false
  }
}

async function submitCustomRule() {
  try {
    if (customRuleEditingId.value) {
      await updateCustomRule(customRuleEditingId.value, customRuleForm)
    } else {
      await createCustomRule(customRuleForm)
    }
    ElMessage.success('动态规则已保存')
    customRuleDialog.value = false
    customRules.value = (await adminCustomRules()).data.data || []
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '保存失败')
  }
}

async function removeCustomRule(row) {
  await deleteCustomRule(row.id)
  ElMessage.success('已删除动态规则')
  customRules.value = (await adminCustomRules()).data.data || []
}

function openFlowModal(row) {
  if (row) {
    flowEditingId.value = row.id
    Object.assign(flowForm, { ...row, minAmount: Number(row.minAmount) })
  } else {
    flowEditingId.value = null
    Object.assign(flowForm, {
      name: '',
      departmentId: null,
      expenseTypeId: null,
      minAmount: 0,
      requireDirector: false,
      requireFinanceReview: false,
      priority: 50,
      enabled: true
    })
  }
  flowDialog.value = true
}

async function submitFlow() {
  try {
    if (flowEditingId.value) {
      await updateApprovalFlow(flowEditingId.value, flowForm)
    } else {
      await createApprovalFlow(flowForm)
    }
    ElMessage.success('审批流策略已保存')
    flowDialog.value = false
    approvalFlows.value = (await adminApprovalFlows()).data.data || []
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '保存失败')
  }
}

async function removeFlow(row) {
  await deleteApprovalFlow(row.id)
  ElMessage.success('已删除审批流策略')
  approvalFlows.value = (await adminApprovalFlows()).data.data || []
}

async function doRetryOutbox(row) {
  await retryOutbox(row.id)
  ElMessage.success('已触发 Outbox 事件重投')
  await loadReliability()
}

async function doReplayDlq() {
  const res = await replayDlq()
  ElMessage.success(`已重放 ${res.data.data.replayed} 条死信消息`)
  await loadReliability()
}

async function doPurgeDlq() {
  await purgeDlq()
  ElMessage.success('已清空死信队列')
  await loadReliability()
}

async function saveCompany() {
  try {
    await saveCompanyApi(company)
    ElMessage.success('企业抬头配置已保存并刷新缓存')
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '保存失败')
  }
}

async function saveType(type) {
  try {
    await saveExpenseType(type.id, type)
    ElMessage.success('费用类型已保存')
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '保存失败')
  }
}

async function addType() {
  if (!newType.name.trim()) {
    ElMessage.warning('请输入费用类型名称')
    return
  }
  try {
    await createExpenseType({ name: newType.name.trim(), limitAmount: newType.limitAmount, enabled: true })
    newType.name = ''
    ElMessage.success('已新增费用类型')
    expenseTypes.value = (await adminExpenseTypes()).data.data.map((t) => ({ ...t, limitAmount: Number(t.limitAmount) }))
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '新增失败')
  }
}

async function saveDeptBudget(b) {
  try {
    await saveBudget({ departmentId: b.departmentId, budgetMonth: b.budgetMonth, monthlyLimit: b.monthlyLimit })
    ElMessage.success(`${b.departmentName} 预算已更新`)
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '保存失败')
  }
}

async function saveRule(rule) {
  try {
    await saveRuleApi(rule.ruleCode, rule)
    ElMessage.success(`规则 ${rule.ruleCode} 已生效`)
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '保存失败')
  }
}

async function addUser() {
  if (!draft.username || !draft.displayName || !draft.departmentId) {
    ElMessage.warning('请完整填写用户名、姓名和部门')
    return
  }
  if (draft.role === 'EMPLOYEE' && !draft.managerId) {
    ElMessage.warning('员工必须选择直属主管')
    return
  }
  try {
    await createUser({
      username: draft.username,
      displayName: draft.displayName,
      role: draft.role,
      departmentId: draft.departmentId,
      managerId: draft.role === 'FINANCE' || draft.role === 'ADMIN' ? null : draft.managerId
    })
    draft.username = ''
    draft.displayName = ''
    ElMessage.success('账号已创建，初始密码 Test123456')
    users.value = (await listUsers()).data.data || []
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '创建失败')
  }
}

async function toggleUser(row, enabled) {
  try {
    await updateUserStatus(row.id, enabled)
    ElMessage.success(`账号 ${row.username} 已${enabled ? '启用' : '停用'}`)
  } catch (err) {
    row.enabled = !enabled
    ElMessage.error(err.response?.data?.message || '操作失败')
  }
}

async function doResetPwd(row) {
  try {
    await resetUserPassword(row.id)
    ElMessage.success(`账号 ${row.username} 密码已重置为 Test123456`)
  } catch (err) {
    ElMessage.error(err.response?.data?.message || '重置失败')
  }
}

onMounted(reload)
</script>

<style scoped>
.dash-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-bottom: 14px;
}

.report-wrap {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.report-meta {
  display: flex;
  align-items: center;
  gap: 12px;
}

.report-body {
  white-space: pre-wrap;
  word-break: break-word;
  background: #f8fafc;
  border: 1px solid var(--border-color);
  border-radius: 10px;
  padding: 16px;
  font-family: inherit;
  font-size: 13.5px;
  line-height: 1.7;
  margin: 0;
}

.dash-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px;
}

.sub-card {
  border: 1px solid var(--border-color);
  border-radius: 10px;
  padding: 16px 18px;
  background: #ffffff;
}

.sub-card h3 {
  margin: 0 0 14px;
  font-size: 15px;
  font-weight: 600;
}

.bar-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
  font-size: 13px;
}

.bar-label {
  width: 195px;
  color: var(--text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.bar-track {
  flex: 1;
  height: 8px;
  background: #f1f5f9;
  border-radius: 999px;
  overflow: hidden;
}

.bar-fill {
  height: 100%;
  background: #2563eb;
  border-radius: 999px;
}

.bar-fill.warn {
  background: #f59e0b;
}

.bar-val {
  width: 36px;
  text-align: right;
  font-weight: 600;
}

.budget-row {
  margin-bottom: 12px;
}

.budget-head {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  margin-bottom: 4px;
  gap: 8px;
  flex-wrap: wrap;
}

.param-line,
.inline-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.inline-row {
  margin-bottom: 10px;
}

.code-pill {
  background: #f1f5f9;
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 12px;
  color: #0f172a;
}

.sub-text {
  font-size: 12px;
  color: var(--text-muted);
}

.json-pre {
  background: #0f172a;
  color: #e2e8f0;
  padding: 12px;
  border-radius: 8px;
  font-size: 12px;
  margin: 0;
  overflow-x: auto;
}

.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 14px;
}

@media (max-width: 1000px) {
  .dash-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-bottom: 14px;
}

.report-wrap {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.report-meta {
  display: flex;
  align-items: center;
  gap: 12px;
}

.report-body {
  white-space: pre-wrap;
  word-break: break-word;
  background: #f8fafc;
  border: 1px solid var(--border-color);
  border-radius: 10px;
  padding: 16px;
  font-family: inherit;
  font-size: 13.5px;
  line-height: 1.7;
  margin: 0;
}

.dash-grid {
    grid-template-columns: 1fr;
  }
}
</style>
