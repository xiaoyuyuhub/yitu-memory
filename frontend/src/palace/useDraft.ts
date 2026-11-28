import { computed, ref, shallowRef } from 'vue'
import { api, ApiError } from '../api/business'
import type { Draft, Scene } from './types'

/**
 * 编辑器用不可变快照记录每个完成的操作。
 * 撤销不依赖 WebGL；属性提交和手柄松开各形成一条命令。
 * 持久化请求串行，旧回包只推进 revision，不覆盖更新的本地内容。
 */
export function useDraft() {
  /**
   * 保存回包负责维护服务器版本，
   * 界面回显仍以本地草稿为准。
   * 草稿通过替换根对象触发组件同步，
   * 不需要让全部物件和历史记录递归响应。
   * 基线保留最后一次成功写入的草稿引用，
   * 因此可快速识别在途请求后的新改动。
   * 成功写回不克隆或合并服务器列表，
   * 否则会把用户等待时的第二次编辑抹掉。
   */
  const scene = shallowRef<Scene>()
  const draft = shallowRef<Draft>()
  const baseline = shallowRef<Draft>()
  /**
   * 历史保存对象快照而不是 GPU 状态，
   * 从而可以在无 WebGL 模式继续撤销。
   * 前后两个栈分别表示撤销和重做方向，
   * 分支写入后丢弃前一次重做。
   * 同一对象的未更改属性可被多个快照共享，
   * 所以动作只创建发生修改的那部分数据。
   */
  const past = shallowRef<Draft[]>([])
  const future = shallowRef<Draft[]>([])
  /**
   * 保存中和有未保存数据是两个状态，
   * 异步发送不会临时让界面误报已保存。
   * 版本冲突需要单独展示持久化停顿，
   * 用户可从面板导出或尝试重新加载。
   * 普通网络错误保留同一版本信息，
   * 下一次按钮操作仍可尝试保存。
   */
  const saving = ref(false)
  const conflict = ref(false)
  const error = ref('')
  const dirty = computed(() => draft.value !== baseline.value)
  /**
   * 自动保存只保留最后一次定时器，
   * 连续批量编辑不产生每键一次网络请求。
   * 显式保存会清除尚未发出的计时器，
   * 在途请求则由所有调用者等待同一个 Promise。
   * 这个承诺的布尔结果只描述是否写入成功，
   * 详细失败原因由错误状态提供给界面。
   */
  let timer: ReturnType<typeof setTimeout> | undefined
  let inflight: Promise<boolean> | undefined
  // 已卸载的编辑器不能再消费在途响应后排队的本地草稿。
  let closed = false

  /** 新快照来自已确认服务器状态，清除属于旧版本的撤销链。 */
  /**
   * 首次读取、主动重载和导入确认都安装服务器版本，
   * 此时基线和当前显示指向同一快照。
   * 导入可以保留一个反向操作的历史起点，
   * 普通刷新或锁定则丢弃不再适用的旧历史。
   * 主动重载前由页面确认是否放弃本地内容，
   * 草稿模块只接收已经确认可替换的结果。
   */
  function install(next: Scene, previous?: Draft) {
    /**
     * 打开新快照会取消旧草稿的计划保存，
     * 避免延迟回调读到其他场景状态。
     * 浏览器退出前由页面负责提醒未保存内容，
     * 这里仅管理生命周期内的计时句柄。
     */
    clearTimeout(timer)
    scene.value = next
    draft.value = { objects: next.objects, gridSnap: next.gridSnap }
    baseline.value = draft.value
    past.value = previous ? [previous] : []
    future.value = []
    conflict.value = false
    error.value = ''
  }

  /** 只记录完整操作，不在手柄移动的每帧写入历史。 */
  /**
   * 每个完成的动作存一个历史快照，
   * 物件属性里的字符输入先留在表单控件。
   * 手柄拖动也只在释放后进入此入口，
   * 没有一连串中间帧占满历史。
   * 截取最后四十九项再追加一项，
   * 无论编辑多久都最多保留五十项。
   */
  function commit(next: Draft) {
    if (closed || !draft.value) return
    past.value = [...past.value.slice(-49), draft.value]
    future.value = []
    draft.value = next
    schedule()
  }

  /** 撤销与重做同样产生一个需要写回的最新快照。 */
  function history(direction: 'undo' | 'redo') {
    /**
     * 使用来源栈的最后一项作为目标快照，
     * 当前快照则移动到相反方向。
     * 空历史时不改变状态或保存计时，
     * 脚本触发也与禁用按钮一致。
     * 缓存引用未发生原地变更，
     * 重复撤销和重做可以恢复完整物件顺序。
     */
    const from = direction === 'undo' ? past : future
    const to = direction === 'undo' ? future : past
    const previous = from.value.at(-1)
    if (!previous || !draft.value) return
    to.value = [...to.value, draft.value]
    from.value = from.value.slice(0, -1)
    draft.value = previous
    schedule()
  }

  /** 连续操作结束 800 毫秒后保存合并快照。 */
  function schedule() {
    clearTimeout(timer)
    if (conflict.value) return
    /**
     * 以最后一次操作作为计时起点，
     * 给连续精确输入留出合并空间。
     * 定时器发送的仍是当时最新完整草稿，
     * 无需捕获某个按钮操作的旧参数。
     * 发生冲突后不再启动计时器，
     * 避免多次用同一过期版本敲打服务器。
     */
    timer = setTimeout(() => { void flush() }, 800)
  }

  /**
   * 请求锁定当前快照与已知版本。
   * 成功后仅认定提交时的副本已写入；在途编辑仍然保持 dirty。
   * 收到 409 后暂停自动提交，等用户决定保留草稿或加载远端。
   */
  async function persist(input: Draft, revision: string) {
    saving.value = true
    error.value = ''
    try {
      /**
       * 向服务器绑定实际发送时的 revision，
       * 持久化请求响应表示此次输入进入数据库。
       * 客户端允许在保存按钮处理中继续操作，
       * 只要新草稿引用不同就再次排队。
       * 在请求结果中区分冲突与普通错误，
       * 前者需要先重新获取版本才有意义。
       * 无论成功与否都恢复保存状态，
       * 以便界面准确显示错误或排队情况。
       */
      scene.value = await api<Scene>('palace/scene', 'PUT', { ...input, expectedRevision: revision })
      /**
       * 回包对应请求发出时的快照，
       * 这是唯一可以确认已经持久化的内容。
       * 正在编辑的浏览器草稿可以拥有不同的引用，
       * 循环会在本次回包以后同步它。
       * 界面因此不会因旧响应一次性清除脏状态，
       * 用户也不需要等待数据库再继续调整对象。
       */
      baseline.value = input
      return true
    } catch (cause) {
      conflict.value = cause instanceof ApiError && cause.status === 409
      error.value = cause instanceof Error ? cause.message : '场景保存失败'
      return false
    } finally {
      saving.value = false
    }
  }

  /** 显式保存和防抖入口共用同一个在途请求，即使两者相撞也不并发。 */
  async function flush(): Promise<boolean> {
    clearTimeout(timer)
    if (closed || conflict.value) return false
    /**
     * 重新检查草稿是循环的必要条件，
     * 等待期间可能已经收到新的编辑命令。
     * 在途保存存在时直接等待，
     * 避免自动与手动保存抢占同一版本。
     * 释放句柄后再发下一次，
     * 它使用上一回包返回的版本。
     * 网络失败不静默循环，
     * 让用户看到保留的内容和明确反馈。
     */
    while (draft.value && scene.value && (dirty.value || inflight)) {
      if (!inflight) {
        inflight = persist(draft.value, scene.value.revision).finally(() => { inflight = undefined })
      }
      /**
       * 共享请求失败时所有等待者都停止同次保存，
       * 错误提示仍由持久化入口保留。
       * 这给显式重试留下单一、可预测的入口，
       * 也避免瞬间离线时循环重试加重故障。
       * 写入成功后继续比较引用，
       * 收敛到没有在途请求也没有未保存变更的状态。
       */
      // 登出会直接卸载宫殿页面。已经发送的请求可能提交，
      // 但旧页面尚未发送的下一份草稿在这里停止。
      if (!await inflight || closed) return false
    }
    return true
  }

  /** 页面离开时清除尚未开始的自动保存，不会撤销已提交的写入。 */
  function close() {
    closed = true
    clearTimeout(timer)
  }

  return { scene, draft, dirty, past, future, saving, conflict, error, install, commit, history, flush, close }
}
