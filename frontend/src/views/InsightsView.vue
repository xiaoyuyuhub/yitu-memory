<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api } from '../api/business'
import { useAction } from '../common/useAction'
import DayBars from '../review/DayBars.vue'
import SummaryCards from '../review/SummaryCards.vue'
import type { Summary, DayCount, WeakCard } from '../review/types'

/**
 * 效果分析展示实测评分、独立回忆比例和当前到期分布。
 * 未来日期来自现有排期，
 * 不把预测说成已经完成的训练。
 * 四个接口都只读，重复刷新不会生成统计记录。
 *
 * 概览包含累计评分及独立准确率。
 * 累计包含已归档的卡片历史。
 * 独立回忆只用未取提示的样本。
 * 空样本不能被理解为忘记了全部知识。
 * 近七日计数表示已经发生的评分。
 * 未来七日按数据库当前排期统计。
 * 两种图轴分别由服务端补齐。
 * 待巩固链接会把用户带回对应知识卡。
 * 任何一张卡都可以复核实际评分历史。
 */
const summary = ref<Summary>()
const trend = ref<DayCount[]>([])
/**
 * 预测日期是用户时区下的日期字符串。
 * 用户不会从颜色深浅误读真实次数。
 * 预测只反映目前已确定的到期日。
 * 重置或归档后会通过查询得到新值。
 * 图表数据无需放入应用全局存储。
 */
const forecast = ref<DayCount[]>([])
const weak = ref<WeakCard[]>([])
const { pending, error, run } = useAction()

/**
 * 数据完整的一组响应才一起替换，
 * 避免混用未加载完成的图表。
 */
/**
 * 并发读取避免四个请求串行等待。
 * 成功时才一起更新四个区域。
 * 各区域为空有自然的空状态。
 * 客户端不为预测虚构更细的日期。
 * 负载失败显示可重试信息。
 * 这些读取不会触发再排期。
 */
async function refresh() {
  const [latestSummary, latestTrend, latestForecast, latestWeak] = await Promise.all([
    api<Summary>('insights/summary'), api<DayCount[]>('insights/review-trend'),
    api<DayCount[]>('insights/due-forecast'), api<WeakCard[]>('insights/weak-cards'),
  ])
  summary.value = latestSummary
  trend.value = latestTrend
  forecast.value = latestForecast
  weak.value = latestWeak
}
onMounted(() => run(refresh))
</script>

<template>
  <section class="business-view">
    <header class="view-heading"><h1>复习分析</h1><button :disabled="pending" @click="run(refresh)">刷新</button></header>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <SummaryCards v-if="summary" :summary="summary" />
    <!--
      趋势和未来到期分两类展示。
      两张图都使用服务端自然日序列。
      范围内没有分数则保留零值。
      显示条宽可以帮助找出高峰日。
      准确数字还可以由旁边文字复核。
      目前预测基于保存的调度结果。
      没有真实样本不展示估算的准确率。
    -->
    <div v-if="summary" class="settings-panels">
      <DayBars title="近七日评分次数" :days="trend" />
      <DayBars title="未来七日到期预测" :days="forecast" />
    </div>
    <!--
      待巩固使用后端已学候选。
      链接保留当前应用部署路径。
      可直接打开实际卡片核对历史。
      没有候选也展示可理解的结果。
      归档的卡片仍保有历史，
      但不会作为下一批待训练卡出现。
    -->
    <section v-if="summary" class="panel insight-weak">
      <h2>待巩固卡片</h2>
      <p v-if="!weak.length" class="muted">还没有到期或需要重学的卡片。</p>
      <ul v-else class="record-list">
        <li v-for="card in weak" :key="card.id" class="weak-item">
          <RouterLink :to="{ name: 'library', query: { card: card.id } }">{{ card.title }}</RouterLink>
          <span>遗忘 {{ card.lapseCount }} 次 · 到期 {{ new Date(card.dueAt).toLocaleString('zh-CN') }}</span>
        </li>
      </ul>
    </section>
  </section>
</template>
