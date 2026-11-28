<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watchEffect } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { api, commandKey } from '../api/business'
import { useAction } from '../common/useAction'
import { createPalace } from '../palace/engine'
import Inspector from '../palace/Inspector.vue'
import { kinds, MAX_OBJECTS } from '../palace/types'
import type { Item, Kind, Layout, Move, Scene, Ticket, Tool, View } from '../palace/types'
import { useDraft } from '../palace/useDraft'

/**
 * 页面协调资源上传、属性面板和场景保存。
 * 引擎对象保留在组件闭包；界面只持有可序列化的 DTO。
 * 手机切换四个控制面板时，画布继续挂载。
 */
/**
 * 编辑器视图只协调用户动作和表单，
 * 草稿模块维护保存和快照历史。
 * 动作锁面向上传、预检、锁定等需要等待的步骤，
 * 编辑保存队列另行确保数据串行。
 * 不同错误来源会以能重试的提示展示，
 * 画布不可用也可以继续使用属性列表。
 */
const { scene, draft, dirty, past, future, saving, conflict, error, install, commit, history, flush, close } = useDraft()
const { pending, error: actionError, message, run } = useAction()
const viewport = ref<HTMLDivElement>()
/**
 * 画布错误与场景保存错误独立展示，
 * 因为 WebGL 失败时数据库可能仍正常。
 * 资源单独出错也通过这里提示相应名称，
 * 用户依然可打开属性或替换素材。
 */
const canvasError = ref('')
/**
 * 文件输入由用户点击带标题的按钮打开，
 * 接口仍接收标准的 multipart 文件。
 * 各类型的选择器单独保持 accept 提示，
 * 实际文件校验由上传服务执行。
 * 隐藏控件不占据面板布局，
 * 可重复选择同一个文件进行恢复尝试。
 */
const imageInput = ref<HTMLInputElement>()
const modelInput = ref<HTMLInputElement>()
const layoutInput = ref<HTMLInputElement>()
/**
 * 选中状态仅保存业务标识，
 * 物件数组改变时从当前草稿重新定位同一对象。
 * 属性面板跟随选择，
 * 找不到该对象时提示使用场景列表。
 * 面板切换不改变相机、缩放或已选物件，
 * 所以手机可以频繁切换查看属性。
 */
const selected = ref<string | null>(null)
let replaceId: string | undefined
const pane = ref<'inventory' | 'properties' | 'objects' | 'layout'>('inventory')
const view = ref<View>('orbit')
const tool = ref<Tool>('select')
/**
 * 页面只持有短期的预检凭证和摘要，
 * 确认时服务端从数据库取回已验证的候选。
 * 用户取消选择文件不会自动确认旧凭证，
 * 只有面板里的确认按钮才会替换。
 * 重载场景或成功应用后清除凭证，
 * 避免误用上一次操作的结果。
 */
const ticket = ref<Ticket>()
/**
 * 按标识解析选中对象时以当前草稿为准，
 * 更新回包不能短暂恢复旧属性。
 * 撤销或删除后找不到原标识属于正常状态，
 * 面板据此展示空状态。
 */
const current = computed(() => draft.value?.objects.find(item => item.id === selected.value))
/**
 * 初始化完成前没有可修改快照，
 * 禁用会生成或提交摆件的入口。
 * 视角切换可在渲染完成后立即操作，
 * 不依赖账户的写入事务。
 * 工具和面板的中文文案在定义处集中，
 * 三个不同控制组可分别展示按下状态。
 */
const blocked = computed(() => pending.value || !draft.value)
/**
 * 面板名称用于导航按钮及选中描述，
 * 键值用于组件分支。
 * 视角工具的枚举分别流向渲染和交互，
 * 不与持久化物件种类混在一起。
 */
const panels = { inventory: '物件库', properties: '属性', objects: '场景列表', layout: '布局' } as const
const views = { orbit: '鸟瞰', walk: '漫游', top: '顶视' } as const
const tools = { select: '选择', translate: '移动', rotate: '旋转', scale: '缩放' } as const
const directions = { forward: '前进', back: '后退', left: '向左', right: '向右' } as const
/**
 * 物件库只列出不依赖用户文件的图形，
 * 图片和 GLB 则由对应输入验证素材后创建。
 * 既有媒体仍从原列表进入属性，
 * 即使当前面板不显示上传控件。
 */
/**
 * 图标辅助在原型式网格中辨认类型，
 * 文本仍是完整按钮名称，图标不会重复朗读。
 * 对象类型约束来自共享枚举，媒体经各自按钮上传。
 */
const palette = {
  LABEL: '▤', SYMBOL: '✦', BOX: '◇', SPHERE: '●', SOFA: '▰', TABLE: '⊙',
  BED: '▱', FRIDGE: '▯', CABINET: '▣', DESK: '▥', ANIMAL: '♧',
} as const
/**
 * 引擎实例含 WebGL 控制器、DOM 元素及节点，
 * Vue 无需追踪这些高频对象变化。
 * 视图通过明确动作与引擎交互，
 * 保存只从响应式业务快照读取。
 * 没有引擎时可选链让控制器动作安全降级，
 * 不会让整张页面无法操作。
 */
let engine: ReturnType<typeof createPalace> | undefined

/** 读取远端当前版本。冲突中的本地草稿只能由明确放弃操作替换。 */
/**
 * 修改中的草稿需要保留到用户明确放弃，
 * 包括服务器已经返回版本冲突的情况。
 * 成功读取后建立新的基准 revision，
 * 旧的预检也一并失效。
 * 如果请求正在发送则没有稳定的读边界，
 * 当前操作直接等待用户下一次重试。
 */
async function read() {
  if (saving.value) return
  if (dirty.value && !window.confirm('重新加载将放弃未保存的本地修改。继续吗？')) return
  install(await api<Scene>('palace/scene'))
  ticket.value = undefined
}

/**
 * 容器挂载后才能测量并创建渲染资源，
 * 创建失败时显示可读的设备提示。
 * 工程运行时通过回调区分选择和修改，
 * 选中对象时可自动转入属性卡。
 * 初始化由同一页面动作包装，
 * 加载失败可从布局面板再次读取。
 * 文档离开提醒在组件卸载时撤除，
 * 不会影响其他业务页。
 */
onMounted(() => {
  if (viewport.value) {
    try {
      engine = createPalace(viewport.value, {
        select: id => { selected.value = id; if (id) pane.value = 'properties' },
        commit: change,
        error: text => { canvasError.value = text },
      })
    } catch {
      /**
       * 渲染能力不足时仍继续挂载数据库编辑入口，
       * 用户可在属性页读取和修改坐标。
       * 错误只在舞台下方展示一次，
       * 不会将未渲染误判为系统丢失物件。
       */
      canvasError.value = '当前设备无法启动 WebGL；仍可使用物件列表和属性面板。'
    }
  }
  window.addEventListener('beforeunload', beforeUnload)
  void run(read)
})
/**
 * 只要对象集合或选择变化就把状态推给引擎，
 * 相机局部运动无须触发 Vue 渲染。
 * 重新加载和撤销通过同一入口更新图形，
 * 免得页面和 Three.js 出现两个版本。
 * 草稿还没到达时不构造可变编辑节点，
 * 底层仍能绘制固定房屋。
 */
watchEffect(() => {
  if (draft.value) engine?.sync(draft.value, selected.value)
})
/**
 * 退出时显式取消草稿定时器和已安装监听器，
 * 留在别的应用页面不会继续渲染屋内。
 * 引擎负责回收第三方资源，
 * 视图只处理注册在 window 的监听。
 * 活动请求由各自完成或中止，
 * 服务端已经成功的提交继续生效。
 */
onUnmounted(() => {
  window.removeEventListener('beforeunload', beforeUnload)
  close()
  engine?.close()
})

/** 关闭或刷新文档时由浏览器保护未成功保存的草稿。 */
/**
 * 浏览器关页无法等待任意异步保存完成，
 * 由原生对话框保护尚未写入的数据。
 * 已取得持久基线时不打断正常退出，
 * 也不依赖浏览器显示自定义文案。
 * 判断同时考虑仍在上传的动作，
 * 避免关闭窗口时用户误以为已经完成。
 */
function beforeUnload(event: BeforeUnloadEvent) {
  if (!dirty.value && !pending.value) return
  event.preventDefault()
  event.returnValue = true
}
/**
 * 认证失效可以跳回登录，
 * 避免本地历史把用户卡在受保护页面。
 * 上传与应用布局整体仍在进行时暂停页面切换，
 * 让操作完成后再由用户离开。
 * 通常先尝试发送最新编辑，
 * 出现冲突或网络失败时由用户决定是否放弃。
 * 关闭浏览器与应用内导航走各自的处理方式，
 * 以适应浏览器不等待异步路由守卫的情况。
 */
onBeforeRouteLeave(async route => {
  if (route.name === 'login') return true
  if (pending.value) return false
  if (dirty.value && !await flush()) return window.confirm('仍有未保存的宫殿修改。离开并放弃吗？')
  return true
})

/** 视角不计入撤销栈，也不会启动保存请求。 */
/**
 * 先更新工具栏的可见视角，再通知渲染实例，
 * 按钮状态也适用于没有 WebGL 的降级模式。
 * 相机按钮不写入保存队列，
 * 返回页面时默认从鸟瞰进入。
 */
function camera(value: View) {
  view.value = value
  engine?.cameraView(value)
}
/**
 * 工具只是对同一场景选择器和手柄的配置，
 * 不会产生新的对象命令。
 * 漫游状态由视图禁用编辑工具按钮，
 * 这样方向移动不和物件手柄抢同一手势。
 * 相机负责导航方向，
 * 画布手势与四个方向按钮都最终调用引擎。
 */
function mode(value: Tool) {
  tool.value = value
  engine?.tool(value)
}
/**
 * 触摸按钮与键盘都对应同一组方向，
 * 步长和活动边界由引擎管理。
 * 只有漫游工具栏展示按钮，
 * 避免与物件方向轴含义混淆。
 */
function move(direction: Move) {
  engine?.move(direction)
}

/** 精确输入与手柄释放共用不可变更新；锁定物件不能从其它入口修改。 */
function change(item: Item) {
  /**
   * 从现有草稿替换目标条目，
   * 其余对象保留旧引用及顺序。
   * 锁定保护需要检查原始条目，
   * 不能依据来自子控件的新内容判断。
   * 页面动作还未完成时拒绝外部变更通知，
   * 避免在远端快照安装前混入未记录编辑。
   */
  const source = draft.value
  if (!source || source.objects.find(old => old.id === item.id)?.locked || pending.value) return
  commit({ ...source, objects: source.objects.map(old => old.id === item.id ? item : old) })
}

/** 新建物件由服务端再验证，浏览器仅生成新标识与初始摆放位置。 */
function add(kind: Kind, assetId: string | null = null, label?: string) {
  const source = draft.value
  if (!source || source.objects.length >= MAX_OBJECTS) throw new Error(`物件数不能超过 ${MAX_OBJECTS}`)
  /**
   * 平面提示优先放在视线高度附近，
   * 常规家具默认从地面起算。
   * 生成实例标识后再写入列表，
   * 上传的资源标识与摆放实例标识分开。
   * 初始颜色可在属性调整，
   * 损坏的旧场景不会影响创建默认色。
   * 操作完成立即选中新件，
   * 用户可直接键入名字和精确位置。
   */
  const center = kind === 'LABEL' || kind === 'SYMBOL' || kind === 'IMAGE'
  /**
   * 实例标识使用现有浏览器兼容实现，
   * 也支持未采用本机 HTTPS 的部署入口。
   * 添加动作固定生成独立标识，
   * 因此列表可以仅靠 ID 确定选中项。
   * 服务器还会在真实保存时检查唯一性，
   * 不能只依赖浏览器预防冲突。
   */
  const id = commandKey()
  const item: Item = {
    id, kind, name: (label || kinds[kind]).slice(0, 150), text: kind === 'SYMBOL' ? '★' : kinds[kind],
    position: { x: .1, y: center ? 1.25 : 0, z: 1.2 }, rotationYDegrees: 0, scale: 1,
    width: null, height: null, color: '#5369d9', anchor: center ? 'CENTER' : 'FLOOR',
    hidden: false, locked: false, assetId, knowledgeCardId: null,
  }
  /**
   * 把新件追加至末尾便于回到列表寻找，
   * 该顺序会写入场景快照。
   * 保存后标识不会重建，
   * 动作历史仍能定位到同一个实例。
   */
  commit({ ...source, objects: [...source.objects, item] })
  selected.value = id
  pane.value = 'properties'
}

/**
 * 打开对应类型的文件选择器。
 * 新建和替换走同一个上传入口。
 * 替换意图保存的是打开时的对象标识，
 * 新建按钮每次清空旧标识。
 * 用户取消上一轮选择时不会意外复用旧目标。
 */
function chooseMedia(kind: 'IMAGE' | 'GLB', id?: string) {
  replaceId = id
  const input = kind === 'IMAGE' ? imageInput.value : modelInput.value
  input?.click()
}

/** 图片与 GLB 共用原有受保护的媒体上传端点。 */
function upload(event: Event, kind: 'IMAGE' | 'GLB') {
  /**
   * 先取出 File，再清空本地控件的临时选择，
   * 以便用户纠正或重选相同素材。
   * 取消对话框时没有输入，
   * 返回后不创建资源或空物件。
   * 只有成功上传会追加实例，
   * 校验错误保持之前的场景内容。
   * 创建前检查当前对象上限，
   * 尽量避免上传随后无法放入的文件。
   */
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  /**
   * 记录的是开始挑选文件时的对象标识，
   * 即使用户后来切换选中项也不会改错。
   * 上传成功前继续显示原图或原模型，
   * 服务端拒绝时原始物件仍可继续使用。
   * 替换保留旧引用在历史里，
   * 用户可以用撤销恢复之前的资源。
   */
  const target = replaceId
  replaceId = undefined
  input.value = ''
  if (!file) return
  return run(async () => {
    if (!target && (draft.value?.objects.length ?? 0) >= MAX_OBJECTS) throw new Error(`物件数不能超过 ${MAX_OBJECTS}`)
    /**
     * 文件名与 MIME 交给浏览器生成请求，
     * 服务端按文件实际内容判定允许类型。
     * 使用相同的资产端点方便集中应用容量限制，
     * 应用前缀则通过共用请求层自动参与。
     */
    const body = new FormData()
    body.set('file', file)
    const asset = await api<{ id: string; originalName: string }>('assets', 'POST', body)
    /**
     * 物件数量限制只约束实例新增，
     * 不妨碍用户在满场景里更换已有图像。
     * 已有物件通过标识查回当前草稿，
     * 避免用开始上传时的旧属性覆盖位置。
     * 仅替换与对象类型对应的素材，
     * 格式检验由共用上传接口执行。
     */
    if (!target) {
      add(kind, asset.id, asset.originalName)
      return
    }
    // 只更换资源引用，保留物件的尺寸、位置和知识卡关联。
    const source = draft.value
    const item = source?.objects.find(old => old.id === target)
    if (!source || !item || item.locked || item.kind !== kind) return
    canvasError.value = ''
    commit({ ...source, objects: source.objects.map(old => old.id === target ? { ...old, assetId: asset.id } : old) })
  })
}

/** 复制创建独立物件但复用资源；绝不上传第二份相同媒体字节。 */
/**
 * 副本继承图形、精确尺寸与素材引用，
 * 位置平移一小段以免完全重合。
 * 创建前检查当前状态和对象上限，
 * 与从物件库添加走相同容量边界。
 * 紧接着选中新对象，
 * 其后属性修改不会修改原件。
 * 名称会截到后端限制以内，
 * 留出追加副本说明的字符。
 */
function duplicate() {
  const source = draft.value
  const item = current.value
  if (!source || !item || item.locked) return
  if (source.objects.length >= MAX_OBJECTS) throw new Error(`物件数不能超过 ${MAX_OBJECTS}`)
  const id = commandKey()
  commit({ ...source, objects: [...source.objects, {
    ...item, id, name: `${item.name.slice(0, 144)} 副本`,
    position: { ...item.position, x: Math.min(1000, item.position.x + .25) },
  }] })
  selected.value = id
}

/** 删除是可撤销的本地操作，不删除共享媒体资源。 */
/**
 * 删除立即移走场景实例并清空选择，
 * 撤销仍可通过快照恢复原来位置。
 * 资源由资产模块保存，
 * 可能同时被其它对象或知识卡使用。
 * 已经锁定时不会生成删除命令，
 * 后端也会执行相同保护。
 */
function remove() {
  const source = draft.value
  const item = current.value
  if (!source || !item || item.locked) return
  commit({ ...source, objects: source.objects.filter(old => old.id !== item.id) })
  selected.value = null
}

/**
 * 锁定独立提交。先同步在途编辑，再依据服务端版本切换状态。
 * 新版本会重建本地撤销链，避免旧快照隐式解锁物件。
 */
async function lock(next: boolean) {
  /**
   * 记录用户点击时所选对象的标识，
   * 等待保存期间可以切换面板但不会锁错对象。
   * 显式锁定请求必须拿到保存后的版本，
   * 否则可能与本页的自动保存冲突。
   * 服务端回包作为新的权威快照，
   * 锁状态保留到另一设备的读取结果中。
   */
  const id = current.value?.id
  if (!id || !await flush() || !scene.value) return
  install(await api<Scene>(`palace/objects/${id}/lock`, 'PUT', { locked: next, expectedRevision: scene.value.revision }))
}

/** 文件导出使用本地下载，不请求公共路径或泄露存储键。 */
/**
 * 布局与草稿下载由浏览器创建本地 Blob，
 * 不需要可公开访问的文件地址。
 * JSON 缩进便于用户查看场景中引用了什么，
 * 文件内容按 DTO 原样序列化。
 */
function download(name: string, layout: Layout) {
  /**
   * 文件在浏览器从已授权的响应生成，
   * 媒体仍以引用清单保留在原实例。
   * 同一个下载帮助方法也接收未持久化的草稿，
   * 用户处理冲突时无需先覆盖服务器状态。
   * 文件名使用业务语义便于辨认，
   * 点击后短暂保留地址让浏览器消费。
   */
  const url = URL.createObjectURL(new Blob([JSON.stringify(layout, null, 2)], { type: 'application/json' }))
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = name
  anchor.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
/**
 * 导出已保存布局前排空等待的编辑，
 * 使下载反映界面所见的最后一次变更。
 * 失败时保留原数据并给出错误，
 * 不会下载一个被误认为最新的服务器文件。
 * 草稿下载则可以在发生版本冲突时直接工作，
 * 后续可使用布局预检重新验证内容。
 */
async function exportSaved() {
  if (await flush()) download('记忆宫殿布局.json', await api<Layout>('palace/layout/export'))
}
/**
 * 直接从当前编辑器状态构造本地文件，
 * 即使服务端版本已变化也能保存到磁盘。
 * 文件带上住宅草模版本和吸附偏好，
 * 可使用同一布局导入流程预检。
 * 未持久化的图形字段保留在文件正文，
 * 媒体链接仍由服务端在恢复时校验。
 */
function exportDraft() {
  if (scene.value && draft.value) {
    download('记忆宫殿草稿.json', { version: 1, baseLayoutVersion: scene.value.baseLayoutVersion, ...draft.value })
  }
}

/** 先预检后确认替换。用户在两个动作之间继续编辑时拒绝应用过期预检。 */
/**
 * 在读入候选正文前检查文件大小，
 * 防止浏览器为误选的大文件长时间解析。
 * 先提交用户未保存的动作，
 * 待确认的候选才绑定清楚的服务器版本。
 * JSON 解析失败交给同一错误提示处理，
 * 不会更新现有场景或清除选择。
 * 服务器返回数量与凭证，
 * 只有确认按钮才进行替换。
 */
function importLayout(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  return run(async () => {
    if (file.size > 2 * 1024 * 1024) throw new Error('布局文件不能超过 2 MiB')
    if (!await flush()) return
    /**
     * 通过预检的文件仍然只是候选，
     * 页面只更新内容摘要和确认入口。
     * 用户继续改动后场景版本会改变，
     * 旧凭证在服务端校验时会被拒绝。
     */
    ticket.value = await api<Ticket>('palace/layout/import/validate', 'POST', JSON.parse(await file.text()))
  })
}
/**
 * 预检之后若本地还有改动，
 * 先保存并重新预检才能基于新版本应用。
 * 用户确认后只发送预检标识，
 * 服务端再次判断是否有其他窗口保存。
 * 成功时把正式结果装成本地基线，
 * 未增加新锁的布局可用撤销恢复此前快照。
 * 切掉旧选择以免继续对不存在的对象编辑，
 * 更新成功提示以反映已完成的阶段。
 */
async function applyLayout() {
  if (!ticket.value || dirty.value || !window.confirm('确认用已预检的布局替换当前摆件？')) return
  /**
   * 确认后使用服务器返回的物件顺序，
   * 并根据锁定条目判断能否构造反向操作。
   * 保留历史的前提是以前已存在相同的锁定对象，
   * 使撤销不会隐式删除后端禁止删除的条目。
   * 允许普通导入从撤销栈回到原布局，
   * 方便快速比较导入前后的摆放方式。
   */
  const previous = draft.value
  const applied = await api<Scene>(`palace/layout/import/${ticket.value.id}/apply`, 'POST')
  // 新锁定物件必须先显式解锁，旧快照无法直接移除它们。
  const canUndo = applied.objects.every(item => !item.locked ||
    previous?.objects.some(old => old.id === item.id && old.locked))
  install(applied, canUndo ? previous : undefined)
  ticket.value = undefined
  selected.value = null
  message.value = '布局已导入。'
}
</script>

<template>
  <section class="business-view palace-editor">
    <!--
      标题使用用户自己的场景名，
      首次读取时显示页面通用名称。
      保存和历史操作集中在场景级工具区，
      不会因为改看属性或布局而移动位置。
      保存状态可由辅助技术感知，
      错误状态与可用操作紧挨着展示。
    -->
    <header class="view-heading">
      <div>
        <h1>{{ scene?.title ?? '记忆宫殿' }}</h1>
        <p class="view-description">在住宅草模上放置记忆线索，保存后可随时回来复习。</p>
      </div>
      <div class="action-row">
        <span class="palace-save-state" role="status">{{ conflict ? '版本冲突' : saving ? '保存中…' : dirty ? '待保存' : scene ? '已保存' : '正在加载' }}</span>
        <!--
          历史为空时展示禁用状态，
          画布仍可使用浏览工具。
          撤销和重做走和普通编辑一样的保存路径，
          按钮点击不能绕开版本校验。
        -->
        <button :disabled="blocked || !past.length" @click="history('undo')">撤销</button>
        <button :disabled="blocked || !future.length" @click="history('redo')">重做</button>
        <button class="primary" :disabled="blocked || conflict || saving" @click="run(async () => { await flush() })">保存场景</button>
      </div>
    </header>
    <p v-if="error || actionError" class="error" role="alert">{{ error || actionError }}</p>
    <p v-if="message" class="notice" role="status">{{ message }}</p>
    <!--
      冲突时保留画布上的本地草稿，
      继续浏览不会误以为已经覆盖数据库。
      导出草稿提供可恢复的文件，
      重新加载会明确提醒当前修改将被替换。
      这两个按钮不依赖 WebGL 成功启动，
      浏览器不支持渲染仍可取回编辑内容。
    -->
    <div v-if="conflict" class="action-row palace-conflict">
      <button @click="exportDraft">导出本地草稿</button><button :disabled="pending" @click="run(read)">重新加载场景</button>
    </div>
    <!--
      屏幕宽时让舞台和属性并排，
      较窄时保持画布后顺序显示面板。
      视角按钮和编辑工具分组，
      便于用户看清哪些按钮改变观察位置。
      网格开关随场景保存，
      但切换视角属于临时交互。
    -->
    <div class="palace-layout">
      <section class="palace-stage">
        <div class="palace-toolbar">
          <!--
            手机可直接点按视角按钮，
            不要求触控设备存在键盘快捷键。
            按钮状态与手势映射同步，
            切换后的画布继续使用已经载入的媒体。
          -->
          <div class="action-row" aria-label="视角">
            <button v-for="(label, key) in views" :key="key" :aria-pressed="view === key" @click="camera(key)">{{ label }}</button>
          </div>
          <div class="action-row" aria-label="编辑工具">
            <button v-for="(label, key) in tools" :key="key" :aria-pressed="tool === key"
              :disabled="view === 'walk' || pending" @click="mode(key)">{{ label }}</button>
            <!--
              网格开关在加载到真实草稿后出现，
              因为保存出的值从场景记录恢复。
              开关会形成可撤销的场景动作，
              离开时随其他待提交内容一并保存。
            -->
            <label v-if="draft"><input type="checkbox" :checked="draft.gridSnap" :disabled="pending"
              @change="commit({ ...draft, gridSnap: ($event.target as HTMLInputElement).checked })" /> 吸附</label>
          </div>
        </div>
        <!--
          同一个画布容器在三个视角下保持挂载，
          切换控制方式无需重建已加载模型。
          下方提示根据视角告知主要操作，
          漫游显示与键盘同源的四个移动按钮。
          WebGL 错误反馈位置紧贴画布，
          未关闭属性和对象列表。
        -->
        <div ref="viewport" class="palace-viewport palace-live" aria-label="三维宫殿视窗"></div>
        <div class="palace-hint">
          <span v-if="canvasError" role="status">{{ canvasError }}</span>
          <span v-else-if="view === 'walk'">拖动查看四周；方向键、WASD 或下方按钮移动。</span>
          <span v-else>拖动调整视角 · 滚轮或双指缩放 · 选择物件后可拖动手柄</span>
        </div>
        <div v-if="view === 'walk'" class="action-row palace-walk">
          <button v-for="(label, key) in directions" :key="key" @click="move(key)">{{ label }}</button>
        </div>
      </section>
      <section class="panel palace-tools">
        <!--
          侧边控制区按用户动作分屏，
          窄屏只展开一个面板降低页面高度。
          各自独立的按钮提供可访问的选中状态，
          库存选择后可直接回到对象属性。
          列表保留隐藏和锁定项，
          所以即使无法直接点选也能修改其开关。
        -->
        <nav class="palace-tabs" aria-label="宫殿编辑面板">
          <button v-for="(label, key) in panels" :key="key" :aria-pressed="pane === key" @click="pane = key">{{ label }}</button>
        </nav>
        <!--
          常见形状在固定按钮网格中选择，
          资源类物件有各自的上传动作。
          点击添加后显示属性面板，
          手机无需在长页面搜索刚创建的物件。
        -->
        <div v-if="pane === 'inventory'">
          <div class="palace-palette">
            <!--
              整张物件卡都能点击，标签与属性面板类型保持同名。
              移动端网格缩紧间距时仍保留完整的触控面积。
              装饰符号只是图形线索，不承担唯一的状态含义。
              没有可编辑快照时禁用所有创建入口。
              已经上传的资源依旧从场景或属性查找。
            -->
            <button v-for="(icon, kind) in palette" :key="kind" :disabled="blocked" @click="run(async () => add(kind))">
              <span class="palace-item-icon" aria-hidden="true">{{ icon }}</span>{{ kinds[kind] }}
            </button>
          </div>
          <div class="action-row">
            <button :disabled="blocked" @click="chooseMedia('IMAGE')">上传图片</button>
            <button :disabled="blocked" @click="chooseMedia('GLB')">导入 GLB</button>
          </div>
        </div>
        <!--
          属性组件按对象身份重新创建，
          切换选择时不会残留前一件的输入。
          取消选择时保留面板导航，
          用户可从列表或视窗开始新的选择。
        -->
        <div v-else-if="pane === 'properties'">
          <Inspector v-if="current" :key="current.id" :item="current" :busy="pending"
            @change="change" @replace="kind => chooseMedia(kind, current?.id)" @lock="next => run(() => lock(next))" @duplicate="run(async () => duplicate())" @remove="remove" />
          <p v-else class="muted">在画布或场景列表选择一个物件。</p>
        </div>
        <div v-else-if="pane === 'objects'">
          <p v-if="!draft?.objects.length" class="muted">场景还没有摆件。</p>
          <!--
            对象列表使用真实名字和类型提示，
            重名也有独立的数据库标识。
            隐藏、锁定项仍然可以定位，
            从列表打开属性不会改变它们的位置。
          -->
          <ul class="record-list palace-list">
            <li v-for="item in draft?.objects" :key="item.id">
              <button :aria-pressed="item.id === selected" @click="selected = item.id; pane = 'properties'">
                <strong>{{ item.name }}</strong><small>{{ item.locked ? '已锁定' : item.hidden ? '隐藏' : kinds[item.kind] }}</small>
              </button>
            </li>
          </ul>
        </div>
        <!--
          导入先展示服务器预检数量，
          用户再明确确认替换。
          保留服务器正常导出与本地草稿导出，
          以适应普通下载和编辑冲突两种场景。
          重新加载动作同样可从此处进入，
          用于接收其他窗口提交后的最新状态。
        -->
        <div v-else class="palace-layout-panel">
          <p>布局文件记录摆件与素材引用，可在当前实例内导出和恢复。</p>
          <div class="action-row">
            <button :disabled="blocked || conflict" @click="run(exportSaved)">导出布局</button>
            <button :disabled="blocked" @click="exportDraft">导出草稿</button>
            <button :disabled="blocked || conflict" @click="layoutInput?.click()">选择布局文件</button>
          </div>
          <!--
            只有已通过预检的文件才能显示确认区域，
            可先对照物件量和素材量。
            尚有未保存编辑时暂时禁用确认，
            避免随手应用过期版本。
          -->
          <section v-if="ticket" class="palace-ticket" aria-label="布局预检">
            <p>预检通过：{{ ticket.objects }} 个物件、{{ ticket.resources }} 个素材引用。</p>
            <button class="primary" :disabled="pending || dirty" @click="run(applyLayout)">确认替换布局</button>
          </section>
          <button :disabled="pending || saving" @click="run(read)">重新加载场景</button>
        </div>
      </section>
    </div>
    <!--
      三类本地文件选择复用当前组件生命周期，
      不额外打开网页或导航到静态根路径。
      文件仅在各自的 change 事件上传或解析，
      取消选文件不会改变原数据。
      从 DOM 隐藏原生输入避免重复控件，
      面板按钮提供对应的可操作文字。
    -->
    <input ref="imageInput" type="file" accept="image/png,image/jpeg,image/webp" hidden @change="upload($event, 'IMAGE')" />
    <input ref="modelInput" type="file" accept=".glb,model/gltf-binary" hidden @change="upload($event, 'GLB')" />
    <input ref="layoutInput" type="file" accept=".json,application/json" hidden @change="importLayout" />
  </section>
</template>
