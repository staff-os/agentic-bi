import { ChevronsUpDown, KeyRound, LogOut } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import type { PortalTheme } from '../../lib/portal'

const THEMES: [PortalTheme, string][] = [
  ['light', '浅色'],
  ['dark', '深色'],
  ['blue-nssa', '企业蓝'],
]

export interface AccountMenuProps {
  name: string
  /** The user's roles, as shown under the name. */
  role?: string
  theme: PortalTheme
  onTheme: (theme: PortalTheme) => void
  /** Only built-in accounts have a password to change here. */
  onChangePassword?: () => void
  onSignOut: () => void
}

const ITEM =
  'flex w-full cursor-pointer items-center gap-2.5 rounded-lg border-0 bg-transparent px-2.5 py-2 text-left text-[13px] font-medium text-foreground transition-colors hover:bg-surface-secondary focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-accent'

/** Who is signed in, at the foot of the side bar: appearance, password and signing out. */
export function AccountMenu({
  name,
  role,
  theme,
  onTheme,
  onChangePassword,
  onSignOut,
  collapsed = false,
}: AccountMenuProps & { collapsed?: boolean }) {
  const [open, setOpen] = useState(false)
  const wrap = useRef<HTMLDivElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    if (!open) return
    const onPointerDown = (e: MouseEvent) => {
      if (wrap.current && !wrap.current.contains(e.target as Node)) setOpen(false)
    }
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      // Closes the menu first; a second Escape may close the drawer around it.
      e.preventDefault()
      setOpen(false)
      trigger.current?.focus()
    }
    document.addEventListener('mousedown', onPointerDown)
    document.addEventListener('keydown', onKeyDown)
    return () => {
      document.removeEventListener('mousedown', onPointerDown)
      document.removeEventListener('keydown', onKeyDown)
    }
  }, [open])

  const initial = (
    <span
      aria-hidden="true"
      className="flex h-7 w-7 shrink-0 items-center justify-center rounded-md bg-accent text-xs font-semibold text-accent-foreground"
    >
      {name.slice(0, 1).toUpperCase()}
    </span>
  )

  return (
    <div ref={wrap} className="account-menu relative w-full min-w-0">
      <button
        ref={trigger}
        type="button"
        // Expanded, the button is named by its own text, so what is read matches what is shown.
        aria-label={collapsed ? `账户：${name}` : undefined}
        aria-expanded={open}
        title={role ? `${name}，${role}` : name}
        onClick={() => setOpen((o) => !o)}
        className={`flex w-full cursor-pointer items-center gap-2.5 rounded-lg border-0 bg-transparent py-1.5 text-left text-foreground transition-colors hover:bg-surface/70 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
          collapsed ? 'justify-center px-0' : 'px-2'
        }`}
      >
        {initial}
        {!collapsed && (
          <>
            <span className="min-w-0 flex-1">
              <span className="sr-only">账户：</span>
              <span className="user block truncate text-[13px] font-semibold">{name}</span>
              {role && (
                <>
                  <span className="sr-only">，</span>
                  <span className="block truncate text-xs text-muted">{role}</span>
                </>
              )}
            </span>
            <ChevronsUpDown className="h-3.5 w-3.5 shrink-0 text-muted" aria-hidden="true" />
          </>
        )}
      </button>

      {open && (
        <div
          role="group"
          aria-label="账户"
          className="popover absolute bottom-full left-0 z-40 mb-1.5 w-60 rounded-xl border border-border bg-overlay p-1.5 shadow-lg"
        >
          {collapsed && (
            <p className="m-0 border-b border-separator px-2.5 pt-1 pb-2.5">
              <span className="user block truncate text-[13px] font-semibold text-foreground">
                {name}
              </span>
              {role && <span className="block truncate text-xs text-muted">{role}</span>}
            </p>
          )}
          <div className="px-2.5 pt-1.5 pb-2.5">
            <p className="m-0 mb-1.5 text-xs text-muted">外观</p>
            <div
              role="group"
              aria-label="外观"
              className="flex gap-0.5 rounded-lg bg-surface-secondary p-0.5"
            >
              {THEMES.map(([key, label]) => (
                <button
                  key={key}
                  type="button"
                  aria-pressed={theme === key}
                  onClick={() => onTheme(key)}
                  className={`flex-1 cursor-pointer rounded-md border-0 py-1 text-xs transition-[color,box-shadow] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
                    theme === key
                      ? 'bg-surface font-semibold text-foreground shadow-2xs'
                      : 'bg-transparent font-medium text-muted hover:text-foreground'
                  }`}
                >
                  {label}
                </button>
              ))}
            </div>
          </div>
          <div className="border-t border-separator pt-1.5">
            {onChangePassword && (
              <button
                type="button"
                className={ITEM}
                onClick={() => {
                  setOpen(false)
                  onChangePassword()
                }}
              >
                <KeyRound className="h-4 w-4 shrink-0 text-muted" aria-hidden="true" />
                <span>修改密码</span>
              </button>
            )}
            <button type="button" className={ITEM} onClick={onSignOut}>
              <LogOut className="h-4 w-4 shrink-0 text-muted" aria-hidden="true" />
              <span>退出登录</span>
            </button>
          </div>
        </div>
      )}
    </div>
  )
}
