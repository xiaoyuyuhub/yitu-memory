<script setup lang="ts">
import { ref } from 'vue'
import { api } from '../api/business'
import { useAction } from '../common/useAction'

/**
 * 单卡历史按需读，
 * 打开大量卡片时不提前加载历史。
 * 每次打开新卡组件都会重建，
 * 不能将其他卡片的记录留在当前表单。
 *
 * 详情打开时不会自动读取历史。
 * 这避免一次浏览触发许多额外查询。
 * 显式动作进入历史数据的读取过程。
 * 该卡片可能包含几个不同学习代。
 * 日期与真实等级关联在历史记录中。
 * 有效实践可以在没有评分时独立显示。
 * 一条历史行以数据库标识作渲染键。
 */
const props = defineProps<{ id: string }>()
interface RatingRow { id: string; generation: number; rating: number; hintUsed: boolean; reviewedAt: string; source: 'NATIVE' | 'LEGACY' }
interface PracticeRow { id: string; kind: string; content: string; updatedAt: string }
const reviews = ref<RatingRow[]>([])
const practices = ref<PracticeRow[]>([])
/**
 * 评级名称与训练用户按钮保持一致。
 * 接口按算法整数值提供评级。
 * 序号零只是异常值的默认展示。
 * 学习代用于说明哪些记录属于重置之前。
 * 查看记录不会重新安排这张卡。
 */
const ratingLabels = ['未知', '忘记', '困难', '记得', '轻松']
const loaded = ref(false)
const { pending, error, run } = useAction()

/**
 * 历史分成评分与实践两类，
 * 显示最近记录而不影响卡片编辑版本。
 */
/**
 * 每次读取默认最近一页。
 * 当前界面不宣称展示完整历史。
 * 先取得两类列表再发布已加载状态。
 * 记录过程与当前卡的编辑操作互不影响。
 * 读到提示标记后可以解释统计分母。
 */
async function load() {
  const [reviewRows, practiceRows] = await Promise.all([
    api<RatingRow[]>(`cards/${props.id}/reviews`), api<PracticeRow[]>(`cards/${props.id}/practices`),
  ])
  reviews.value = reviewRows
  practices.value = practiceRows
  loaded.value = true
}
</script>

<template>
  <section class="card-history">
    <h3>复习与实践历史</h3>
    <button :disabled="pending" @click="run(load)">{{ loaded ? '刷新历史' : '加载最近历史' }}</button>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <!--
      评分以时间、等级和学习代呈现。
      曾看提示的记录保留可见标记。
      以前的学习代仍可供用户核对。
      旧原型评级单独标注来源。
      实践单独呈现自己实际写入的文本。
      不会尝试从应用情景自动填充实践。
      历史查询与当前训练操作相互独立。
    -->
    <template v-if="loaded">
      <p v-if="!reviews.length && !practices.length" class="muted">暂未保存评分或实践。</p>
      <ul v-if="reviews.length">
        <li v-for="item in reviews" :key="item.id">
          {{ new Date(item.reviewedAt).toLocaleString('zh-CN') }} · {{ ratingLabels[item.rating] }}
          <span v-if="item.source === 'LEGACY'"> · 旧原型</span><span v-else> · 第 {{ item.generation }} 代</span><span v-if="item.hintUsed"> · 使用过提示</span>
        </li>
      </ul>
      <ul v-if="practices.length">
        <li v-for="item in practices" :key="item.id" class="review-text">{{ item.content }}</li>
      </ul>
    </template>
  </section>
</template>
