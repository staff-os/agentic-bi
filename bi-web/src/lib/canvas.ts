import type { Widget } from './dashboard'

export type Rect = { x: number; y: number; rows: number; w: number }
export const pageOf = (w: Widget) => w.layout.page || '首页'
export const sizeRows = { S: 4, M: 7, L: 10 }
const clamp = (v: number, lo: number, hi: number) => Math.max(lo, Math.min(v, hi))
export function adjust(rect: Rect, dx: number, dy: number, resize: boolean): Rect {
  return resize
    ? { ...rect, w: clamp(rect.w + dx, 3, 12 - rect.x), rows: clamp(rect.rows + dy, 4, 24) }
    : { ...rect, x: clamp(rect.x + dx, 0, 12 - rect.w), y: clamp(rect.y + dy, 0, 999) }
}
export function autoLayout(w: Widget): Widget {
  const { page, h, w: width } = w.layout
  return {
    ...w,
    layout: {
      page,
      h,
      w: [3, 4, 6, 8, 12].reduce(
        (best, v) => (Math.abs(v - width) < Math.abs(best - width) ? v : best),
        12,
      ),
    },
  }
}
// 先放置正在操作的组件，再保留其他组件的位置。冲突时向下顺延。
export function arrange(list: Widget[], page: string, focus?: string, patch?: Rect) {
  const occupied = new Set<number>()
  const result = new Map<string, Widget>()
  const group = list.filter((w) => pageOf(w) === page)
  const priority = (w: Widget) => (w.id === focus ? 0 : w.layout.box ? 1 : 2)
  for (const item of group.sort((a, b) => priority(a) - priority(b))) {
    const saved = item.id === focus && patch ? patch : item.layout.box
    const width = item.id === focus && patch ? patch.w : item.layout.w
    const rows = saved?.rows ?? sizeRows[item.layout.h]
    const cells = (x: number, y: number) => {
      const ids: number[] = []
      for (let j = y; j < y + rows; j++) for (let i = x; i < x + width; i++) ids.push(j * 12 + i)
      return ids
    }
    let done = false
    for (let y = saved?.y ?? 0; y <= 999 && !done; y++) {
      for (let x = saved ? Math.min(saved.x, 12 - width) : 0; x <= 12 - width; x++) {
        const ids = cells(x, y)
        if (ids.every((id) => !occupied.has(id))) {
          for (const id of ids) occupied.add(id)
          result.set(item.id, {
            ...item,
            layout: { ...item.layout, w: width, box: { x, y, rows } },
          })
          done = true
          break
        }
        if (saved) break
      }
    }
    if (!done) return list
  }
  return list.map((w) => result.get(w.id) ?? w)
}
