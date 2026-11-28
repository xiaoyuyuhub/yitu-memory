/**
 * 记忆类型用于分类筛选和表单选项。
 * AUTO 只属于原文收集，
 * 手工稿件和成品使用明确类型。
 *
 * 这里集中展示正式类型的中文文案。
 * 同一选项既用于加工又用于卡片筛选。
 * 改变展示词不会改变服务端的枚举值。
 * 笔记状态的标签只反映服务器回包。
 * 用户操作不会直接将状态改成已入库。
 */
export const memoryTypes = {
  CONCEPT: '概念', SEQUENCE: '顺序', SCENARIO: '情景', HABIT: '习惯', PRINCIPLE: '原则',
} as const
export type MemoryType = keyof typeof memoryTypes
export const noteStatuses = {
  INBOX: '待加工', REVIEW_READY: '待确认', CONVERTED: '已入库',
  PROCESSING: '加工中', DELETED: '已删除',
} as const

/**
 * 原文可单独更新或软删除。
 * allowAi 只表示是否允许明确发起模型加工，
 * 不会因保存而自动调用。
 */
export interface NoteInput {
  title: string
  original: string
  category: string
  requestedType: MemoryType | 'AUTO'
  allowAi: boolean
}
/**
 * 前端保存直出的 UUID 与版本字符串。
 * 展示原文时不会解析这些字段。
 * 版本仅在下一次更新或删除时回传。
 * 后端用该值判断之前的读取是否过期。
 */
export interface Note extends NoteInput {
  id: string
  status: keyof typeof noteStatuses
  version: string
}

/**
 * 成品和草稿共用同一表单数据。
 * 图片可通过 ID 预览、替换或解绑，
 * null 明确表示未关联资源。
 */
export interface Content {
  title: string
  category: string
  memoryType: MemoryType
  question: string
  answer: string
  mnemonic: string
  practiceScene: string
  visualAssetId: string | null
}
/**
 * 草稿拥有独立标识和版本。
 * noteId 只负责定位其原文归属关系。
 * 草稿被删除的原文或不同所有者隐藏。
 * 编辑字段不承载用户账号信息。
 * 业务返回同一类型用于创建和恢复。
 */
export interface Draft extends Content {
  id: string
  noteId: string
  version: string
}
export interface NoteDetail {
  note: Note
  draft: Draft | null
  cardId: string | null
}
/**
 * 正式卡复制入库时选定的正文和加工信息。
 * 它之后可以独立维护，不回写源文。
 * 归档标记控制参与训练的资格。
 * 到期时间由服务端保存并随卡片返回。
 * 显示时浏览器可以按本地格式渲染日期。
 * 资产 ID 为空表示当前成品没有关联图像。
 */
export interface Card extends Content {
  id: string
  original: string
  allowAi: boolean
  archived: boolean
  version: string
  dueAt: string
}

/**
 * 多读一行得到是否有下一页，
 * 前端不用根据当前条数猜测。
 */
export interface Page<T> {
  items: T[]
  page: number
  hasMore: boolean
}

/**
 * 上传返回公开 ID，
 * 读取路径统一由 API 助手生成。
 */
export interface Asset {
  id: string
  originalName: string
}

/**
 * 从服务器快照复制编辑字段，
 * 避免将 ID、版本等只读字段随表单改写。
 * 草稿与成品在这个边界共用结构。
 */
export function contentFrom(source: Content): Content {
  /**
   * 此处列出允许编辑的字段而非拷贝整个对象。
   * 选择别的记录时由页面重新构造独立快照。
   * 表单比较从同一字段顺序产生的快照。
   * 服务器返回的确认状态不会被写回输入。
   * 图片解绑保留 null，服务端区别于未指定。
   * 后续增加稿件字段应与后端 DTO 同时演进。
   */
  return {
    title: source.title, category: source.category, memoryType: source.memoryType,
    question: source.question, answer: source.answer, mnemonic: source.mnemonic,
    practiceScene: source.practiceScene, visualAssetId: source.visualAssetId,
  }
}
