import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import * as client from '../../lib/api'
import type { QueryPilots } from '../../lib/business'
import type { SessionEvent } from '../../lib/types'
import { ChatView } from './ChatView'

const settings: QueryPilots = {
  revision: 1,
  language: 'OFF',
  businessChatMode: 'OFF',
  temporal: true,
  multiFact: false,
}
let root: Root
let host: HTMLDivElement
let receive: (event: SessionEvent) => void
beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  vi.stubGlobal('matchMedia', () => ({
    matches: false,
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
  }))
  vi.spyOn(client.api.analysis, 'fields').mockRejectedValue(new Error())
  vi.spyOn(client.api.questions, 'saved').mockResolvedValue([])
  vi.spyOn(client.api.models, 'options').mockRejectedValue(new Error())
  vi.spyOn(client.api.questionFiles, 'get').mockRejectedValue(new Error())
  vi.spyOn(client, 'followSession').mockImplementation((_id, onEvent) => {
    receive = onEvent
    return { close: vi.fn() }
  })
  host = document.createElement('div')
  document.body.append(host)
  root = createRoot(host)
})

afterEach(() => {
  act(() => root.unmount())
  host.remove()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

async function open() {
  await act(async () =>
    root.render(
      <ChatView
        session={{ id: 's', title: '会话', createdAt: '2026-01-01' }}
        userName="用户"
        onCreated={vi.fn()}
        onChanged={vi.fn()}
        onDeleted={vi.fn()}
      />,
    ),
  )
}

function deliver(seq: number, type: string, payload: SessionEvent['payload']) {
  receive({ seq, type, payload, sessionId: 's', at: new Date().toISOString() })
}

async function preview(datasets: { key: string; name: string }[] = []) {
  await act(async () => {
    deliver(1, 'user_message', { text: '上月各区域回款', datasets })
    deliver(2, 'business_preview', {
      title: '核对回款',
      originSeq: 1,
      actionable: true,
      expiresAt: new Date(Date.now() + 60000).toISOString(),
    })
    deliver(3, 'turn_done', { awaiting: 'business_confirm' })
  })
}

function confirmButton() {
  return [...host.querySelectorAll('button')].find((b) => b.textContent === '确认取数')
}

it.each(['未启用', '读取失败'])(
  '初始试点设置%s时，仍能确认当前会话收到的有效预览',
  async (status) => {
    const read = vi.spyOn(client.api.business, 'settings')
    if (status === '未启用') read.mockResolvedValue(settings)
    else read.mockRejectedValue(new Error())
    const submit = vi
      .spyOn(client.api.business, 'act')
      .mockResolvedValue({ accepted: true, operationId: 'operation' })
    await open()
    expect(host.textContent).toContain('对象问数')
    await preview()
    await act(async () => confirmButton()?.click())
    expect(submit).toHaveBeenCalledWith('s', 2, { action: 'confirm' }, [])
    expect(confirmButton()).toBeUndefined()
    expect(host.querySelector('button[aria-label="更多"]')).toBeTruthy()
  },
)

it('回到工作台刷新菜单，晚到的旧设置不能覆盖实时卡片', async () => {
  let complete: (value: QueryPilots) => void
  vi.spyOn(client.api.business, 'settings')
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve
        }),
    )
    .mockResolvedValue(settings)
  await open()
  await preview()
  await act(async () => complete(settings))
  expect(host.querySelector('button[aria-label="更多"]')).toBeTruthy()
  expect(confirmButton()).toBeDefined()
  await act(async () => {
    window.dispatchEvent(new Event('focus'))
  })
  expect(host.textContent).toContain('对象问数')
  expect(confirmButton()).toBeDefined()
  await act(async () => deliver(4, 'user_message', { text: '另一个问题' }))
  expect(confirmButton()).toBeUndefined()
})

it('文件范围不允许操作对象预览', async () => {
  vi.spyOn(client.api.business, 'settings').mockResolvedValue({
    ...settings,
    businessChatMode: 'ACTIVE',
  })
  await open()
  await preview([{ key: 'chatfile_' + 'a'.repeat(32), name: '临时文件' }])
  expect(confirmButton()).toBeUndefined()
})
