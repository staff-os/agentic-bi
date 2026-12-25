import { Button } from '@heroui/react'
import { useEffect, useRef, useState, type ReactNode } from 'react'
import type { LucideIcon } from 'lucide-react'

export interface MenuAction {
  label: string
  icon: LucideIcon
  onSelect: () => void
  /** Starts a new group, set off by a line. */
  separated?: boolean
}

export interface ActionMenuProps {
  /** Name of the menu, and of the button when it only shows an icon. */
  label: string
  /** What the button shows. */
  children: ReactNode
  actions: MenuAction[]
  iconOnly?: boolean
  isDisabled?: boolean
}

/** A button with a drop-down of less frequent page actions, usable by keyboard throughout. */
export function ActionMenu({ label, children, actions, iconOnly, isDisabled }: ActionMenuProps) {
  const [open, setOpen] = useState(false)
  const wrap = useRef<HTMLDivElement>(null)
  const list = useRef<HTMLUListElement>(null)

  useEffect(() => {
    if (!open) return
    list.current?.querySelector('button')?.focus()
    const onPointerDown = (e: MouseEvent) => {
      if (wrap.current && !wrap.current.contains(e.target as Node)) setOpen(false)
    }
    document.addEventListener('mousedown', onPointerDown)
    return () => document.removeEventListener('mousedown', onPointerDown)
  }, [open])

  const close = () => {
    setOpen(false)
    wrap.current?.querySelector('button')?.focus()
  }

  const onKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === 'Escape') {
      e.stopPropagation()
      close()
      return
    }
    if (e.key === 'Tab') {
      setOpen(false)
      return
    }
    const items = [...(list.current?.querySelectorAll('button') ?? [])]
    const at = items.findIndex((item) => item === document.activeElement)
    const to = {
      ArrowDown: (at + 1) % items.length,
      ArrowUp: (at - 1 + items.length) % items.length,
      Home: 0,
      End: items.length - 1,
    }[e.key]
    if (to === undefined) return
    e.preventDefault()
    items[to]?.focus()
  }

  if (actions.length === 0) return null
  return (
    <div ref={wrap} className="action-menu relative">
      <Button
        type="button"
        variant={iconOnly ? 'ghost' : 'secondary'}
        size="sm"
        isIconOnly={iconOnly}
        isDisabled={isDisabled}
        aria-label={iconOnly ? label : undefined}
        aria-haspopup="menu"
        aria-expanded={open}
        className={iconOnly ? 'text-muted hover:text-foreground' : 'gap-1.5'}
        onPress={() => setOpen((o) => !o)}
      >
        {children}
      </Button>
      {open && (
        <ul
          ref={list}
          role="menu"
          aria-label={label}
          onKeyDown={onKeyDown}
          className="menu absolute top-full right-0 z-30 m-0 mt-1.5 flex min-w-[180px] list-none flex-col gap-0.5 rounded-xl border border-border bg-overlay p-1.5 shadow-lg"
        >
          {actions.map(({ label: name, icon: Icon, onSelect, separated }) => (
            <li
              key={name}
              role="none"
              className={separated ? 'mt-1 border-t border-separator pt-1.5' : undefined}
            >
              <button
                type="button"
                role="menuitem"
                tabIndex={-1}
                className="flex w-full cursor-pointer items-center gap-2 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left text-[13px] font-medium text-foreground hover:bg-surface-secondary focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-accent"
                onClick={() => {
                  close()
                  onSelect()
                }}
              >
                <Icon className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
                <span>{name}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}
