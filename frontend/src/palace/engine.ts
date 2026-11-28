import * as T from 'three'
import { OrbitControls } from 'three/addons/controls/OrbitControls.js'
import { TransformControls } from 'three/addons/controls/TransformControls.js'
import { alignShape, apartment, disposeShape, localShape, mediaShape } from './objects'
import type { Draft, Item, Move, Tool, View } from './types'

/** 挂载到视窗的渲染实例拥有全部 Three.js 对象。 */
/**
 * 逻辑对象的根节点用于拾取与变换，
 * 每件摆件的所有可见子节点都可追溯到这个根。
 * 形状与加载控制器作为可替换资源保存，
 * 模型加载回调可以确认当前记录仍有效。
 * 变换参数留在数据对象中，
 * 便于在手柄拖动后计算业务缩放。
 */
interface Mounted {
  group: T.Group
  shape: T.Object3D
  key: string
  data: Item
  controller: AbortController
}
/** 引擎把选中与手柄提交通过回调交回编辑器。 */
/**
 * 点选结果通过物件标识回传，
 * 选空地时提交空标识。
 * 持久化动作由页面写入历史，
 * 引擎不读取网络场景版本。
 * 渲染错误独立报告，
 * 属性面板可在不可渲染时继续工作。
 */
interface Actions {
  select: (id: string | null) => void
  commit: (item: Item) => void
  error: (message: string) => void
}

/**
 * 相机、点选、变换和资源处理的运行时。
 * 通过场景 DTO 同步变换和模型，对未改变形状复用当前 GPU 资源。
 * 渲染由事件驱动，静止时没有动画循环。
 */
export function createPalace(container: HTMLDivElement, actions: Actions) {
  /**
   * 画布使用容器控制布局，
   * 无需将设备像素直接写成元素宽度。
   * 允许键盘聚焦，
   * 让漫游快捷键限定在编辑视窗内。
   * 页面离开时由同一实例释放上下文，
   * 避免单页路由多次进入后耗尽浏览器上限。
   */
  const renderer = new T.WebGLRenderer({ antialias: true, alpha: true })
  const canvas = renderer.domElement
  canvas.tabIndex = 0
  canvas.setAttribute('aria-label', '三维宫殿编辑画布')
  container.append(canvas)
  /**
   * 房屋和物件共享同一米制坐标系，
   * 网格只作为对齐参考。
   * 地面网格略微抬起，
   * 以减少深度缓冲导致的共面闪烁。
   * 半球光模拟上下方向亮度差，
   * 定向光突出家具立体轮廓。
   * 透明画布显示舞台下的浅蓝渐变，
   * 切换视角时更容易辨认空白区和实际地板。
   */
  const scene = new T.Scene()
  const room = apartment()
  const grid = new T.GridHelper(16, 64, '#6e85a5', '#a9bbd1')
  grid.position.y = .025
  scene.add(room, grid, new T.HemisphereLight('#ffffff', '#9a7c6d', 2.6))
  const sunlight = new T.DirectionalLight('#fff5e9', 1.8)
  sunlight.position.set(6, 8, 4)
  scene.add(sunlight)
  /**
   * 透视镜头同时用于漫游和鸟瞰，
   * 顶视通过固定旋转方向获得平面构图。
   * 两个控制器共用一张画布，
   * 拖拽物件期间暂停相机拖动。
   * 辅助操作控件作为单独节点，
   * 不会被写入物件列表或参加拾取。
   * 场景相机与网格的临时状态不得推进数据库版本，
   * 这样只浏览页面也能保持历史干净。
   */
  const camera = new T.PerspectiveCamera(42, 1, .05, 160)
  const orbit = new OrbitControls(camera, canvas)
  // 只给观察镜头加入阻尼，拖动精确物件仍直接提交坐标。
  // 减少动态效果的设备沿用直接转动，不增加惯性。
  const damped = !window.matchMedia('(prefers-reduced-motion: reduce)').matches
  orbit.enableDamping = damped
  orbit.dampingFactor = .18
  const hand = new TransformControls(camera, canvas)
  scene.add(hand.getHelper())
  /**
   * 记录由稳定的业务标识索引，
   * 数组重排不会造成素材重新装载。
   * 删除场景行时先处理绘制节点，
   * 异步返回也会复核对应标识。
   * 绘制状态与 Vue 响应式对象保持独立，
   * 避免渲染对象被深层代理。
   */
  const entries = new Map<string, Mounted>()
  const ray = new T.Raycaster()
  let active: string | null = null
  let view: View = 'orbit'
  let tool: Tool = 'select'
  /**
   * 动画帧标识为零意味着当前没有排队的绘制，
   * 非零帧保留取消句柄。
   * 手柄释放与点选分别走不同回调，
   * 因此需要记录拖动和按下的状态。
   * 漫游方向采用先偏航再俯仰，
   * 左右移动不会因俯仰产生高度变化。
   */
  let frame = 0
  let stopped = false
  let dragging = false
  let press: { id: number; x: number; y: number; moved: boolean } | undefined
  const look = new T.Euler(0, 0, 0, 'YXZ')

  /** 一次交互可发多个 change 事件，但同帧只绘制一次。 */
  function render() {
    if (stopped || frame) return
    /**
     * 由浏览器选择合适的时机重绘，
     * 当前事件只更新内存中的几何和相机。
     * 拖拽、容器缩放、图片加载完成可以共用这次绘制，
     * 避免几个来源抢占同一帧。
     * 已经退出场景时忽略迟到的回调，
     * 因为 GPU 上下文已由页面关闭。
     */
    frame = requestAnimationFrame(() => {
      frame = 0
      if (stopped) return
      // update 只有姿态变化时才发出下一次 change，静止场景不持续重绘。
      if (damped && !dragging && view !== 'walk') orbit.update()
      renderer.render(scene, camera)
    })
  }

  /** 根据容器真实尺寸更新画布，窄屏限制像素比。 */
  function resize() {
    const { clientWidth: width, clientHeight: height } = container
    if (!width || !height) return
    /**
     * 移动端优先保持输入响应，
     * 主动限制高分屏的实际像素数。
     * 相机视锥依据 CSS 视窗尺寸，
     * 与渲染缓冲实际像素倍率无关。
     * 缩放只更新画布缓冲，
     * 页面布局继续由样式表负责，
     * 这也避免尺寸观察器交替触发。
     */
    renderer.setPixelRatio(Math.min(window.devicePixelRatio, width <= 600 ? 1.25 : 1.75))
    renderer.setSize(width, height, false)
    camera.aspect = width / height
    camera.updateProjectionMatrix()
    render()
  }

  /** 当前选中物件、可见状态和工具共同决定手柄是否可用。 */
  function attach() {
    const entry = active ? entries.get(active) : undefined
    if (!entry || entry.data.locked || entry.data.hidden || tool === 'select' || view === 'walk') {
      hand.detach()
      return
    }
    /**
     * 旋转只绕竖直轴，
     * 与业务模型持久化的方向一致。
     * 平移仍显示高度轴，
     * 可将标签放到房间上方。
     * 缩放通过手柄暂时预览，
     * 统一比例将在手势结束时归并。
     */
    hand.setMode(tool)
    /**
     * 手柄辅助线使用世界竖直轴，
     * 家具旋转不包含翻转和侧倾。
     * 伸缩时各轴可临时产生不同的比例，
     * 松手后的持久化值是统一比例。
     * 附着在实例顶层节点意味着，
     * 无论素材有多少子部件都一起移动。
     */
    hand.showX = tool !== 'rotate'
    hand.showZ = tool !== 'rotate'
    hand.showY = true
    hand.attach(entry.group)
  }

  /** 切换浏览方式时保留摆件位置和当前编辑数据。 */
  function cameraView(next: View) {
    // 清除上一视角剩余的惯性，再定位到新视角起点。
    // 漫游的四元数由其自身控制，不与轨道控制器混用。
    if (damped && view !== 'walk') {
      orbit.enableDamping = false
      orbit.update()
      orbit.enableDamping = true
    }
    view = next
    /**
     * 统一的观察中心覆盖主要房间与过道。
     * 从顶视只允许平移和缩放，
     * 防止拖动改变视角语义。
     * 极小的水平偏移保持相机姿态稳定，
     * 避免沿相机上方向的严格奇点。
     * 漫游使用人眼高度并位于玄关，
     * 左拖右拖只调整观察方向。
     */
    orbit.target.set(-.4, 0, -.25)
    if (view === 'top') camera.position.set(-.4, 17, -.249)
    else if (view === 'walk') {
      camera.position.set(3.1, 1.58, 3.25)
      look.set(0, -.2, 0)
    } else camera.position.set(8.7, 9, 11)
    /**
     * 漫游方向由本地欧拉量控制，
     * 暂停轨道控制器后没有两个相机写入者。
     * 读到顶视状态时保留轨道的缩放能力，
     * 并避免用户不小心改变观察角度。
     * 调整完相机重新判断手柄是否应该显示，
     * 因此从漫游回到编辑时能恢复所选物件。
     */
    orbit.enabled = view !== 'walk'
    orbit.enableRotate = view === 'orbit'
    if (view === 'walk') camera.quaternion.setFromEuler(look)
    else orbit.update()
    attach()
    render()
  }

  /** 低速步进，用键盘和手机方向键共用同一入口。 */
  function move(direction: Move) {
    if (view !== 'walk') return
    /**
     * 移动由当前朝向计算，
     * 所以面对不同房间时前进仍遵循视觉方向。
     * 将向量投影在地板上，
     * 向下看也不会穿过地板。
     * 范围限制在草模外包区域，
     * 墙体碰撞留给更详细的场景模型。
     * 按钮一步与键盘一步一致，
     * 避免不同设备积累不一样的位移。
     */
    const forward = camera.getWorldDirection(new T.Vector3())
    forward.y = 0
    forward.normalize()
    const right = forward.clone().cross(camera.up).normalize()
    const offset = direction === 'forward' ? forward : direction === 'back' ? forward.negate()
      : direction === 'left' ? right.negate() : right
    camera.position.addScaledVector(offset, .26)
    camera.position.x = T.MathUtils.clamp(camera.position.x, -4.9, 4.4)
    camera.position.z = T.MathUtils.clamp(camera.position.z, -5.3, 3.7)
    render()
  }

  /** 手柄释放后只提交一次持久变更，并统一为业务缩放比例。 */
  function commitTransform() {
    const entry = active ? entries.get(active) : undefined
    if (!entry || !dragging || entry.data.locked) return
    const group = entry.group
    /**
     * 任一轴上的手柄都可形成等比缩放，
     * 取最偏离原比例的轴作为意图。
     * 精度限制减少浮点抖动重复写入，
     * 角度转换在引擎边界完成。
     * 坐标和比例在提交前按服务边界收拢，
     * 以免拖动溢出变成一次必然失败的自动保存。
     * 事件只回传一个完整对象，
     * 页面能据此保留原快照用于撤销。
     */
    const scale = [group.scale.x, group.scale.y, group.scale.z]
      .reduce((a, b) => Math.abs(a - entry.data.scale) >= Math.abs(b - entry.data.scale) ? a : b)
    const coord = (v: number) => T.MathUtils.clamp(Number(v.toFixed(3)), -1000, 1000)
    actions.commit({
      ...entry.data, position: { x: coord(group.position.x), y: coord(group.position.y), z: coord(group.position.z) },
      rotationYDegrees: Number(T.MathUtils.radToDeg(group.rotation.y).toFixed(2)) % 360,
      scale: T.MathUtils.clamp(Number(scale.toFixed(3)), .05, 10),
    })
  }

  /** 只在图形字段变化时替换形状，变换位移不重载资源。 */
  function install(item: Item, key: string) {
    /**
     * 根节点在资产到达前已经存在，
     * 因此可立即选择并调整它的位置。
     * 占位几何使用同样的锚点规则，
     * 异步替换不会重新生成业务标识。
     * 在异步解析尚未完成时允许再次编辑，
     * 回调必须检查记录身份，
     * 以免把旧资源插回重做后的场景。
     */
    const group = new T.Group()
    group.userData.item = item.id
    const shape = localShape(item)
    alignShape(shape, item)
    group.add(shape)
    scene.add(group)
    const controller = new AbortController()
    /**
     * 每次替换产生新的中止信号，
     * 已销毁节点可以通知底层 fetch 停止。
     * 解析完成比网络取消更晚的情况仍可能发生，
     * 这时直接销毁解析结果。
     * 使用当时最新的对象锚点，
     * 并释放已经从场景摘除的占位图形。
     * 出错仍保留物件和占位外观，
     * 允许用户删除出错对象或重新上传。
     */
    const entry: Mounted = { group, shape, key, data: item, controller }
    if (item.assetId) void mediaShape(item, controller.signal).then(asset => {
      if (stopped || entries.get(item.id) !== entry) {
        disposeShape(asset)
        return
      }
      alignShape(asset, entry.data)
      disposeShape(entry.shape)
      entry.shape = asset
      group.add(asset)
      render()
    }).catch(() => {
      if (!controller.signal.aborted) actions.error(`${item.name} 的资源无法显示，可在属性中替换。`)
    })
    return entry
  }

  /** 移除对象也取消尚未开始展示的资源读取。 */
  /**
   * 媒体节点和业务记录可以处在不同的完成阶段，
   * 删除时统一标明当前加载已不再需要。
   * 节点从场景树分离后不会命中拾取射线，
   * 也不会被下一次重绘带回。
   * 媒体原始文件独立存在于服务端，
   * 清除绘制节点不影响后续撤销时重载。
   */
  function remove(entry: Mounted) {
    entry.controller.abort()
    disposeShape(entry.shape)
    entry.group.removeFromParent()
  }

  /**
   * 将草稿同步到可视对象。
   * 先清理已移除的层级，再应用坐标和选择。
   * 导入、撤销和重新加载都走这个入口。
   */
  function sync(draft: Draft, selected: string | null) {
    /**
     * 先释放消失的记录，
     * 再按对象顺序同步可见节点。
     * 通过图形输入得到缓存键，
     * 位置、旋转、比例改变无需重新解码。
     * 形状依赖的颜色、大小、文字和素材标识改变时，
     * 才开始构造新的资源。
     * 选中对象可能在撤销中消失，
     * 手柄在所有节点同步完以后再绑定。
     */
    const incoming = new Set(draft.objects.map(item => item.id))
    for (const [id, entry] of entries) if (!incoming.has(id)) {
      remove(entry)
      entries.delete(id)
    }
    for (const item of draft.objects) {
      const key = JSON.stringify([item.kind, item.color, item.width, item.height, item.text, item.name,
        item.anchor, item.assetId])
      let entry = entries.get(item.id)
      if (entry?.key !== key) {
        if (entry) remove(entry)
        entry = install(item, key)
        entries.set(item.id, entry)
      }
      /**
       * 把数据对象替换到记录中，
       * 随后拖动可基于最新属性创建命令。
       * 用角度构造三维旋转量，
       * 避免在数据库混用度与弧度。
       * 隐藏对象仍保持定位和原资源，
       * 再次显示时可立即恢复。
       * 吸附作用只在用户操纵手柄时开启，
       * 不修正精确输入的坐标。
       */
      entry.data = item
      entry.group.position.set(item.position.x, item.position.y, item.position.z)
      // 将 Y 设为欧拉角的首轴，
      // 这样纯 Y 旋转超过九十度时，
      // 控制器回写四元数也不会改用 X、Z 表达同一个方向。
      entry.group.rotation.set(0, T.MathUtils.degToRad(item.rotationYDegrees), 0, 'YXZ')
      entry.group.scale.setScalar(item.scale)
      entry.group.visible = !item.hidden
    }
    /**
     * 网格显示与平移吸附共用用户偏好，
     * 拖动时每格对应四分之一米。
     * 旋转吸附采用十五度间隔，
     * 对应服务端可以保留的角度精度。
     * 用属性输入编辑时不经过控制器，
     * 因此用户仍可在格线之间选择精确位置。
     */
    grid.visible = draft.gridSnap
    hand.setTranslationSnap(draft.gridSnap ? .25 : null)
    hand.setRotationSnap(draft.gridSnap ? Math.PI / 12 : null)
    active = selected
    attach()
    render()
  }

  /** 单击点选与拖拽相机区分；手柄获得输入后不重复触发选中。 */
  function down(event: PointerEvent) {
    /**
     * 跟踪主指针用来区分轻点与拖动，
     * OrbitControls 自己管理多指视角手势。
     * 捕获只在漫游时生效，
     * 用户拖出视窗边缘后仍能收到结束事件。
     * 手柄已接管输入时把当前位置记作已移动，
     * 避免松开时误选手柄后方的家具。
     */
    if (!event.isPrimary) return
    press = { id: event.pointerId, x: event.clientX, y: event.clientY, moved: dragging }
    if (view === 'walk') canvas.setPointerCapture(event.pointerId)
  }
  /**
   * 每次移动量取自上一个处理点，
   * 第一次超过阈值才认作手势。
   * 漫游垂直角度被限制在人眼可操作的范围，
   * 防止继续旋转导致视角倒转。
   * 其他视角由专用控制器处理，
   * 当前处理只为它们标记是否应跳过点选。
   */
  function turn(event: PointerEvent) {
    if (press?.id !== event.pointerId) return
    const dx = event.clientX - press.x
    const dy = event.clientY - press.y
    if (!press.moved && Math.hypot(dx, dy) < 5) return
    press.moved = true
    if (view !== 'walk') return
    look.y -= dx * .005
    look.x = T.MathUtils.clamp(look.x - dy * .005, -1.1, 1.1)
    press.x = event.clientX
    press.y = event.clientY
    camera.quaternion.setFromEuler(look)
    render()
  }
  /**
   * 指针结束时先释放跟踪标记，
   * 取消事件或者从漫游退出时不拾取。
   * 射线坐标使用画布实际边界，
   * 避免窄屏滚动后用错视窗坐标。
   * 只向可见摆件发射选择射线，
   * 地板及工具手柄不拦截业务选中。
   * 命中的子网格沿父节点找标识，
   * 多部件家具仍选中同一物件。
   */
  function up(event: PointerEvent) {
    if (press?.id !== event.pointerId) return
    const moved = press.moved
    press = undefined
    if (moved || view === 'walk' || event.type !== 'pointerup') return
    /**
     * 射线转换把视口坐标归一化到裁剪空间，
     * 确保画布放在不同布局下仍可点选。
     * 浏览器指针的纵坐标向下，
     * 射线输入纵轴则向上。
     * 计算只依赖最近画布边界，
     * 跨屏幕缩放后无需维护坐标缓存。
     */
    const bounds = canvas.getBoundingClientRect()
    ray.setFromCamera(new T.Vector2(
      (event.clientX - bounds.left) / bounds.width * 2 - 1,
      -(event.clientY - bounds.top) / bounds.height * 2 + 1,
    ), camera)
    const roots = [...entries.values()].filter(entry => entry.group.visible).map(entry => entry.group)
    let node: T.Object3D | undefined = ray.intersectObjects(roots, true)[0]?.object
    while (node && !node.userData.item) node = node.parent ?? undefined
    actions.select(node?.userData.item ?? null)
  }

  /** 只在画布拥有焦点时拦截漫游按键。 */
  function key(event: KeyboardEvent) {
    /**
     * 仅拦截明确支持的移动键，
     * 普通页面滚动和属性框输入不受影响。
     * 方向键和字母键映射到同一种移动动作，
     * 画布聚焦时浏览器无需再处理默认滚动。
     * 点击布局外控件时，
     * 该监听器不会抢占表单焦点。
     */
    const directions: Record<string, Move> = {
      w: 'forward', s: 'back', a: 'left', d: 'right',
      ArrowUp: 'forward', ArrowDown: 'back', ArrowLeft: 'left', ArrowRight: 'right',
    }
    if (view !== 'walk' || !directions[event.key]) return
    event.preventDefault()
    move(directions[event.key])
  }

  /**
   * 控制器的更新由事件驱动，
   * 相机浏览时也无需长期运行循环。
   * 提交监听与绘制监听独立，
   * 只在释放手柄时更新草稿。
   * 两个控制器在按键与指针共享的情况下，
   * 通过拖拽状态保证控制权切换。
   */
  orbit.addEventListener('change', render)
  hand.addEventListener('change', render)
  hand.addEventListener('mouseUp', commitTransform)
  hand.addEventListener('dragging-changed', event => {
    dragging = Boolean(event.value)
    if (press && dragging) press.moved = true
    orbit.enabled = !dragging && view !== 'walk'
  })
  canvas.addEventListener('pointerdown', down)
  canvas.addEventListener('pointermove', turn)
  canvas.addEventListener('pointerup', up)
  canvas.addEventListener('pointercancel', up)
  canvas.addEventListener('keydown', key)
  /**
   * 视窗尺寸可能因侧栏或屏幕宽度而变化，
   * 监听容器比只监听浏览器窗口更可靠。
   * 初始读到的尺寸可能尚未稳定，
   * 后续观察结果会调整比例。
   * 相机先进入鸟瞰状态，
   * 之后画布加载再反映当前设备尺寸。
   */
  const observer = new ResizeObserver(resize)
  observer.observe(container)
  cameraView('orbit')
  resize()

  return {
    sync, cameraView, move,
    /** 工具切换只展示相应手柄，不产生保存记录。 */
    tool(next: Tool) { tool = next; attach(); render() },
    /** 释放观察器、控制器、加载器持有的资源与当前 WebGL 上下文。 */
    close() {
      /**
       * 先标记引擎已退出减少异步回调风险，
       * 再撤销浏览器事件和帧回调。
       * 释放控制器后无需继续处理画布输入，
       * 素材请求随节点一起取消。
       * GPU 资源由创建它的模块显式回收，
       * 旧视图因此不会在后台持有场景内容。
       */
      stopped = true
      cancelAnimationFrame(frame)
      observer.disconnect()
      canvas.removeEventListener('pointerdown', down)
      canvas.removeEventListener('pointermove', turn)
      canvas.removeEventListener('pointerup', up)
      canvas.removeEventListener('pointercancel', up)
      canvas.removeEventListener('keydown', key)
      hand.detach()
      hand.dispose()
      orbit.dispose()
      entries.forEach(remove)
      disposeShape(room)
      grid.dispose()
      renderer.dispose()
      renderer.forceContextLoss()
      canvas.remove()
    },
  }
}
