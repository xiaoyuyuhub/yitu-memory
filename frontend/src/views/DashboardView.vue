<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api } from '../api/business'
import { useAction } from '../common/useAction'
import SummaryCards from '../review/SummaryCards.vue'
import DayBars from '../review/DayBars.vue'
// 导入 origin 原型的训练画幅，随构建一同交付而不请求外部地址。
import heroArtwork from '../assets/dashboard-illustration.svg'
import type { DayCount, Plan, Summary } from '../review/types'

/**
 * 工作台同时展示持久历史与今日选卡计划。
 * 两类响应分别来自后端，
 * 不把新卡总数当作已经到期的复习。
 *
 * 工作台按已验证身份查询个人数据。
 * 真实统计和份额是两个不同的接口。
 * 额度预览不会预留新卡或者消费次数。
 * 新知识会在计划中独立显示。
 * 曾经归档的知识仍可贡献累计统计。
 * 今日完成以有效落盘的评分为准。
 * 用户回到此处可以看到刚提交的结果。
 * 工作台只是入口，不维持训练队列。
 * 未读取到数据之前不填入假数字。
 */
const summary = ref<Summary>()
const plan = ref<Plan>()
/**
 * 近七天趋势直接复用效果分析端点。
 * undefined 表示还没有收到合法日期序列，
 * 已读取的全零列表则仍然是有效统计。
 * 趋势出错时保留已有的图表数据，
 * 并由同一个刷新按钮触发重试。
 * 工作台只读访问这些端点，不会抢占训练题目。
 */
const trend = ref<DayCount[]>()
const trendError = ref(false)
/**
 * 快捷入口复用工作台已经存在的 Vue 路由，
 * 标题提供操作结果，描述说明进入后可以做什么。
 * 这些卡片不启动网络写入，
 * 用户到对应页面后再决定编辑或训练。
 */
const shortcuts = [
  { route: 'inbox', icon: '＋', label: '收集新知识', detail: '保存原文与加工草稿' },
  { route: 'review', icon: '◎', label: '每日训练', detail: '继续回忆、实践和评分' },
  { route: 'images', icon: '◇', label: '图像联想', detail: '查看知识卡的记忆线索' },
  { route: 'palace', icon: '⬡', label: '记忆宫殿', detail: '摆放和复看空间物件' },
] as const
const { pending, error, run } = useAction()

/**
 * 每次打开重新读取实际数据，
 * 评分后从训练页返回会得到新值。
 */
/**
 * 计划与概览的两个读请求共同更新。
 * 趋势单独处理失败，趋势接口短暂不可用时仍能看到当日计划。
 * 三条请求并行发起，省去等待前一个响应的往返。
 * 如果已有趋势数据，网络失败时继续用上次结果。
 * 正常返回后清除旧的失败提示。
 * 主概览的错误仍由 useAction 显示给用户。
 * 当日计划依照服务端时区和额度口径。
 * 错误区域让用户可显式重试。
 * 选择开始训练会进入独立的训练页。
 * 进入新一轮时仍由后端复核实际数据。
 */
async function refresh() {
  const [nextSummary, nextPlan, latestTrend] = await Promise.all([
    api<Summary>('dashboard'),
    api<Plan>('training/plan'),
    api<DayCount[]>('insights/review-trend').catch(() => undefined),
  ])
  summary.value = nextSummary
  plan.value = nextPlan
  trendError.value = latestTrend === undefined
  if (latestTrend) trend.value = latestTrend
}
/**
 * 每次从训练返回都会重新挂载工作台。
 * 这时更新评分总数和今日余量。
 * 无数据接口成功前只保留页面结构。
 * 需要重读时也可点击刷新按钮。
 * 网络慢不会触发真正的训练写入。
 */
onMounted(() => run(refresh))
</script>

<template>
  <section class="business-view dashboard-view">
    <header class="view-heading"><h1>记忆工作台</h1><button :disabled="pending" @click="run(refresh)">刷新</button></header>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <!--
      页首保留一个明确的主要动作。
      图形是装饰，不承载训练数据。
      今日到期与额度只有接口成功才显示。
      窄屏压缩装饰，为文字留出空间。
      链接通过路由生成完整部署路径。
    -->
    <!--
      主视觉把开始训练放在最先可达的行动位置。
      右侧计划并排列出三项实际数量，以便点击之前查阅额度。
      装饰图形沿用原型画幅，随应用资源交付，不需要请求外站。
      趋势和入口位于下方，页面进入时不触发训练写入。
      手机把两个区域按阅读顺序折成单列。
    -->
    <div class="dashboard-overview">
      <section class="memory-hero">
        <div class="memory-hero-copy">
          <p class="hero-kicker">主动回忆 · 间隔复习</p>
          <h2>今天，从一次独立回忆开始。</h2>
          <p v-if="plan">还有 {{ plan.due }} 张已到期卡片，今日可再评分 {{ plan.remaining }} 次。</p>
          <RouterLink class="hero-action" :to="{ name: 'review' }">开始今日训练 <span aria-hidden="true">→</span></RouterLink>
        </div>
        <img class="hero-illustration" :src="heroArtwork" alt="" aria-hidden="true" />
      </section>
      <!--
        计划数量来自训练预览接口。
        用户实际进入训练时由服务重新核对每日额度。
        这里只呈现可读统计，打开工作台不会消耗训练次数。
      -->
      <section class="panel dashboard-plan">
        <h2>今日训练计划</h2>
        <dl v-if="plan">
          <div><dt>已学到期</dt><dd>{{ plan.due }} 张</dd></div>
          <div><dt>剩余评分</dt><dd>{{ plan.remaining }} 次</dd></div>
          <div><dt>可学新知识</dt><dd>{{ plan.remainingNew }} 张</dd></div>
        </dl>
        <p v-else class="muted">等待读取今日计划。</p>
        <RouterLink class="text-action" :to="{ name: 'insights' }">查看复习分析 <span aria-hidden="true">→</span></RouterLink>
      </section>
    </div>
    <SummaryCards v-if="summary" :summary="summary" />
    <!--
      快捷入口和复习趋势沿用原型的工作台分区。
      趋势使用用户时区的真实七日数据，零次仍保留当天标签。
      两组卡片在窄屏顺序堆叠，不要求用户横向滚动页面。
    -->
    <div class="dashboard-secondary">
      <!--
        四个常用入口都有可见目标和可读辅助文本。
        焦点落在整个卡片链接，鼠标和触摸共享命中面积。
        这些描述不重复请求进度状态。
        一条点击只执行一次命名路由跳转。
      -->
      <section class="panel">
        <h2>快速进入</h2>
        <div class="shortcut-grid">
          <RouterLink v-for="item in shortcuts" :key="item.route" :to="{ name: item.route }" class="shortcut">
            <span class="shortcut-icon" aria-hidden="true">{{ item.icon }}</span>
            <span><strong>{{ item.label }}</strong><small>{{ item.detail }}</small></span>
          </RouterLink>
        </div>
      </section>
      <!--
        共用的趋势组件仍为日期和实际次数提供文本。
        本页仅使用 CSS 调整柱图方向，分析页继续使用横条。
        尚无数据和拿到七个零值有不同的阅读反馈。
        刷新失败时已有日期仍可用。
      -->
      <DayBars v-if="trend" title="近七天训练趋势" :days="trend" />
      <section v-else class="panel">
        <h2>近七天训练趋势</h2>
        <p class="muted">{{ trendError ? '暂时无法读取趋势，可刷新重试。' : '正在读取评分记录。' }}</p>
      </section>
    </div>
  </section>
</template>
