import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  FUNCTIONS,
  calcField,
  expressionCalc,
  insertAt,
  upsertCalcField,
  type CalcCheck,
} from '../../lib/calc'
import { SENSITIVITY_LABEL, uniqueKey, type FieldSpec, type Role } from '../../lib/dataset'
import type { EditorContext } from './DatasetEditor'

const KEY = /^[a-z][a-z0-9_]{0,62}$/

/** The check result under the expression: type and sample values, or what is wrong. */
export function CheckResult({ check }: { check: CalcCheck }) {
  const errors = check.issues.filter((i) => i.level === 'error')
  if (errors.length > 0) {
    return (
      <div role="alert" className="calc-check error">
        {errors.map((i, n) => (
          <p key={n}>{i.message}</p>
        ))}
      </div>
    )
  }
  return (
    <div role="status" className="calc-check ok">
      <p>
        ✓ 结果类型：{check.type}
        {check.masked
          ? ' · 示例值按你的权限不可见'
          : check.samples.length > 0
            ? ` · 示例值：${check.samples.join('、')}`
            : ' · 你能看到的数据里没有非空值'}
      </p>
      {check.issues.map((i, n) => (
        <p key={n} className="warn">
          {i.message}
        </p>
      ))}
    </div>
  )
}

/**
 * Checks a calculated field on the server and, when it has no errors, puts it in the draft with its
 * sensitivity raised to what it reads.
 */
export function useCalcSave(ctx: EditorContext, original: FieldSpec | null, onDone: () => void) {
  const [check, setCheck] = useState<CalcCheck | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const run = (field: FieldSpec, then?: (c: CalcCheck) => void) => {
    setBusy(true)
    setError(null)
    api.datasets
      .checkCalc(ctx.datasetKey, ctx.draft, field)
      .then(
        (c) => {
          setCheck(c)
          then?.(c)
        },
        (e: Error) => setError(e.message),
      )
      .finally(() => setBusy(false))
  }
  const save = (field: FieldSpec) =>
    run(field, (c) => {
      if (c.issues.some((i) => i.level === 'error')) return
      ctx.setDraft(
        upsertCalcField(
          ctx.draft,
          { ...field, sensitivity: Math.max(field.sensitivity, c.sensitivity) },
          original?.key ?? null,
          ctx.options.dimensions.map((d) => d.key),
        ),
      )
      onDone()
    })
  return { check, busy, error, run, save, clear: () => setCheck(null), setError }
}

/** Creates or edits a calculated field written as an expression. */
export function CalcFieldDialog({
  ctx,
  field,
  onClose,
}: {
  ctx: EditorContext
  field: FieldSpec | null
  onClose: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const area = useRef<HTMLTextAreaElement>(null)
  const { draft } = ctx
  const taken = draft.fields.map((f) => f.key)
  const [key, setKey] = useState(field?.key ?? uniqueKey('calc_field', taken))
  const [name, setName] = useState(field?.name ?? '')
  const [role, setRole] = useState<Role>(field?.role ?? 'MEASURE')
  const [sensitivity, setSensitivity] = useState(field?.sensitivity ?? 0)
  const [expression, setExpression] = useState(field?.calc?.expression ?? '')
  const [fn, setFn] = useState('')
  const close = () => ref.current?.close()
  const { check, busy, error, run, save, clear, setError } = useCalcSave(ctx, field, close)
  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])

  const build = (): FieldSpec =>
    calcField(draft, {
      key,
      name: name.trim() || key,
      role,
      sensitivity,
      calc: expressionCalc(expression),
    })
  const problem = (): string | null => {
    if (!KEY.test(key)) return '标识只能使用小写字母、数字和下划线，以字母开头'
    if (!field && taken.includes(key)) return `标识 ${key} 已被使用`
    if (!expression.trim()) return '请填写表达式'
    return null
  }
  const insert = (text: string) => {
    const el = area.current
    const start = el?.selectionStart ?? expression.length
    const end = el?.selectionEnd ?? start
    const r = insertAt(expression, start, end, text)
    setExpression(r.text)
    clear()
    requestAnimationFrame(() => {
      el?.focus()
      el?.setSelectionRange(r.caret, r.caret)
    })
  }
  const doc = FUNCTIONS.find((f) => f.name === fn)
  const minimum = check?.sensitivity ?? 0
  const others = draft.fields.filter((f) => f.key !== field?.key)

  return (
    <dialog
      ref={ref}
      className="publish-dialog calc-dialog"
      aria-label={field ? `编辑计算字段「${field.name}」` : '新建计算字段'}
      onClose={onClose}
    >
      <h3>{field ? `编辑计算字段「${field.name}」` : '新建计算字段'}</h3>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          const p = problem()
          if (p) {
            setError(p)
            return
          }
          save(build())
        }}
      >
        <div className="row">
          <div className="field">
            <label htmlFor="cf-key">标识</label>
            <input
              id="cf-key"
              className="mono"
              value={key}
              disabled={Boolean(field)}
              onChange={(e) => setKey(e.target.value)}
            />
          </div>
          <div className="field">
            <label htmlFor="cf-name">显示名</label>
            <input
              id="cf-name"
              value={name}
              placeholder="如：净收入"
              onChange={(e) => setName(e.target.value)}
            />
          </div>
        </div>
        <fieldset className="inline">
          <legend>角色</legend>
          <label className="bi-choice">
            <input
              type="radio"
              name="cf-role"
              checked={role === 'MEASURE'}
              onChange={() => setRole('MEASURE')}
            />
            度量（结果为数字，可被指标聚合）
          </label>
          <label className="bi-choice">
            <input
              type="radio"
              name="cf-role"
              checked={role === 'DIMENSION'}
              onChange={() => setRole('DIMENSION')}
            />
            维度（用来分组和筛选）
          </label>
        </fieldset>
        <div className="field">
          <label htmlFor="cf-expr">表达式</label>
          <textarea
            id="cf-expr"
            ref={area}
            className="mono"
            rows={4}
            value={expression}
            placeholder="[支付金额] - [退款金额]"
            onChange={(e) => {
              setExpression(e.target.value)
              clear()
            }}
          />
          <p className="help-text muted">
            字段写在方括号里（显示名或标识），文本用单引号。按行计算：求和、计数等聚合请在「指标」里做。
          </p>
        </div>
        <div className="row">
          <div className="field">
            <label htmlFor="cf-insert-field">插入字段</label>
            <select
              id="cf-insert-field"
              value=""
              onChange={(e) => e.target.value && insert(`[${e.target.value}]`)}
            >
              <option value="">选择字段…</option>
              {others.map((f) => (
                <option key={f.key} value={f.name}>
                  {f.name}
                  {f.name !== f.key ? `（${f.key}）` : ''}
                </option>
              ))}
            </select>
          </div>
          <div className="field">
            <label htmlFor="cf-insert-fn">插入函数</label>
            <select
              id="cf-insert-fn"
              value={fn}
              onChange={(e) => {
                const f = FUNCTIONS.find((x) => x.name === e.target.value)
                setFn(e.target.value)
                if (f) insert(f.name === 'CASE' ? 'CASE WHEN  THEN  ELSE  END' : `${f.name}(`)
              }}
            >
              <option value="">选择函数…</option>
              {FUNCTIONS.map((f) => (
                <option key={f.name} value={f.name}>
                  {f.name}
                </option>
              ))}
            </select>
          </div>
        </div>
        {doc && (
          <p className="muted">
            <span className="mono">{doc.signature}</span>：{doc.help}
          </p>
        )}
        <div className="field">
          <label htmlFor="cf-sens">敏感级别</label>
          <select
            id="cf-sens"
            value={Math.max(sensitivity, minimum)}
            onChange={(e) => setSensitivity(Number(e.target.value))}
          >
            {SENSITIVITY_LABEL.map((l, i) => (
              <option key={l} value={i} disabled={i < minimum}>
                {l}
              </option>
            ))}
          </select>
          <p className="help-text muted">不能低于所引用字段的最高级别，检查后自动调高。</p>
        </div>
        <div>
          <button
            type="button"
            disabled={busy}
            onClick={() => {
              const p = problem()
              if (p) setError(p)
              else run(build())
            }}
          >
            {busy ? '检查中…' : '检查'}
          </button>
        </div>
        {check && <CheckResult check={check} />}
        {error && (
          <p role="alert" className="error">
            {error}
          </p>
        )}
        <div className="actions">
          <button type="button" onClick={close}>
            取消
          </button>
          <button type="submit" className="primary" disabled={busy}>
            保存
          </button>
        </div>
      </form>
    </dialog>
  )
}
