import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import { widgetFromAnswer, type DashboardSummary, type SemanticQuery } from '../../lib/dashboard'
import type { ChartSpec } from '../../lib/types'

/** Adds a 问数 answer (its query and chart type) to an existing or a new dashboard's draft. */
export function AddToDashboardDialog({
  query,
  chart,
  note,
  onDone,
  onClose,
}: {
  query: SemanticQuery
  chart: ChartSpec | undefined
  /** Shown in the dialog, e.g. how the chart will look on a dashboard. */
  note?: string | null
  onDone: (dashboardId: string, title: string) => void
  onClose: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [boards, setBoards] = useState<DashboardSummary[] | null>(null)
  const [target, setTarget] = useState<'existing' | 'new'>('existing')
  const [boardId, setBoardId] = useState('')
  const [newTitle, setNewTitle] = useState('')
  const [title, setTitle] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
    api.dashboards.list().then(
      (all) => {
        const mine = all.filter((b) => b.canEdit)
        setBoards(mine)
        if (mine[0]) setBoardId(mine[0].id)
        else setTarget('new')
      },
      (e: Error) => setError(e.message),
    )
  }, [])

  const submit = async () => {
    setError(null)
    if (target === 'new' && !newTitle.trim()) {
      setError('请输入新看板的名称')
      return
    }
    if (target === 'existing' && !boardId) {
      setError('请选择看板')
      return
    }
    setBusy(true)
    try {
      let id = boardId
      let name = boards?.find((b) => b.id === boardId)?.title ?? ''
      if (target === 'new') {
        const created = await api.dashboards.create(newTitle.trim())
        id = created.id
        name = newTitle.trim()
      }
      await api.dashboards.addWidget(id, widgetFromAnswer(query, chart, title))
      onDone(id, name)
      ref.current?.close()
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <dialog ref={ref} className="publish-dialog" aria-label="添加到看板" onClose={onClose}>
      <h3>添加到看板</h3>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          void submit()
        }}
      >
        <fieldset>
          <legend>加到</legend>
          {boards && boards.length > 0 && (
            <div className="target-row">
              <label className="radio">
                <input
                  type="radio"
                  name="target"
                  checked={target === 'existing'}
                  onChange={() => setTarget('existing')}
                />
                已有看板
              </label>
              <select
                aria-label="选择看板"
                value={boardId}
                disabled={target !== 'existing'}
                onChange={(e) => setBoardId(e.target.value)}
              >
                {boards.map((b) => (
                  <option key={b.id} value={b.id}>
                    {b.title}
                  </option>
                ))}
              </select>
            </div>
          )}
          <div className="target-row">
            <label className="radio">
              <input
                type="radio"
                name="target"
                checked={target === 'new'}
                onChange={() => setTarget('new')}
              />
              新建看板
            </label>
            <input
              aria-label="新看板名称"
              placeholder="新看板名称"
              maxLength={64}
              value={newTitle}
              disabled={target !== 'new'}
              onChange={(e) => setNewTitle(e.target.value)}
            />
          </div>
        </fieldset>
        <div className="field">
          <label htmlFor="ad-title">组件标题</label>
          <input
            id="ad-title"
            placeholder="留空则自动生成"
            maxLength={64}
            value={title}
            onChange={(e) => setTitle(e.target.value)}
          />
        </div>
        {note && (
          <p className="warning" role="note">
            {note}
          </p>
        )}
        <p className="muted">
          加入的是这个答案的查询方式，不是当前的数字：看板打开时会按查看者的权限重新计算。
        </p>
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        <div className="actions">
          <button type="button" onClick={() => ref.current?.close()}>
            取消
          </button>
          <button type="submit" className="primary" disabled={busy || boards === null}>
            添加
          </button>
        </div>
      </form>
    </dialog>
  )
}
