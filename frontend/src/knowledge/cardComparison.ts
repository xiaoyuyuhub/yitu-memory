import { memoryTypes } from './types'
import type { Card, Content } from './types'

/** 对比只考虑可写字段，不用服务生成的版本或时间戳制造差异。 */
export type CardFields = Content & Pick<Card, 'original' | 'allowAi'>

const labels = {
  title: '加工标题', category: '加工分类', memoryType: '记忆类型', question: '训练问题',
  answer: '参考答案', mnemonic: '记忆联想', practiceScene: '应用情景', visualAssetId: '联想图片',
  original: '卡片原文', allowAi: '允许 AI 加工',
} as const
const fields = Object.keys(labels) as (keyof CardFields)[]

/**
 * 采用三份快照识别双方分别改过的字段。
 * 版本冲突可能来自不在编辑表单中的动作。
 * 如果两边正文均未改变，仍可以在新版本上继续保存。
 */
export function compareCard(base: CardFields, mine: CardFields, remote: CardFields) {
  return fields
    .filter(field => mine[field] !== base[field] || remote[field] !== base[field])
    .map(field => ({
      field, label: labels[field], mine: mine[field], remote: remote[field], localChanged: mine[field] !== base[field],
    }))
}

/**
 * 用户选择保留本地改动时，只覆盖本地确实改过的字段。
 * 入参是独立的对象，原先三个版本可继续用于界面展示。
 */
export function mergeCard(remote: CardFields, differences: ReturnType<typeof compareCard>): CardFields {
  const merged = { ...remote }
  for (const difference of differences) {
    if (difference.localChanged) Object.assign(merged, { [difference.field]: difference.mine })
  }
  return merged
}

/**
 * 对照区按已知类型格式化数据。
 * 文本中原有的换行交给样式保留。
 * 图片 ID 用来识别差异，界面不会将其当作任意资源地址。
 */
export function describeField(field: keyof CardFields, value: CardFields[keyof CardFields]) {
  if (typeof value === 'boolean') return value ? '允许' : '不允许'
  if (field === 'memoryType') return memoryTypes[value as Card['memoryType']]
  return value || '空'
}
