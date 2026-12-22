import { useEffect, useState } from 'react'
import { Button } from '@heroui/react'
import { api, type ReviewItem, type Schedule, type MailStatus, type ReportRun } from '../../lib/api'
import { shortTime, type ChannelKey, type Recipient } from '../../lib/monitor'
import { DELIVERY_STATE, channelLabel, targetProblem } from '../../lib/reports'
import type { Catalog } from '../../lib/types'
import { Field } from '../Field'
import { BiSelect } from '../ui'
import { ChannelChoice, RecipientPicker } from './RecipientPicker'
import { ReportRuns } from './ReportDelivery'

const days = ['一', '二', '三', '四', '五', '六', '日']
const codes = ['MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN']
type History = { id: string; runs: ReportRun[]; mail: MailStatus[] }

export function ReportSchedules({ me, catalog }: { me: string; catalog: Catalog | null }) {
  const [reviews, setReviews] = useState<ReviewItem[]>([])
  const [decision, setDecision] = useState('')
  const [list, setList] = useState<Schedule[]>([])
  const [create, setCreate] = useState(false)
  const [history, setHistory] = useState<History | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [confirm, setConfirm] = useState('')
  const [detail, setDetail] = useState(true)
  const [metrics, setMetrics] = useState<string[]>([])
  const [dims, setDims] = useState<string[]>([])
  const [push, setPush] = useState(false)
  const [people, setPeople] = useState<Recipient[]>([])
  const [members, setMembers] = useState<string[]>([])
  const [channels, setChannels] = useState<ChannelKey[]>(['email'])
  const mail = channels.includes('email')
  useEffect(() => {
    api.schedules.options().then(
      (o) => setPush(o.push),
      () => setPush(false),
    )
    api.schedules.reviews().then(setReviews, (e: Error) => setError(e.message))
    api.schedules.list().then(setList, (e: Error) => setError(e.message))
  }, [])
  const act = async (work: () => Promise<unknown>, id?: string) => {
    setBusy(true)
    setError('')
    try {
      await work()
      setList(await api.schedules.list())
      setReviews(await api.schedules.reviews())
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
          按创建人的数据权限生成上周报告，审查通过后按所选渠道投递。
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
      <details className="rounded-xl border border-separator bg-surface p-4">
        <summary className="cursor-pointer font-medium">
          人工复核 · 待处理{' '}
          <span className="bi-num">{reviews.filter((x) => x.state === 'PENDING').length}</span>
        </summary>
        <div className="mt-3 flex flex-col gap-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <p className="text-xs text-muted">
              管理员批准后按创建者当前权限重新生成，校验通过才会发送。
            </p>
            <Button
              size="sm"
              variant="ghost"
              isDisabled={busy}
              onPress={() => void act(async () => setDecision(''))}
            >
              刷新复核列表
            </Button>
          </div>
          {decision && <p role="status">{decision}</p>}
          {!reviews.length && <p className="text-muted">暂无复核记录</p>}
          {reviews.map((item) => (
            <ReviewRow
              key={item.id}
              item={item}
              busy={busy}
              decide={(approve, note) =>
                void act(async () => {
                  setDecision('')
                  const result = await api.schedules.decide(item.id, approve, note)
                  setDecision(
                    result.state === 'DELIVERED'
                      ? '已通过校验，周报已入队'
                      : result.state === 'WITHHELD'
                        ? '再次校验未通过，已生成新的复核记录'
                        : '已驳回，周报未发送',
                  )
                }, item.scheduleId)
              }
            />
          ))}
        </div>
      </details>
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
              const problem = targetProblem(channels, members, people)
              if (problem) {
                setError(problem)
                return
              }
              void act(async () => {
                await api.schedules.create({
                  name: value('title'),
                  recipients: mail
                    ? value('recipients')
                        .split(/[,，]/)
                        .map((s) => s.trim())
                    : [],
                  channels,
                  members: channels.some((c) => c !== 'email') ? members : [],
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
                setMembers([])
                setChannels(['email'])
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
            </fieldset>
            <fieldset disabled={busy}>
              <legend>接收人与渠道</legend>
              <div className="flex flex-col gap-3">
                <p className="text-xs text-muted">
                  所有接收人看到的都是按你的数据权限生成的内容，请确认分享范围。
                </p>
                {push ? (
                  <div className="flex flex-col gap-1.5">
                    <span className="text-xs">企业消息接收人</span>
                    <RecipientPicker
                      onRoutes={setPeople}
                      me={me}
                      value={members}
                      channels={[]}
                      onChange={setMembers}
                    />
                  </div>
                ) : (
                  <p className="text-xs text-muted">
                    管理员尚未配置站内链接的访问地址，目前只能发送邮件。
                  </p>
                )}
                <ChannelChoice
                  inbox={false}
                  people={push ? people : []}
                  recipients={members}
                  value={channels}
                  onChange={setChannels}
                />
                {channels.some((c) => c !== 'email') && (
                  <p className="text-xs text-muted">
                    企业消息只包含摘要和站内链接，完整周报需登录后查看。
                  </p>
                )}
                {mail && (
                  <Field label="收件邮箱" hint="多个地址用逗号分隔，邮件包含完整周报。">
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
                )}
              </div>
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
            {s.owner} · {s.channels.map(channelLabel).join('、')} ·{' '}
            {[...s.recipients, ...s.members].join('，')}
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
              <span>删除「{s.name}」？已入队的消息仍将投递，周报全文会一并删除。</span>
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
            <ReportRuns
              runs={history.runs}
              messages={history.mail}
              busy={busy}
              onRetry={(id) => void act(() => api.schedules.retry(s.id, id), s.id)}
            />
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
          {channelLabel(m.channel)} · {shortTime(m.createdAt)} · {DELIVERY_STATE[m.state]} · 尝试{' '}
          {m.attempts} 次 {m.error}{' '}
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

function ReviewRow({
  item,
  busy,
  decide,
}: {
  item: ReviewItem
  busy: boolean
  decide: (approve: boolean, note: string) => void
}) {
  const [note, setNote] = useState('')
  return (
    <section className="flex min-w-0 flex-col gap-2 border-t border-separator pt-3">
      <h4 className="font-medium">
        {item.title} ·{' '}
        {item.state === 'PENDING'
          ? '待复核'
          : item.state === 'REJECTED'
            ? '已驳回'
            : '已批准重新生成'}
      </h4>
      <p className="bi-num text-xs text-muted">
        {item.owner} · {shortTime(item.createdAt)}
      </p>
      {item.issues.length > 0 && <p>{item.issues.join('；')}</p>}
      {item.body && (
        <details>
          <summary className="cursor-pointer">查看未通过的原文</summary>
          <p className="whitespace-pre-wrap break-words">{item.body}</p>
        </details>
      )}
      {item.state === 'PENDING' && item.canReview && (
        <div className="form-layout">
          <form aria-label={'复核' + item.title} onSubmit={(e) => e.preventDefault()}>
            <Field label="复核意见">
              {(id) => (
                <textarea
                  id={id}
                  value={note}
                  onChange={(e) => setNote(e.target.value)}
                  maxLength={500}
                  required
                  rows={2}
                />
              )}
            </Field>
            <div className="bi-inline-row">
              <Button
                size="sm"
                isDisabled={busy || !note.trim()}
                onPress={() => decide(true, note)}
              >
                批准并重新校验
              </Button>
              <Button
                size="sm"
                variant="secondary"
                isDisabled={busy || !note.trim()}
                onPress={() => decide(false, note)}
              >
                驳回
              </Button>
            </div>
          </form>
        </div>
      )}
      {item.note && (
        <p className="text-xs text-muted">
          {item.reviewer} · {item.decisionAt && shortTime(item.decisionAt)} · {item.note}
        </p>
      )}
    </section>
  )
}
