<script setup lang="ts">
import { ref } from 'vue'
import { api, apiUrl } from '../api/business'
import { memoryTypes } from './types'
import type { Asset, Content } from './types'

/**
 * 草稿与正式卡复用手工加工字段。
 * 调用方负责版本和保存动作，
 * 本组件只编辑传入表单并按成功上传回包写回图片 ID。
 *
 * 上层组件负责创建和比较表单快照。
 * 这些输入控件负责当前表单的具体字段。
 * 复用同一布置使稿件和正式卡一致。
 * 正式卡通过属性开启必填浏览器验证。
 * 草稿能空着问题或答案继续保存。
 * 图片上传单独汇报状态给父表单。
 * 父页面据此阻止提交或切换记录。
 * 错误文字只属于这一组字段内部。
 * 文件输入不长期缓存源文件。
 */
const value = defineModel<Content>({ required: true })
const uploading = defineModel<boolean>('uploading', { required: true })
const props = defineProps<{ requiredText?: boolean }>()
/**
 * 本字段组的文件错误不与主表单版本错误混用。
 * 这样用户可修复上传，继续整理已有问答。
 * 提交成品时只从当前字段读新图片 ID。
 * 预览可见不代表正式关系已经保存。
 * 主页面的成功提示才确认该关系已经提交。
 */
const uploadError = ref('')

/**
 * 图片只在用户明确选中文件时上传。
 * 上传成功不立即修改后端关联，
 * 关联与问答一并由草稿或卡片保存接口提交。
 * 上传失败保留已绑定图片，
 * 重选同一文件仍可重新触发。
 */
async function upload(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file || uploading.value) return
  uploading.value = true
  uploadError.value = ''
  try {
    /**
   * multipart 字段名与后端上传入口一致。
   * 成功只得到可引用的资源 ID。
   * 它尚未与当前卡的数据库记录关联。
   * 此时本地表单可以手工改选或解绑。
   * 表单保存时版本保护对这个 ID 也生效。
   * 若更新被别的页面抢先，关联不会覆盖。
   */
  const data = new FormData()
    data.set('file', file)
    const asset = await api<Asset>('assets', 'POST', data)
    value.value.visualAssetId = asset.id
  } catch (cause) {
    uploadError.value = cause instanceof Error ? cause.message : '图片上传失败。'
  /**
   * 上传由浏览器文件控件自行读取。
   * 异常退出也要解除控件的忙碌状态。
   * 清除文件选择允许用户重新提交同一个文件。
   * 上传后的合成表单只持有公开资产标识。
   * 图片本身的生命周期交给后台持久化服务。
   */
  } finally {
    uploading.value = false
    input.value = ''
  }
}
</script>

<template>
  <!--
    每个输入带可点击标签。草稿允许问答留空，
    入库和正式卡编辑才要求填写完整。
    图片下载和预览走同一资源服务，路径始终在应用前缀内。
  -->
  <!--
    加工标题和分类可以不同于最初的原文记录。
    原文段由收集页保存，这里只维护加工结果。
    选中的记忆类型控制卡库分类。
    用户可用换行组织较长的问答。
    所有字段长度在服务器也单独校验。
    输入区保留手工整理的顺序。
  -->
  <label>加工标题<input v-model="value.title" required maxlength="200" /></label>
  <label>加工分类<input v-model="value.category" maxlength="200" /></label>
  <label>记忆类型
    <select v-model="value.memoryType">
      <option v-for="(label, type) in memoryTypes" :key="type" :value="type">{{ label }}</option>
    </select>
  </label>
  <label>训练问题<textarea v-model="value.question" :required="props.requiredText" maxlength="2000" rows="2" /></label>
  <!--
    多条答案按实际行数展开，最多显示十四行，超限继续使用原有滚动和拉伸。
    短卡保持较紧凑的默认高度，长稿可以直接对照多个条目。
    行数只是编辑区布局，不影响答案的换行或最大长度。
  -->
  <label>参考答案<textarea v-model="value.answer" :required="props.requiredText" maxlength="10000"
    :rows="Math.min(14, Math.max(3, value.answer.split('\n').length))" /></label>
  <label>记忆联想<textarea v-model="value.mnemonic" maxlength="4000" rows="2" /></label>
  <label>应用情景<textarea v-model="value.practiceScene" maxlength="4000" rows="2" /></label>
  <!--
    输入仅允许普通图像，具体格式由服务器验证。
    图片通过已有的资源 ID 查找。
    直接打开图片时不会泄露存储目录。
    解除绑定只改变当前表单的待保存值。
    用户先决定是否提交该变更。
    下载会保留原文件名，权限仍由会话检查。
  -->
  <label>联想图片<input type="file" accept="image/png,image/jpeg,image/webp" :disabled="uploading" @change="upload" /></label>
  <p v-if="uploading" role="status">正在上传图片…</p>
  <p v-if="uploadError" class="error" role="alert">{{ uploadError }}</p>
  <!--
    相同预览路径可用于草稿和正式卡。
    img 使用服务器认证返回的真实字节。
    此处没有把文件内容转换成 HTML 模板。
    图像加载不改变待保存字段。
  -->
  <div v-if="value.visualAssetId" class="asset-preview">
    <img :src="apiUrl(`assets/${value.visualAssetId}/content`).href" alt="联想图片预览" />
    <div class="action-row">
      <a :href="apiUrl(`assets/${value.visualAssetId}/download`).href">下载图片</a>
      <button type="button" @click="value.visualAssetId = null">解除绑定</button>
    </div>
  </div>
</template>
