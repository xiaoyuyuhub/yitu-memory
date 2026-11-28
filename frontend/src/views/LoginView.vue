<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElButton, ElInput } from 'element-plus'
import { signIn } from '../api/auth'
import { signedInDestination } from '../router'

/**
 * 表单只保存本次输入和请求状态。
 * 原生提交事件让回车和按钮共用同一条认证链。
 * 错误反馈走可读区域，密码无论结果如何在提交完成后清除。
 *
 * 视图状态按职责划分
 * 路由提供连接故障和目标页面，表单字段只绑定到原生提交动作。
 * pending 状态保护慢连接中的重复点击，也用于按钮反馈。
 * error 来自当前提交或首次进入时的服务可用性，
 * 密码始终不写入这些状态。
 * 保留用户名可减少重试成本；
 * 认证信息清空使返回页面不会显示此前的口令。
 * 页面不自行接受带查询参数的外部重定向。
 */
const route = useRoute()
const router = useRouter()
const username = ref('')
const password = ref('')
const pending = ref(false)
const error = ref(route.query.unavailable === '1' ? '暂时无法连接服务，请重试。' : '')

/**
 * 阻止在途重复提交。成功后导航仍将走路由守卫，
 * 确认服务器会话已经建立。
 * replace 使浏览器返回键不会回到刚提交过的认证页。
 */
async function submit() {
  /**
   * 测试浏览器与鼠标用户可能触发多次提交，
   * 表单级守卫覆盖这两种入口。
   * 提交前清理旧消息，
   * 随后以获取新令牌、发送凭据、验证会话的顺序进行。
   * 异常时不清除用户名，方便用户修正输入或在网络恢复后重试。
   * 失败原因若来自非预期异常，会归一为短提示而不展示运行堆栈。
   * 无论成功或失败，finally 都解除加载状态；
   * 成功时视图可能已被卸载。
   */
  if (pending.value) return
  pending.value = true
  error.value = ''
  try {
    await signIn(username.value, password.value)
    await router.replace(signedInDestination(route.query.next))
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '登录失败，请重试'
  } finally {
    password.value = ''
    pending.value = false
  }
}
</script>

<template>
  <!--
    登录表单保持原生标签关联，输入框由 Element Plus 提供响应式样式。
    用户名和密码分别使用浏览器识别的自动完成提示，便于使用密码管理器。
    提交按钮与回车走同一逻辑，并显示在途反馈。
    错误使用 alert 区域，屏幕阅读器无需重新定位即可听到反馈。
    图标是装饰，隐藏其朗读以保留简洁的页面标题。
  -->
  <main class="login-frame">
    <section class="login-card">
      <span class="mark" aria-hidden="true">◈</span>
      <h1>忆途</h1>
      <p>科学记忆工作台</p>
      <form @submit.prevent="submit">
        <label for="username">用户名</label>
        <ElInput id="username" v-model="username" autocomplete="username" maxlength="64" required />
        <label for="password">密码</label>
        <ElInput id="password" v-model="password" type="password" autocomplete="current-password" required />
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <ElButton native-type="submit" type="primary" :loading="pending">登录</ElButton>
      </form>
    </section>
  </main>
</template>
