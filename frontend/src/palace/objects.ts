import * as T from 'three'
import { apiUrl } from '../api/business'
import type { Item } from './types'

/**
 * 固定住宅使用同一组局部坐标。
 * 它不进入摆放数据，也不参与点选、拖拽和保存。
 * 墙体留低沿以便鸟瞰，房间划分沿用原型的住宅草模。
 */
export function apartment() {
  /**
   * 固定结构拥有单独的根，
   * 引擎可以一次释放墙体和房间标签。
   * 多个地板和墙面复用单位几何，
   * 实际尺度由每个节点变换设置。
   * 暖色区域表示普通居住空间，
   * 灰蓝色用于厨房与卫浴等湿区。
   */
  const root = new T.Group()
  const floor = new T.MeshStandardMaterial({ color: '#dec29f' })
  const wet = new T.MeshStandardMaterial({ color: '#aac0c6' })
  const wall = new T.MeshStandardMaterial({ color: '#eee5db' })
  const frame = new T.MeshStandardMaterial({ color: '#364154' })
  const unit = new T.BoxGeometry()
  /**
   * 地板中心位于零高度以下，
   * 保证家具以零作为落地参考。
   * 参数从平面图转成横向 X 和纵深 Z，
   * 家具无需感知板面厚度。
   * 共享几何使用本地缩放，
   * 每一块仍可组合成不同的房间轮廓。
   */
  const slab = (x: number, z: number, width: number, depth: number, material: T.Material) => {
    const mesh = new T.Mesh(unit, material)
    mesh.position.set(x, -.08, z)
    mesh.scale.set(width, .15, depth)
    root.add(mesh)
  }
  // 左侧卧室和客厅，右侧厨房、卫浴与玄关；厨房向外连阳台。
  slab(-2.4, 1.6, 5.2, 4.2, floor)
  slab(-2.6, -2.55, 4.8, 4.1, floor)
  slab(.45, -.2, 1.2, 7.9, floor)
  slab(2.65, -2.6, 3.2, 3.8, wet)
  slab(1.85, .1, 1.55, 1.45, wet)
  slab(2.85, 2.45, 3.5, 2.6, floor)
  slab(3, -4.95, 2.6, .9, wet)

  /**
   * 共享一套盒几何，通过变换形成墙段与黑框门。
   * 墙段留出的空隙与室内通道相连。
   */
  const segment = (x: number, z: number, w: number, d: number, h = .78, material: T.Material = wall) => {
    const mesh = new T.Mesh(unit, material)
    mesh.position.set(x, h / 2, z)
    mesh.scale.set(w, h, d)
    root.add(mesh)
  }
  /**
   * 周边和房间隔墙使用相同的薄墙宽度，
   * 外沿有意让部分墙段降低。
   * 漫游以眼睛高度观察，
   * 固定隔墙只作为识别空间的视觉提示。
   * 黑色门框提示入口与卧室的通道位置，
   * 色调在俯视和透视时都与墙面拉开。
   */
  segment(-4.95, -.45, .12, 8.2)
  segment(-2.4, -4.58, 5.2, .12)
  segment(-2.7, -.53, 4.45, .12)
  segment(-2.44, 3.72, 4.9, .12, .22)
  segment(1, -3.2, .12, 2.7)
  segment(4.25, -1.18, .12, 6.8)
  segment(2.85, -.68, 2.5, .12)
  segment(2.08, .92, 1.85, .12)
  segment(2.66, .06, .12, 1.62)
  segment(3, -5.4, 2.65, .12, .32)
  segment(3.4, 3.73, 1.8, .12, .12, frame)
  for (const [x, z] of [[3.75, 3.72], [2.55, 3.72], [-.42, -.53], [.5, -.53]]) {
    segment(x, z, .08, .13, 1.86, frame)
  }
  /**
   * 房间名称放在地板局部层，
   * 不参与场景导入与删除。
   * 面板绕横轴转成水平，
   * 鸟瞰下可以把名称和对应地块一起辨认。
   * 深色字配浅底，
   * 降低与用户自行新增的记忆标签混淆。
   */
  for (const [label, x, z] of [
    ['客厅 · 办公区', -2.5, 2.85], ['卧室', -2.6, -1.35], ['厨房', 2.55, -1.4],
    ['卫生间', 1.8, .43], ['生活阳台', 3.05, -5.0], ['玄关', 3.25, 2.6],
  ] as const) {
    const tag = textPanel(label, '#6a533d', 1.35, .32, true)
    tag.position.set(x, .015, z)
    tag.rotation.x = -Math.PI / 2
    root.add(tag)
  }
  return root
}

/**
 * 文字用本地画布映射，Unicode 与手输文本都按纯文字绘制。
 * 长文本依物件比例折行，完整内容仍可从属性面板编辑。
 */
function textPanel(text: string, color: string, width: number, height: number, quiet = false) {
  /**
   * 采用固定纹理分辨率，
   * 以取得相近的文字清晰度。
   * 长、短文字复用同一画布大小，
   * 模型尺寸则通过实际平面宽高决定。
   * 设备或浏览器不支持画布时抛出清楚的错误，
   * 不尝试下载站外字体或图片。
   */
  const canvas = document.createElement('canvas')
  canvas.width = 512
  canvas.height = 256
  const ctx = canvas.getContext('2d')
  if (!ctx) throw new Error('无法绘制文字纹理')
  /**
   * 低对比底色用于对齐房间标识，
   * 用户物件则采用其保存的配色。
   * 画布先填满背景，
   * 因此旋转后仍显示完整面板。
   * 字体优先设备的系统字体，
   * 能以常规字形显示中文与符号。
   */
  ctx.fillStyle = quiet ? '#f2e6d3' : color
  ctx.fillRect(0, 0, 512, 256)
  ctx.fillStyle = quiet ? color : '#ffffff'
  ctx.textAlign = 'center'
  ctx.textBaseline = 'middle'
  ctx.font = `${quiet ? 64 : 48}px system-ui`
  /**
   * 纹理只消化可见面积允许的前几行，
   * 长内容不影响原始文本编辑。
   * 用 Unicode 匹配识别字符，
   * 对代理对字符不从中间截断。
   * 平面使用双面材质，
   * 相机转到背面仍能找到标签位置。
   * 声明色彩空间减少贴图和界面色板的可见差异。
   */
  const lines = (text.match(/.{1,14}/gu) ?? ['']).slice(0, 4)
  lines.forEach((line, i) => ctx.fillText(line, 256, 128 + (i - (lines.length - 1) / 2) * 52, 480))
  const texture = new T.CanvasTexture(canvas)
  texture.colorSpace = T.SRGBColorSpace
  return new T.Mesh(new T.PlaneGeometry(width, height),
    new T.MeshBasicMaterial({ map: texture, side: T.DoubleSide }))
}

/**
 * 先创建可立即选中的形状。
 * 复杂资源稍后替换这个形状，编辑过程不用等待网络。
 */
export function localShape(item: Item) {
  /**
   * 颜色落在实例级属性，
   * 默认色用在用户尚未选择的情况。
   * 可选尺寸同时支持小路标和大号挂牌，
   * 各几何再应用自己的厚度和比例。
   * 基本形状用分离部件组合，
   * 无需下载默认家具模型。
   */
  const color = item.color ?? '#5369d9'
  const width = item.width ?? 1.3
  const height = item.height ?? .65
  const root = new T.Group()
  if (item.kind === 'LABEL' || item.kind === 'SYMBOL') {
    root.add(textPanel(item.text || item.name, color, width, height))
    return root
  }
  /**
   * 统一材质参与场景光照，
   * 浅色配件用于显示边缘和把手。
   * 盒子几何按天然尺寸构建，
   * 室内位置只在实例根节点应用。
   * 单件家具的各部件沿局部中心摆放，
   * 可以成为一个整体进行旋转。
   */
  const main = new T.MeshStandardMaterial({ color })
  const accent = new T.MeshStandardMaterial({ color: new T.Color(color).lerp(new T.Color('#ffffff'), .32) })
  const box = (w: number, h: number, d: number, x: number, y: number, z: number, material = main) => {
    const mesh = new T.Mesh(new T.BoxGeometry(w, h, d), material)
    mesh.position.set(x, y, z)
    root.add(mesh)
  }
  /**
   * 实体分支决定可辨认的轮廓，
   * 家具通过若干盒体和圆盘提供差异。
   * 沙发靠背与扶手共用辅助色，
   * 方便在鸟瞰中理解正向。
   * 桌腿相对桌板向下，
   * 最终由形状边界自动对齐地面。
   * 未配置尺寸的家电应用预置高度，
   * 仍允许用户从属性面板修改模型大小。
   */
  switch (item.kind) {
    case 'SOFA':
      box(width, height * .55, .85, 0, .25, 0)
      box(width, height, .22, 0, height * .6, -.34, accent)
      box(.16, .48, .8, -width / 2, .3, 0)
      box(.16, .48, .8, width / 2, .3, 0)
      break
    case 'TABLE': case 'DESK':
      root.add(new T.Mesh(item.kind === 'TABLE' ? new T.CylinderGeometry(width / 2, width / 2, .1, 28)
        : new T.BoxGeometry(width, .1, .75), main))
      box(.12, height, .12, -width / 3, -height / 2, 0, accent)
      box(.12, height, .12, width / 3, -height / 2, 0, accent)
      break
    case 'BED':
      box(width, .23, 1.92, 0, .16, 0)
      box(width * .94, Math.max(.1, height - .24), 1.82, 0, .37, .02, accent)
      box(width, .68, .12, 0, .3, -.92)
      break
    case 'FRIDGE': case 'CABINET':
      box(Math.min(width, .96), item.height ?? 1.5, .68, 0, 0, 0)
      box(.045, .23, .04, .25, .12, .36, accent)
      break
    case 'SPHERE': case 'ANIMAL':
      root.add(new T.Mesh(new T.SphereGeometry(Math.min(width, height) / 2, 20, 14), main))
      if (item.kind === 'ANIMAL') box(.26, .26, .26, .24, .18, .05, accent)
      break
    default:
      box(width, height, .56, 0, 0, 0)
  }
  /**
   * 以对象引用检查是否实际用到浅色材质，
   * 没有使用的材质不应等待节点释放。
   * 常见方块仅需要一套绘制材质，
   * 避免进入大量对象时累积多余资源。
   * 媒体占位共享普通方块分支，
   * 解析完成后会换成真实模型或图片。
   */
  if (!root.children.some(child => child instanceof T.Mesh && child.material === accent)) accent.dispose()
  return root
}

/**
 * 预览只接受从资源端点取得的内容。
 * GLB 允许内嵌纹理，加载器拒绝站外或站内任意旁路引用。
 */
export async function mediaShape(item: Item, signal: AbortSignal) {
  /**
   * 入口只接受当前账号授权的宫殿资源标识，
   * 由应用基础路径生成完整内容地址。
   * 复用同源 Session，无需从页面读取凭据，
   * 请求随物件删除或者场景退出中止。
   * 加载失败由调用方保留占位，
   * 不直接修改场景记录。
   */
  if (!item.assetId) throw new Error('缺少资源')
  const response = await fetch(apiUrl(`assets/${item.assetId}/content`), { signal })
  if (!response.ok) throw new Error('资源无法加载')
  if (item.kind === 'GLB') {
    /**
     * 模型加载器延迟到首次出现 GLB 时再下载，
     * 纯文字家具场景不需要解析模块。
     * 应用前缀由现有构建与运行时设置管理，
     * 动态模块同样通过当前页面加载。
     * 同一模块由浏览器缓存，
     * 后续物件无需重新下载加载器。
     */
    const { GLTFLoader } = await import('three/addons/loaders/GLTFLoader.js')
    /**
     * 每次导入独立加载管理器，
     * 不影响其他 Three.js 资源模块。
     * GLB 解析可以生成内部临时地址，
     * 内嵌数据也可以由内联 URI 解码。
     * 阻止其余引用避免模型偷偷拉取外部文件，
     * 仅以本次读取的二进制作为模型输入。
     */
    const manager = new T.LoadingManager()
    manager.setURLModifier(url => {
      if (url.startsWith('blob:') || url.startsWith('data:')) return url
      throw new Error('模型包含外部资源')
    })
    return (await new GLTFLoader(manager).parseAsync(await response.arrayBuffer(), '')).scene
  }
  /**
   * 图片内容经授权请求得到 Blob，
   * 创建的临时 URL 只供纹理解码。
   * 解码后从真实宽高计算默认纵横比，
   * 有明确高度时使用用户给出的尺寸。
   * 即使 Promise 拒绝也回收临时地址，
   * 释放地址不会销毁已经解码的纹理。
   */
  const url = URL.createObjectURL(await response.blob())
  try {
    /**
     * 上传图片以双面方式显示，
     * 旋转到画框背面仍可看到提示。
     * 默认宽度保持物件库的画框比例，
     * 真实图片纵横比决定默认高度。
     * 资源加载给出正确的颜色空间，
     * 避免工作台上传图片后出现明显偏色。
     */
    const texture = await new T.TextureLoader().loadAsync(url)
    texture.colorSpace = T.SRGBColorSpace
    const ratio = texture.image.width / texture.image.height
    const width = item.width ?? 1.3
    return new T.Mesh(new T.PlaneGeometry(width, item.height ?? width / (ratio || 1)),
      new T.MeshBasicMaterial({ map: texture, side: T.DoubleSide }))
  } finally {
    URL.revokeObjectURL(url)
  }
}

/** 将形状中心或底边对齐持久的锚点。GLB 形状先适配初始展示空间。 */
export function alignShape(shape: T.Object3D, item: Item) {
  /**
   * 锚点通过真实形状包围盒计算，
   * 内嵌模型即使远离几何原点也能对齐。
   * 超大 GLB 缩入两米的最大跨度，
   * 小的模型维持原尺寸。
   * 缩放先作用在对象自身单位，
   * 随后实例仍可用手柄调整整体大小。
   * 落地锚点把包围盒最低点移动至参考面，
   * 中心锚点常用于墙上图像。
   */
  const bounds = new T.Box3().setFromObject(shape)
  if (bounds.isEmpty()) return
  const size = bounds.getSize(new T.Vector3())
  const center = bounds.getCenter(new T.Vector3())
  const factor = item.kind === 'GLB' ? Math.min(1, 2 / Math.max(size.x, size.y, size.z, .001)) : 1
  shape.scale.multiplyScalar(factor)
  shape.position.addScaledVector(center, -factor)
  if (item.anchor === 'FLOOR') shape.position.y += size.y * factor / 2
}

/**
 * 释放层级中的各类 GPU 资源。
 * 布局内共享的材质按引用去重，同一张纹理只关闭一次。
 */
export function disposeShape(shape: T.Object3D) {
  /**
   * 遍历层级并收集唯一几何、材质和纹理，
   * 防止同一屋内重复引用导致重复释放。
   * 图片材质和家具材质均从对象本身读取，
   * 无需依赖它们的创建方式。
   * 纹理若由 ImageBitmap 支持，
   * 回收位图再释放 GPU 纹理地址。
   * 最后将根从父场景分离，
   * 后到的绘制不会访问已释放节点。
   */
  const geometry = new Set<T.BufferGeometry>()
  const material = new Set<T.Material>()
  const textures = new Set<T.Texture>()
  shape.traverse(node => {
    if (!(node instanceof T.Mesh)) return
    geometry.add(node.geometry)
    for (const target of Array.isArray(node.material) ? node.material : [node.material]) {
      material.add(target)
      for (const value of Object.values(target)) if (value instanceof T.Texture) textures.add(value)
    }
  })
  textures.forEach(texture => {
    if (texture.image instanceof ImageBitmap) texture.image.close()
    /**
     * 纹理的位图不一定由 ImageBitmap 保存，
     * HTML 图像和画布对象由浏览器管理。
     * 材质处置不承担位图释放责任，
     * 所以单独遍历已收集的纹理。
     * 调用顺序保持对象持有的引用有效，
     * 框架销毁前即可找到全部 GPU 资源。
     */
    texture.dispose()
  })
  material.forEach(item => item.dispose())
  geometry.forEach(item => item.dispose())
  shape.removeFromParent()
}
