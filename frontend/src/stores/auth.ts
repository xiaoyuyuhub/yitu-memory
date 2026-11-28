import { shallowRef } from 'vue'
import { defineStore } from 'pinia'
import { currentAccount } from '../api/auth'

/**
 * 共享身份只在内存保存。路由守卫调用 refresh，
 * 退出与改密由各动作成功后调用 clear。
 * 服务端会话是权威，浏览器刷新不会从本地存储恢复用户名。
 * 组件退出后也不会保留认证凭据或关联会话 ID。
 */
export const useAuthStore = defineStore('auth', () => {
  /**
   * 账号 DTO 仅含显示名称。
   * 用浅层引用即可承载整体替换。
   * 重新认证时直接使用新对象。
   * 不会把写请求凭据附在响应对象上。
   * 并发页面读到的展示信息来自同一 store。
   */
  const account = shallowRef<Awaited<ReturnType<typeof currentAccount>>>(null)

  /**
   * 校验当前浏览器会话。
   * 路由会区分普通未登录和网络异常，
   * 因而这里将后端或连接错误交还给调用方。
   */
  /**
   * 路由每次进入受保护页面时调用。
   * 由后端返回是否有真实认证会话。
   * 如果会话被另一个浏览器改密撤销，
   * 下一次刷新得到空身份并重新进入登录。
   * 网络错误不当作成功授权。
   */
  async function refresh() {
    account.value = await currentAccount()
    return account.value
  }

  /**
   * 先完成服务器退出再调用。
   * 这里仅同步界面，不能代替服务器作废 Cookie 或 CSRF 状态。
   */
  function clear() {
    account.value = null
  }

  /**
   * 对外暴露显示值与两个明确动作。
   * 未登录时显示值保持为空。
   * 网络异常的提示由当前页面路由管理。
   * 服务器会话 Cookie 不放在 store 中。
   * 同一个应用可以从任意子路径进入这个身份边界。
   */
  return { account, refresh, clear }
})
