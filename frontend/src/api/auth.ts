/**
 * 认证接口依赖浏览器同源会话。密码只随登录表单发送，
 * 客户端不保存 Session ID。
 * URL 以 HTML base 为基准，
 * 深层路由和首页访问相同的 API。
 */
interface Account {
  /** 页面展示使用的当前登录名。 */
  /**
   * 字段只包含展示名，不能用作业务请求中的所有者凭据。
   * 空账号响应由登录边界处理，业务页面无权从本地构造身份对象。
   */
  username: string
}

/** 从服务端读取动态 header 名称，安全链可独立调整其策略。 */
interface CsrfData {
  /**
   * Spring Security 为浏览器写请求选择的 HTTP 头。
   * 读取和提交使用同名头，
   * 令牌通过 JSON 体传输而非查询字符串。
   */
  headerName: string
  /**
   * 会话对应的临时令牌，仅在内存中保留到下一次提交。
   * 登录或退出均可能使旧值失效，因此业务组件无需缓存它。
   */
  token: string
}

/**
 * 只封装认证请求共用的 URL 和 Cookie 规则。
 * 请求失败由调用方决定显示登录错误、重试或保留当前页面。
 */
function request(path: string, options?: RequestInit): Promise<Response> {
  /**
   * 部署入口决定 URL 基准，
   * 资源可能位于不同服务器的不同前缀。
   * URL 构造函数可显式看到当前文档 base，
   * 避免从访问路径取父目录造成错误。
   * 使用 same-origin 让浏览器管理可信的站点会话，
   * 脚本不读取会话 Cookie。
   * 禁止请求缓存以应对回退、硬刷新及登录刚完成的状态切换。
   * 预期端点由本模块调用方固定传入，
   * 没有让用户输入拼接到网络目标。
   */
  return fetch(new URL(`api/v1/auth/${path}`, document.baseURI), {
    ...options,
    credentials: 'same-origin',
    cache: 'no-store',
  })
}

/**
 * 已退出或会话过期返回 null。网络与服务端异常仍向上传递，
 * 避免暂时断网时将一个已登录用户错误送回登录页。
 */
export async function currentAccount(): Promise<Account | null> {
  /**
   * 这个接口汇总后端对会话的实际判断，
   * 不能仅凭前端已有用户名判断。
   * 权限缺失是可恢复的浏览器状态；其他非成功状态属于服务故障。
   * 如果 Cookie 被清除或实例重启，
   * 下一次访问需要验证宿主当前会话。
   * 响应所含展示数据可以短暂留在工作台，下一次路由验证重新读取。
   */
  const response = await request('me')
  if (response.status === 401) return null
  if (!response.ok) throw new Error('暂时无法验证登录状态')
  const result: { data: Account } = await response.json()
  return result.data
}

/**
 * 每次写操作都取得当前会话的令牌。
 * Spring 登录时会轮换会话和 CSRF 状态，
 * 前端不用维护旧令牌的作废时机。
 */
export async function csrfHeaders(): Promise<Headers> {
  /**
   * 登录前可能尚无会话，读取令牌将建立与后续提交配套的匿名会话。
   * Cookie 的作用域和过期策略由服务端决定，
   * 前端只负责发送返回的头。
   * 如果请求令牌失败，登录提交尚未发送，
   * 用户重试时可以重新建立状态。
   * 读取成功时返回可直接交给 fetch 的 Headers，
   * 调用结果不会进入页面渲染。
   */
  const response = await request('csrf')
  if (!response.ok) throw new Error('暂时无法获取登录校验信息')
  const result: { data: CsrfData } = await response.json()
  return new Headers({ [result.data.headerName]: result.data.token })
}

/**
 * 使用表单协议交给 Spring Security 的标准登录过滤器。
 * 对账号不存在和密码错误展示统一反馈，其他异常保留可重试提示。
 */
export async function signIn(username: string, password: string): Promise<void> {
  /**
   * 表单字段契约与 Spring 登录过滤器一致，
   * URLSearchParams 正确转义特殊字符。
   * 等待 CSRF 完成再提交，
   * 因此后端校验的 Cookie 和令牌来自同一次初始化。
   * 约定只接受 204，
   * 防止网关错误地返回其他应用的 HTML 时页面宣告登录完成。
   * 网络失败由界面呈现，之后用户再次提交将取得新令牌。
   */
  const response = await request('login', {
    method: 'POST',
    headers: await csrfHeaders(),
    body: new URLSearchParams({ username, password }),
  })
  if (response.status === 401) throw new Error('用户名或密码不正确')
  if (response.status !== 204) throw new Error('暂时无法登录，请稍后重试')
}

/**
 * 登录退出都需要 CSRF。服务器返回成功后才跳转，
 * 这样网络异常时页面不会显示一个未真实完成的登出结果。
 */
export async function signOut(): Promise<void> {
  /**
   * POST 退出属于状态变更，
   * 即使缺少业务 JSON 也要附加当前令牌。
   * 服务端先销毁认证，
   * 路由随后用 replace 去掉当前工作台地址。
   * 浏览器中剩余的历史页面仍会在进入路由时重新验证会话。
   */
  const response = await request('logout', { method: 'POST', headers: await csrfHeaders() })
  if (response.status !== 204) throw new Error('暂时无法退出，请稍后重试')
}
