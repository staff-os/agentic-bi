import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  FORMAT_LABEL,
  POLARITY_LABEL,
  blankComposite,
  compositeProblem,
  insertMetric,
  type KeyName,
  type NewComposite,
  type Polarity,
  type Replay,
} from '../../lib/metrics'
import { ReplayTable } from './ReplayTable'

/** Creates a composite metric from atomic ones; its first version goes straight to review. */
export function CompositeDialog({
  metrics,
  dimensions,
  onCreated,
  onClose,
}: {
  metrics: KeyName[]
  dimensions: KeyName[]
  onCreated: (key: string) => void
  onClose: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [form, setForm] = useState<NewComposite>(blankComposite)
  const [synonyms, setSynonyms] = useState('')
  const [dimension, setDimension] = useState(dimensions[0]?.key ?? '')
  const [preview, setPreview] = useState<Replay | null>(null)
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])
  const set = (patch: Partial<NewComposite>) => setForm((f) => ({ ...f, ...patch }))
  const request = (): NewComposite => ({
    ...form,
    key: form.key.trim(),
    synonyms: synonyms
      .split(/[,，、]/)
      .map((s) => s.trim())
      .filter(Boolean),
  })

  const run = async (submitting: boolean) => {
    const problem = compositeProblem(form, submitting)
    if (problem) {
      setError(problem)
      return
    }
    setBusy(submitting ? 'submit' : 'preview')
    setError(null)
    try {
      if (submitting) {
        await api.metrics.createComposite(request(), dimension)
        onCreated(form.key.trim())
        ref.current?.close()
      } else {
        setPreview(await api.metrics.previewComposite(request(), dimension))
        setBusy(null)
      }
    } catch (e) {
      setError((e as Error).message)
      setBusy(null)
    }
  }

  return (
    <dialog
      ref={ref}
      className="publish-dialog monitor-dialog"
      aria-label="新建复合指标"
      onClose={onClose}
    >
      <h3>新建复合指标</h3>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          void run(true)
        }}
      >
        <div className="field-row">
          <div className="field">
            <label htmlFor="cm-name">名称</label>
            <input
              id="cm-name"
              maxLength={50}
              value={form.name}
              onChange={(e) => set({ name: e.target.value })}
            />
          </div>
          <div className="field">
            <label htmlFor="cm-key">标识</label>
            <input
              id="cm-key"
              className="mono"
              maxLength={63}
              placeholder="如 avg_order_value"
              value={form.key}
              onChange={(e) => set({ key: e.target.value })}
            />
          </div>
        </div>
        <div className="field">
          <label htmlFor="cm-expression">表达式</label>
          <input
            id="cm-expression"
            className="mono"
            placeholder="如 gmv / order_cnt"
            value={form.expression}
            onChange={(e) => set({ expression: e.target.value })}
          />
          <div className="chips" role="group" aria-label="可用指标">
            {metrics.map((m) => (
              <button
                type="button"
                key={m.key}
                className="chip"
                onClick={() => set({ expression: insertMetric(form.expression, m.key) })}
              >
                {m.name}（{m.key}）
              </button>
            ))}
          </div>
          <p className="muted small">只能用原子指标、数字、+ − × ÷ 和括号，最多 5 个指标。</p>
        </div>
        <div className="field-row">
          <div className="field">
            <label htmlFor="cm-unit">单位</label>
            <input
              id="cm-unit"
              maxLength={16}
              value={form.unit}
              onChange={(e) => set({ unit: e.target.value })}
            />
          </div>
          <div className="field">
            <label htmlFor="cm-format">格式</label>
            <select
              id="cm-format"
              value={form.format}
              onChange={(e) => set({ format: e.target.value })}
            >
              {Object.entries(FORMAT_LABEL).map(([k, l]) => (
                <option key={k} value={k}>
                  {l}
                </option>
              ))}
            </select>
          </div>
          <div className="field">
            <label htmlFor="cm-polarity">方向</label>
            <select
              id="cm-polarity"
              value={form.polarity}
              onChange={(e) => set({ polarity: e.target.value as Polarity })}
            >
              {(Object.keys(POLARITY_LABEL) as Polarity[]).map((p) => (
                <option key={p} value={p}>
                  {POLARITY_LABEL[p]}
                </option>
              ))}
            </select>
          </div>
        </div>
        <div className="field">
          <label htmlFor="cm-synonyms">同义词</label>
          <input
            id="cm-synonyms"
            placeholder="多个用逗号分隔"
            value={synonyms}
            onChange={(e) => setSynonyms(e.target.value)}
          />
        </div>
        <div className="field">
          <label htmlFor="cm-description">说明</label>
          <input
            id="cm-description"
            maxLength={500}
            value={form.description}
            onChange={(e) => set({ description: e.target.value })}
          />
        </div>
        <div className="field">
          <label htmlFor="cm-reason">新建原因（提交时必填）</label>
          <input
            id="cm-reason"
            maxLength={500}
            value={form.reason}
            onChange={(e) => set({ reason: e.target.value })}
          />
        </div>
        <div className="field-row">
          <div className="field">
            <label htmlFor="cm-dimension">上周拆分维度</label>
            <select
              id="cm-dimension"
              value={dimension}
              onChange={(e) => setDimension(e.target.value)}
            >
              <option value="">不拆分</option>
              {dimensions.map((d) => (
                <option key={d.key} value={d.key}>
                  {d.name}
                </option>
              ))}
            </select>
          </div>
          <button type="button" disabled={busy !== null} onClick={() => void run(false)}>
            {busy === 'preview' ? '试算中…' : '试算'}
          </button>
        </div>
        {preview && (
          <ReplayTable
            replay={preview}
            format={form.format}
            unit={form.unit}
            beforeLabel=""
            afterLabel={form.name || '新指标'}
            dimensionName={dimensions.find((d) => d.key === preview.dimension)?.name}
          />
        )}
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        <div className="actions">
          <button type="button" onClick={() => ref.current?.close()}>
            取消
          </button>
          <button type="submit" className="primary" disabled={busy !== null}>
            {busy === 'submit' ? '提交中…' : '提交评审'}
          </button>
        </div>
      </form>
    </dialog>
  )
}
