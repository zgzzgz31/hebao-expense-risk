import { createRouter, createWebHistory } from 'vue-router'
import AppLayout from '../components/AppLayout.vue'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/login', component: () => import('../views/LoginView.vue'), meta: { public: true, title: '登录' } },
    {
      path: '/',
      component: AppLayout,
      redirect: '/claims',
      children: [
        { path: 'dashboard', component: () => import('../views/DashboardView.vue'), meta: { title: '经营与风控驾驶舱', roles: ['ADMIN', 'FINANCE', 'MANAGER'] } },
        { path: 'claims', component: () => import('../views/ClaimListView.vue'), meta: { title: '报销中心' } },
        { path: 'claims/new', component: () => import('../views/NewClaimView.vue'), meta: { title: '新建报销' } },
        { path: 'claims/:id', component: () => import('../views/ClaimDetailView.vue'), meta: { title: '报销单详情与风控审计' } },
        { path: 'wallet', component: () => import('../views/WalletView.vue'), meta: { title: '我的电子票夹' } },
        { path: 'finance', component: () => import('../views/FinanceQueueView.vue'), meta: { title: '财务审核与批量打款台', roles: ['FINANCE'] } },
        { path: 'approvals', component: () => import('../views/ApprovalQueueView.vue'), meta: { title: '审批工作台', roles: ['MANAGER'] } },
        { path: 'admin', component: () => import('../views/AdminView.vue'), meta: { title: '风控与管理中心', roles: ['ADMIN'] } },
        { path: 'notices', component: () => import('../views/NoticeView.vue'), meta: { title: '消息通知中心' } }
      ]
    }
  ]
})

router.beforeEach((to) => {
  if (to.meta.public) {
    return true
  }
  const token = localStorage.getItem('token')
  if (!token) {
    return { path: '/login' }
  }
  const role = localStorage.getItem('role') || ''
  if (to.meta.roles && !to.meta.roles.includes(role)) {
    return { path: '/claims' }
  }
  return true
})

export default router
