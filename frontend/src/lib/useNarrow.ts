import { useCallback, useMemo, useSyncExternalStore } from 'react'

export function useNarrow(width: number) {
  const media = useMemo(() => window.matchMedia(`(max-width: ${width}px)`), [width])
  const subscribe = useCallback(
    (notify: () => void) => {
      media.addEventListener('change', notify)
      return () => media.removeEventListener('change', notify)
    },
    [media],
  )
  // 登录跳转或旋转屏幕时，首次渲染与订阅之间也可能发生宽度变化。
  return useSyncExternalStore(subscribe, () => media.matches)
}
