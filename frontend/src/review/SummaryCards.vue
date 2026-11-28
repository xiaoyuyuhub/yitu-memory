<script setup lang="ts">
import type { Summary } from './types'

/**
 * 工作台与分析共用指标组件。
 * 百分比来自服务端已经确定的分母，
 * 这里仅做本地格式化，并独立显示无样本状态。
 *
 * 同一组件服务两个页面的可比较指标。
 * 活动知识卡和累计评分是不同计数。
 * 数字与单位由各自的标签表达。
 * 无独立样本时保留破折号而非零。
 * 真实零比例仍格式化为百分比。
 * 模板不会把准确率用于调度算法。
 */
defineProps<{ summary: Summary }>()
</script>

<template>
  <!-- 数值与指标名成对输出，读屏可以正常识别。 -->
  <dl class="summary-cards">
    <div><dt>使用中的知识卡</dt><dd>{{ summary.activeCards }}</dd></div>
    <div><dt>到期复习</dt><dd>{{ summary.due }}</dd></div>
    <div><dt>今日已评分</dt><dd>{{ summary.todayGraded }}</dd></div>
    <div><dt>累计评分</dt><dd>{{ summary.totalReviews }}</dd></div>
    <div><dt>独立回忆准确率</dt><dd>{{ summary.independentAccuracy === null ? '—' : (summary.independentAccuracy * 100).toFixed(1) + '%' }}</dd></div>
    <div><dt>已保存实践</dt><dd>{{ summary.practices }}</dd></div>
  </dl>
</template>
