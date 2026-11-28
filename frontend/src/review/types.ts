/**
 * Training API 的公开类型。
 * 服务器保存当前题和队列，
 * 前端不通过本地数组猜测进度。
 * 未揭晓时 reveal 为 null，
 * 视图没有提前渲染答案的输入。
 */
export type Mode = 'SMART' | 'DUE' | 'MIX' | 'SINGLE'
export const modes = { SMART: '智能优先', DUE: '仅到期', MIX: '随机巩固', SINGLE: '单卡训练' } as const
export const ratings = { AGAIN: '忘记', HARD: '困难', GOOD: '记得', EASY: '轻松' } as const
export type Rating = keyof typeof ratings
export const statuses = { ACTIVE: '训练中', COMPLETED: '本次训练完成', ENDED: '已主动结束', EXPIRED: '会话已过期' } as const

/**
 * 今日额度来自用户自然日内实际完成评分，
 * 预览从不预扣。
 */
/**
 * 接口把总额度和新卡额度分别表达。
 * 已评分量不可与队列长度混淆。
 * 未开始的卡可作为智能训练候选。
 * 已学到期量用于今日复习预览。
 * 新卡即使内部存在起始日期也不在该计数。
 * 用户可从这些信息判断可选训练模式。
 */
export interface Plan {
  dailyLimit: number
  newLimit: number
  graded: number
  fresh: number
  remaining: number
  remainingNew: number
  due: number
  learned: number
  newCards: number
}

/** 只有坚实保存的结果才进入进度。跳过与评分分别展示。 */
/**
 * total 是实际选中的卡片数。
 * graded 只计算有效评分。
 * skipped 只计算最终退出的题。
 * 两者之和可用于显示处理进度。
 * 第一次稍后再做仍属于候选。
 */
interface Progress {
  total: number
  graded: number
  skipped: number
  status: keyof typeof statuses
}

/**
 * 题目版本用于拒绝旧页面的写入。
 * 卡片内容变更后服务端仅允许跳过或结束。
 *
 * 题目的分类和问题在回忆阶段可见。
 * 回忆持久内容可显示给用户本人。
 * 提示标记表示是否将此题计作独立样本。
 * 即使刷新也不重新生成标记。
 * 揭晓之前不会收到可渲染的图片标识。
 * 快照失效后题目文本可以为空。
 */
interface Question {
  id: string
  cardId: string
  question: string | null
  category: string
  memoryType: string
  recall: string
  hintUsed: boolean
  hint: string | null
  skipCount: number
  version: string
  stale: boolean
  reveal: null | {
    answer: string
    mnemonic: string
    practiceScene: string
    imageId: string | null
    practice: string
  }
}
/**
 * 会话有自己的持久 ID。
 * 当前题变化不会改变会话地址。
 * 记录的请求张数可大于实际队列。
 * 进度里 total 才是实际训练规模。
 * 完成时 current 为 null。
 */
export interface Session {
  id: string
  mode: Mode
  requestedLimit: number
  progress: Progress
  current: Question | null
}

/** 概览与分析页共享服务端指标定义。 */
/**
 * 活动卡数量使用当前未归档范围。
 * 历史分数可以包含现在已经归档的卡。
 * 准确率用小数传输而非带百分号的字符串。
 * 无可用独立样本以 null 表达。
 * 实践只计算用户提交过的文本记录。
 */
export interface Summary {
  activeCards: number
  due: number
  todayGraded: number
  totalReviews: number
  practices: number
  independentAccuracy: number | null
}
/**
 * 日期保持服务端给定的自然日文本。
 * 当天次数是聚合整数。
 * 可以同时显示数值和视觉比例。
 * 没有数据的日期仍存在并等于零。
 * 前端无需将日期重新解释成 UTC。
 */
export interface DayCount { day: string; count: number }
/**
 * 待巩固行是卡库的摘要链接。
 * 预测时间属于单卡持久排期。
 * 遗忘次数来自向重学的转移记录。
 * 难度为空时视图可以省略该指标。
 * 这些字段不构成对用户能力的诊断。
 */
export interface WeakCard {
  id: string
  title: string
  lapseCount: number
  difficulty: number | null
  dueAt: string
}
