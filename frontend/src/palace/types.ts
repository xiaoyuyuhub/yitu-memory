/**
 * 浏览器只持有场景数据，Three.js 对象留在引擎闭包。
 * 坐标以米为单位，Y 为离地高度，旋转统一用度。
 */
/**
 * 使用服务端枚举作为对象类型的稳定标识，
 * 显示名称可在界面调整而不改变协议。
 * 饰品与模型共用一个物件 DTO，
 * 让持久化、撤销和导入使用同一形态。
 * 两个媒体类型由上传入口创建，
 * 不会出现在无素材即可创建的按钮中。
 */
export const kinds = {
  LABEL: '文字标签', SYMBOL: '符号', IMAGE: '图片画框', GLB: 'GLB 模型',
  BOX: '方块', SPHERE: '球体', SOFA: '沙发', TABLE: '圆桌', BED: '床',
  FRIDGE: '冰箱', CABINET: '柜子', DESK: '办公桌', ANIMAL: '想象动物',
} as const
export type Kind = keyof typeof kinds

/** 视角和编辑手柄分别切换；相机状态不改动摆件。 */
export type View = 'orbit' | 'top' | 'walk'
/**
 * 编辑模式只描述画布当前工作方式，
 * 可安全在物件选中后切换。
 * 选择模式与三种可变换模式分离，
 * 使用户能单纯选取而不误改对象。
 * 漫游移动方向独立于工具，
 * 通过专用按钮及键盘映射调用。
 */
export type Tool = 'select' | 'translate' | 'rotate' | 'scale'
export type Move = 'forward' | 'back' | 'left' | 'right'

/** 与后端共用明确的公开快照字段。 */
/**
 * 水平坐标以房间固定平面为参考，
 * 纵向使用 Three.js 的 Y 轴。
 * 属性面板显示单位，
 * 拖拽回调和手输可互相检查。
 * 序列化到服务端后仍保持三轴结构，
 * 以免落地物和悬挂物共享同一低维坐标。
 */
export interface Position { x: number; y: number; z: number }
/**
 * 每个 ID 只对应单一实例，
 * 复制一个对象生成新的实例标识。
 * 名称用于查找，
 * 文字与颜色可以形成明显的提示内容。
 * 宽高为局部几何尺寸，
 * 整个物件的缩放则使用统一比例。
 * 普通形状由运行时生成，
 * 图片和模型则从素材端点获取。
 * 知识卡关联保存可选引用，
 * 因此独立宫殿也可在没有卡片时使用。
 */
export interface Item {
  id: string
  kind: Kind
  name: string
  text: string
  position: Position
  rotationYDegrees: number
  scale: number
  width: number | null
  height: number | null
  color: string | null
  anchor: 'FLOOR' | 'CENTER'
  hidden: boolean
  locked: boolean
  assetId: string | null
  knowledgeCardId: string | null
}
/**
 * 草稿描述最终预期摆件和吸附偏好，
 * 包括删除后可能存在的空列表。
 * 服务端快照额外提供场景身份与版本，
 * 用于将后续保存绑定准确的起点。
 * 不把草稿修改为局部 JSON 差异，
 * 防止撤销或导入绕开最终一致校验。
 */
export interface Draft { gridSnap: boolean; objects: Item[] }
export interface Scene extends Draft { id: string; title: string; baseLayoutVersion: string; revision: string }
/**
 * 布局版本描述文件格式，
 * 草模版本描述坐标参考。
 * 两项版本独立于数据库 revision，
 * 这样布局能被验证而不受导出时的版本号限制。
 * 预检凭证提供到期时间和数量，
 * 不要求浏览器在确认步骤重复传输文件。
 */
export interface Layout extends Draft { version: 1; baseLayoutVersion: string }
export interface Ticket { id: string; revision: string; objects: number; resources: number; expiresAt: string }


/**
 * 与服务端场景上限一致。
 * 仅限制画布上的业务摆件，草模墙体和辅助网格不计入。
 * 后端仍会核对来自浏览器或导入布局的实际数量。
 */
export const MAX_OBJECTS = 500
