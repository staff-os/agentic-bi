import { useEffect, useState } from 'react'
import { Button } from '@heroui/react'
import { api } from '../../lib/api'
import {
  type MetricPolicy,
  type MetricDetail,
  type Replay,
  type ReviewProgress,
  type Steward,
} from '../../lib/metrics'
import { Field } from '../Field'
import { BiDialog, BiSelect } from '../ui'
import { ReplayTable } from './ReplayTable'

function useStewards() {
  const [options, setOptions] = useState<Steward[]>([])
  const [error, setError] = useState('')
  useEffect(() => {
    api.metrics.reviewers().then(setOptions, (e: Error) => setError(e.message))
  }, [])
  return { options, error }
}

export function PolicyEditor({
  value,
  change,
}: {
  value?: MetricPolicy
  change: (policy: MetricPolicy | undefined) => void
}) {
  const { options, error } = useStewards()
  const [me, setMe] = useState('')
  useEffect(() => {
    api.me().then(
      (x) => setMe(x.userId),
      () => setMe(''),
    )
  }, [])
  const stages = value?.stages ?? []
  function update(groups: string[][], date = value?.effectiveAt) {
    change(groups.length || date ? { stages: groups, effectiveAt: date } : undefined)
  }
  return (
    <details className="my-3 rounded-xl border border-border p-3 text-sm">
      <summary className="cursor-pointer font-medium">
        审批与生效时间 · {stages.length ? stages.length + ' 级审批' : '其他管理员单人审批'} ·{' '}
        {value?.effectiveAt ? '定时生效' : '批准后生效'}
      </summary>
      <p className="my-2 text-xs text-muted">
        按顺序逐级审批，同一级所有人员都需批准。可选本租户近期登录的管理员。
      </p>
      {error && <p role="alert">{error}</p>}
      {stages.map((group, i) => (
        <fieldset className="my-2 rounded-lg border border-border p-2" key={i}>
          <legend>第 {i + 1} 级会签</legend>
          <div className="bi-choice-group flex-wrap">
            {options
              .filter((x) => x.id !== me)
              .map((x) => (
                <label key={x.id} className="bi-choice">
                  <input
                    type="checkbox"
                    checked={group.includes(x.id)}
                    disabled={!group.includes(x.id) && stages.flat().includes(x.id)}
                    onChange={(e) =>
                      update(
                        stages.map((list, j) =>
                          i !== j
                            ? list
                            : e.target.checked
                              ? [...list, x.id]
                              : list.filter((id) => id !== x.id),
                        ),
                      )
                    }
                  />
                  {x.name}（{x.id}）
                </label>
              ))}
            <button
              type="button"
              className="bi-link-btn"
              onClick={() => update(stages.filter((_, n) => i !== n))}
            >
              删除本级
            </button>
          </div>
        </fieldset>
      ))}
      <button
        type="button"
        className="bi-link-btn mb-3"
        disabled={stages.length >= 5}
        onClick={() => update([...stages, []])}
      >
        添加审批级别
      </button>
      <Field
        label="计划生效时间"
        hint="平台何时开始使用新口径，按本机时区，留空则审批完成后立即生效。不是口径适用的业务日期。"
      >
        {(id, h) => (
          <input
            id={id}
            aria-describedby={h}
            type="datetime-local"
            className="bi-input"
            onChange={(e) => {
              const date = e.target.value ? new Date(e.target.value).toISOString() : undefined
              change(stages.length || date ? { stages, effectiveAt: date } : undefined)
            }}
          />
        )}
      </Field>
    </details>
  )
}

export function Lifecycle({
  detail,
  changed,
}: {
  detail: MetricDetail
  changed: (s: string) => void
}) {
  const [open, setOpen] = useState(false)
  const [owner, setOwner] = useState(detail.owner)
  const [offline, setOffline] = useState(!!detail.offline)
  const { options, error } = useStewards()
  const [reason, setReason] = useState('')
  const [problem, setProblem] = useState('')
  const [busy, setBusy] = useState(false)
  async function save() {
    setBusy(true)
    try {
      await api.metrics.manage(detail.key, {
        owner,
        offline,
        reason,
        expectedOwner: detail.owner,
        expectedOffline: !!detail.offline,
      })
      setOpen(false)
      changed('指标管理设置已更新')
    } catch (e) {
      setProblem((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <>
      <button
        type="button"
        onClick={() => {
          setOwner(detail.owner)
          setOffline(!!detail.offline)
          setReason('')
          setProblem('')
          setOpen(true)
        }}
      >
        管理指标
      </button>
      {open && (
        <BiDialog
          title="管理指标"
          onClose={() => setOpen(false)}
          footer={
            <>
              <Button size="sm" variant="ghost" onPress={() => setOpen(false)}>
                取消
              </Button>
              <Button
                size="sm"
                isDisabled={
                  busy || !reason.trim() || (owner === detail.owner && offline === !!detail.offline)
                }
                onPress={() => void save()}
              >
                确认变更
              </Button>
            </>
          }
        >
          <div className="flex flex-col gap-4 text-sm">
            <Field label="指标负责人">
              {(id) => (
                <BiSelect id={id} value={owner} onChange={(e) => setOwner(e.target.value)}>
                  <option value={detail.owner}>{detail.owner}</option>
                  {options
                    .filter((x) => x.id !== detail.owner)
                    .map((x) => (
                      <option key={x.id} value={x.id}>
                        {x.name}（{x.id}）
                      </option>
                    ))}
                </BiSelect>
              )}
            </Field>
            <Field label="上线状态">
              {(id) => (
                <BiSelect
                  id={id}
                  value={offline ? 'off' : 'on'}
                  onChange={(e) => setOffline(e.target.value === 'off')}
                >
                  <option value="on">在线</option>
                  <option value="off">下线</option>
                </BiSelect>
              )}
            </Field>
            {offline && (
              <p>
                下线后问数、看板和订阅无法继续查询此指标。当前有 {detail.uses.length} 处引用、
                {detail.composites.length} 个复合指标依赖。
              </p>
            )}
            <Field label="变更原因">
              {(id) => (
                <textarea
                  className="bi-input"
                  id={id}
                  rows={3}
                  maxLength={500}
                  value={reason}
                  onChange={(e) => setReason(e.target.value)}
                />
              )}
            </Field>
            {(error || problem) && (
              <p role="alert" className="text-danger">
                {problem || error}
              </p>
            )}
          </div>
        </BiDialog>
      )}
    </>
  )
}

export function Progress({
  metric,
  version,
  children,
}: {
  metric: string
  version: number
  children?: React.ReactNode
}) {
  const [loaded, setLoaded] = useState(false)
  const [data, setData] = useState<ReviewProgress>()
  const [error, setError] = useState('')
  useEffect(() => {
    api.metrics.progress(metric, version).then(
      (x) => {
        setData(x)
        setLoaded(true)
      },
      (e: Error) => setError(e.message),
    )
  }, [metric, version])
  if (error) return <p role="alert">{error}</p>
  if (!data) return loaded ? children : null
  return (
    <>
      <section aria-label="审批进度" className="mb-3 rounded-xl border border-border p-4 text-sm">
        <h3>审批进度</h3>
        {data.policy.stages.map((list, i) => (
          <p key={i}>
            第 {i + 1} 级 · {list.join('、')}
          </p>
        ))}
        {data.votes.map((v) => (
          <p key={v.reviewer}>
            {v.reviewer} 已批准 · {new Date(v.at).toLocaleString()} {v.comment}
          </p>
        ))}
        <p>
          {data.ready
            ? '审批完成，等待生效'
            : data.waiting.length
              ? '等待 ' + data.waiting.join('、')
              : '等待其他管理员审批'}
        </p>
        {data.policy.effectiveAt && (
          <p>计划生效时间 {new Date(data.policy.effectiveAt).toLocaleString()}</p>
        )}
      </section>
      {data.canVote && children}
    </>
  )
}

export function VersionComparison({ detail }: { detail: MetricDetail }) {
  const versions = detail.versions
  const [left, setLeft] = useState(versions[0]?.version ?? 0)
  const [right, setRight] = useState(versions.at(-1)?.version ?? 0)
  const [run, setRun] = useState<Replay | null>(null)
  const [error, setError] = useState('')
  if (versions.length < 2) return null
  const pair = [left, right].map((n) => versions.find((v) => v.version === n))
  const published =
    !!detail.editor || pair.every((v) => v?.status === 'active' || v?.status === 'current')
  return (
    <section
      className="mb-4 flex flex-col gap-3 rounded-xl border border-border p-4"
      aria-label="版本对比"
    >
      <h3>版本对比</h3>
      <div className="bi-form-grid-2">
        {pair.map((v, i) => (
          <div key={i}>
            <Field label={i ? '对比版本' : '基准版本'}>
              {(id) => (
                <BiSelect
                  id={id}
                  value={v?.version}
                  onChange={(e) => {
                    setError('')
                    setRun(null)
                    ;(i ? setRight : setLeft)(Number(e.target.value))
                  }}
                >
                  {versions.map((x) => (
                    <option key={x.version} value={x.version}>
                      v{x.version}
                    </option>
                  ))}
                </BiSelect>
              )}
            </Field>
            <p className="my-2 text-sm">{v?.text}</p>
            <p className="text-xs text-muted">{v?.reason}</p>
          </div>
        ))}
      </div>
      {left !== right && published && !detail.offline && (
        <div>
          <Button
            size="sm"
            variant="secondary"
            onPress={() => {
              setError('')
              api.metrics
                .compare(detail.key, left, right)
                .then(setRun, (e: Error) => setError(e.message))
            }}
          >
            试算两个版本
          </Button>
        </div>
      )}
      {error && <p role="alert">{error}</p>}
      {run && (
        <ReplayTable
          replay={run}
          format={detail.format}
          unit={detail.unit}
          beforeLabel={'v' + left}
          afterLabel={'v' + right}
        />
      )}
    </section>
  )
}
