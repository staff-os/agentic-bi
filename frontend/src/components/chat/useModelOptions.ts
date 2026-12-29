import { useCallback, useEffect, useRef, useState } from 'react'
import { api, ApiError } from '../../lib/api'
import type { ModelOptions } from '../../lib/models'

/** 文件问数固定用本地规则。普通问数只合并当前选择器尚未返回的加载请求。 */
export function useModelOptions(enabled: boolean) {
  const [models, setModels] = useState<ModelOptions | null>(null)
  const pending = useRef<Promise<ModelOptions> | null>(null)
  const refresh = useCallback(() => {
    if (!enabled || pending.current) return
    const request = api.models.options()
    pending.current = request
    const accept = (result: ModelOptions | null) => {
      if (pending.current !== request) return
      pending.current = null
      setModels(result)
    }
    void request.then(accept, () => accept(null))
  }, [enabled])

  useEffect(() => {
    // 严格模式的首次挂载会立即清理，实际保留的挂载才需要读取。
    let active = true
    void Promise.resolve().then(() => {
      if (!active) return
      if (enabled) refresh()
      else setModels(null)
    })
    if (enabled) window.addEventListener('focus', refresh)
    return () => {
      active = false
      pending.current = null
      window.removeEventListener('focus', refresh)
    }
  }, [enabled, refresh])

  const onRejected = useCallback(
    (error: unknown, id: string) => {
      // 只有明确指定外部模型时才会校验选择。限流、会话冲突、断网等无需再取模型列表。
      if (id && id !== 'rules' && error instanceof ApiError && error.code === 'INVALID_REQUEST') {
        pending.current = null
        refresh()
      }
    },
    [refresh],
  )

  return { models, refresh, onRejected }
}
