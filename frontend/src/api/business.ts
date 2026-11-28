/** 保留 HTTP 状态供需处理乐观锁冲突的编辑器使用。 */
export class ApiError extends Error {
  /** 现有页面仍可按普通 Error 展示消息。 */
  constructor(public readonly status: number, message: string) {
    super(message)
  }
}

import { csrfHeaders } from './auth'

/**
 * 生成同源业务 URL。
 * 前缀从部署生成的 HTML base 读取，
 * 路由越深也不会将 API 或资源错误拼到当前页面的父目录。
 * 调用方传应用内相对资源路径，
 * 统一插入 API 版本。
 *
 * 部署环境提供的 base 结尾带斜杠。
 * 因此相对路径不会丢掉当前应用段。
 * API 与普通页面分别使用各自的前缀入口。
 * 文件下载时也走这里组装相对地址。
 * 数据库只存资源 ID，端口变化无需迁移。
 * 调用方应传递固定端点或已经编码的值。
 */
export function apiUrl(path: string): URL {
  return new URL(`api/v1/${path}`, document.baseURI)
}

/**
 * 写操作先取得当前 CSRF 令牌。
 * 浏览器自主管理会话 Cookie，
 * 同一个函数也接收浏览器编码的 multipart 文件，
 * 保持上传 boundary。
 * 后端失败时保留字段级提示，
 * 尤其是过时版本和校验信息。
 * 成功的 204 只表示命令完成，
 * 由外层据此清理视图。
 */
export async function api<T>(path: string, method: 'GET' | 'POST' | 'PUT' | 'DELETE' = 'GET',
  payload?: unknown, key?: string): Promise<T> {
  /**
   * 读请求从 API 获取持久结果。
   * 对 GET 不附加写入令牌，保持协议清晰。
   * 写请求每次单独获取当前令牌。
   * 避免登录轮换后复用先前的匿名值。
   * 重放键只附加到约定支持的命令。
   * 服务端实际比较该键和请求内容。
   * 图片上传时浏览器负责 multipart 边界。
   * 键和值的编码均由平台 API 完成。
   * 同一来源的请求由浏览器发送会话。
   * 通过内部端口部署也不需要跨域。
   */
  const headers = method === 'GET' ? new Headers() : await csrfHeaders()
  if (key) headers.set('Idempotency-Key', key)
  /**
   * 上传和 JSON 写入共用鉴权头但采用不同编码。
   * FormData 的 Content-Type 由浏览器生成。
   * 手工设置 multipart 头会遗漏分隔边界。
   * JSON 结构由具体类型的调用方装配。
   * 没有正文的读取与删除不发送无意义数据。
   */
  let body: BodyInit | undefined
  if (payload instanceof FormData) body = payload
  // 备份 Blob 带已选定的媒体类型，浏览器发送原始文件字节。
  // 继续沿用本函数的 CSRF、前缀定位和错误提示。
  else if (payload instanceof Blob) body = payload
  else if (payload !== undefined) {
    headers.set('Content-Type', 'application/json')
    body = JSON.stringify(payload)
  }
  /**
   * 请求发往当前应用的可信相对地址。
   * 凭据由浏览器同源策略自动附加。
   * 禁止读写缓存以得到真实编辑版本。
   * 同样避免从共享代理复用另一用户的内容。
   * JSON 和二进制响应在此处分开，
   * 最终文件 URL 由浏览器直接请求。
   */
  const response = await fetch(apiUrl(path), {
    method, headers, body, credentials: 'same-origin', cache: 'no-store',
  })
  /**
   * 状态码先于数据解码判断。
   * 无响应体的成功命令无需再解析 JSON。
   * 网络异常由页面动作入口统一提示。
   * 如果代理生成非 JSON 错误，仍展示状态。
   * 字段错误尽量保留到用户当前表单。
   * 收到 409 时保持未保存输入。
   * 重新读取最新版本由用户决定。
   * 由类型参数明确每个端点的返回数据。
   */
  if (response.status === 204) return undefined as T
  if (!response.ok) {
    const failure = await response.json().catch(() => null)
    const fields = failure?.fieldErrors?.map((field: { field: string; message: string }) =>
      `${field.field} ${field.message}`).join('；')
    throw new ApiError(response.status, fields || failure?.message || `请求失败（${response.status}）`)
  }
  const result: { data: T } = await response.json()
  return result.data
}

/**
 * 首次提交生成随机命令键。
 * 当前编辑器保留它直到统一保存动作成功，
 * 避免用户在网络异常后重试时再创建一条笔记或卡片。
 * 使用 getRandomValues 以兼容局域网的普通 HTTP 复核入口。
 */
export function commandKey(): string {
  /**
   * 随机数来自浏览器提供的安全随机源。
   * 设置 UUID 版本与变体位以符合服务器格式。
   * 原文和确认分别拥有不共享的命令键。
   * 选择另一条记录时才开始新的编辑命令。
   * 同一页面内重试仍使用原先生成的键。
   * 文件上传本身生成独立资源 ID。
   */
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64
  bytes[8] = (bytes[8] & 63) | 128
  const hex = Array.from(bytes, (value) => value.toString(16).padStart(2, '0')).join('')
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-')
}
