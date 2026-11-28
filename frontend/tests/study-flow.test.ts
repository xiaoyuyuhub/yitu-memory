import { describe, expect, it } from 'vitest'
import { compareCard, mergeCard, type CardFields } from '../src/knowledge/cardComparison'
import { unavailableTraining, type Plan } from '../src/review/types'

describe('卡片对比与合并', () => {
  it('保留远端独有变化，重叠字段使用用户明确选择的本地改动', () => {
    const base: CardFields = {
      title: '旧标题', original: '原文', category: '旧分类', memoryType: 'CONCEPT',
      question: '问题', answer: '旧答案', mnemonic: '', practiceScene: '', visualAssetId: '旧图片', allowAi: true,
    }
    const mine = { ...base, answer: '我的答案', visualAssetId: null }
    const remote = { ...base, answer: '远端答案', category: '远端分类', allowAi: false }
    const differences = compareCard(base, mine, remote)
    expect(differences.map(row => row.field)).toEqual(['category', 'answer', 'visualAssetId', 'allowAi'])
    expect(mergeCard(remote, differences)).toEqual({ ...remote, answer: '我的答案', visualAssetId: null })
    expect(remote.answer).toBe('远端答案')
  })
})

describe('训练开始提示', () => {
  const plan: Plan = {
    dailyLimit: 8, newLimit: 3, graded: 0, fresh: 0, learned: 2,
    remaining: 8, remainingNew: 3, due: 0, mixEligible: 0, newCards: 0,
  }
  it('学习步骤未到期时阻止发空的批量请求，单卡资格保留给服务端', () => {
    expect(unavailableTraining(plan, 'SMART', false)).toContain('下一次复习还没到')
    expect(unavailableTraining(plan, 'MIX', false)).toContain('没有可巩固的卡')
    expect(unavailableTraining(plan, 'DUE', false)).toContain('没有到期的卡')
    expect(unavailableTraining(plan, 'SMART', true)).toBe('')
    expect(unavailableTraining({ ...plan, mixEligible: 1 }, 'MIX', false)).toBe('')
    expect(unavailableTraining({ ...plan, newCards: 2 }, 'SMART', false)).toBe('')
    expect(unavailableTraining({ ...plan, remaining: 0 }, 'SMART', true)).toContain('次数已经用完')
  })
})
