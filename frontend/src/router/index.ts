import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '../stores/auth'
import LoginView from '../views/LoginView.vue'
import WorkspaceView from '../views/WorkspaceView.vue'

/**
 * 部署前缀来自 HTML base。
 * 名为 palace 的路由由工作台惰性加载 Three.js 场景，
 * 避免首次登录时下载 3D 依赖。
 *
 * 路由表中的前导斜杠相对于忆途逻辑空间，
 * 不用于生成站点根地址。
 * 命名路由是排序和导航的契约，
 * 侧栏、回跳都无需重复写 URL 字符串。
 * 首页收敛到工作台入口，
 * 守卫会从该入口保存下一步。
 * 未知页面回落工作台；
 * 未知 API 与静态文件缺失由 Nginx 或 Servlet 处理。
 * 部署改前缀只影响 history 的 base，
 * 已声明的功能路由无需修改。
 */
export const router = createRouter({
  history: createWebHistory(new URL(document.baseURI).pathname),
  routes: [
    { path: '/', redirect: { name: 'dashboard' } },
    { path: '/login', name: 'login', component: LoginView },
    { path: '/dashboard', name: 'dashboard', component: WorkspaceView },
    { path: '/review', name: 'review', component: WorkspaceView },
    { path: '/images', name: 'images', component: WorkspaceView },
    { path: '/insights', name: 'insights', component: WorkspaceView },
    { path: '/palace', name: 'palace', component: WorkspaceView },
    { path: '/inbox', name: 'inbox', component: WorkspaceView },
    { path: '/library', name: 'library', component: WorkspaceView },
    { path: '/settings', name: 'settings', component: WorkspaceView },
    { path: '/:pathMatch(.*)*', redirect: { name: 'dashboard' } },
  ],
})

/**
 * 所有已知工作台入口由服务端验证会话，
 * 包括直开深链接和刷新。
 * 服务短时不可用时进入登录页面显示清楚的连接错误。
 *
 * 导航直开、点击链接与刷新最后走同一校验入口。
 * 进入登录页时不请求身份，
 * 首次没有 Cookie 的用户仍可输入凭据。
 * 会话失效时只把逻辑路径放入查询参数，
 * 登录成功后再应用允许名单。
 * 上游不可用时让用户看到连接问题，
 * 避免把所有身份查询失败表现成密码错误。
 * 守卫返回的目标仍属于忆途 router，
 * 因此外层部署前缀由同一处拼接。
 */
router.beforeEach(async (to) => {
  if (to.name === 'login') return true
  /**
   * 应用入口先装配 Pinia 再安装 Router。
   * 因此首次导航时就可以读取同一身份 store。
   * 存储中的用户名只用于界面展示。
   * 后端鉴权不会因为存在展示名而被跳过。
   * 刷新失败保留页内的可回跳路径。
   * 该路径回传前仍由路由白名单检查。
   */
  const auth = useAuthStore()
  try {
    await auth.refresh()
  } catch {
    return { name: 'login', query: { unavailable: '1', next: to.fullPath } }
  }
  return auth.account ? true : { name: 'login', query: { next: to.fullPath } }
})

/**
 * 登录回跳只允许本应用已知路由，
 * 并保留它们的查询参数。
 * 原始字符串即使来自地址栏，
 * 也不会作为外部导航目标。
 */
export function signedInDestination(next: unknown) {
  if (typeof next !== 'string' || !next.startsWith('/') || next.startsWith('//')) {
    return { name: 'dashboard' }
  }
  /**
   * 先交给 Router 解析路由及查询参数，
   * 再以明确的命名路由返回。
   * 任何没有匹配到许可页面的路径回到工作台，
   * 防止历史链接成为外部重定向。
   * 路径即使被输入为编码形式，
   * 也不直接分配给 location。
   * 保留片段和查询供深链接恢复页面选项。
   * 这里只提供登录后的落点，
   * 真正的访问授权仍会经过下一次守卫。
   * 浏览器深链接已含部署前缀，
   * 但 Router 传给此处的是站内逻辑路径。
   * 外层门户跳转时可以保留查询字符串，
   * 应用通过命名路由恢复页面。
   * 直接粘贴同域另一个应用的路径也不会进入受保护的任意目的地。
   * 以后扩展回跳范围时需要明确增加对应的命名路由。
   */
  const destination = router.resolve(next)
  /**
   * 路由表使用明确名字标识各业务区。
   * 可允许的名字不从用户输入直接采用。
   * 如果以后加业务页，更新这一白名单。
   * 参数和 hash 只有在命名路由合法时传递。
   * 这使不同部署前缀共享同一个回跳判断。
   */
  const name = destination.name
  if (typeof name !== 'string' || !['dashboard', 'palace', 'inbox', 'library', 'settings', 'review', 'insights', 'images'].includes(name)) return { name: 'dashboard' }
  return { name, query: destination.query, hash: destination.hash }
}
