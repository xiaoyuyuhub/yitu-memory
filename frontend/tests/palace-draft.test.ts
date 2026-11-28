import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { api, ApiError } from '../src/api/business'
import { useDraft } from '../src/palace/useDraft'
import type { Draft, Scene } from '../src/palace/types'

vi.mock('../src/api/business', async importOriginal => ({
  ...await importOriginal<typeof import('../src/api/business')>(),
  api: vi.fn(),
}))

const save = vi.mocked(api)
const empty: Draft = { objects: [], gridSnap: true }
const fixture = (revision: string, current = empty): Scene =>
  ({ ...current, id: 'test-scene', title: '测试宫殿', baseLayoutVersion: 'apartment-v1', revision })

function setup() {
  const editor = useDraft()
  editor.install(fixture('1'))
  return editor
}

function waitResponse() {
  let respond!: (scene: Scene) => void
  const pending = new Promise<Scene>(resolve => { respond = resolve })
  return { pending, respond }
}

beforeEach(() => {
  vi.useFakeTimers()
  save.mockReset()
})
afterEach(() => vi.useRealTimers())

describe('宫殿保存协调', () => {
  it('800ms 内合并多次编辑，只发送最新快照', async () => {
    const editor = setup()
    save.mockResolvedValue(fixture('2'))
    editor.commit({ ...empty, gridSnap: false })
    await vi.advanceTimersByTimeAsync(400)
    editor.commit({ ...empty })
    await vi.advanceTimersByTimeAsync(799)
    expect(save).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1)
    expect(save).toHaveBeenCalledExactlyOnceWith('palace/scene', 'PUT', { ...empty, expectedRevision: '1' })
    expect(editor.dirty.value).toBe(false)
    editor.close()
  })

  it('两个显式保存等待同一写入，旧回包不会覆盖在途编辑', async () => {
    const editor = setup()
    const first = waitResponse()
    const changed = { ...empty, gridSnap: false }
    save.mockReturnValueOnce(first.pending).mockResolvedValueOnce(fixture('3'))
    editor.commit(changed)
    const firstAction = editor.flush()
    const repeated = editor.flush()
    editor.commit({ ...empty })
    expect(save).toHaveBeenCalledTimes(1)
    first.respond(fixture('2', changed))
    expect(await Promise.all([firstAction, repeated])).toEqual([true, true])
    expect(save.mock.calls.map(([, , payload]) => payload)).toEqual([
      { ...changed, expectedRevision: '1' }, { ...empty, expectedRevision: '2' },
    ])
    expect(editor.dirty.value).toBe(false)
    editor.close()
  })

  it('收到 409 后保留本地草稿，取消自动覆盖，重载后继续编辑', async () => {
    const editor = setup()
    save.mockRejectedValueOnce(new ApiError(409, '版本冲突'))
    editor.commit({ ...empty, gridSnap: false })
    expect(await editor.flush()).toBe(false)
    expect(editor.conflict.value).toBe(true)
    expect(editor.draft.value?.gridSnap).toBe(false)
    await vi.advanceTimersByTimeAsync(2500)
    expect(await editor.flush()).toBe(false)
    expect(save).toHaveBeenCalledTimes(1)
    editor.install(fixture('8'))
    save.mockResolvedValueOnce(fixture('9'))
    editor.commit({ ...empty, gridSnap: false })
    expect(await editor.flush()).toBe(true)
    expect(save.mock.calls[1]?.[2]).toMatchObject({ expectedRevision: '8' })
    editor.close()
  })

  it('临时断网保留草稿和 revision，用户可再提交', async () => {
    const editor = setup()
    save.mockRejectedValueOnce(new Error('离线')).mockResolvedValueOnce(fixture('2'))
    editor.commit({ ...empty, gridSnap: false })
    expect(await editor.flush()).toBe(false)
    expect(editor.dirty.value).toBe(true)
    expect(editor.conflict.value).toBe(false)
    expect(await editor.flush()).toBe(true)
    expect(save.mock.calls[0]?.[2]).toEqual(save.mock.calls[1]?.[2])
    editor.close()
  })

  it('退出宫殿后不再发送排队草稿，也不重放已发出的请求', async () => {
    const editor = setup()
    const first = waitResponse()
    save.mockReturnValueOnce(first.pending)
    editor.commit({ ...empty, gridSnap: false })
    const action = editor.flush()
    editor.commit({ ...empty })
    editor.close()
    first.respond(fixture('2'))
    expect(await action).toBe(false)
    await vi.advanceTimersByTimeAsync(1200)
    expect(save).toHaveBeenCalledTimes(1)
  })

  it('历史最多保留五十步，分支编辑清除重做', () => {
    const editor = setup()
    for (let index = 0; index < 60; index += 1) editor.commit({ ...empty, gridSnap: index % 2 === 0 })
    expect(editor.past.value).toHaveLength(50)
    editor.history('undo')
    expect(editor.future.value).toHaveLength(1)
    editor.history('redo')
    expect(editor.draft.value?.gridSnap).toBe(false)
    editor.history('undo')
    editor.commit({ ...empty, gridSnap: false })
    expect(editor.future.value).toHaveLength(0)
    editor.close()
  })
})
