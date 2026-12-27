import { useCallback, useEffect, useRef, useState } from 'react'

/** 每个区块独立加载，刷新后忽略上一轮请求。 */
export function useResource<T>(read: () => Promise<T>) {
  const [data, setData] = useState<T>()
  const [error, setError] = useState('')
  const sequence = useRef(0)
  const reload = useCallback(() => {
    const ticket = ++sequence.current
    return read().then(
      (result) => {
        if (sequence.current !== ticket) return
        setData(result)
        setError('')
      },
      (e: Error) => {
        if (sequence.current !== ticket) return
        setData(undefined)
        setError(e.message)
      },
    )
  }, [read])
  useEffect(() => {
    void reload()
  }, [reload])
  return { data, error, reload }
}
