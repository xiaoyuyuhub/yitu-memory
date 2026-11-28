<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api/business'
import { useAction } from '../common/useAction'
import { useAuthStore } from '../stores/auth'
import BackupPanel from '../backup/BackupPanel.vue'
import AssetCleanupPanel from '../asset/AssetCleanupPanel.vue'

/**
 * 复习设置以服务器快照为准。
 * 表单保存后接收新的版本，
 * 密码输入使用独立状态并在提交结束后清除。
 */
interface Settings {
  dailyLimit: number
  newLimit: number
  desiredRetention: number
  zoneId: string
  aiEnabled: boolean
  version: string
}
/**
 * 训练表单和密码表单共享页面提示。
 * 两个动作不会同时提交给服务器。
 * 账号状态来自内存中的认证 store。
 * 设置值不从本地缓存进行恢复。
 * 这样新设备加载到的口径也一致。
 * 字段需要区分数字、开关和字符串。
 * 版本作为不可修改的字符串随偏好回传。
 */
const router = useRouter()
const auth = useAuthStore()
/**
 * 未加载状态用 undefined 表达。
 * 这样界面不会先显示猜测的默认值。
 * 表单受数据库返回的版本保护。
 * 保存动作返回的版本成为新的编辑基点。
 * 密码字段既不继承数据库状态，
 * 也不会作为设置的可复用字段。
 */
const preferences = ref<Settings>()
/**
 * 明文输入只由当前页面临时持有。
 * 成功以后立即结束活动认证。
 * 失败时不把输入原样放到错误信息中。
 * 保存设置不会附带两个密码字段。
 * 切换页面后没有浏览器存储副本。
 */
const current = ref('')
const next = ref('')
const { pending, error, message, run } = useAction()

/**
 * 进入页面读取真实设置。
 * 加载失败时允许重试，
 * 避免用默认值覆盖数据。
 *
 * 读取为空时不默认写公式或覆盖已有值。
 * 只有得到服务器结果才启用偏好表单。
 * 重新加载提供处理版本冲突的能动选择。
 * 来自另一个窗口的设置以最新提交为准。
 */
async function load() {
  preferences.value = await api<Settings>('settings')
}

/**
 * 表单校验和服务器约束均通过后，
 * 由接口回包推进版本。
 *
 * 浏览器仅做快捷范围提示。
 * 后端还会检查新卡上限和保持率选项。
 * 时区使用可识别的区域标识符。
 * 保存成功后同步服务端版本。
 * 由后端时间策略计算自然日，前端不提前推断。
 */
async function save() {
  if (!preferences.value) return
  preferences.value = await api<Settings>('settings', 'PUT', preferences.value)
  message.value = '训练偏好已保存。'
}

/**
 * 改密后当前会话由服务端失效，
 * 重新建立身份后才能继续操作。
 *
 * 旧密码与新密码只发送到认证入口。
 * 成功后清理认证 store 并进入登录页。
 * 服务端同步撤销现有会话。
 * 失败也会清空两处密码输入。
 * 新旧凭据都不会进入偏好对象。
 */
async function updatePassword() {
  try {
    await api<void>('auth/password', 'PUT', { currentPassword: current.value, newPassword: next.value })
    auth.clear()
    await router.replace({ name: 'login' })
  } finally {
    current.value = ''
    next.value = ''
  }
}

onMounted(() => run(load))
</script>

<template>
  <section class="business-view">
    <header class="view-heading"><h1>设置</h1><button :disabled="pending" @click="run(load)">重新加载</button></header>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="message" class="notice" role="status">{{ message }}</p>
    <!--
      偏好和密码分成不同工作区。
      用户保存偏好之后可以继续当前会话。
      独立修改密码才会结束认证。
      移动端布局将两组表单自然堆叠。
    -->
    <div class="settings-panels">
      <section v-if="preferences" class="panel">
        <h2>训练偏好</h2>
        <!--
          每日新知识上限依赖训练总上限。
          编辑时可用控件范围直接发现约束。
          是否允许 AI 与模型联通状态是两件事。
          关闭偏好不会删除已保存知识。
          保存的偏好会在后续训练功能复用。
        -->
        <form class="editor" @submit.prevent="run(save)">
          <fieldset :disabled="pending">
            <label>每日训练上限<input v-model.number="preferences.dailyLimit" required type="number" min="1" max="100" /></label>
            <label>每日新知识上限<input v-model.number="preferences.newLimit" required type="number" min="0" :max="Math.min(30, preferences.dailyLimit)" /></label>
            <label>目标保持率<select v-model="preferences.desiredRetention"><option :value="0.85">85%</option><option :value="0.90">90%</option><option :value="0.95">95%</option></select></label>
            <label>时区<input v-model="preferences.zoneId" required maxlength="80" placeholder="Asia/Shanghai" /></label>
            <label class="check"><input v-model="preferences.aiEnabled" type="checkbox" />允许使用 AI 加工</label>
            <button type="submit" class="primary">保存偏好</button>
          </fieldset>
        </form>
      </section>
      <!-- 账户表单与训练设置独立提交，改密会结束当前会话。 -->
      <section class="panel">
        <h2>修改密码</h2>
        <!--
          浏览器密码管理器区分当前与新密码。
          修改成功后需要重新进行会话认证。
          每个密码输入标明用途，避免填错。
        -->
        <form class="editor" @submit.prevent="run(updatePassword)">
          <fieldset :disabled="pending">
            <label>当前密码<input v-model="current" required type="password" autocomplete="current-password" maxlength="256" /></label>
            <label>新密码<input v-model="next" required type="password" autocomplete="new-password" minlength="12" maxlength="256" /></label>
            <button type="submit">修改密码并退出</button>
          </fieldset>
        </form>
      </section>
    </div>
    <!-- 备份单独管理校验凭证和覆盖确认，表单回包互不干扰。 -->
    <BackupPanel />
    <!-- 素材回收单独显示，清理前由用户查看当前未引用列表。 -->
    <AssetCleanupPanel />
  </section>
</template>
