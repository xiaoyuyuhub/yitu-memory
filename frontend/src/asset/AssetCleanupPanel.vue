<script setup lang="ts">
import { ref } from 'vue'
import { api } from '../api/business'
import { useAction } from '../common/useAction'

/**
 * 清理以预览时的素材标识作为用户选择。
 * 浏览器不处理磁盘路径，也不会根据叫法推断引用。
 * 后端在确认时重新检查业务关系和保留期，
 * 因此事务期间出现的持久关联不会被误删。
 */
interface UnusedFile { id: string; originalName: string; byteSize: number }

/**
 * undefined 对应尚未查看的状态，空列表是成功预览。
 * 请求状态和错误仅影响当前卡片，
 * 不清空同页已经编辑的训练设置或备份确认。
 * 后端每批最多提供一百个真实候选。
 * 空列表不会启用清理按钮。
 * 同页导航离开后不缓存预览结果。
 */
const candidates = ref<UnusedFile[]>()
const { pending, error, message, run } = useAction()

/**
 * 读取清理候选只展示文件名与大小。
 * 点击预览不会发出删除命令，
 * 刷新结果会替换可确认的当前批次。
 */
async function preview() {
  candidates.value = await api<UnusedFile[]>('assets/cleanup')
}

/**
 * 原生确认表达清理的不可逆影响。
 * 同意后只提交当前列表的标识，接受服务端返回的实际完成数。
 * 刷新结果显示剩余可清理内容，或者已经没有空闲附件。
 * 如果返回维护繁忙，保留原列表，用户可稍后重新确认。
 */
async function remove() {
  if (!candidates.value?.length || !window.confirm('删除当前列表中仍未使用的文件？')) return
  /**
   * 列表由预览接口产生，表单不允许输入其它 ID。
   * 用户确认以后提交的是这批标识的副本，
   * 异步响应不会修改已经选定的范围。
   * 若文件在提交前已被关联则由服务端保留，
   * 完成数来自响应，不用预览条数猜测。
   */
  const selected = candidates.value.map(file => file.id)
  const removed = await api<number>('assets/cleanup', 'POST', { ids: selected })
  candidates.value = undefined
  message.value = `已清理 ${removed} 项素材记录。`
  // 完成后重新获取资格，避免列表保留已被回收的条目。
  // 下一批可能有其它未使用的文件，仍需另一次明确确认。
  await preview()
}
</script>

<template>
  <section class="panel media-cleanup">
    <h2>素材管理</h2>
    <p class="muted">可清理至少 24 小时前上传且未被使用的文件。清理会删除原文件。</p>
    <!--
      查看与清理是两个独立动作。
      只有读到确定的非空候选时才出现确认入口。
      页面保留可读的文件名和数量，不显示存储键。
      清理按钮的禁用状态覆盖整个写入与刷新过程。
    -->
    <div class="action-row">
      <button :disabled="pending" @click="run(preview)">查看可清理文件</button>
      <button v-if="candidates?.length" :disabled="pending" @click="run(remove)">清理当前列表</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="message" class="notice" role="status">{{ message }}</p>
    <!--
      空结果只在已成功预览后出现，
      尚未操作时没有待处理文件的断言。
      列表保留文字单位供触摸用户核对，
      长名称在当前卡片内换行。
      删除错误沿用普通请求的可重试反馈。
    -->
    <p v-if="candidates && !candidates.length" class="muted">当前没有可清理的文件。</p>
    <!-- 列表允许纵向滚动，长文件名不会撑宽手机设置页。 -->
    <ul v-if="candidates?.length" class="cleanup-list">
      <li v-for="file in candidates" :key="file.id">
        <span>{{ file.originalName }}</span><span>{{ (file.byteSize / 1024).toLocaleString('zh-CN', { maximumFractionDigits: 2 }) }} KiB</span>
      </li>
    </ul>
  </section>
</template>
