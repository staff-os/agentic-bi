import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  ACCESS_DAYS,
  accessTerm,
  departmentTree,
  type AccessRequest,
  type GroupOption,
  type UserGroup,
} from '../../lib/permissions'
import { BiSelect } from '../ui'

const labels = { PENDING: '待审批', APPROVED: '已通过', REJECTED: '已驳回' }

export function AccessPanel({
  groups,
  onChanged,
  preset,
}: {
  groups?: UserGroup[]
  onChanged?: () => void
  /** 打开时直接展开，并选中这个用户组 */
  preset?: string
}) {
  const review = !!groups
  const panel = useRef<HTMLDetailsElement>(null)
  useEffect(() => {
    if (preset) panel.current?.scrollIntoView({ block: 'start' })
  }, [preset])
  const [requests, setRequests] = useState<AccessRequest[]>([])
  const [options, setOptions] = useState<GroupOption[]>([])
  const [group, setGroup] = useState(preset ?? '')
  const [days, setDays] = useState('30')
  const current = options.find((o) => o.id === group)?.endsAt
  const [reason, setReason] = useState('')
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState('')
  const [error, setError] = useState('')
  const paths = departmentTree(groups ?? [])
  async function run(action?: () => Promise<void>) {
    setBusy(true)
    setError('')
    setNotice('')
    try {
      if (action) {
        await action()
        setNotice(review ? '审批已完成' : '申请已提交')
        setGroup('')
        setReason('')
        onChanged?.()
      }
      setRequests(await api.permissions.requests(review))
      if (!review) setOptions(await api.permissions.groupOptions())
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <details
      ref={panel}
      className="bi-access-panel my-3 rounded-xl border border-separator bg-surface p-4"
      open={preset ? true : undefined}
      onToggle={(e) => {
        if (e.currentTarget.open) void run()
      }}
    >
      <summary className="cursor-pointer text-sm font-semibold">
        {review ? '部门权限审批' : '申请部门权限'}
      </summary>
      <div className="mt-3 flex flex-col gap-3 text-sm">
        {!review && (
          <form
            className="flex flex-col gap-3"
            onSubmit={(e) => {
              e.preventDefault()
              void run(() => api.permissions.apply(group, reason, days ? Number(days) : null))
            }}
          >
            <div className="bi-form-grid-2">
              <div className="field">
                <label htmlFor="requested-group">申请加入</label>
                <BiSelect
                  id="requested-group"
                  required
                  value={group}
                  onChange={(e) => setGroup(e.target.value)}
                >
                  <option value="">选择部门或用户组</option>
                  {options.map((g) => (
                    <option key={g.id} value={g.id}>
                      {g.name}
                      {g.endsAt ? '（续期）' : ''}
                    </option>
                  ))}
                </BiSelect>
                {current && (
                  <p className="text-xs text-muted">
                    当前权限到 {new Date(current).toLocaleString()}，续期从这个时间起顺延
                  </p>
                )}
              </div>
              <div className="field">
                <label htmlFor="requested-days">期限</label>
                <BiSelect
                  id="requested-days"
                  value={days}
                  onChange={(e) => setDays(e.target.value)}
                >
                  {ACCESS_DAYS.map((d) => (
                    <option key={d.label} value={d.value}>
                      {d.label}
                    </option>
                  ))}
                </BiSelect>
              </div>
              <div className="field">
                <label htmlFor="request-reason">申请理由</label>
                <input
                  id="request-reason"
                  className="bi-input"
                  maxLength={300}
                  required
                  value={reason}
                  onChange={(e) => setReason(e.target.value)}
                />
              </div>
            </div>
            <button
              className="primary w-fit"
              type="submit"
              disabled={busy || !group || !reason.trim()}
            >
              提交申请
            </button>
          </form>
        )}
        <div className="bi-inline-row">
          <strong>{review ? '部门加入申请' : '我的申请'}</strong>
          <button type="button" disabled={busy} onClick={() => void run()}>
            刷新申请
          </button>
        </div>
        {error && (
          <p className="text-danger" role="alert">
            {error}
          </p>
        )}
        {notice && <p role="status">{notice}</p>}
        {!requests.length && !busy && !error && <p className="text-muted">暂无申请记录</p>}
        {requests.map((req) => {
          const target = paths.find((v) => v.group.id === req.groupId)
          return (
            <article
              className="flex flex-wrap items-center justify-between gap-3 border-t border-separator pt-3"
              key={req.id}
            >
              <div className="min-w-0 [overflow-wrap:anywhere]">
                <strong>
                  {req.applicant} · {target?.path ?? req.groupName}
                </strong>
                <p>{req.reason}</p>
                <p className="text-xs text-muted">
                  {new Date(req.createdAt).toLocaleString()} · {accessTerm(req)} ·{' '}
                  {labels[req.state]} {req.reviewer}
                </p>
              </div>
              {review && req.state === 'PENDING' && (
                <div className="bi-inline-row">
                  {target?.group.version !== req.version && (
                    <span>部门已变更，请驳回后重新申请</span>
                  )}
                  <button
                    type="button"
                    className="primary"
                    disabled={busy || target?.group.version !== req.version}
                    onClick={() => void run(() => api.permissions.decide(req.id, true))}
                  >
                    通过
                  </button>
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => void run(() => api.permissions.decide(req.id, false))}
                  >
                    驳回
                  </button>
                </div>
              )}
            </article>
          )
        })}
      </div>
    </details>
  )
}
