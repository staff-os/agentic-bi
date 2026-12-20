import { useEffect, useState } from 'react'
import { Button } from '@heroui/react'
import { api, type Schedule, type MailStatus, type ReportRun } from '../../lib/api'
import { shortTime } from '../../lib/monitor'
import type { Catalog } from '../../lib/types'
import { Field } from '../Field'
import { BiSelect } from '../ui'

const states: Record<string, string> = {
  PENDING: '等待投递',
  SENT: '已发送',
  FAILED: '失败',
  SENDING: '发送中',
  RETRY: '等待重试',
  WITHHELD: '审查未通过',
  DELIVERED: '已入队',
}
const days = ['一', '二', '三', '四', '五', '六', '日']
const codes = ['MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN']
type History = { id: string; runs: ReportRun[]; mail: MailStatus[] }

export function ReportSchedules({ catalog }: { catalog: Catalog | null }) {
  const [list, setList] = useState<Schedule[]>([])
  const [create, setCreate] = useState(false)
  const [history, setHistory] = useState<History | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [confirm, setConfirm] = useState('')
  const [detail, setDetail] = useState(true)
  const [metrics, setMetrics] = useState<string[]>([])
  const [dims, setDims] = useState<string[]>([])
  useEffect(() => {
    api.schedules.list().then(setList, (e: Error) => setError(e.message))
  }, [])
  const act = async (work: () => Promise<unknown>, id?: string) => {
    setBusy(true)
    setError('')
    try {
      await work()
      setList(await api.schedules.list())
      setConfirm('')
      if (id) {
        const [runs, mail] = await Promise.all([api.schedules.runs(id), api.schedules.mail(id)])
        setHistory({ id, runs, mail })
      } else setHistory(null)
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  const label = (key: string) =>
    catalog?.metrics.find((m) => m.key === key)?.name ??
    catalog?.dimensions.find((d) => d.key === key)?.name ??
    key
  return (
    <section aria-label="经营周报" className="flex min-w-0 flex-col gap-4 text-sm">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <p className="text-xs text-muted">
          按创建人的数据权限生成上周报告，审查通过后进入邮件发件箱。
        </p>
        <Button
          size="sm"
          variant="primary"
          isDisabled={!catalog || busy}
          onPress={() => {
            setCreate(!create)
            setError('')
          }}
        >
          {create ? '取消新建' : '新建周报'}
        </Button>
      </div>
      {create && catalog && (
        <div className="form-layout">
          <form
            aria-label="新建周报"
            onSubmit={(e) => {
              e.preventDefault()
              const data = new FormData(e.currentTarget)
              const value = (key: string) => String(data.get(key) ?? '').trim()
              const [h, m] = value('time').split(':')
              if (!metrics.length) {
                setError('请至少选择一个指标')
                return
              }
              void act(async () => {
                await api.schedules.create({
                  name: value('title'),
                  recipients: value('recipients')
                    .split(/[,，]/)
                    .map((s) => s.trim()),
                  cron: ['0', Number(m), Number(h), '*', '*', value('day')].join(' '),
                  variables: {
                    title: value('title'),
                    template: detail ? 'detail' : 'summary',
                    metrics,
                    dimensions: detail ? dims : [],
                  },
                })
                setCreate(false)
                setMetrics([])
                setDims([])
                setDetail(true)
              })
            }}
          >
            <fieldset disabled={busy}>
              <legend>报告内容</legend>
              <div className="bi-form-grid-2">
                <Field label="周报标题">
                  {(id) => (
                    <input
                      id={id}
                      required
                      maxLength={100}
                      name="title"
                      placeholder="例如设备运行周报"
                    />
                  )}
                </Field>
                <Field label="报告模板">
                  {(id) => (
                    <BiSelect
                      id={id}
                      value={detail ? 'detail' : 'summary'}
                      onChange={(e) => setDetail(e.target.value === 'detail')}
                    >
                      <option value="detail">指标与维度拆解</option>
                      <option value="summary">指标摘要</option>
                    </BiSelect>
                  )}
                </Field>
              </div>
              <fieldset>
                <legend>核心指标 · 最多 10 项</legend>
                <div className="bi-choice-group flex-wrap">
                  {catalog.metrics.map((x) => (
                    <label key={x.key} className="bi-choice">
                      <input
                        type="checkbox"
                        checked={metrics.includes(x.key)}
                        disabled={!metrics.includes(x.key) && metrics.length >= 10}
                        onChange={(e) =>
                          setMetrics(
                            e.target.checked
                              ? [...metrics, x.key]
                              : metrics.filter((k) => k !== x.key),
                          )
                        }
                      />
                      {x.name}
                    </label>
                  ))}
                </div>
              </fieldset>
              {detail && (
                <fieldset>
                  <legend>拆解维度 · 最多 5 项</legend>
                  <p className="text-xs text-muted">
                    {metrics[0]
                      ? '拆解首个指标「' + label(metrics[0]) + '」'
                      : '请先选中需要拆解的指标'}
                  </p>
                  <div className="bi-choice-group flex-wrap">
                    {catalog.dimensions.map((x) => (
                      <label key={x.key} className="bi-choice">
                        <input
                          type="checkbox"
                          checked={dims.includes(x.key)}
                          disabled={!dims.includes(x.key) && dims.length >= 5}
                          onChange={(e) =>
                            setDims(
                              e.target.checked ? [...dims, x.key] : dims.filter((k) => k !== x.key),
                            )
                          }
                        />
                        {x.name}
                      </label>
                    ))}
                  </div>
                </fieldset>
              )}
            </fieldset>
            <fieldset disabled={busy}>
              <legend>发送安排</legend>
              <div className="bi-form-grid-2">
                <Field label="发送日">
                  {(id) => (
                    <BiSelect id={id} name="day">
                      {codes.map((day, i) => (
                        <option key={day} value={day}>
                          每周{days[i]}
                        </option>
                      ))}
                    </BiSelect>
                  )}
                </Field>
                <Field label="发送时间（北京时间）">
                  {(id) => <input id={id} name="time" type="time" defaultValue="09:00" required />}
                </Field>
              </div>
              <Field
                label="收件邮箱"
                hint="多个地址用逗号分隔。收件人将看到你有权查看的报告内容，请确认分享范围。"
              >
                {(id, h) => (
                  <input
                    id={id}
                    name="recipients"
                    required
                    aria-describedby={h}
                    placeholder="team@example.com"
                  />
                )}
              </Field>
            </fieldset>
            <Button type="submit" size="sm" variant="primary" isDisabled={busy}>
              保存周报
            </Button>
          </form>
        </div>
      )}
      {error && (
        <p role="alert" className="text-danger">
          {error}
        </p>
      )}
      {!list.length && !create && !error && (
        <p className="py-8 text-center text-muted">
          暂无经营周报。新建周报后，可在这里查看运行和投递记录。
        </p>
      )}
      {list.map((s) => (
        <article
          key={s.id}
          className="flex flex-col gap-3 rounded-xl border border-separator bg-surface p-4"
        >
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h3 className="font-semibold">{s.name}</h3>
            <span className="bi-num text-xs text-muted">
              {s.enabled ? '下次运行 ' + shortTime(s.next.split('[')[0]) : '已暂停'}
            </span>
          </div>
          <p className="text-xs">
            {s.variables.metrics.map(label).join('、')}
            {s.variables.dimensions.length
              ? ' · 按' + s.variables.dimensions.map(label).join('、') + '拆解'
              : ' · 摘要'}
          </p>
          <p className="break-all text-xs text-muted">
            {s.owner} · {s.recipients.join('，')}
          </p>
          <div className="flex flex-wrap gap-2">
            <Button
              size="sm"
              variant="secondary"
              isDisabled={busy}
              onPress={() => void act(() => api.schedules.run(s.id), s.id)}
            >
              立即运行
            </Button>
            <Button
              size="sm"
              variant="secondary"
              isDisabled={busy}
              onPress={() => void act(() => api.schedules.enable(s.id, !s.enabled))}
            >
              {s.enabled ? '暂停' : '恢复'}
            </Button>
            <Button
              size="sm"
              variant="ghost"
              isDisabled={busy}
              onPress={() => void act(() => Promise.resolve(), s.id)}
            >
              {history?.id === s.id ? '刷新记录' : '投递记录'}
            </Button>
            <Button size="sm" variant="ghost" isDisabled={busy} onPress={() => setConfirm(s.id)}>
              删除
            </Button>
          </div>
          {confirm === s.id && (
            <div className="flex items-center gap-2">
              <span>删除「{s.name}」？已入队邮件仍将投递。</span>
              <Button
                size="sm"
                isDisabled={busy}
                onPress={() => void act(() => api.schedules.remove(s.id))}
              >
                确认删除
              </Button>
              <Button size="sm" variant="ghost" onPress={() => setConfirm('')}>
                取消
              </Button>
            </div>
          )}
          {history?.id === s.id && (
            <div
              className="flex flex-col gap-2 border-t border-separator pt-3 text-xs"
              role="status"
            >
              <h4>邮件投递</h4>
              {!history.mail.length && <p>暂无邮件</p>}
              {history.mail.map((row) => (
                <div key={row.id} className="bi-num flex flex-wrap items-center gap-2">
                  <span>
                    {shortTime(row.createdAt)} · {states[row.state]} · 尝试 {row.attempts} 次{' '}
                    {row.error} {row.sentAt && '送达服务器 ' + shortTime(row.sentAt)}{' '}
                    {row.state === 'RETRY' && '下次 ' + shortTime(row.nextAt)}
                  </span>
                  {row.state === 'FAILED' && (
                    <Button
                      size="sm"
                      isDisabled={busy}
                      onPress={() => void act(() => api.schedules.retry(s.id, row.id), s.id)}
                    >
                      重新投递
                    </Button>
                  )}
                </div>
              ))}
              <h4>运行历史</h4>
              {!history.runs.length && <p>暂无运行记录</p>}
              {history.runs.map((run, i) => (
                <p className="bi-num" key={run.firedAt + i}>
                  {shortTime(run.firedAt)} · {states[run.status]} · {run.detail}
                </p>
              ))}
            </div>
          )}
        </article>
      ))}
    </section>
  )
}

export function MonitorMail({ id }: { id: string }) {
  const [messages, setMessages] = useState<MailStatus[]>([])
  const [err, setErr] = useState('')
  const [revision, setRevision] = useState(0)
  useEffect(() => {
    api.monitor.mail(id).then(setMessages, (e: Error) => setErr(e.message))
  }, [id, revision])
  return (
    <>
      {err && <p role="alert">{err}</p>}
      {messages.map((m) => (
        <p className="bi-num text-xs" key={m.id}>
          邮件 · {shortTime(m.createdAt)} · {states[m.state]} · 尝试 {m.attempts} 次 {m.error}{' '}
          {m.state === 'FAILED' && (
            <Button
              size="sm"
              onPress={() => {
                setErr('')
                api.monitor.retry(id, m.id).then(
                  () => setRevision((r) => r + 1),
                  (e: Error) => setErr(e.message),
                )
              }}
            >
              重新投递
            </Button>
          )}
        </p>
      ))}
    </>
  )
}
