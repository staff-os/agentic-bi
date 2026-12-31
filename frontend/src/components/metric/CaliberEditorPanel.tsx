import { DeleteDialog } from '../ui'
import { PolicyEditor } from './Governance'
import type { MetricPolicy } from '../../lib/metrics'
import { useState } from 'react'
import { api } from '../../lib/api'
import {
  ADDITIVITY_LABEL,
  AGG_LABEL,
  OP_LABEL,
  formProblem,
  fromForm,
  insertMetric,
  toForm,
  versionOf,
  type AggFunction,
  type Additivity,
  type CaliberForm,
  type CaliberVersion,
  type EditorField,
  type FilterRow,
  type MetricDetail,
  type Replay,
} from '../../lib/metrics'
import { ReplayTable } from './ReplayTable'

/**
 * Edits a metric's next caliber: a new draft from the current one, or the open draft. Saves,
 * test-runs against the current caliber, submits for review, withdraws or deletes.
 */
export function CaliberEditorPanel({
  detail,
  draft,
  onChanged,
  onClose,
}: {
  detail: MetricDetail
  /** The open draft or version under review by this user; null starts a new draft. */
  draft: CaliberVersion | null
  onChanged: (message: string) => void
  onClose: () => void
}) {
  const editor = detail.editor
  // 新草稿沿用当前口径的计算方式，但不沿用它的生效日期。
  const base =
    draft?.definition ?? (detail.current && { ...detail.current.definition, effectiveFrom: null })
  const [form, setForm] = useState<CaliberForm>(() =>
    toForm(base ?? { filters: [], timeField: '', additivity: 'ADDITIVE' }, draft?.reason ?? ''),
  )
  const [policy, setPolicy] = useState<MetricPolicy>()
  const [dimension, setDimension] = useState(editor?.dimensions[0]?.key ?? '')
  const [replay, setReplay] = useState<Replay | null>(draft?.replay ?? null)
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [confirmDelete, setConfirmDelete] = useState(false)
  const [tried, setTried] = useState(false)
  const [version, setVersion] = useState<number | null>(draft?.version ?? null)
  const [dirty, setDirty] = useState(draft === null)
  if (!editor) return null
  const fields = editor.fields
  const reviewing = draft?.status === 'review'
  const set = (patch: Partial<CaliberForm>) => {
    setForm((f) => ({ ...f, ...patch }))
    setDirty(true)
  }
  const problem = formProblem(form)
  const composite = detail.type === 'composite'

  const run = async (what: string, action: () => Promise<void>) => {
    setBusy(what)
    setError(null)
    try {
      await action()
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(null)
    }
  }

  /** Saves the form; returns the version saved. */
  const save = async (): Promise<number> => {
    const definition = fromForm(form, fields)
    const saved =
      version === null
        ? await api.metrics.createChange(detail.key, definition, form.reason.trim())
        : await api.metrics.saveChange(detail.key, version, definition, form.reason.trim())
    setVersion(saved.version)
    setDirty(false)
    return saved.version
  }

  const needForm = () => {
    setTried(true)
    return problem !== null
  }

  const dimensionName = editor.dimensions.find((d) => d.key === dimension)?.name

  return (
    <section className="caliber-editor" aria-labelledby="caliber-editor-title">
      <h3 id="caliber-editor-title">
        修改口径：{detail.name}（当前 {versionOf(detail.current?.caliberId ?? null)}
        {version !== null && `，草稿 v${version}`}）
      </h3>
      {reviewing && <p className="note">这个版本正在评审中。要修改，请先撤回到草稿。</p>}
      {draft?.comment && draft.status === 'draft' && (
        <p className="notice bad">
          被 {draft.reviewedBy} 驳回：{draft.comment}
        </p>
      )}
      <fieldset disabled={reviewing || busy !== null}>
        <legend className="sr-only">口径定义</legend>
        {composite ? (
          <div className="field">
            <label htmlFor="ce-expression">表达式</label>
            <input
              id="ce-expression"
              className="mono"
              value={form.expression}
              onChange={(e) => set({ expression: e.target.value })}
            />
            <div className="chips" role="group" aria-label="可用指标">
              {editor.metrics.map((m) => (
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
          </div>
        ) : form.conversion ? (
          <p className="note">
            漏斗转化指标：从 {form.conversion.baseMetric} 到 {form.conversion.conversionMetric}
            。这里不能修改转化定义，保存后继续沿用。
          </p>
        ) : (
          <>
            <div className="bi-choice-group mb-3" role="radiogroup" aria-label="计算方式">
              <label className="bi-choice">
                <input
                  type="radio"
                  name="ce-mode"
                  checked={form.mode === 'plain'}
                  onChange={() => set({ mode: 'plain' })}
                />
                <span>聚合</span>
              </label>
              <label className="bi-choice">
                <input
                  type="radio"
                  name="ce-mode"
                  checked={form.mode === 'ratio'}
                  onChange={() => set({ mode: 'ratio', additivity: 'NON_ADDITIVE' })}
                />
                <span>比率（分子 / 分母）</span>
              </label>
            </div>
            {form.mode === 'plain' ? (
              <AggregationPicker
                id="ce-agg"
                label="聚合"
                fn={form.fn}
                field={form.field}
                fields={fields}
                onChange={(fn, field) => set({ fn, field })}
              />
            ) : (
              <>
                <AggregationPicker
                  id="ce-num"
                  label="分子"
                  fn={form.numFn}
                  field={form.numField}
                  fields={fields}
                  onChange={(fn, field) => set({ numFn: fn, numField: field })}
                />
                <AggregationPicker
                  id="ce-den"
                  label="分母"
                  fn={form.denFn}
                  field={form.denField}
                  fields={fields}
                  onChange={(fn, field) => set({ denFn: fn, denField: field })}
                />
              </>
            )}
            <FilterRows
              rows={form.filters}
              fields={fields}
              onChange={(filters) => set({ filters })}
            />
            <div className="field-row">
              <div className="field">
                <label htmlFor="ce-time">时间字段</label>
                <select
                  id="ce-time"
                  value={form.timeField}
                  onChange={(e) => set({ timeField: e.target.value })}
                >
                  <option value="">请选择</option>
                  {fields
                    .filter((f) => f.semanticType === 'TIME')
                    .map((f) => (
                      <option key={f.key} value={f.key}>
                        {f.name}
                      </option>
                    ))}
                </select>
              </div>
              <div className="field">
                <label htmlFor="ce-additivity">可加性</label>
                <select
                  id="ce-additivity"
                  value={form.additivity}
                  onChange={(e) => set({ additivity: e.target.value as Additivity })}
                >
                  {(Object.keys(ADDITIVITY_LABEL) as Additivity[]).map((a) => (
                    <option key={a} value={a}>
                      {ADDITIVITY_LABEL[a]}
                    </option>
                  ))}
                </select>
              </div>
            </div>
          </>
        )}
        {form.nonAdditive && (
          <p className="note">
            已配置半累加窗口：按「
            {form.nonAdditive.windowGroupings
              .map((key) => fields.find((f) => f.key === key)?.name ?? key)
              .join('、') || '查询维度'}
            」分别取
            {form.nonAdditive.choice === 'MIN' ? '最早' : '最新'}
            快照后再汇总。这里不能修改窗口，保存后继续沿用。
          </p>
        )}
        <div className="field">
          <label htmlFor="ce-effective">口径生效日期（选填）</label>
          <input
            id="ce-effective"
            type="date"
            aria-describedby="ce-effective-hint"
            value={form.effectiveFrom}
            onChange={(e) => set({ effectiveFrom: e.target.value })}
          />
          <span id="ce-effective-hint" className="muted small">
            新口径从哪个业务日期起适用，{detail.current ? '留空取批准生效当天' : '留空适用全部日期'}
            。查询跨过这一天时提示口径变化，不改变取数：批准后所有日期都按新口径计算。平台何时切换口径由「计划生效时间」决定。
          </span>
        </div>
        <div className="field">
          <label htmlFor="ce-reason">变更原因（必填）</label>
          <textarea
            id="ce-reason"
            rows={2}
            maxLength={500}
            value={form.reason}
            onChange={(e) => set({ reason: e.target.value })}
          />
        </div>
      </fieldset>
      {((tried && problem) || error) && (
        <p className="error" role="alert">
          {(tried && problem) || error}
        </p>
      )}
      <div className="bi-field-action-row mb-3">
        <div className="field">
          <label htmlFor="ce-dimension">上周拆分维度</label>
          <select
            id="ce-dimension"
            value={dimension}
            onChange={(e) => setDimension(e.target.value)}
          >
            <option value="">不拆分</option>
            {editor.dimensions.map((d) => (
              <option key={d.key} value={d.key}>
                {d.name}
              </option>
            ))}
          </select>
        </div>
        <button
          type="button"
          disabled={busy !== null}
          onClick={() =>
            void run('replay', async () => {
              if (!reviewing && needForm()) return
              const v = reviewing || !dirty ? (version as number) : await save()
              setReplay(await api.metrics.replay(detail.key, v, dimension))
            })
          }
        >
          {busy === 'replay' ? '试算中…' : '试算对比'}
        </button>
      </div>
      {replay && (
        <ReplayTable
          replay={replay}
          format={detail.format}
          unit={detail.unit}
          beforeLabel={`当前 ${versionOf(detail.current?.caliberId ?? null)}`}
          afterLabel="新口径"
          dimensionName={dimensionName}
        />
      )}
      {!reviewing && <PolicyEditor value={policy} change={setPolicy} />}
      <div className="actions">
        {!reviewing && (
          <>
            <button
              type="button"
              disabled={busy !== null || !dirty}
              onClick={() =>
                void run('save', async () => {
                  if (needForm()) return
                  const v = await save()
                  onChanged(`已保存草稿 v${v}`)
                })
              }
            >
              {busy === 'save' ? '保存中…' : '保存草稿'}
            </button>
            <button
              type="button"
              className="primary"
              disabled={busy !== null}
              onClick={() =>
                void run('submit', async () => {
                  if (needForm()) return
                  const v = dirty || version === null ? await save() : version
                  const r = await api.metrics.submit(detail.key, v, dimension, policy)
                  setReplay(r.replay)
                  onChanged(`已提交 v${v} 评审，等待其他数据管理员或平台管理员批准`)
                })
              }
            >
              {busy === 'submit' ? '试算并提交中…' : '提交评审'}
            </button>
          </>
        )}
        {reviewing && version !== null && (
          <button
            type="button"
            disabled={busy !== null}
            onClick={() =>
              void run('withdraw', async () => {
                await api.metrics.withdraw(detail.key, version)
                onChanged(`已撤回 v${version}，回到草稿`)
              })
            }
          >
            撤回到草稿
          </button>
        )}
        {version !== null && !reviewing && (
          <button
            type="button"
            className="danger"
            disabled={busy !== null}
            aria-haspopup="dialog"
            onClick={() => setConfirmDelete(true)}
          >
            删除草稿
          </button>
        )}
        <button type="button" onClick={onClose} disabled={busy !== null}>
          关闭
        </button>
      </div>
      {confirmDelete && version !== null && !reviewing && (
        <DeleteDialog
          title="删除口径草稿"
          name={`${detail.name} · v${version}`}
          onClose={() => setConfirmDelete(false)}
          onConfirm={() =>
            run('delete', async () => {
              await api.metrics.removeChange(detail.key, version)
              onChanged(`已删除草稿 v${version}`)
            })
          }
        >
          草稿及未保存的修改将一并删除，不影响已发布的口径。
        </DeleteDialog>
      )}
    </section>
  )
}

function AggregationPicker({
  id,
  label,
  fn,
  field,
  fields,
  onChange,
}: {
  id: string
  label: string
  fn: AggFunction
  field: string
  fields: EditorField[]
  onChange: (fn: AggFunction, field: string) => void
}) {
  const usable = fields.filter(
    (f) => f.semanticType === 'MEASURE' || f.semanticType === 'IDENTIFIER',
  )
  return (
    <div className="field-row">
      <div className="field">
        <label htmlFor={`${id}-fn`}>{label}方式</label>
        <select
          id={`${id}-fn`}
          value={fn}
          onChange={(e) => onChange(e.target.value as AggFunction, field)}
        >
          {(Object.keys(AGG_LABEL) as AggFunction[]).map((a) => (
            <option key={a} value={a}>
              {AGG_LABEL[a]}
            </option>
          ))}
        </select>
      </div>
      <div className="field">
        <label htmlFor={`${id}-field`}>{label}字段</label>
        <select id={`${id}-field`} value={field} onChange={(e) => onChange(fn, e.target.value)}>
          <option value="">请选择</option>
          {usable.map((f) => (
            <option key={f.key} value={f.key}>
              {f.name}（{f.key}）
            </option>
          ))}
        </select>
      </div>
    </div>
  )
}

function FilterRows({
  rows,
  fields,
  onChange,
}: {
  rows: FilterRow[]
  fields: EditorField[]
  onChange: (rows: FilterRow[]) => void
}) {
  const update = (i: number, patch: Partial<FilterRow>) =>
    onChange(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)))
  return (
    <fieldset className="filter-rows">
      <legend>过滤条件</legend>
      {rows.length === 0 && <p className="muted small">不过滤，统计全部数据。</p>}
      {rows.map((r, i) => {
        const values = fields.find((f) => f.key === r.field)?.values ?? []
        const list = `ce-values-${i}`
        return (
          <div className="field-row" key={i} role="group" aria-label={`过滤条件 ${i + 1}`}>
            <select
              aria-label="过滤字段"
              value={r.field}
              onChange={(e) => update(i, { field: e.target.value })}
            >
              <option value="">请选择字段</option>
              {fields.map((f) => (
                <option key={f.key} value={f.key}>
                  {f.name}
                </option>
              ))}
            </select>
            <select
              aria-label="比较方式"
              value={r.op}
              onChange={(e) => update(i, { op: e.target.value })}
            >
              {Object.entries(OP_LABEL).map(([op, l]) => (
                <option key={op} value={op}>
                  {l}
                </option>
              ))}
            </select>
            <input
              aria-label="取值"
              placeholder="多个取值用逗号分隔"
              list={values.length ? list : undefined}
              disabled={r.op === 'is_null'}
              value={r.values}
              onChange={(e) => update(i, { values: e.target.value })}
            />
            {values.length > 0 && (
              <datalist id={list}>
                {values.map((v) => (
                  <option key={v} value={v} />
                ))}
              </datalist>
            )}
            <button
              type="button"
              aria-label={`删除过滤条件 ${i + 1}`}
              onClick={() => onChange(rows.filter((_, j) => j !== i))}
            >
              ✕
            </button>
          </div>
        )
      })}
      <button
        type="button"
        className="link"
        onClick={() => onChange([...rows, { field: '', op: 'eq', values: '' }])}
      >
        + 添加条件
      </button>
    </fieldset>
  )
}
