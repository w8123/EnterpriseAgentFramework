// 平台管理员篇的截图。
import { loginReachai, openReachai, settle } from './helpers.mjs'

export const adminShots = [
  {
    name: 'admin-login',
    title: '管理台登录页',
    fresh: true,
    async run({ page, env }) {
      await page.goto(`${env.reachai}/login`)
      await settle(page, 1500)
    },
  },
  {
    name: 'admin-exploration-notice',
    title: '首次登录的探索站提示',
    fresh: true,
    async run({ page, env }) {
      await loginReachai(page, env, env.reachaiAdmin, { keepNotice: true })
    },
  },
  {
    name: 'admin-getting-started',
    title: '开始使用：接入路线和系统体检',
    fresh: true,
    async run({ page, env }) {
      await openReachai(page, env, '/getting-started')
    },
  },
]

/** 以下截图在一键体验初始化完成后拍。 */
async function asAdmin(context) {
  await context.addInitScript(() => {
    try {
      for (let id = 1; id <= 5; id++) localStorage.setItem(`reachai.sidebar.workspace.user.${id}`, 'admin')
    } catch { /* 隐私模式下忽略 */ }
  })
}

adminShots.push(
  {
    name: 'admin-sandbox',
    title: '沙箱管理与运行环境',
    async run({ page, context, env }) {
      await asAdmin(context)
      await openReachai(page, env, '/sandbox')
      await page.getByRole('heading', { name: '沙箱管理', exact: true }).first().waitFor()
      await page.getByText('运行概览', { exact: true }).first().waitFor()
    },
  },
  {
    name: 'admin-getting-started-done',
    title: '开始使用：五步完成后的样子和系统体检',
    async run({ page, context, env }) {
      await asAdmin(context)
      await openReachai(page, env, '/getting-started')
    },
  },
  {
    name: 'admin-accounts',
    title: '组织与人员 · 人员目录',
    async run({ page, context, env }) {
      await asAdmin(context)
      await openReachai(page, env, '/settings/platform-users')
      await page.getByRole('tab', { name: /人员目录/ }).waitFor()
      await settle(page, 1500)
    },
  },
  {
    name: 'admin-roles',
    title: '角色与授权 · 角色权限矩阵',
    async run({ page, context, env }) {
      await asAdmin(context)
      await openReachai(page, env, '/settings/access-roles')
      await page.getByRole('tab', { name: '角色权限矩阵' }).waitFor()
      await settle(page, 1500)
    },
  },
  {
    name: 'admin-auth-providers',
    title: '认证源配置',
    async run({ page, context, env }) {
      await asAdmin(context)
      await openReachai(page, env, '/settings/auth-providers')
    },
  },
)
