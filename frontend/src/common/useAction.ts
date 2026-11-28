import { ref } from 'vue'

/**
 * 每个页面拥有自己的请求与失败状态。
 * 保存时禁用同页上的其他写入，
 * 避免先刷新列表再收到旧稿件的返回值；
 * 回包失败时不重建表单，
 * 保留仍可修改的未保存输入。
 */
export function useAction() {
  /**
   * pending 是页面内动作锁，不是服务端锁。
   * 版本冲突仍由服务器比较数据库状态。
   * 错误和成功提示均跟随本次用户操作。
   * 页面挂载时复用同一锁读取初始数据。
   * 组件销毁后这些状态自然脱离渲染。
   * 待上传状态由图片组件另外管理。
   * 这是因为上传可以发生在表单尚未提交时。
   */
  const pending = ref(false)
  const error = ref('')
  const message = ref('')

  /**
   * 一次用户动作内可按顺序完成多项明确的请求，
   * 如保存再刷新。
   * 捕获网络或业务异常以可读文本提示，
   * 结束时总能恢复控件。
   */
  async function run(action: () => Promise<void>) {
    /**
     * 先检查入口是否已有动作正在执行。
     * 禁用按钮提供即时反馈，守卫覆盖程序触发。
     * 调用方负责把恢复、更新和提示作为一组传入。
     * 成功提示只在动作确认完成后设置。
     * 错误提示未把表单引用重置。
     * 这样用户可以保留输入以修正有效字段。
     */
    if (pending.value) return
    pending.value = true
    /**
     * 每次新动作切换反馈到当前上下文。
     * 识别旧错误并清理过时的成功文字。
     * 异步拒绝在同一处转换为可读文本。
     * 网络超时或并发错误后表单仍然可用。
     * 同一个视图下一次动作仍按照顺序执行。
     */
    error.value = ''
    message.value = ''
    try {
      await action()
    } catch (cause) {
      error.value = cause instanceof Error ? cause.message : '操作失败，请重试。'
    } finally {
      pending.value = false
    }
  }
  return { pending, error, message, run }
}
