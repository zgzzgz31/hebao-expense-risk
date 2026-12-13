<template>
  <div class="login-page">
    <div class="login-left">
      <div class="hero-badge">Enterprise Expense & Risk Control</div>
      <h1>企业智能报销与风控审核平台</h1>
      <p class="hero-desc">
        基于 Java 21 虚拟线程、DeepSeek 多模态混合识票、14 维实时风控与 SpEL 沙箱、Outbox + RabbitMQ 削峰及全链路审计构建的企业级智能费控平台。
      </p>
      <div class="feature-grid">
        <div class="feature-item">
          <div class="feature-title">混合识票预填单与电子票夹</div>
          <div class="feature-sub">支持数电票 PDF 零成本直提与 DeepSeek 多模态识图，SHA-256 缓存免重扣费，随手入票夹一键报销</div>
        </div>
        <div class="feature-item">
          <div class="feature-title">R001–R014 反舞弊矩阵 + SpEL 动态引擎</div>
          <div class="feature-sub">覆盖查重、抬头税号、缺票、超标、连号、AI 语义合规、视觉防伪篡改、拆单避限及员工-销方关联图谱</div>
        </div>
        <div class="feature-item">
          <div class="feature-title">AI 审单副驾驶与银企批量打款归档</div>
          <div class="feature-sub">结合历史均额与部门预算输出 AI 研判建议，支持多级审批、批量付款批次、银行代发 CSV 与 PDF 归档凭证</div>
        </div>
      </div>
    </div>

    <div class="login-right">
      <div class="login-card">
        <h2>欢迎登录</h2>
        <p class="sub-title">请使用企业账号登录工作台</p>

        <el-form label-position="top" @submit.prevent="submit">
          <el-form-item label="用户名">
            <el-input v-model="username" size="large" placeholder="请输入用户名" autocomplete="username" />
          </el-form-item>
          <el-form-item label="登录密码">
            <el-input
              v-model="password"
              size="large"
              type="password"
              show-password
              placeholder="请输入密码"
              autocomplete="current-password"
            />
          </el-form-item>

          <el-button type="primary" size="large" native-type="submit" :loading="loading" class="submit-btn">
            登录进入平台
          </el-button>
        </el-form>

        <p v-if="error" class="error">{{ error }}</p>

        <div class="quick-box">
          <div class="quick-label">体验账号快捷填入（默认密码 Test123456）：</div>
          <div class="quick-btns">
            <el-button size="small" @click="fill('employee')">员工 employee</el-button>
            <el-button size="small" @click="fill('manager')">主管 manager</el-button>
            <el-button size="small" @click="fill('director')">总监 director</el-button>
            <el-button size="small" @click="fill('finance')">财务 finance</el-button>
            <el-button size="small" @click="fill('admin')">管理员 admin</el-button>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '../stores/auth'

const router = useRouter()
const auth = useAuthStore()

const username = ref('')
const password = ref('')
const loading = ref(false)
const error = ref('')

function fill(account) {
  username.value = account
  password.value = 'Test123456'
  error.value = ''
}

async function submit() {
  error.value = ''
  if (!username.value.trim() || !password.value) {
    error.value = '请输入用户名和密码'
    return
  }
  loading.value = true
  try {
    const data = await auth.login(username.value.trim(), password.value)
    if (data.role === 'FINANCE') {
      await router.push('/finance')
    } else if (data.role === 'ADMIN') {
      await router.push('/dashboard')
    } else {
      await router.push('/claims')
    }
  } catch (exception) {
    const data = exception.response?.data
    error.value = (data && data.message) || (typeof data === 'string' ? data : '') || '登录失败'
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.login-page {
  min-height: 100vh;
  display: grid;
  grid-template-columns: 1.15fr 1fr;
  background: #f8fafc;
}

.login-left {
  background: linear-gradient(155deg, #0f172a 0%, #1e293b 65%, #1d4ed8 100%);
  color: #f8fafc;
  padding: 64px 56px;
  display: flex;
  flex-direction: column;
  justify-content: center;
}

.hero-badge {
  display: inline-block;
  align-self: flex-start;
  padding: 4px 12px;
  border-radius: 999px;
  background: rgba(96, 165, 250, 0.16);
  border: 1px solid rgba(96, 165, 250, 0.35);
  color: #93c5fd;
  font-size: 12px;
  font-weight: 600;
  margin-bottom: 18px;
}

.login-left h1 {
  font-size: 32px;
  line-height: 1.25;
  margin: 0 0 14px;
}

.hero-desc {
  color: #cbd5e1;
  font-size: 15px;
  line-height: 1.7;
  max-width: 520px;
  margin: 0 0 36px;
}

.feature-grid {
  display: flex;
  flex-direction: column;
  gap: 16px;
  max-width: 520px;
}

.feature-item {
  background: rgba(255, 255, 255, 0.06);
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 12px;
  padding: 16px 18px;
}

.feature-title {
  font-size: 14px;
  font-weight: 600;
  color: #ffffff;
  margin-bottom: 4px;
}

.feature-sub {
  font-size: 13px;
  color: #94a3b8;
  line-height: 1.5;
}

.login-right {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 40px 24px;
}

.login-card {
  width: 100%;
  max-width: 420px;
  background: #ffffff;
  border: 1px solid var(--border-color);
  border-radius: 16px;
  padding: 36px 32px;
  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.06);
}

.login-card h2 {
  margin: 0 0 6px;
  font-size: 22px;
}

.sub-title {
  margin: 0 0 24px;
  font-size: 13px;
  color: var(--text-muted);
}

.submit-btn {
  width: 100%;
  margin-top: 8px;
}

.error {
  color: #dc2626;
  font-size: 13px;
  margin: 12px 0 0;
}

.quick-box {
  margin-top: 24px;
  padding-top: 18px;
  border-top: 1px dashed var(--border-color);
}

.quick-label {
  font-size: 12px;
  color: var(--text-muted);
  margin-bottom: 10px;
}

.quick-btns {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

@media (max-width: 900px) {
  .login-page {
    grid-template-columns: 1fr;
  }
  .login-left {
    display: none;
  }
}
</style>
