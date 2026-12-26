import { QualityPolicyEditor } from './QualityPolicyEditor'
import { LineageButton } from '../LineageCenter'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { formatTime } from '../../lib/datasource'
import {
  OUTCOMES,
  qualityLine,
  qualityProblem,
  type DatasetQuality,
  type QualityRule,
} from '../../lib/quality'

/** What a published dataset's data is checked for, and what the latest check found. */
export function QualityPanel({ datasetKey }: { datasetKey: string }) {
  const [view, setView] = useState<DatasetQuality | null>(null)
  const [rule, setRule] = useState<QualityRule | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [notice, setNotice] = useState<string | null>(null)

  useEffect(() => {
    api.quality.get(datasetKey).then(
      (v) => {
        setView(v)
        setRule(v.rule)
      },
      (e: Error) => setError(e.message),
    )
  }, [datasetKey])

  const act = async (work: () => Promise<DatasetQuality>, done: string) => {
    setBusy(true)
    setError(null)
    setNotice(null)
    try {
      const v = await work()
      setView(v)
      setRule(v.rule)
      setNotice(done)
    } catch (e) {
      setError(e instanceof Error ? e.message : '操作失败，请重试')
    } finally {
      setBusy(false)
    }
  }

  if (!view || !rule) {
    return error ? (
      <p role="alert" className="error">
        {error}
      </p>
    ) : (
      <p role="status">加载中…</p>
    )
  }

  const problem = qualityProblem(rule)
  const changed = JSON.stringify(rule) !== JSON.stringify(view.rule)
  const nameOf = (key: string) => view.fields.find((f) => f.key === key)?.name ?? key
  const spare = view.fields.filter((f) => !rule.nulls.some((n) => n.field === f.key))
  const spareKeys = view.fields.filter((f) => !rule.keys.includes(f.key))

  return (
    <section aria-label="数据质量" aria-busy={busy}>
      <p className="muted small">
        每天的数据到齐后检查一次，收到更新通知后再查一次。只统计数量，不读取具体内容。未通过时通知设置人和数据集负责人，人工查询仍可查看数值。可按下方策略暂停自动结论。
      </p>
      <label className="check">
        <input
          type="checkbox"
          checked={rule.enabled}
          onChange={(e) => setRule({ ...rule, enabled: e.target.checked })}
        />
        自动检查数据质量
      </label>

      <div className="rule-row">
        <label>
          空值率
          <select
            aria-label="添加空值率检查"
            value=""
            disabled={spare.length === 0}
            onChange={(e) =>
              setRule({ ...rule, nulls: [...rule.nulls, { field: e.target.value, maxPercent: 0 }] })
            }
          >
            <option value="">添加字段…</option>
            {spare.map((f) => (
              <option key={f.key} value={f.key}>
                {f.name}
              </option>
            ))}
          </select>
        </label>
      </div>
      {rule.nulls.map((n) => (
        <div className="rule-row" key={n.field}>
          <label>
            {nameOf(n.field)}最多
            <input
              type="number"
              min={0}
              max={99}
              aria-label={`${nameOf(n.field)}空值率上限`}
              value={Number.isNaN(n.maxPercent) ? '' : n.maxPercent}
              onChange={(e) =>
                setRule({
                  ...rule,
                  nulls: rule.nulls.map((x) =>
                    x.field === n.field ? { ...x, maxPercent: e.target.valueAsNumber } : x,
                  ),
                })
              }
            />
            % 为空
          </label>
          <button
            type="button"
            aria-label={`移除${nameOf(n.field)}的空值率检查`}
            onClick={() =>
              setRule({ ...rule, nulls: rule.nulls.filter((x) => x.field !== n.field) })
            }
          >
            移除
          </button>
        </div>
      ))}

      <div className="rule-row">
        <label>
          主键不重复
          <select
            aria-label="添加主键字段"
            value=""
            disabled={spareKeys.length === 0 || rule.keys.length >= 5}
            onChange={(e) => setRule({ ...rule, keys: [...rule.keys, e.target.value] })}
          >
            <option value="">添加字段…</option>
            {spareKeys.map((f) => (
              <option key={f.key} value={f.key}>
                {f.name}
              </option>
            ))}
          </select>
        </label>
        {rule.keys.map((k) => (
          <button
            type="button"
            key={k}
            aria-label={`${nameOf(k)} ×，从主键移除`}
            onClick={() => setRule({ ...rule, keys: rule.keys.filter((x) => x !== k) })}
          >
            {nameOf(k)} ×
          </button>
        ))}
      </div>

      <label className="check">
        <input
          type="checkbox"
          checked={rule.rowChange !== null}
          disabled={!view.dated}
          onChange={(e) => setRule({ ...rule, rowChange: e.target.checked ? 50 : null })}
        />
        检查行数突变
      </label>
      {!view.dated && <p className="muted small">主时间字段不在主表上，无法按天比较行数。</p>}
      {rule.rowChange !== null && (
        <div className="rule-row">
          <label>
            与前 7 天的中位数相差超过
            <input
              type="number"
              min={10}
              max={500}
              aria-label="行数变化上限"
              value={Number.isNaN(rule.rowChange) ? '' : rule.rowChange}
              onChange={(e) => setRule({ ...rule, rowChange: e.target.valueAsNumber })}
            />
            % 时提醒
          </label>
        </div>
      )}
      {problem && changed && (
        <p role="alert" className="error">
          {problem}
        </p>
      )}
      <div className="actions">
        <button
          type="button"
          disabled={busy || !changed || problem !== null}
          onClick={() =>
            void act(
              () => api.quality.save(datasetKey, rule),
              rule.enabled ? '已保存并检查。' : '已保存。',
            )
          }
        >
          {busy ? '处理中…' : '保存检查项'}
        </button>
        <button
          type="button"
          disabled={busy || changed || !view.result}
          onClick={() => void act(() => api.quality.check(datasetKey), '已重新检查。')}
        >
          重新检查
        </button>
      </div>
      {view.ruleRev ? (
        <QualityPolicyEditor key={view.ruleRev} view={view} disabled={changed || busy} />
      ) : null}
      {notice && <p role="status">{notice}</p>}
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}

      {view.result && (
        <>
          <p>
            {qualityLine(view.result)}
            <span className="muted small"> · {formatTime(view.result.checkedAt)}</span>
          </p>
          {view.result.findings.length > 0 && (
            <table aria-label="质量检查结果">
              <thead>
                <tr>
                  <th scope="col">检查项</th>
                  <th scope="col">结果</th>
                  <th scope="col">说明</th>
                </tr>
              </thead>
              <tbody>
                {view.result.findings.map((f) => (
                  <tr key={f.id}>
                    <td>{f.name}</td>
                    <td>
                      <span className={`badge status-${OUTCOMES[f.outcome].tone}`}>
                        {OUTCOMES[f.outcome].label}
                      </span>
                    </td>
                    <td>
                      {f.detail}
                      {f.outcome === 'FAIL' &&
                        (f.id === 'keys' ? (
                          view.rule.keys.map((k) => (
                            <LineageButton
                              key={k}
                              label={'查看' + nameOf(k) + '影响'}
                              name={k}
                              target={{ kind: 'field', key: datasetKey + '.' + k }}
                            />
                          ))
                        ) : (
                          <LineageButton
                            name={f.name}
                            label="查看影响"
                            target={
                              f.id.startsWith('null:')
                                ? { kind: 'field', key: datasetKey + '.' + f.id.slice(5) }
                                : { kind: 'dataset', key: datasetKey }
                            }
                          />
                        ))}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </>
      )}
    </section>
  )
}
