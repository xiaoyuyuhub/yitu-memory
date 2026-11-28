<script setup lang="ts">
import { computed } from 'vue'
import type { DayCount } from './types'

/**
 * 日期序列由服务端补齐并排序。
 * 每个柱条仅按照本图最大计数缩放；
 * 数值同时以文字呈现，
 * 第七天为零时也保留日期标签和可读的零值。
 */
/**
 * 趋势与预测是两个不同数据集。
 * 父视图分别决定标题和日期范围。
 * 柱条内部无需知道查询接口。
 * 这样统计逻辑仍保留在服务端。
 * 未来也可以复用同一显示格式。
 */
const props = defineProps<{ title: string; days: DayCount[] }>()
/**
 * 整张图使用同一个缩放分母。
 * 全部为零时仍能计算确定的宽度。
 * 日期由服务端排序，组件不重排。
 * 具体数字保存在文本中便于复核。
 * 彩色轨道只是辅助阅读，不重复朗读。
 */
const maximum = computed(() => Math.max(1, ...props.days.map(day => day.count)))
</script>

<template>
  <section class="panel">
    <h2>{{ title }}</h2>
    <!--
      柱条以共同最大值为参照。
      每条旁边保留原始次数。
      辅助技术读取日期和数字即可。
      CSS 轨道不携带独有信息。
      归一结果可在工作台作纵柱，也可在分析作横柱。
      预测和趋势分别传入各自的数据。
    -->
    <ol class="day-bars">
      <li v-for="day in days" :key="day.day">
        <time :datetime="day.day">{{ day.day.slice(5) }}</time>
        <div class="day-track" aria-hidden="true"><span :style="{ '--yitu-bar': (day.count / maximum * 100) + '%' }"></span></div>
        <span>{{ day.count }}</span>
      </li>
    </ol>
  </section>
</template>
