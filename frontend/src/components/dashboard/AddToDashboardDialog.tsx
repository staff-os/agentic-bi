import { Button } from '@heroui/react'
import { useEffect, useState } from 'react'
import { useAnswerReuse, type AnswerSource } from '../../lib/useAnswerReuse'
import { api } from '../../lib/api'
import {
  widgetFromAnswer,
  type DashboardSummary,
  type PivotSetting,
  type SemanticQuery,
} from '../../lib/dashboard'
import type { Calculation } from '../../lib/analysis'
import type { ChartSpec } from '../../lib/types'
import { BiDialog, BiSelect } from '../ui'

/** Adds a 问数 answer (its query and chart type) to an existing or a new dashboard's draft. */
export function AddToDashboardDialog({
  query,
  source,
  chart,
  calculations,
  pivot,
  note,
  onDone,
  onClose,
}: {
  query: SemanticQuery
  source?: AnswerSource
  chart: ChartSpec | undefined
  /** Calculated fields of the analysis, carried over with the query. */
  calculations?: Calculation[]
  /** The crosstab layout of the analysis, when it is shown as one. */
  pivot?: PivotSetting
  /** Shown in the dialog, e.g. how the chart will look on a dashboard. */
  note?: string | null
  onDone: (dashboardId: string, title: string) => void
  onClose: () => void
}) {
  const [boards, setBoards] = useState<Pick<DashboardSummary, 'id' | 'title'>[] | null>(null)
  const [target, setTarget] = useState<'existing' | 'new'>('existing')
  const [boardId, setBoardId] = useState('')
  const [newTitle, setNewTitle] = useState('')
  const [title, setTitle] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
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

  const preview = useAnswerReuse(source)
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
      const widget = widgetFromAnswer(query, chart, title, calculations, pivot)
      const previewId = await preview('ADD_WIDGET', widget)
      let id = boardId
      let name = boards?.find((b) => b.id === boardId)?.title ?? ''
      if (target === 'new') {
        const created = await api.dashboards.create(newTitle.trim())
        setBoards((previous) => [...(previous ?? []), { id: created.id, title: newTitle.trim() }])
        setTarget('existing')
        setBoardId(created.id)
        id = created.id
        name = newTitle.trim()
      }
      await api.dashboards.addWidget(id, widget, previewId)
      onDone(id, name)
      onClose()
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <BiDialog title="添加到看板" onClose={onClose}>
      <form
        className="flex flex-col gap-4"
        onSubmit={(e) => {
          e.preventDefault()
          void submit()
        }}
      >
        <fieldset className="m-0 flex flex-col gap-2.5 border-0 p-0">
          <legend className="mb-1 text-xs font-semibold text-foreground">加到</legend>
          {boards && boards.length > 0 && (
            <div className="target-row flex flex-wrap items-center gap-3 rounded-xl border border-separator bg-surface-secondary/50 p-3">
              <label className="bi-choice shrink-0 text-sm font-medium text-foreground">
                <input
                  type="radio"
                  name="target"
                  checked={target === 'existing'}
                  onChange={() => setTarget('existing')}
                />
                <span>已有看板</span>
              </label>
              <BiSelect
                aria-label="选择看板"
                wrapperClassName="flex-1 min-w-[180px]"
                value={boardId}
                disabled={target !== 'existing'}
                onChange={(e) => setBoardId(e.target.value)}
              >
                {boards.map((b) => (
                  <option key={b.id} value={b.id}>
                    {b.title}
                  </option>
                ))}
              </BiSelect>
            </div>
          )}
          <div className="target-row flex flex-wrap items-center gap-3 rounded-xl border border-separator bg-surface-secondary/50 p-3">
            <label className="bi-choice shrink-0 text-sm font-medium text-foreground">
              <input
                type="radio"
                name="target"
                checked={target === 'new'}
                onChange={() => setTarget('new')}
              />
              <span>新建看板</span>
            </label>
            <input
              aria-label="新看板名称"
              placeholder="新看板名称"
              maxLength={64}
              value={newTitle}
              disabled={target !== 'new'}
              onChange={(e) => setNewTitle(e.target.value)}
              className="bi-input min-w-[180px] flex-1"
            />
          </div>
        </fieldset>

        <div className="field flex flex-col gap-1.5">
          <label htmlFor="ad-title" className="text-xs font-medium text-foreground">
            组件标题
          </label>
          <input
            id="ad-title"
            placeholder="留空则自动生成"
            maxLength={64}
            value={title}
            onChange={(e) => setTitle(e.target.value)}
          />
        </div>

        {note && (
          <p className="warning m-0" role="note">
            {note}
          </p>
        )}

        <p className="muted m-0 text-xs leading-relaxed text-muted">
          加入的是这个答案的查询方式，不是当前的数字：看板打开时会按查看者的权限重新计算。
        </p>

        {error && (
          <p className="error m-0" role="alert">
            {error}
          </p>
        )}

        <div className="actions flex justify-end gap-2 border-t border-separator pt-4">
          <Button type="button" variant="ghost" size="sm" onPress={onClose}>
            取消
          </Button>
          <Button
            type="submit"
            variant="primary"
            size="sm"
            className="primary"
            isDisabled={busy || boards === null}
          >
            添加
          </Button>
        </div>
      </form>
    </BiDialog>
  )
}
