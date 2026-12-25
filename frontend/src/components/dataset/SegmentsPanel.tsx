import { CalendarRange } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  MAX_SEGMENTS,
  addSegment,
  issuesFor,
  removeSegment,
  segmentProblems,
  startSegments,
  updateSegment,
} from '../../lib/dataset'
import type { TableSummary } from '../../lib/datasource'
import { BiSelect } from '../ui'
import type { EditorContext } from './DatasetEditor'

/** 按日期切换底表：每一段对应一张已同步的表和它的起止日期，查询时按日期选表或合并。 */
export function SegmentsPanel({ ctx }: { ctx: EditorContext }) {
  const { draft, setDraft, readOnly } = ctx
  const segments = draft.segments ?? []
  const editing = segments.length > 0 && !readOnly
  const [tables, setTables] = useState<TableSummary[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    if (!editing) return
    let live = true
    api.dataSources.tables(draft.dataSource).then(
      (all) => live && setTables(all),
      (e: Error) => live && setError(e.message),
    )
    return () => {
      live = false
    }
  }, [editing, draft.dataSource])

  if (readOnly && segments.length === 0) return null
  const time = draft.fields.find((f) => f.key === draft.timeField)
  const local = segmentProblems(draft)
  // 正在编辑的内容以本地检查为准，避免同一问题显示两遍。
  const problems = local.length ? local : issuesFor(ctx.issues, 'segments').map((i) => i.message)
  const names = [...new Set((tables ?? []).map((t) => t.name))]

  return (
    <section className="bi-segments-card" aria-label="按日期切换底表">
      <div className="bi-sql-model-head">
        <CalendarRange size={15} aria-hidden="true" />
        <h3>按日期切换底表</h3>
        {segments.length > 0 && (
          <span className="muted">
            按 {time ? `${time.name}（${time.column}）` : '主时间字段'} 切换
          </span>
        )}
      </div>
      <p className="muted small">
        {segments.length === 0
          ? '历史数据和新数据分在不同的表时使用。当前只读取主表。'
          : '查询只落在一段时读取那张表，跨段时按日期合并。各段日期须首尾相接，同名列的类型须兼容；日期为空的记录不属于任何一段，不会计入。'}
      </p>
      {segments.length > 0 && (
        <div className="scroll">
          <table aria-label="分段底表" className="grid bi-segments">
            <thead>
              <tr>
                <th scope="col">底表</th>
                <th scope="col">起始日期（含）</th>
                <th scope="col">结束日期（含）</th>
                <th scope="col">说明</th>
                {!readOnly && <th scope="col">操作</th>}
              </tr>
            </thead>
            <tbody>
              {segments.map((s, i) =>
                readOnly ? (
                  <tr key={i}>
                    <td className="mono">{s.targetTable}</td>
                    <td>{s.effectiveFrom ?? '不限'}</td>
                    <td>{s.effectiveTo ?? '不限'}</td>
                    <td>{s.label || '—'}</td>
                  </tr>
                ) : (
                  <tr key={i}>
                    <td>
                      <BiSelect
                        aria-label={`第 ${i + 1} 段底表`}
                        value={s.targetTable}
                        onChange={(e) =>
                          setDraft(updateSegment(draft, i, { targetTable: e.target.value }))
                        }
                      >
                        <option value="">{tables ? '请选择' : '加载中…'}</option>
                        {s.targetTable && !names.includes(s.targetTable) && (
                          <option value={s.targetTable}>{s.targetTable}</option>
                        )}
                        {names.map((n) => (
                          <option key={n} value={n}>
                            {n}
                            {n === draft.base.table ? '（主表）' : ''}
                          </option>
                        ))}
                      </BiSelect>
                    </td>
                    <td>
                      <input
                        type="date"
                        className="bi-input"
                        aria-label={`第 ${i + 1} 段起始日期`}
                        value={s.effectiveFrom ?? ''}
                        onChange={(e) =>
                          setDraft(
                            updateSegment(draft, i, { effectiveFrom: e.target.value || null }),
                          )
                        }
                      />
                    </td>
                    <td>
                      <input
                        type="date"
                        className="bi-input"
                        aria-label={`第 ${i + 1} 段结束日期`}
                        value={s.effectiveTo ?? ''}
                        onChange={(e) =>
                          setDraft(updateSegment(draft, i, { effectiveTo: e.target.value || null }))
                        }
                      />
                    </td>
                    <td>
                      <input
                        className="bi-input"
                        aria-label={`第 ${i + 1} 段说明`}
                        placeholder="例如：旧系统"
                        maxLength={64}
                        value={s.label ?? ''}
                        onChange={(e) =>
                          setDraft(updateSegment(draft, i, { label: e.target.value || null }))
                        }
                      />
                    </td>
                    <td>
                      <button
                        type="button"
                        className="danger"
                        aria-label={`删除第 ${i + 1} 段`}
                        onClick={() => setDraft(removeSegment(draft, i))}
                      >
                        删除
                      </button>
                    </td>
                  </tr>
                ),
              )}
            </tbody>
          </table>
        </div>
      )}
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
      {problems.map((p) => (
        <p key={p} role="alert" className="error">
          {p}
        </p>
      ))}
      {!readOnly && (
        <div className="bi-sql-actions">
          {segments.length === 0 ? (
            <button type="button" onClick={() => setDraft(startSegments(draft))}>
              配置分段底表
            </button>
          ) : (
            <>
              <button
                type="button"
                disabled={segments.length >= MAX_SEGMENTS}
                onClick={() => setDraft(addSegment(draft))}
              >
                添加一段
              </button>
              <button type="button" onClick={() => setDraft({ ...draft, segments: [] })}>
                取消切换，只读取主表
              </button>
            </>
          )}
        </div>
      )}
    </section>
  )
}
