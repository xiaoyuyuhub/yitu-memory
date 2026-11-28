<script setup lang="ts">
import { defineAsyncComponent, onMounted, onUnmounted, ref } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ElButton } from 'element-plus'
import { useAuthStore } from '../stores/auth'
import { signOut } from '../api/auth'

/**
 * 工作台承接登录后的展示状态与基础导航。
 * 3D 引擎仅在进入宫殿时加载，
 * 后续业务入口可以沿同一路由增加。
 *
 * 3D 路由入口按需异步解析。
 * 动态 chunk 使用打包器生成的相对 URL，
 * 依靠当前脚本地址保持前缀。
 * 工作台和宫殿共用导航容器，
 * 切换时只卸载宫殿内的 WebGL 预览。
 * 空业务工作台仅展示真实会话名称，
 * 后续再加载真实的训练统计。
 * 当前模块只拥有退出动作的 pending 和错误；
 * 认证展示来源仍是守卫。
 */
const PalaceView = defineAsyncComponent(() => import('./PalaceView.vue'))
/**
 * 收集、卡库和设置按需分包。
 * 访问登录页时不需要加载各业务组件。
 * 页面导航共享同一认证入口。
 * 复习和统计页从同一已认证布局进入。
 * 返回工作台后可以继续进入已完成的业务模块。
 * 宫殿预览仍有独立的资源生命周期。
 */
const InboxView = defineAsyncComponent(() => import('./InboxView.vue'))
const LibraryView = defineAsyncComponent(() => import('./LibraryView.vue'))
const SettingsView = defineAsyncComponent(() => import('./SettingsView.vue'))
/**
 * 这三个页面共享认证布局但各自请求数据。
 * 训练代码不需要在登录页提前加载。
 * 分析图只在进入分析路由时加载。
 * 工作台返回后会重新加载真实指标。
 * 不把旧的统计对象保存到全局 store。
 * 路由和访问前缀仍由同一个工作台装配。
 */
const DashboardView = defineAsyncComponent(() => import('./DashboardView.vue'))
const TrainingView = defineAsyncComponent(() => import('./TrainingView.vue'))
/**
 * 图库页面保持按需加载。
 * 用户只在进入时读取相关图片。
 * 静态资源路径沿用当前站点前缀。
 * 侧栏同一个入口在手机也可使用。
 * 未登录时仍统一交给认证守卫。
 */
const ImagesView = defineAsyncComponent(() => import('./ImagesView.vue'))
const InsightsView = defineAsyncComponent(() => import('./InsightsView.vue'))
const auth = useAuthStore()
/**
 * 菜单沿用原型的内容分组，定义一次路由与可读标题。
 * 手机端把主要入口放在底栏，其余入口沿用同一组路由。
 */
/**
 * 入口文字与工作台面包屑同一来源。
 * 键盘和读屏可用实际链接访问页面。
 * 图标提供快速识别，但不会重复朗读文字。
 * 当前页面的色块与文字同时提供定位。
 * 工作台布局不会存储 AI 任务结果。
 * 移动浏览使用同样的业务路由。
 */
const sections = [
  { name: 'dashboard', label: '工作台', icon: '◈', compact: '首页' },
  { name: 'review', label: '每日训练', icon: '◎', compact: '训练' },
  { name: 'inbox', label: '收集与 AI 加工', icon: '▤', compact: '收集' },
  { name: 'library', label: '知识卡库', icon: '▣' },
  { name: 'images', label: '图像联想', icon: '◇' },
  { name: 'insights', label: '复习分析', icon: '▥' },
  { name: 'palace', label: '记忆宫殿', icon: '⬡', compact: '宫殿' },
  { name: 'settings', label: '设置', icon: '⚙' },
] as const
/**
 * 主入口与更多面板从同一份菜单派生。
 * 路由标题和实际链接保持同一名字，
 * 小屏使用短标签，读屏仍可获得完整页面含义。
 * 原生对话框负责焦点圈定和 Escape，关闭后回到底栏触发器。
 */
const primary = sections.filter(item => 'compact' in item)
const secondary = sections.filter(item => !('compact' in item))
const more = ref<HTMLDialogElement>()
const moreOpen = ref(false)

/**
 * 更多面板仅在有实际对话框节点时打开。
 * 状态只投影到 aria-expanded，页面跳转仍由路由器决定。
 * 直接关闭、点击背景和 Escape 都通过 close 事件归一。
 * 如果平板旋转到桌面断点，显式结束原生模态，
 * 避免隐藏对话框后仍阻止桌面页面交互。
 * 该监听器与工作台挂载周期一致，
 * 切换到登录界面时不保留对已卸载组件的引用。
 */
function showMore() {
  if (!more.value || more.value.open) return
  more.value.showModal()
  moreOpen.value = true
}

/**
 * CSS 与脚本使用同一个移出手机版的宽度。
 * 如果旋转时对话框还在最上层，
 * 先通过 close 释放浏览器设定的模态状态。
 * 监听器不因页面内容切换重新注册，
 * 刷新和登出都会由工作台自身清理。
 */
const mobileViewport = window.matchMedia('(max-width: 767px)')
function closeWide(event: MediaQueryListEvent) {
  if (!event.matches) more.value?.close()
}
onMounted(() => mobileViewport.addEventListener('change', closeWide))
onUnmounted(() => mobileViewport.removeEventListener('change', closeWide))
/**
 * 当前路由确定内容区和顶栏标题。
 * 导航选择不读取用户的知识数量。
 * 同一布局可服务图库和训练。
 * 业务组件独立处理各自的加载错误。
 * 退出认证后由统一守卫恢复登录界面。
 */
const route = useRoute()
const router = useRouter()
const error = ref('')
const pending = ref(false)

/**
 * 退出时先作废服务器会话，
 * 再清掉内存中的账户展示。
 * 保留异常反馈，用户可以在服务恢复后重试。
 */
async function logout() {
  /**
   * 同一次退出请求完成前禁止再次点按，
   * 以免同一会话被重复作废。
   * pending 持续到导航完成，
   * 反向历史不会保留这次身份动作。
   * 网络意外中断时暂保页面，
   * 下一次身份访问由服务端确认实际结果。
   * 工作台只调用已经封装的退出接口，
   * 不需要了解 Cookie 名称和存储细节。
   */
  if (pending.value) return
  pending.value = true
  error.value = ''
  try {
    await signOut()
    auth.clear()
    await router.replace({ name: 'login' })
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '退出失败，请重试'
  } finally {
    pending.value = false
  }
}
</script>

<template>
  <!--
    桌面侧栏与手机导航复用路由数据，由断点决定哪组可见。
    导航区域提供可读名称，键盘可按文章结构到达主要入口。
    工作台与宫殿共用退出入口和异常展示，页面切换不复制认证逻辑。
    PalaceView 由条件卸载触发真正的资源回收。
  -->
  <div class="workspace">
    <aside class="workspace-sidebar">
      <!--
        标识和已登录用户信息放在独立区域。
        用户名称较长时不改变页面内容宽度。
        侧栏随桌面视口保持可滚动。
        手机使用底部栏，桌面和短屏复用同样的入口地址。
        这不会改变实际路径或组件权限。
      -->
      <div class="app-brand">
        <span class="brand-mark" aria-hidden="true">◈</span>
        <div><strong>忆途</strong><small>科学记忆工作台</small></div>
      </div>
      <nav aria-label="主要导航">
        <RouterLink v-for="item in sections" :key="item.name" :to="{ name: item.name }" :title="item.label" :aria-label="item.label">
          <span class="nav-icon" aria-hidden="true">{{ item.icon }}</span><span class="nav-label">{{ item.label }}</span>
        </RouterLink>
      </nav>
      <div class="sidebar-account">
        <span>{{ auth.account?.username }}</span>
        <ElButton :loading="pending" @click="logout">退出登录</ElButton>
      </div>
    </aside>
    <main class="workspace-content">
      <!-- 顶栏保留真实面包屑。在手机端同时承担品牌与当前位置。 -->
      <div class="app-topbar" aria-label="当前位置">
        <span class="topbar-brand">忆途</span><span aria-hidden="true">/</span><strong>{{ sections.find(item => item.name === route.name)?.label }}</strong>
      </div>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <PalaceView v-if="route.name === 'palace'" />
      <InboxView v-else-if="route.name === 'inbox'" />
      <LibraryView v-else-if="route.name === 'library'" />
      <SettingsView v-else-if="route.name === 'settings'" />
      <TrainingView v-else-if="route.name === 'review'" />
      <ImagesView v-else-if="route.name === 'images'" />
      <InsightsView v-else-if="route.name === 'insights'" />
      <DashboardView v-else />
    </main>
    <!--
      四个最高频入口始终出现在手机底栏，
      更多按钮打开同一个原生对话框。
      实际导航依旧由 RouterLink 生成，保留部署前缀与浏览器历史。
      对话框关闭后底栏仍处于原来的页面，便于继续编辑或训练。
    -->
    <nav class="mobile-tabbar" aria-label="手机快捷导航">
      <RouterLink v-for="item in primary" :key="item.name" :to="{ name: item.name }" :aria-label="item.label">
        <span aria-hidden="true">{{ item.icon }}</span>{{ item.compact }}
      </RouterLink>
      <button type="button" aria-haspopup="dialog" aria-controls="mobile-more" :aria-expanded="moreOpen"
        :class="{ 'more-current': secondary.some(item => item.name === route.name) }" @click="showMore">
        <span aria-hidden="true">☷</span>更多
      </button>
    </nav>
    <!--
      模态面板靠近激活它的导航区域，
      先聚焦关闭按钮，让键盘用户可以立即返回。
      原生关闭事件同时同步按键和下方按钮状态，
      手机竖屏的安全区由样式处理。
    -->
    <dialog id="mobile-more" ref="more" class="mobile-more" aria-labelledby="mobile-more-title"
      @click.self="more?.close()" @close="moreOpen = false">
      <div class="mobile-more-content">
        <header><h2 id="mobile-more-title">更多功能</h2><button type="button" autofocus @click="more?.close()">关闭</button></header>
        <div class="mobile-more-grid">
          <RouterLink v-for="item in secondary" :key="item.name" :to="{ name: item.name }" @click="more?.close()">
            <span aria-hidden="true">{{ item.icon }}</span>{{ item.label }}
          </RouterLink>
        </div>
        <button type="button" class="mobile-sign-out" :disabled="pending" @click="logout">退出登录</button>
        <!-- 退出失败时错误仍显示在拥有焦点的面板内。 -->
        <p v-if="error" class="error" role="alert">{{ error }}</p>
      </div>
    </dialog>
  </div>
</template>
