import { PolicyEditor } from './Governance'
import type { MetricPolicy } from '../../lib/metrics'
import { Button } from '@heroui/react'
import { Play, Sparkles } from 'lucide-react'
import { useState } from 'react'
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
import { BiDialog, BiSelect } from '../ui'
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
  const [form, setForm] = useState<NewComposite>(blankComposite)
  const [synonyms, setSynonyms] = useState('')
  const [policy, setPolicy] = useState<MetricPolicy>()
  const [dimension, setDimension] = useState(dimensions[0]?.key ?? '')
  const [preview, setPreview] = useState<Replay | null>(null)
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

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
        await api.metrics.createComposite(request(), dimension, policy)
        onCreated(form.key.trim())
        onClose()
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
    <BiDialog
      title="新建复合指标"
      subtitle="由已有原子指标组合计算，首版口径提交后经另一位管理员评审生效。"
      wide
      onClose={onClose}
      footer={
        <>
          <Button type="button" variant="ghost" size="sm" onPress={onClose}>
            取消
          </Button>
          <Button
            type="submit"
            form="composite-metric-form"
            variant="primary"
            size="sm"
            className="primary"
            isDisabled={busy !== null}
          >
            {busy === 'submit' ? '提交中…' : '提交评审'}
          </Button>
        </>
      }
    >
      <form
        id="composite-metric-form"
        className="flex flex-col gap-4"
        onSubmit={(e) => {
          e.preventDefault()
          void run(true)
        }}
      >
        <div className="grid gap-3.5 sm:grid-cols-2">
          <div className="field m-0 flex flex-col gap-1.5">
            <label htmlFor="cm-name" className="text-xs font-medium text-foreground">
              名称
            </label>
            <input
              id="cm-name"
              maxLength={50}
              placeholder="例如：客单价"
              value={form.name}
              onChange={(e) => set({ name: e.target.value })}
            />
          </div>
          <div className="field m-0 flex flex-col gap-1.5">
            <label htmlFor="cm-key" className="text-xs font-medium text-foreground">
              标识
            </label>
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

        <div className="field m-0 flex flex-col gap-2 rounded-xl border border-separator bg-surface-secondary/45 p-3.5">
          <label htmlFor="cm-expression" className="text-xs font-semibold text-foreground">
            表达式
          </label>
          <input
            id="cm-expression"
            className="mono w-full"
            placeholder="如 gmv / order_cnt"
            value={form.expression}
            onChange={(e) => set({ expression: e.target.value })}
          />
          <div className="chips flex flex-wrap gap-1.5 pt-0.5" role="group" aria-label="可用指标">
            {metrics.map((m) => (
              <button
                type="button"
                key={m.key}
                className="inline-flex cursor-pointer items-center gap-1 rounded-full border border-border bg-surface px-2.5 py-1 text-xs font-medium text-foreground transition-colors hover:border-accent/50 hover:bg-accent-soft hover:text-accent-soft-foreground"
                onClick={() => set({ expression: insertMetric(form.expression, m.key) })}
              >
                <Sparkles className="h-3 w-3 text-accent" aria-hidden="true" />
                <span>
                  {m.name}（<span className="mono">{m.key}</span>）
                </span>
              </button>
            ))}
          </div>
          <p className="muted small m-0 text-[11px] text-muted">
            只能用原子指标、数字、+ − × ÷ 和括号，最多 5 个指标。
          </p>
        </div>

        <div className="grid gap-3.5 sm:grid-cols-3">
          <div className="field m-0 flex flex-col gap-1.5">
            <label htmlFor="cm-unit" className="text-xs font-medium text-foreground">
              单位
            </label>
            <input
              id="cm-unit"
              maxLength={16}
              placeholder="如 元、%"
              value={form.unit}
              onChange={(e) => set({ unit: e.target.value })}
            />
          </div>
          <div className="field m-0 flex flex-col gap-1.5">
            <label htmlFor="cm-format" className="text-xs font-medium text-foreground">
              格式
            </label>
            <BiSelect
              id="cm-format"
              wrapperClassName="w-full"
              value={form.format}
              onChange={(e) => set({ format: e.target.value })}
            >
              {Object.entries(FORMAT_LABEL).map(([k, l]) => (
                <option key={k} value={k}>
                  {l}
                </option>
              ))}
            </BiSelect>
          </div>
          <div className="field m-0 flex flex-col gap-1.5">
            <label htmlFor="cm-polarity" className="text-xs font-medium text-foreground">
              方向
            </label>
            <BiSelect
              id="cm-polarity"
              wrapperClassName="w-full"
              value={form.polarity}
              onChange={(e) => set({ polarity: e.target.value as Polarity })}
            >
              {(Object.keys(POLARITY_LABEL) as Polarity[]).map((p) => (
                <option key={p} value={p}>
                  {POLARITY_LABEL[p]}
                </option>
              ))}
            </BiSelect>
          </div>
        </div>

        <div className="grid gap-3.5 sm:grid-cols-2">
          <div className="field m-0 flex flex-col gap-1.5">
            <label htmlFor="cm-synonyms" className="text-xs font-medium text-foreground">
              同义词
            </label>
            <input
              id="cm-synonyms"
              placeholder="多个用逗号分隔"
              value={synonyms}
              onChange={(e) => setSynonyms(e.target.value)}
            />
          </div>
          <div className="field m-0 flex flex-col gap-1.5">
            <label htmlFor="cm-description" className="text-xs font-medium text-foreground">
              说明
            </label>
            <input
              id="cm-description"
              maxLength={500}
              placeholder="描述该指标的业务含义"
              value={form.description}
              onChange={(e) => set({ description: e.target.value })}
            />
          </div>
        </div>

        <div className="field m-0 flex flex-col gap-1.5">
          <label htmlFor="cm-reason" className="text-xs font-medium text-foreground">
            新建原因（提交时必填）
          </label>
          <input
            id="cm-reason"
            maxLength={500}
            placeholder="说明引入该复合指标的业务背景"
            value={form.reason}
            onChange={(e) => set({ reason: e.target.value })}
          />
        </div>

        <div className="flex flex-wrap items-end gap-3 rounded-xl border border-separator bg-surface-secondary/35 p-3.5">
          <div className="field m-0 min-w-[200px] flex-1 flex-col gap-1.5">
            <label htmlFor="cm-dimension" className="text-xs font-medium text-foreground">
              上周拆分维度
            </label>
            <BiSelect
              id="cm-dimension"
              wrapperClassName="w-full"
              value={dimension}
              onChange={(e) => setDimension(e.target.value)}
            >
              <option value="">不拆分</option>
              {dimensions.map((d) => (
                <option key={d.key} value={d.key}>
                  {d.name}
                </option>
              ))}
            </BiSelect>
          </div>
          <Button
            type="button"
            variant="secondary"
            size="sm"
            className="gap-1.5"
            isDisabled={busy !== null}
            onPress={() => void run(false)}
          >
            <Play className="h-3.5 w-3.5" aria-hidden="true" />
            <span>{busy === 'preview' ? '试算中…' : '试算'}</span>
          </Button>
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

        <PolicyEditor value={policy} change={setPolicy} />
        {error && (
          <p className="error m-0" role="alert">
            {error}
          </p>
        )}
      </form>
    </BiDialog>
  )
}
