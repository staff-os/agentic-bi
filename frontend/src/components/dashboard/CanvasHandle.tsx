import { Move, MoveDiagonal2 } from 'lucide-react'
import { useRef } from 'react'
import { adjust, type Rect } from '../../lib/canvas'
import type { Widget } from '../../lib/dashboard'

export function CanvasHandle({
  widget,
  resize = false,
  place,
}: {
  widget: Widget
  resize?: boolean
  place: (box: Rect, commit: boolean) => void
}) {
  const start = useRef<{ x: number; y: number; col: number; rect: Rect } | null>(null)
  const box = widget.layout.box
  if (!box) return null
  const rect = { ...box, w: widget.layout.w }
  const label = (resize ? '缩放' : '拖动') + (widget.title || '组件')
  const Icon = resize ? MoveDiagonal2 : Move
  return (
    <button
      type="button"
      className={
        'inline-flex h-7 w-7 touch-none items-center justify-center rounded-md border border-border bg-surface text-muted hover:text-foreground ' +
        (resize ? 'cursor-nwse-resize' : 'cursor-move')
      }
      aria-label={label}
      title={label + '，也可使用方向键'}
      onKeyDown={(e) => {
        const dx = Number(e.key === 'ArrowRight') - Number(e.key === 'ArrowLeft')
        const dy = Number(e.key === 'ArrowDown') - Number(e.key === 'ArrowUp')
        if (dx || dy) {
          e.preventDefault()
          place(adjust(rect, dx, dy, resize), true)
        }
      }}
      onPointerDown={(e) => {
        const grid = e.currentTarget.closest('.dashboard-grid')
        if (!grid || e.button !== 0) return
        e.currentTarget.setPointerCapture(e.pointerId)
        start.current = { rect, x: e.clientX, y: e.clientY, col: (grid.clientWidth + 16) / 12 }
      }}
      onPointerMove={(e) => {
        const s = start.current
        if (s)
          place(
            adjust(
              s.rect,
              Math.round((e.clientX - s.x) / s.col),
              Math.round((e.clientY - s.y) / 64),
              resize,
            ),
            false,
          )
      }}
      onPointerCancel={() => {
        start.current = null
        place(rect, false)
      }}
      onPointerUp={(e) => {
        const s = start.current
        start.current = null
        if (s)
          place(
            adjust(
              s.rect,
              Math.round((e.clientX - s.x) / s.col),
              Math.round((e.clientY - s.y) / 64),
              resize,
            ),
            true,
          )
      }}
    >
      <Icon size={15} aria-hidden="true" />
    </button>
  )
}
