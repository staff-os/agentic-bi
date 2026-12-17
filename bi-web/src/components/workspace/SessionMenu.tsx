import { useState } from 'react'
import { api } from '../../lib/api'
import type { SessionInfo } from '../../lib/types'

/** Pin, rename or delete a conversation. Deleting asks first: it cannot be undone. */
export function SessionMenu({
  session,
  onChanged,
  onDeleted,
}: {
  session: SessionInfo
  onChanged: (s: SessionInfo) => void
  onDeleted: (id: string) => void
}) {
  const [open, setOpen] = useState(false)
  const [mode, setMode] = useState<'menu' | 'rename' | 'delete'>('menu')
  const [title, setTitle] = useState(session.title)
  const [error, setError] = useState<string | null>(null)

  const close = () => {
    setOpen(false)
    setMode('menu')
    setError(null)
  }
  const run = async (work: () => Promise<void>) => {
    setError(null)
    try {
      await work()
      close()
    } catch (e) {
      setError((e as Error).message)
    }
  }
  return (
    <div className="session-menu">
      <button
        type="button"
        className="ghost more"
        aria-label={`会话「${session.title}」的操作`}
        aria-expanded={open}
        onClick={() => (open ? close() : setOpen(true))}
      >
        ⋯
      </button>
      {open && (
        <div className="popover" role="group" aria-label={`会话「${session.title}」的操作`}>
          {mode === 'menu' && (
            <>
              <button
                type="button"
                onClick={() =>
                  void run(async () =>
                    onChanged(await api.updateSession(session.id, { pinned: !session.pinned })),
                  )
                }
              >
                {session.pinned ? '取消置顶' : '置顶'}
              </button>
              <button
                type="button"
                onClick={() => {
                  setTitle(session.title)
                  setMode('rename')
                }}
              >
                重命名
              </button>
              <button type="button" className="danger" onClick={() => setMode('delete')}>
                删除
              </button>
            </>
          )}
          {mode === 'rename' && (
            <form
              onSubmit={(e) => {
                e.preventDefault()
                void run(async () =>
                  onChanged(await api.updateSession(session.id, { title: title.trim() })),
                )
              }}
            >
              <label>
                新标题
                <input value={title} maxLength={200} onChange={(e) => setTitle(e.target.value)} />
              </label>
              <button type="submit" disabled={!title.trim()}>
                保存
              </button>
              <button type="button" className="link" onClick={close}>
                取消
              </button>
            </form>
          )}
          {mode === 'delete' && (
            <div>
              <p>删除后不能恢复，确定删除「{session.title}」？</p>
              <button
                type="button"
                className="danger"
                onClick={() =>
                  void run(async () => {
                    await api.deleteSession(session.id)
                    onDeleted(session.id)
                  })
                }
              >
                确定删除
              </button>
              <button type="button" className="link" onClick={close}>
                取消
              </button>
            </div>
          )}
          {error && <p role="alert">{error}</p>}
        </div>
      )}
    </div>
  )
}
