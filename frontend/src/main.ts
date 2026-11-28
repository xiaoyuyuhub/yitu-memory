import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { RouterView } from 'vue-router'
import 'element-plus/es/components/button/style/css'
import 'element-plus/es/components/input/style/css'
// 按需加载删除确认框样式，复用 Element Plus 的焦点与键盘处理。
import 'element-plus/es/components/message-box/style/css'
import './style.css'
import { router } from './router'

/**
 * 页面与应用上下文均由同一个路由入口装配。
 * 容器生成 HTML base，
 * 前端无需在构建时知道部署域名或上游端口。
 *
 * 页面启动与部署注入
 * Nginx 提供完整的 HTML，
 * 入口 base 先于 ES module 加载。
 * 浏览器之后对相对资源路径的解析均使用这个 base，
 * 即使地址栏是宫殿深链接。
 * 路由器读取同一运行时值建立 history，
 * API 从同一 base 拼接同源 URL。
 * 根组件仅作为当前路由的渲染出口，
 * 认证状态由路由模块装配。
 * 应用挂载只发生一次，
 * 窗口尺寸变化由各页面负责响应，
 * 无需重新装配。
 *
 * Pinia 先于路由挂载。
 * 守卫在首次导航开始时已能读取认证 store。
 * 业务页可分别维护自己的表单和列表。
 * 全局只保存需要跨页面共享的身份。
 * 页面卸载会清理自身的临时编辑状态。
 */
createApp(RouterView).use(createPinia()).use(router).mount('#app')
