import { Button } from '@heroui/react'
import { MoreHorizontal, Pencil, Pin, PinOff, Trash2 } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import type { SessionInfo } from '../../lib/types'

/** Room the open menu needs to the right of its button. */
const MENU_WIDTH = 280

/** Pin, rename or delete a conversation. Deleting asks first: it cannot be undone. */
export function SessionMenu({
  session,
  onChanged,
  onDeleted,
  besideTitle = false,
}: {
  session: SessionInfo
  onChanged: (s: SessionInfo) => void
  onDeleted: (id: string) => void
  /** The button follows a title, so the menu opens to the right where there is room. */
  besideTitle?: boolean
}) {
  const [open, setOpen] = useState(false)
  const [toRight, setToRight] = useState(false)
  const [mode, setMode] = useState<'menu' | 'rename' | 'delete'>('menu')
  const [title, setTitle] = useState(session.title)
  const [error, setError] = useState<string | null>(null)
  const wrapRef = useRef<HTMLDivElement>(null)

  const close = () => {
    setOpen(false)
    setMode('menu')
    setError(null)
  }

  useEffect(() => {
    if (!open) return
    const onPointerDown = (e: MouseEvent) => {
      if (wrapRef.current && !wrapRef.current.contains(e.target as Node)) close()
    }
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') close()
    }
    document.addEventListener('mousedown', onPointerDown)
    document.addEventListener('keydown', onKeyDown)
    return () => {
      document.removeEventListener('mousedown', onPointerDown)
      document.removeEventListener('keydown', onKeyDown)
    }
  }, [open])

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
    <div ref={wrapRef} className="session-menu relative shrink-0">
      <button
        type="button"
        className="ghost more inline-flex h-7 w-7 cursor-pointer items-center justify-center rounded-md border-0 bg-transparent text-muted opacity-70 transition-all hover:bg-surface-tertiary hover:text-foreground hover:opacity-100 focus-visible:opacity-100 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-accent"
        aria-label={`会话「${session.title}」的操作`}
        aria-expanded={open}
        onClick={() => {
          if (open) return close()
          const left = wrapRef.current?.getBoundingClientRect().left ?? 0
          setToRight(besideTitle && left + MENU_WIDTH < window.innerWidth)
          setOpen(true)
        }}
      >
        <MoreHorizontal className="h-4 w-4" aria-hidden="true" />
      </button>

      {open && (
        <div
          className={`popover absolute top-full z-30 mt-1 min-w-[200px] rounded-xl border border-border bg-overlay p-1.5 shadow-lg ${
            toRight ? 'left-0' : 'right-0'
          }`}
          role="group"
          aria-label={`会话「${session.title}」的操作`}
        >
          {mode === 'menu' && (
            <div className="flex flex-col gap-0.5">
              <button
                type="button"
                className="flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-xs font-medium text-foreground transition-colors hover:bg-surface-secondary"
                onClick={() =>
                  void run(async () =>
                    onChanged(await api.updateSession(session.id, { pinned: !session.pinned })),
                  )
                }
              >
                {session.pinned ? (
                  <PinOff className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                ) : (
                  <Pin className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                )}
                <span>{session.pinned ? '取消置顶' : '置顶'}</span>
              </button>
              <button
                type="button"
                className="flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-xs font-medium text-foreground transition-colors hover:bg-surface-secondary"
                onClick={() => {
                  setTitle(session.title)
                  setMode('rename')
                }}
              >
                <Pencil className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                <span>重命名</span>
              </button>
              <div className="my-1 h-px bg-separator" role="separator" />
              <button
                type="button"
                className="danger flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-xs font-medium text-danger transition-colors hover:bg-danger-soft"
                onClick={() => setMode('delete')}
              >
                <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                <span>删除</span>
              </button>
            </div>
          )}

          {mode === 'rename' && (
            <form
              className="flex flex-col gap-2.5 p-1.5"
              onSubmit={(e) => {
                e.preventDefault()
                void run(async () =>
                  onChanged(await api.updateSession(session.id, { title: title.trim() })),
                )
              }}
            >
              <label className="flex flex-col gap-1 text-xs font-medium text-muted">
                新标题
                <input
                  className="bi-input w-full text-xs"
                  value={title}
                  maxLength={200}
                  onChange={(e) => setTitle(e.target.value)}
                />
              </label>
              <div className="flex items-center justify-end gap-1.5">
                <Button type="button" variant="ghost" size="sm" onPress={close}>
                  取消
                </Button>
                <Button type="submit" variant="primary" size="sm" isDisabled={!title.trim()}>
                  保存
                </Button>
              </div>
            </form>
          )}

          {mode === 'delete' && (
            <div className="flex flex-col gap-2.5 p-1.5">
              <p className="m-0 text-xs leading-relaxed text-foreground">
                删除后不能恢复，确定删除「{session.title}」？
              </p>
              <div className="flex items-center justify-end gap-1.5">
                <Button type="button" variant="ghost" size="sm" onPress={close}>
                  取消
                </Button>
                <Button
                  type="button"
                  variant="danger"
                  size="sm"
                  onPress={() =>
                    void run(async () => {
                      await api.deleteSession(session.id)
                      onDeleted(session.id)
                    })
                  }
                >
                  确定删除
                </Button>
              </div>
            </div>
          )}

          {error && (
            <p
              role="alert"
              className="mt-1.5 mb-0 rounded-md bg-danger-soft px-2 py-1 text-xs text-danger-soft-foreground"
            >
              {error}
            </p>
          )}
        </div>
      )}
    </div>
  )
}
