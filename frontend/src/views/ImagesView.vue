<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, apiUrl } from '../api/business'
import { useAction } from '../common/useAction'
import type { Page } from '../knowledge/types'

/**
 * 联想图库只显示仍绑定在草稿或卡片上的真实资源。
 * 图片通过同源内容端点显示，
 * HTML 和 SVG 源码不会插入页面模板。
 *
 * 一条卡片或稿件关联只对应一份实际图片。
 * 所有关联都可能被用户替换或解绑。
 * 资源字段不暴露本地存储路径。
 * 媒体类型让页面区分普通图片和矢量。
 * 图库不尝试从 SVG 内容提取标题。
 * 标题始终来自持久的知识对象。
 */
interface Visual { assetId: string; cardId: string | null; noteId: string | null; title: string; source: string; mime: string }
/**
 * 未读取时先保留 undefined。
 * 服务端成功返回空页才显示空态。
 * 读取更多只替换当前页，不无限累加。
 * 当前预览还需使用有效关联资源。
 * 后台解绑后重新进入图库就会更新。
 */
const images = ref<Page<Visual>>()
/**
 * 网格负责扫描和选择，不自动打开内容编辑。
 * 选择项只在本页的列表范围有效。
 * 翻页之后预览区域回到空态。
 * 直接下载使用同一图片资源的独立入口。
 * 变更关联应进入对应的知识记录。
 */
const selected = ref<Visual>()
/**
 * 服务器是分页游标的唯一来源。
 * 操作中禁用翻页以避免多次请求。
 * 预览区的选择只在本页持有。
 * 重读不会覆盖卡片编辑器。
 * 消息不会包含资源的内部存储键。
 */
const { pending, error, run } = useAction()

/**
 * 请求一页后保留真实分页状态，
 * 不在浏览器缓存整个知识库。
 */
/**
 * 获取时不会再次发送任何模型请求。
 * 列表由当前用户的实际绑定推导。
 * 不显示尚未绑定的暂存文件。
 * 服务端决定是否存在下一页。
 * 旧选择在重读后不能指向另一张图。
 */
async function load(page = 1) {
  images.value = await api<Page<Visual>>(`images?page=${page}`)
  selected.value = undefined
}
/**
 * 进入图库立即读取当前已发布关联。
 * 加载状态与真正空列表分开。
 * 预览图采用实际资源 URL。
 * 站内跳转由同一个应用路由生成。
 * 挂载不需要 DeepSeek API Key。
 */
onMounted(() => run(() => load()))
</script>

<template>
  <section class="business-view">
    <header class="view-heading">
      <div><h1>图像联想</h1><p class="view-description">用一幅图连起关键线索，帮助复习时主动提取。</p></div>
      <RouterLink :to="{ name: 'inbox' }">打开收集箱</RouterLink>
    </header>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <!--
      缩略图用受保护的同源资源请求。
      标题使用纯文本，缩略图不重复朗读。
      选中状态同时有边框和可访问标记。
      预览保留图片原来的尺寸比例。
      窄屏时预览顺序移到网格下面。
      解绑或重新生成通过原卡或原稿进行。
    -->
    <div v-if="images?.items.length" class="visual-layout">
      <div class="visual-grid">
        <button v-for="item in images.items" :key="`${item.assetId}-${item.cardId ?? item.noteId}`" class="visual-tile"
          :aria-pressed="selected === item" @click="selected = item">
          <img :src="apiUrl(`assets/${item.assetId}/content`).href" alt="" loading="lazy" />
          <span><strong>{{ item.title }}</strong><small>{{ item.mime === 'image/svg+xml' ? '矢量联想' : '上传图片' }}</small></span>
        </button>
      </div>
      <section class="panel visual-preview">
        <h2>图片预览</h2>
        <template v-if="selected">
          <img :src="apiUrl(`assets/${selected.assetId}/content`).href" :alt="selected.title" />
          <p>{{ selected.title }}</p>
          <div class="action-row">
            <a :href="apiUrl(`assets/${selected.assetId}/download`).href">下载图片</a>
            <RouterLink v-if="selected.cardId" :to="{ name: 'library', query: { card: selected.cardId } }">打开知识卡</RouterLink>
            <RouterLink v-else-if="selected.noteId" :to="{ name: 'inbox', query: { note: selected.noteId } }">打开草稿</RouterLink>
          </div>
        </template>
        <p v-else class="muted">选择一张图片查看细节。</p>
      </section>
    </div>
    <!--
      请求成功但空列表时解释如何得到第一张图。
      网络异常另用错误提示呈现。
      加载前不把暂时空值当成数据为空。
    -->
    <section v-else-if="images" class="panel visual-empty">
      <h2>还没有联想图</h2>
      <p>可以为草稿上传图片，或生成一张 SVG。</p>
    </section>
    <div v-if="images && (images.page > 1 || images.hasMore)" class="action-row visual-pagination">
      <button :disabled="pending || images.page <= 1" @click="run(() => load(images!.page - 1))">上一页</button>
      <span>第 {{ images.page }} 页</span>
      <button :disabled="pending || !images.hasMore" @click="run(() => load(images!.page + 1))">下一页</button>
    </div>
  </section>
</template>
