import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import type { DatasetSpec } from '../../lib/dataset'
import {
  applyDrafts,
  type DescriptionDrafts,
  type DraftPick,
  type FieldDraft,
} from '../../lib/datasetAssist'

const pickOf = (d: FieldDraft): DraftPick => ({
  field: d.field,
  description: d.description || null,
  dimension: d.dimension,
  // 同义词会改变提问的含义，默认不选，由建模人员逐个确认。
  synonyms: [],
})

/** Drafts field descriptions and synonyms with the tenant's model; the steward picks. */
export function DescriptionDialog({
  datasetKey,
  draft,
  onApply,
  onClose,
}: {
  datasetKey: string
  draft: DatasetSpec
  onApply: (next: DatasetSpec) => void
  onClose: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [result, setResult] = useState<DescriptionDrafts | null>(null)
  const [picks, setPicks] = useState<Record<string, DraftPick>>({})
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])

  const generate = () => {
    setBusy(true)
    setError(null)
    api.datasets
      .draftDescriptions(datasetKey, draft)
      .then(
        (r) => {
          setResult(r)
          setPicks(Object.fromEntries(r.drafts.map((d) => [d.field, pickOf(d)])))
        },
        (e: Error) => setError(e.message),
      )
      .finally(() => setBusy(false))
  }

  const change = (d: FieldDraft, patch: Partial<DraftPick>) =>
    setPicks((p) => ({ ...p, [d.field]: { ...(p[d.field] ?? pickOf(d)), ...patch } }))
  const chosen = Object.values(picks).filter((p) => p.description?.trim() || p.synonyms.length > 0)
  return (
    <dialog
      ref={ref}
      className="join-dialog bi-describe-dialog"
      aria-label="生成说明和同义词"
      onClose={onClose}
    >
      <h3>生成说明和同义词</h3>
      <div className="bi-dialog-body">
        <p className="muted">
          把没有说明的字段的表名、列名和注释发送给系统配置的分析模型，不发送任何数据。隐藏字段和疑似个人信息的字段不会发送。结果只是草稿，勾选后才写入。
        </p>
        {error && (
          <p role="alert" className="error">
            {error}
          </p>
        )}
        {result && (
          <p role="status">
            已发送 {result.sent} 个字段，得到 {result.drafts.length} 份草稿。
            {result.withheld.length > 0 &&
              `没有发送疑似个人信息的字段：${result.withheld.join('、')}。`}
            {result.remaining > 0 && `还有 ${result.remaining} 个字段，写入后可再次生成。`}
          </p>
        )}
        {result?.note && <p className="warn">{result.note}</p>}
        {result && result.drafts.length > 0 && (
          <table aria-label="说明和同义词草稿" className="grid fields">
            <thead>
              <tr>
                <th scope="col">字段</th>
                <th scope="col">说明</th>
                <th scope="col">同义词</th>
              </tr>
            </thead>
            <tbody>
              {result.drafts.map((d) => {
                const pick = picks[d.field] ?? pickOf(d)
                return (
                  <tr key={d.field}>
                    <td>{d.name}</td>
                    <td>
                      {d.description && (
                        <div className="bi-inline-row">
                          <input
                            type="checkbox"
                            aria-label={`采用 ${d.name} 的说明`}
                            checked={pick.description !== null}
                            onChange={(e) =>
                              change(d, { description: e.target.checked ? d.description : null })
                            }
                          />
                          <input
                            aria-label={`${d.name} 的说明`}
                            maxLength={200}
                            disabled={pick.description === null}
                            value={pick.description ?? d.description}
                            onChange={(e) => change(d, { description: e.target.value })}
                          />
                        </div>
                      )}
                    </td>
                    <td>
                      {d.synonyms.map((w) => (
                        <div key={w.text}>
                          <label className="bi-choice">
                            <input
                              type="checkbox"
                              disabled={w.blockers.length > 0}
                              checked={pick.synonyms.includes(w.text)}
                              onChange={(e) =>
                                change(d, {
                                  synonyms: e.target.checked
                                    ? [...pick.synonyms, w.text]
                                    : pick.synonyms.filter((x) => x !== w.text),
                                })
                              }
                            />
                            {w.text}
                          </label>
                          {[...w.blockers, ...w.warnings].map((m) => (
                            <div key={m} className={w.blockers.length > 0 ? 'error' : 'warn'}>
                              {m}
                            </div>
                          ))}
                        </div>
                      ))}
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        )}
        <div className="actions">
          {result && result.drafts.length > 0 ? (
            <button
              type="button"
              className="primary"
              disabled={chosen.length === 0}
              onClick={() => {
                onApply(applyDrafts(draft, chosen))
                ref.current?.close()
              }}
            >
              写入草稿
            </button>
          ) : (
            <button type="button" className="primary" disabled={busy} onClick={generate}>
              {busy ? '生成中…' : result ? '重新生成' : '生成草稿'}
            </button>
          )}
          <button type="button" onClick={() => ref.current?.close()}>
            取消
          </button>
        </div>
      </div>
    </dialog>
  )
}
