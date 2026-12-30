import { ConfirmDialog } from '../ui'
import { Field } from '../Field'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { formatTime } from '../../lib/datasource'
import {
  TYPE_LABEL,
  USE_LABEL,
  VERSION_LABEL,
  openVersion,
  percent,
  rollbackTarget,
  trendResult,
  value,
  versionOf,
  weekLabel,
  type Compared,
  type MetricDetail,
} from '../../lib/metrics'
import { ImpactPanel } from '../ImpactPanel'
import { Chart } from '../Chart'
import { CaliberEditorPanel } from './CaliberEditorPanel'
import { Lifecycle, VersionComparison, Progress } from './Governance'
import { ReviewPanel } from './ReviewPanel'

import { MetricGraph } from './MetricGraph'
import { MetricPlayground } from './MetricPlayground'

type Tab = 'impact' | 'graph' | 'definition' | 'versions' | 'uses' | 'trend' | 'playground'

/** A metric's page: its definition, versions, who uses it and its trend; changes for stewards. */
export function MetricDetailPage({
  metricKey,
  onBack,
  onOpenMetric,
  onOpenDashboard,
  onOpenItem,
  onAsk,
}: {
  metricKey: string
  onBack: () => void
  onOpenMetric: (key: string) => void
  onOpenDashboard: (id: string) => void
  onOpenItem: (id: string) => void
  onAsk: (question: string) => void
}) {
  const [detail, setDetail] = useState<MetricDetail | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [tab, setTab] = useState<Tab>('definition')
  const [editing, setEditing] = useState(false)
  const [notice, setNotice] = useState<string | null>(null)
  const [revision, setRevision] = useState(0)
  const [rollingBack, setRollingBack] = useState(false)

  useEffect(() => {
    api.metrics.get(metricKey).then(setDetail, (e: Error) => setError(e.message))
  }, [metricKey, revision])

  if (error) {
    return (
      <>
        <button type="button" className="link back" onClick={onBack}>
          ← 指标目录
        </button>
        <p role="alert">{error}</p>
      </>
    )
  }
  if (!detail) return <p role="status">加载中…</p>
  const open = openVersion(detail)
  const target = rollbackTarget(detail)
  const changed = (message: string) => {
    setNotice(message)
    setEditing(false)
    setRollingBack(false)
    setRevision((r) => r + 1)
  }
  const mineOpen = open !== null && detail.actions.edit
  const tabs: [Tab, string][] = [
    ['definition', '定义'],
    ['versions', `版本 ${detail.versions.length}`],
    [
      'uses',
      `被引用 ${detail.uses.length + detail.composites.length + detail.verifiedQuestions.length}`,
    ],
    ['trend', '走势'],
    ...(!detail.offline && detail.current
      ? ([
          ['playground', '即时分析'],
          ['graph', '关系图谱'],
        ] as [Tab, string][])
      : []),
  ]
  if (detail.editor && detail.current && !detail.offline) tabs.push(['impact', '影响分析'])

  return (
    <>
      <button type="button" className="link back" onClick={onBack}>
        ← 指标目录
      </button>
      <div className="page-head">
        <div>
          <h2>
            {detail.name}
            {open?.status === 'review' && (
              <span className="badge warn-badge">
                {detail.current ? '变更待评审' : '待评审（新指标）'}
              </span>
            )}
            {open?.status === 'draft' && <span className="badge">有草稿</span>}
          </h2>
          <p className="muted">
            <span className="mono">{detail.key}</span> · {TYPE_LABEL[detail.type]}指标 ·{' '}
            {detail.domainName}域{detail.unit && ` · 单位 ${detail.unit}`} · 负责人 {detail.owner}
          </p>
          {detail.synonyms.length > 0 && (
            <p className="muted">同义词：{detail.synonyms.join('、')}</p>
          )}
        </div>
        <div className="actions">
          {detail.offline && <span>已下线</span>}
          {detail.editor && detail.current && !open && !editing && (
            <Lifecycle detail={detail} changed={changed} />
          )}
          {detail.actions.edit && !editing && !detail.offline && (
            <button type="button" className="primary" onClick={() => setEditing(true)}>
              {mineOpen
                ? open.status === 'review'
                  ? `查看 v${open.version}（评审中）`
                  : `继续修改 v${open.version}`
                : '修改口径'}
            </button>
          )}
          {!detail.offline && detail.actions.rollback && target && (
            <button type="button" aria-haspopup="dialog" onClick={() => setRollingBack(true)}>
              回滚到 v{target.version}
            </button>
          )}
        </div>
      </div>
      {notice && (
        <div role="status" className="notice ok">
          <strong>{notice}</strong>
        </div>
      )}
      {detail.actions.note && !detail.actions.review && (
        <p className="note">{detail.actions.note}</p>
      )}
      {rollingBack && target && (
        <RollbackBox
          detail={detail}
          version={target.version}
          onDone={changed}
          onCancel={() => setRollingBack(false)}
        />
      )}
      {editing && (
        <CaliberEditorPanel
          detail={detail}
          draft={mineOpen ? open : null}
          onChanged={changed}
          onClose={() => setEditing(false)}
        />
      )}
      {open?.status === 'review' && detail.editor && (
        <Progress key={revision} metric={detail.key} version={open.version}>
          {detail.actions.review && (
            <ReviewPanel detail={detail} version={open} onDecided={changed} />
          )}
        </Progress>
      )}
      <div role="tablist" aria-label="指标详情" className="tabs">
        {tabs.map(([k, label]) => (
          <button
            type="button"
            role="tab"
            key={k}
            id={`md-tab-${k}`}
            aria-selected={tab === k}
            aria-controls={`md-panel-${k}`}
            onClick={() => setTab(k)}
          >
            {label}
          </button>
        ))}
      </div>
      <section role="tabpanel" id={`md-panel-${tab}`} aria-labelledby={`md-tab-${tab}`}>
        {tab === 'definition' && <DefinitionTab detail={detail} onOpenMetric={onOpenMetric} />}
        {tab === 'versions' && (
          <>
            <VersionComparison detail={detail} />
            <VersionsTab detail={detail} />
          </>
        )}
        {tab === 'uses' && (
          <UsesTab
            detail={detail}
            onOpenMetric={onOpenMetric}
            onOpenDashboard={onOpenDashboard}
            onOpenItem={onOpenItem}
            onAsk={onAsk}
          />
        )}
        {tab === 'impact' && detail.editor && detail.current && !detail.offline && (
          <ImpactPanel
            key={revision}
            target={{ type: 'metric', key: detail.key, version: 0 }}
            overview
          />
        )}
        {tab === 'graph' && <MetricGraph metric={detail.key} open={onOpenMetric} />}
        {tab === 'playground' && <MetricPlayground detail={detail} />}
        {tab === 'trend' && <TrendTab detail={detail} />}
      </section>
    </>
  )
}

function DefinitionTab({
  detail,
  onOpenMetric,
}: {
  detail: MetricDetail
  onOpenMetric: (key: string) => void
}) {
  const c = detail.current
  const l = detail.lineage
  return (
    <div className="metric-definition">
      {c ? (
        <>
          <h3>
            定义（当前口径 {versionOf(c.caliberId)}
            {c.reviewedBy &&
              `，${c.reviewedAt ? formatTime(c.reviewedAt) + ' ' : ''}由 ${c.reviewedBy} 批准`}
            ）
          </h3>
          <p className="definition-text">{c.text}</p>
        </>
      ) : (
        <p className="note">这个指标的第一个版本还在评审中，批准后才能在问数和看板中使用。</p>
      )}
      {detail.description && <p className="muted">{detail.description}</p>}
      <dl className="kv">
        {c && (
          <>
            <dt>适用日期</dt>
            <dd>{c.applies}</dd>
          </>
        )}
        {l.inputs.length > 0 ? (
          <>
            <dt>计算自</dt>
            <dd>
              {l.inputs.map((m, i) => (
                <span key={m.key}>
                  {i > 0 && '、'}
                  <button type="button" className="link" onClick={() => onOpenMetric(m.key)}>
                    {m.name}
                  </button>
                </span>
              ))}
            </dd>
          </>
        ) : (
          l.dataset && (
            <>
              <dt>来源</dt>
              <dd>
                数据集「{l.datasetName}」 → 数据源 <span className="mono">{l.dataSource}</span> → 表{' '}
                <span className="mono">{l.table}</span>
              </dd>
              <dt>用到的字段</dt>
              <dd>{l.fields.join('、')}</dd>
            </>
          )
        )}
        {detail.composites.length > 0 && (
          <>
            <dt>使用中的复合指标</dt>
            <dd>
              {detail.composites.map((m, i) => (
                <span key={m.key}>
                  {i > 0 && '、'}
                  <button type="button" className="link" onClick={() => onOpenMetric(m.key)}>
                    {m.name}
                  </button>
                </span>
              ))}
            </dd>
          </>
        )}
      </dl>
    </div>
  )
}

function VersionsTab({ detail }: { detail: MetricDetail }) {
  return (
    <table className="grid" aria-label="版本">
      <thead>
        <tr>
          <th scope="col">版本</th>
          <th scope="col">状态</th>
          <th scope="col">适用日期</th>
          <th scope="col">与上一版的差异</th>
          <th scope="col">原因</th>
          <th scope="col">提交</th>
          <th scope="col">评审</th>
        </tr>
      </thead>
      <tbody>
        {[...detail.versions].reverse().map((v) => (
          <tr key={v.caliberId}>
            <td className="mono">v{v.version}</td>
            <td>
              <span className={`badge ver-${v.status}`}>{VERSION_LABEL[v.status]}</span>
            </td>
            <td>{v.applies}</td>
            <td>
              <ul className="plain">
                {v.diff.map((d) => (
                  <li key={d}>{d}</li>
                ))}
              </ul>
            </td>
            <td>{v.reason}</td>
            <td>
              {v.proposedBy ?? '—'}
              <div className="muted small">{v.submittedAt ? formatTime(v.submittedAt) : ''}</div>
            </td>
            <td>
              {v.reviewedBy ?? '—'}
              <div className="muted small">{v.reviewedAt ? formatTime(v.reviewedAt) : ''}</div>
              {v.comment && <div className="small">意见：{v.comment}</div>}
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

function UsesTab({
  detail,
  onOpenMetric,
  onOpenDashboard,
  onOpenItem,
  onAsk,
}: {
  detail: MetricDetail
  onOpenMetric: (key: string) => void
  onOpenDashboard: (id: string) => void
  onOpenItem: (id: string) => void
  onAsk: (question: string) => void
}) {
  const empty =
    detail.uses.length + detail.composites.length + detail.verifiedQuestions.length === 0
  if (empty) return <p className="empty">还没有看板、订阅、告警或已验证问句用到这个指标。</p>
  return (
    <div className="metric-uses">
      {detail.uses.length > 0 && (
        <table className="grid" aria-label="引用它的看板、订阅和告警">
          <thead>
            <tr>
              <th scope="col">类型</th>
              <th scope="col">名称</th>
              <th scope="col">创建人</th>
              <th scope="col">经由</th>
            </tr>
          </thead>
          <tbody>
            {detail.uses.map((u) => (
              <tr key={`${u.kind}:${u.id}`}>
                <td>{USE_LABEL[u.kind] ?? u.kind}</td>
                <td>
                  <button
                    type="button"
                    className="link"
                    onClick={() =>
                      u.kind === 'dashboard' ? onOpenDashboard(u.id) : onOpenItem(u.id)
                    }
                  >
                    {u.title}
                  </button>
                </td>
                <td>{u.owner}</td>
                <td>{u.via ? `复合指标 ${u.via}` : '直接使用'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {detail.composites.length > 0 && (
        <>
          <h3>复合指标</h3>
          <ul className="plain">
            {detail.composites.map((m) => (
              <li key={m.key}>
                <button type="button" className="link" onClick={() => onOpenMetric(m.key)}>
                  {m.name}
                </button>
              </li>
            ))}
          </ul>
        </>
      )}
      {detail.verifiedQuestions.length > 0 && (
        <>
          <h3>已验证问句</h3>
          <ul className="plain">
            {detail.verifiedQuestions.map((q) => (
              <li key={q}>
                <button
                  type="button"
                  className="link"
                  aria-label={`问「${q}」`}
                  onClick={() => onAsk(q)}
                >
                  {q}
                </button>
              </li>
            ))}
          </ul>
        </>
      )}
    </div>
  )
}

function TrendTab({ detail }: { detail: MetricDetail }) {
  const [rows, setRows] = useState<Compared[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    api.metrics.trend(detail.key).then(setRows, (e: Error) => setError(e.message))
  }, [detail.key])
  if (error) return <p role="alert">{error}</p>
  if (!rows) return <p role="status">加载中…</p>
  if (rows.length === 0) return <p className="empty">指标还没有生效的口径，没有走势。</p>
  const { spec, result } = trendResult(rows, detail)
  return (
    <div className="metric-trend">
      <p className="muted small">近 {rows.length} 周，按当前口径和你的数据权限计算。</p>
      <Chart spec={spec} result={result} />
      <table className="grid compact" aria-label="近几周的值">
        <thead>
          <tr>
            <th scope="col">周</th>
            <th scope="col">{detail.name}</th>
            <th scope="col">环比</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r, i) => {
            const prev = i > 0 ? rows[i - 1]?.after : null
            const wow = prev && r.after !== null ? r.after / prev - 1 : null
            return (
              <tr key={r.label}>
                <td>{weekLabel(r.label)}</td>
                <td className="num">{value(r.after, detail.format, detail.unit)}</td>
                <td className="num">{percent(wow)}</td>
              </tr>
            )
          })}
        </tbody>
      </table>
    </div>
  )
}

function RollbackBox({
  detail,
  version,
  onDone,
  onCancel,
}: {
  detail: MetricDetail
  version: number
  onDone: (message: string) => void
  onCancel: () => void
}) {
  const [reason, setReason] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const go = async () => {
    if (!reason.trim()) {
      setError('请填写回滚原因')
      return
    }
    setBusy(true)
    setError(null)
    try {
      await api.metrics.rollback(detail.key, reason.trim())
      onDone(`已回滚到 v${version}，用到「${detail.name}」的地方从现在起按 v${version} 计算`)
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }
  return (
    <ConfirmDialog
      title="回滚口径"
      name={`${detail.name} · ${versionOf(detail.current?.caliberId ?? null)} → v${version}`}
      description={
        <>
          问数、看板、订阅和告警将立即按 v{version} 计算。
          <br />
          负责人和使用方会收到通知。
        </>
      }
      action="确认回滚"
      danger
      busy={busy}
      disabled={!reason.trim()}
      onClose={onCancel}
      onConfirm={() => void go()}
    >
      <Field label="回滚原因（必填）">
        {(id) => (
          <textarea
            id={id}
            className="bi-input resize-y"
            rows={3}
            required
            disabled={busy}
            maxLength={500}
            value={reason}
            onChange={(e) => setReason(e.target.value)}
          />
        )}
      </Field>
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
    </ConfirmDialog>
  )
}
