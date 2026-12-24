import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  calcField,
  numeric,
  parseBreaks,
  rangeNames,
  toggleValue,
  ungrouped,
  type GroupCount,
} from '../../lib/calc'
import { uniqueKey, type Calc, type CalcGroup, type FieldSpec } from '../../lib/dataset'
import { CheckResult, useCalcSave } from './CalcFieldDialog'
import type { EditorContext } from './DatasetEditor'

const KEY = /^[a-z][a-z0-9_]{0,62}$/

/**
 * Creates or edits a group field: another field's values put into named groups, or a number split
 * into ranges. Values in no group fall into 「其他」 or keep themselves.
 */
export function GroupFieldDialog({
  ctx,
  field,
  onClose,
}: {
  ctx: EditorContext
  field: FieldSpec | null
  onClose: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const { draft } = ctx
  const taken = draft.fields.map((f) => f.key)
  const sources = draft.fields.filter(
    (f) => f.key !== field?.key && (f.role === 'DIMENSION' || f.role === 'MEASURE'),
  )
  const calc = field?.calc
  const [key, setKey] = useState(field?.key ?? uniqueKey('group_field', taken))
  const [name, setName] = useState(field?.name ?? '')
  const [source, setSource] = useState(
    calc?.source ?? sources.find((f) => f.role === 'DIMENSION')?.key ?? '',
  )
  const [mode, setMode] = useState<'values' | 'ranges'>(calc?.mode ?? 'values')
  const [groups, setGroups] = useState<CalcGroup[]>(
    calc?.mode === 'values' && calc.groups.length ? calc.groups : [{ name: '分组 1', values: [] }],
  )
  const [breaksText, setBreaksText] = useState(calc?.breaks.join(', ') ?? '')
  const [labels, setLabels] = useState<string[]>(
    calc?.mode === 'ranges' ? calc.groups.map((g) => g.name) : [],
  )
  const [other, setOther] = useState<string | null>(calc ? calc.other : '其他')
  const [values, setValues] = useState<string[]>(() => [
    ...new Set(calc?.groups.flatMap((g) => g.values) ?? []),
  ])
  const [loading, setLoading] = useState(false)
  const [extra, setExtra] = useState('')
  const [preview, setPreview] = useState<GroupCount[] | null>(null)
  const close = () => ref.current?.close()
  const { check, busy, error, save, clear, setError } = useCalcSave(ctx, field, close)
  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])

  const sourceField = draft.fields.find((f) => f.key === source)
  const canRange = sourceField ? numeric(sourceField) : false
  const breaks = parseBreaks(breaksText)

  const changed = () => {
    clear()
    setPreview(null)
  }
  const build = (): FieldSpec => {
    const c: Calc =
      mode === 'ranges'
        ? {
            kind: 'group',
            expression: null,
            source,
            mode,
            groups: labels.map((n) => ({ name: n, values: [] })),
            breaks: breaks ?? [],
            other: null,
          }
        : { kind: 'group', expression: null, source, mode, groups, breaks: [], other }
    return calcField(draft, {
      key,
      name: name.trim() || key,
      role: 'DIMENSION',
      sensitivity: field?.sensitivity ?? 0,
      calc: c,
    })
  }
  const problem = (): string | null => {
    if (!KEY.test(key)) return '标识只能使用小写字母、数字和下划线，以字母开头'
    if (!field && taken.includes(key)) return `标识 ${key} 已被使用`
    if (!source) return '请选择来源字段'
    if (mode === 'ranges' && !breaks) return '分界点要写成从小到大的数字，如 100, 500'
    return null
  }
  const loadValues = () => {
    setLoading(true)
    setError(null)
    api.datasets
      .collectValues(ctx.datasetKey, draft, source)
      .then(
        (r) => setValues([...new Set([...values, ...r.values.map((v) => v.value)])]),
        (e: Error) => setError(e.message),
      )
      .finally(() => setLoading(false))
  }
  const runPreview = () => {
    const p = problem()
    if (p) {
      setError(p)
      return
    }
    setError(null)
    api.datasets.previewGroups(ctx.datasetKey, draft, build()).then(setPreview, (e: Error) => {
      setPreview(null)
      setError(e.message)
    })
  }
  const rest = ungrouped(values, groups)

  return (
    <dialog
      ref={ref}
      className="publish-dialog calc-dialog"
      aria-label={field ? `编辑分组字段「${field.name}」` : '新建分组字段'}
      onClose={onClose}
    >
      <h3>{field ? `编辑分组字段「${field.name}」` : '新建分组字段'}</h3>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          const p = problem()
          if (p) setError(p)
          else save(build())
        }}
      >
        <div className="row">
          <div className="field">
            <label htmlFor="gf-key">标识</label>
            <input
              id="gf-key"
              className="mono"
              value={key}
              disabled={Boolean(field)}
              onChange={(e) => setKey(e.target.value)}
            />
          </div>
          <div className="field">
            <label htmlFor="gf-name">显示名</label>
            <input
              id="gf-name"
              value={name}
              placeholder="如：渠道大类"
              onChange={(e) => setName(e.target.value)}
            />
          </div>
          <div className="field">
            <label htmlFor="gf-source">来源字段</label>
            <select
              id="gf-source"
              value={source}
              onChange={(e) => {
                setSource(e.target.value)
                setValues([])
                setGroups(groups.map((g) => ({ ...g, values: [] })))
                const next = draft.fields.find((f) => f.key === e.target.value)
                if (mode === 'ranges' && !(next && numeric(next))) setMode('values')
                changed()
              }}
            >
              {sources.map((f) => (
                <option key={f.key} value={f.key}>
                  {f.name}
                </option>
              ))}
            </select>
          </div>
        </div>
        <fieldset className="inline">
          <legend>分组方式</legend>
          <label className="bi-choice">
            <input
              type="radio"
              name="gf-mode"
              checked={mode === 'values'}
              onChange={() => {
                setMode('values')
                changed()
              }}
            />
            按取值
          </label>
          <label className="bi-choice">
            <input
              type="radio"
              name="gf-mode"
              checked={mode === 'ranges'}
              disabled={!canRange}
              onChange={() => {
                setMode('ranges')
                changed()
              }}
            />
            按区间{canRange ? '' : '（来源字段需要是数字）'}
          </label>
        </fieldset>

        {mode === 'values' ? (
          <>
            <div className="row">
              <button type="button" disabled={loading || !source} onClick={loadValues}>
                {loading ? '读取中…' : values.length ? '重新读取取值' : '读取取值'}
              </button>
              <input
                aria-label="手动添加取值"
                placeholder="手动添加取值"
                value={extra}
                onChange={(e) => setExtra(e.target.value)}
              />
              <button
                type="button"
                disabled={!extra.trim()}
                onClick={() => {
                  setValues([...new Set([...values, extra.trim()])])
                  setExtra('')
                }}
              >
                添加
              </button>
            </div>
            <ul className="plain calc-groups" aria-label="分组">
              {groups.map((g, i) => (
                <li key={i}>
                  <fieldset>
                    <legend className="row">
                      <input
                        aria-label={`第 ${i + 1} 组的组名`}
                        value={g.name}
                        onChange={(e) => {
                          setGroups(
                            groups.map((x, j) => (j === i ? { ...x, name: e.target.value } : x)),
                          )
                          changed()
                        }}
                      />
                      <button
                        type="button"
                        className="link"
                        aria-label={`删除分组「${g.name}」`}
                        disabled={groups.length === 1}
                        onClick={() => {
                          setGroups(groups.filter((_, j) => j !== i))
                          changed()
                        }}
                      >
                        ✕
                      </button>
                    </legend>
                    {values.length === 0 && <p className="muted">先读取或添加取值。</p>}
                    {values.map((v) => (
                      <label key={v} className="check">
                        <input
                          type="checkbox"
                          checked={g.values.includes(v)}
                          onChange={(e) => {
                            setGroups(toggleValue(groups, i, v, e.target.checked))
                            changed()
                          }}
                        />
                        {v}
                      </label>
                    ))}
                  </fieldset>
                </li>
              ))}
            </ul>
            <button
              type="button"
              onClick={() => {
                setGroups([...groups, { name: `分组 ${groups.length + 1}`, values: [] }])
                changed()
              }}
            >
              + 添加分组
            </button>
            <fieldset className="inline">
              <legend>未分组的取值{rest.length ? `（${rest.length} 个）` : ''}</legend>
              <label className="bi-choice">
                <input
                  type="radio"
                  name="gf-other"
                  checked={other !== null}
                  onChange={() => {
                    setOther('其他')
                    changed()
                  }}
                />
                归入
              </label>
              <input
                aria-label="未分组取值归入的组名"
                value={other ?? ''}
                disabled={other === null}
                onChange={(e) => {
                  setOther(e.target.value)
                  changed()
                }}
              />
              <label className="bi-choice">
                <input
                  type="radio"
                  name="gf-other"
                  checked={other === null}
                  onChange={() => {
                    setOther(null)
                    changed()
                  }}
                />
                保留原值
              </label>
            </fieldset>
          </>
        ) : (
          <>
            <div className="field">
              <label htmlFor="gf-breaks">分界点</label>
              <input
                id="gf-breaks"
                value={breaksText}
                placeholder="如：100, 500"
                onChange={(e) => {
                  setBreaksText(e.target.value)
                  setLabels(rangeNames(parseBreaks(e.target.value) ?? []))
                  changed()
                }}
              />
              <p className="help-text muted">
                从小到大，用逗号分隔；n 个分界点分出 n+1 档，空值不归入任何一档。
              </p>
            </div>
            {labels.length > 0 && (
              <ul className="plain calc-groups" aria-label="分档名称">
                {labels.map((l, i) => (
                  <li key={i}>
                    <input
                      aria-label={`第 ${i + 1} 档的名称`}
                      value={l}
                      onChange={(e) => {
                        setLabels(labels.map((x, j) => (j === i ? e.target.value : x)))
                        changed()
                      }}
                    />
                  </li>
                ))}
              </ul>
            )}
          </>
        )}

        <div className="row">
          <button type="button" onClick={runPreview}>
            预览
          </button>
          {preview && (
            <p role="status" className="muted">
              {preview.length === 0
                ? '你能看到的数据里没有行'
                : preview.map((p) => `${p.group} ${p.rows.toLocaleString()} 行`).join(' · ')}
            </p>
          )}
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
