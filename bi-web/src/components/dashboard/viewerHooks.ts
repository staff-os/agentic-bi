import { useCallback, useEffect, useRef, useState, type RefObject } from 'react'
import { reloadDue } from '../../lib/dashboardView'

/** How often a running page checks whether an automatic reload is due. */
const CHECK_MS = 30_000

/**
 * Automatic reload while the page is in front: bumps `reload` once per interval, pauses while the
 * tab is hidden and catches up as soon as it is shown again. `touch` records a manual refresh.
 */
export function useAutoReload(minutes: number) {
  const [reload, setReload] = useState(0)
  const [updatedAt, setUpdatedAt] = useState(() => new Date())
  const [paused, setPaused] = useState(false)
  const last = useRef(new Date())

  const touch = useCallback(() => {
    const now = new Date()
    last.current = now
    setUpdatedAt(now)
  }, [])

  useEffect(() => {
    if (minutes <= 0) return
    const check = () => {
      if (document.visibilityState !== 'visible') {
        setPaused(true)
        return
      }
      setPaused(false)
      const now = new Date()
      if (reloadDue(minutes, last.current, now)) {
        last.current = now
        setUpdatedAt(now)
        setReload((r) => r + 1)
      }
    }
    const timer = window.setInterval(check, CHECK_MS)
    document.addEventListener('visibilitychange', check)
    return () => {
      window.clearInterval(timer)
      document.removeEventListener('visibilitychange', check)
    }
  }, [minutes])

  return { reload, updatedAt, paused: minutes > 0 && paused, touch }
}

/**
 * Full-screen presentation of one element. Uses the browser's full screen when it is allowed and
 * an in-page presentation mode otherwise; Esc leaves either.
 */
export function usePresentation(target: RefObject<HTMLElement | null>) {
  const [presenting, setPresenting] = useState(false)

  const exit = useCallback(() => {
    setPresenting(false)
    if (document.fullscreenElement) void document.exitFullscreen().catch(() => undefined)
  }, [])

  const enter = useCallback(() => {
    setPresenting(true)
    const el = target.current
    if (el && document.fullscreenEnabled && typeof el.requestFullscreen === 'function') {
      // Refused (no user gesture, a frame without permission): the in-page mode stays on.
      void el.requestFullscreen().catch(() => undefined)
    }
  }, [target])

  useEffect(() => {
    if (!presenting) return
    // Leaving the browser's full screen (its own Esc handling) ends the presentation too.
    const onChange = () => {
      if (!document.fullscreenElement) setPresenting(false)
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') exit()
    }
    document.addEventListener('fullscreenchange', onChange)
    window.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('fullscreenchange', onChange)
      window.removeEventListener('keydown', onKey)
    }
  }, [presenting, exit])

  return { presenting, enter, exit }
}

/** Saves a blob under a file name. */
export function saveFile(blob: Blob, fileName: string) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = fileName
  a.click()
  URL.revokeObjectURL(url)
}
