import { useCallback, useEffect, useState } from 'react'
import { api } from '../../lib/api'
import type { DataSourceView } from '../../lib/datasource'

export type SourceAction = 'test' | 'sync' | 'refresh'
export interface SourceNotice {
  key: string
  name: string
  ok: boolean
  text: string
}

export function useSourceList() {
  const [rows, setRows] = useState<DataSourceView[]>()
  const [error, setError] = useState('')
  const [revision, reload] = useState(0)
  const [refreshing, setRefreshing] = useState(false)
  const [pending, setPending] = useState<{ key: string; action: SourceAction }>()
  const [notice, setNotice] = useState<SourceNotice>()

  useEffect(() => {
    let live = true
    api.dataSources.list().then(
      (list) => {
        if (live) {
          setRows(list)
          setError('')
          setRefreshing(false)
        }
      },
      (e: Error) => {
        if (live) {
          setError(e.message)
          setRefreshing(false)
        }
      },
    )
    return () => {
      live = false
    }
  }, [revision])

  const replace = useCallback((row: DataSourceView) => {
    setRows((list) => list?.map((item) => (item.key === row.key ? row : item)))
  }, [])

  const run = async (row: DataSourceView, action: SourceAction) => {
    if (pending || refreshing) return
    const { key, name } = row
    setPending({ key, action })
    setNotice(undefined)
    try {
      if (action === 'refresh') {
        replace(await api.dataSources.pull(key, row.version))
        setNotice({ key, name, ok: true, text: '已刷新外部快照' })
      } else if (action === 'test') {
        const result = await api.dataSources.test(key)
        replace({ ...row, lastTest: result, status: result.ok ? 'OK' : 'FAILED' })
        setNotice({
          key,
          name,
          ok: result.ok,
          text: result.ok
            ? '连接成功 · ' + result.latencyMs + ' ms'
            : result.title + ' ' + result.hint,
        })
      } else {
        const result = await api.dataSources.sync(key)
        if (result.state === 'RUNNING') replace({ ...row, syncState: 'RUNNING' })
        else {
          replace(await api.dataSources.get(key))
          setNotice({
            key,
            name,
            ok: result.state === 'OK',
            text: result.state === 'OK' ? '同步完成' : '同步失败',
          })
        }
      }
    } catch (e) {
      setNotice({ key, name, ok: false, text: (e as Error).message })
      setRefreshing(true)
      reload((n) => n + 1)
    } finally {
      setPending(undefined)
    }
  }
  // Only follow running tasks. A filter, selection or layout change must not stop the poll.
  useEffect(() => {
    const keys = rows?.filter((r) => r.syncState === 'RUNNING').map((r) => r.key)
    if (refreshing || !keys?.length) return
    let live = true
    let timer: number
    const poll = async () => {
      let failed = false
      await Promise.all(
        keys.map(async (key) => {
          try {
            const result = await api.dataSources.syncRun(key)
            if (!live || result.state === 'RUNNING') return
            const updated = await api.dataSources.get(key)
            if (!live || updated.syncState === 'RUNNING') return
            replace(updated)
            if (updated.syncState === 'OK' || updated.syncState === 'FAILED') {
              const ok = updated.syncState === 'OK'
              setNotice({ key, name: updated.name, ok, text: ok ? '同步完成' : '同步失败' })
            }
          } catch {
            failed = true
          }
        }),
      )
      if (!live) return
      setError(failed ? '读取同步进度失败，稍后自动重试。' : '')
      timer = window.setTimeout(poll, failed ? 10000 : 2000)
    }
    timer = window.setTimeout(poll, 1500)
    return () => {
      live = false
      window.clearTimeout(timer)
    }
  }, [rows, refreshing, replace])
  return {
    rows,
    notice,
    error,
    pending,
    refreshing,
    run,
    refresh: () => {
      setRefreshing(true)
      setError('')
      setNotice(undefined)
      reload((n) => n + 1)
    },
  }
}
