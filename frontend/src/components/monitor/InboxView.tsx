import { Alert, Button, Spinner } from '@heroui/react'
import {
  Bell,
  BellRing,
  Check,
  CheckCheck,
  ChevronDown,
  Database,
  KeyRound,
  Mail,
  Newspaper,
  Settings2,
} from 'lucide-react'
import { useEffect, useId, useState } from 'react'
import { api } from '../../lib/api'
import type { Rating } from '../../lib/automation'
import {
  MESSAGE_KIND_LABEL,
  shortTime,
  type InboxMessage,
  type MessageAction,
  type MessageBlock,
  type MessageKind,
} from '../../lib/monitor'
import { AccessPanel } from '../permission/AccessPanel'
import { BiDialog, BiSelect, EmptyState, PageHeader } from '../ui'

/** The caller's messages from subscriptions, alerts and the platform. */
export function InboxView({
  revision,
  onAsk,
  onOpenDashboard,
  onOpenItem,
  onOpenIncident,
  onOpenDataset,
  onOpenDataSource,
  onOpenMetric,
  onReadChange,
}: {
  revision: number
  onAsk: (question: string) => void
  onOpenDashboard: (id: string) => void
  onOpenDataset: (key: string) => void
  onOpenDataSource: (key: string) => void
  onOpenMetric: (key: string) => void
  onOpenItem: (id: string) => void
  onOpenIncident: (id: string) => void
  /** 读状态保存成功后，同步刷新未读数和消息列表。 */
  onReadChange: () => void
}) {
  const [kind, setKind] = useState<MessageKind | ''>('')
  const [unreadOnly, setUnreadOnly] = useState(false)
  const [items, setItems] = useState<InboxMessage[] | null>(null)
  // 标记成功后立即移除已读项，服务端刷新时再补齐更早的未读消息。
  const messages = unreadOnly && items ? items.filter((m) => !m.readAt) : items
  const [error, setError] = useState<string | null>(null)
  /** 本人可以评价的自动分析，未列出的已过期 */
  const [ratings, setRatings] = useState<Record<string, Rating | null>>({})
  // 空字符串表示新申请，续期时预选消息指定的用户组。
  const [accessGroup, setAccessGroup] = useState<string | null>(null)

  useEffect(() => {
    // 切换筛选或收到新的刷新通知后，旧请求即使晚返回也不能覆盖当前列表。
    let active = true
    api.inbox.list(kind || undefined, unreadOnly).then(
      (result) => {
        if (!active) return
        setItems(result)
        setError(null)
      },
      (e: Error) => {
        if (active) setError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [kind, unreadOnly, revision])

  const rateable = (messages ?? []).some((m) =>
    m.body.actions.some((a) => a.kind === 'rate_analysis'),
  )
  useEffect(() => {
    if (!rateable) return
    let active = true
    api.monitor.analyses().then(
      (all) => {
        if (active) setRatings(Object.fromEntries(all.map((a) => [a.finding, a.rating ?? null])))
      },
      () => undefined,
    )
    return () => {
      active = false
    }
  }, [rateable, revision])

  const rate = async (finding: string, rating: Rating) => {
    try {
      await api.monitor.rate(finding, rating)
      setRatings((all) => ({ ...all, [finding]: rating }))
      setError(null)
    } catch (e) {
      setError((e as Error).message)
    }
  }

  const setRead = async (m: InboxMessage, read: boolean) => {
    if (Boolean(m.readAt) === read) return
    try {
      if (read) await api.inbox.read(m.id)
      else await api.inbox.markUnread(m.id)
      const at = read ? new Date().toISOString() : null
      setItems((all) => all?.map((x) => (x.id === m.id ? { ...x, readAt: at } : x)) ?? null)
      onReadChange()
    } catch (e) {
      setError((e as Error).message)
    }
  }

  const readAll = async () => {
    try {
      await api.inbox.readAll()
      const at = new Date().toISOString()
      setItems((all) => all?.map((x) => (x.readAt ? x : { ...x, readAt: at })) ?? null)
      onReadChange()
    } catch (e) {
      setError((e as Error).message)
    }
  }

  const follow = (m: InboxMessage, a: MessageAction) => {
    void setRead(m, true)
    if (a.kind === 'ask') onAsk(a.target)
    else if (a.kind === 'open_dashboard') onOpenDashboard(a.target)
    else if (a.kind === 'open_incident') onOpenIncident(a.target)
    else if (a.kind === 'open_dataset') onOpenDataset(a.target)
    else if (a.kind === 'open_datasource') onOpenDataSource(a.target)
    else if (a.kind === 'open_metric') onOpenMetric(a.target)
    else if (a.kind === 'renew_access') setAccessGroup(a.target)
    else onOpenItem(a.target)
  }

  const hasUnread = messages?.some((m) => !m.readAt)

  const changeFilter = (nextKind: MessageKind | '', nextUnreadOnly: boolean) => {
    setItems(null)
    setError(null)
    setKind(nextKind)
    setUnreadOnly(nextUnreadOnly)
  }

  return (
    <section className="inbox flex w-full min-w-0 flex-col" aria-label="消息">
      <PageHeader
        title="消息"
        className="max-sm:[&>div:first-child]:basis-full max-sm:[&>.actions]:w-full"
        badges={
          <>
            <BiSelect
              size="sm"
              aria-label="消息类型"
              value={kind}
              onChange={(e) => changeFilter(e.target.value as MessageKind | '', unreadOnly)}
            >
              <option value="">全部类型</option>
              {(Object.keys(MESSAGE_KIND_LABEL) as MessageKind[]).map((k) => (
                <option key={k} value={k}>
                  {MESSAGE_KIND_LABEL[k]}
                </option>
              ))}
            </BiSelect>
            <label className="bi-choice min-h-8">
              <input
                type="checkbox"
                checked={unreadOnly}
                onChange={(e) => changeFilter(kind, e.target.checked)}
              />
              只看未读
            </label>
          </>
        }
        actions={
          <div className="head-actions flex flex-wrap items-center gap-2 max-sm:w-full max-sm:justify-between">
            <Button
              type="button"
              variant="ghost"
              size="sm"
              className="gap-1.5 text-muted max-sm:px-1"
              onPress={() => setAccessGroup('')}
            >
              <KeyRound className="size-3.5" aria-hidden="true" />
              申请部门权限
            </Button>
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="gap-1.5"
              isDisabled={!hasUnread}
              onPress={() => void readAll()}
            >
              <CheckCheck className="h-3.5 w-3.5" aria-hidden="true" />
              <span>全部标为已读</span>
            </Button>
          </div>
        }
      />

      {accessGroup !== null && (
        <BiDialog title="申请部门权限" onClose={() => setAccessGroup(null)}>
          <AccessPanel preset={accessGroup} />
        </BiDialog>
      )}
      {error && (
        <Alert status="danger" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {messages === null && !error && (
        <p role="status" className="flex items-center gap-2 py-8 text-sm text-muted">
          <Spinner size="sm" />
          <span>加载中…</span>
        </p>
      )}
      {messages && messages.length === 0 && (
        <EmptyState
          icon={<Bell className="h-5 w-5" aria-hidden="true" />}
          title={unreadOnly ? '暂无未读消息' : '没有消息。'}
          description={
            unreadOnly
              ? '取消「只看未读」可查看已读消息。'
              : '订阅看板或设置告警后，推送会出现在这里；消息保留 90 天。'
          }
        />
      )}

      {messages && messages.length > 0 && (
        <ul className="messages m-0 list-none divide-y divide-separator rounded-xl border border-separator bg-surface p-0">
          {messages.map((m) => (
            <li key={m.id}>
              <Message
                message={m}
                ratings={ratings}
                onRate={rate}
                onFollow={(action) => follow(m, action)}
                onReadChange={() => setRead(m, !m.readAt)}
              />
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

const MESSAGE_ICONS = { SUBSCRIPTION: Newspaper, ALERT: BellRing, SYSTEM: Settings2 }
const SCROLLABLE = { role: 'group', 'aria-label': '消息明细，可滚动', tabIndex: 0 }

function Message({
  message: m,
  ratings,
  onRate,
  onFollow,
  onReadChange,
}: {
  message: InboxMessage
  ratings: Record<string, Rating | null>
  onRate: (finding: string, rating: Rating) => void
  onFollow: (action: MessageAction) => void
  onReadChange: () => Promise<void>
}) {
  const [expanded, setExpanded] = useState(false)
  const [saving, setSaving] = useState(false)
  const ReadIcon = m.readAt ? Mail : Check
  const detailId = useId()
  const prefix = /^【([^】]+)】(?=.)/.exec(m.title)
  const category = prefix?.[1] ?? MESSAGE_KIND_LABEL[m.kind]
  const Icon =
    category === '数据源' ? Database : category === '权限' ? KeyRound : MESSAGE_ICONS[m.kind]
  const { blocks, actions } = m.body
  const metricNotice = m.kind === 'SYSTEM' && actions.some((a) => a.kind === 'open_metric')
  // 表格和长通知的补充信息按需展开，告警条件和分析结论始终可见。
  const summary: MessageBlock[] = []
  const details: MessageBlock[] = []
  for (const block of blocks) {
    if (m.kind === 'SUBSCRIPTION' && (block.type === 'table' || summary.length >= 3)) {
      details.push(block)
    } else if (m.kind === 'SYSTEM' && block.title !== '原因') {
      // 指标变更优先展示评审意见，较长的新旧口径留在明细中。
      const fold = metricNotice ? block.type === 'note' : summary.length >= 2
      if (fold) details.push(block)
      else summary.push(block)
    } else {
      summary.push(block)
    }
  }
  const links = actions.filter((a) => a.kind !== 'rate_analysis')
  const detailLabel =
    details.length === 1 && details[0]?.type === 'table' && details[0].title
      ? details[0].title
      : '查看详情'

  return (
    <article
      aria-label={m.title}
      className={`message ${m.readAt ? '' : 'unread'} grid min-w-0 grid-cols-[minmax(0,1fr)_auto] items-center gap-x-2 gap-y-1.5 px-3 py-3 [overflow-wrap:anywhere] md:grid-cols-[7rem_minmax(0,1fr)_auto] md:gap-x-3 md:px-5 md:py-4`}
    >
      <div className="flex items-center gap-1.5 text-xs font-medium text-muted md:gap-2">
        <span
          role="img"
          className={`dot size-1.5 shrink-0 rounded-full ${m.readAt ? 'bg-surface-tertiary' : 'bg-(--bi-teal)'}`}
          aria-label={m.readAt ? '已读' : '未读'}
        />
        <Icon className="size-4 shrink-0 max-[350px]:hidden" aria-hidden="true" />
        {category}
      </div>
      <h3
        className={`message-head col-span-full row-start-2 m-0 min-w-0 text-sm md:col-span-1 md:col-start-2 md:row-start-1 ${m.readAt ? 'font-medium text-muted' : 'font-semibold text-foreground'}`}
      >
        {m.title.slice(prefix?.[0].length ?? 0)}
      </h3>
      <div className="col-start-2 row-start-1 flex min-h-9 items-center gap-2 md:col-start-3 md:min-h-6 md:gap-4">
        <Button
          type="button"
          variant="ghost"
          size="sm"
          className="link gap-1 px-1 text-xs text-muted md:h-6 md:min-h-6"
          isPending={saving}
          onPress={() => {
            setSaving(true)
            void onReadChange().finally(() => setSaving(false))
          }}
        >
          <ReadIcon className="size-3.5" aria-hidden="true" />
          {m.readAt ? '标为未读' : '标为已读'}
        </Button>
        <time dateTime={m.createdAt} className="bi-num text-xs whitespace-nowrap text-muted">
          {shortTime(m.createdAt)}
        </time>
      </div>
      <div className="col-span-full flex min-w-0 flex-col gap-2 empty:hidden md:col-start-2">
        {summary.length > 0 && (
          <div className="flex flex-wrap gap-x-8 gap-y-1">
            {summary.map((b, i) => (
              <Block key={i} block={b} />
            ))}
          </div>
        )}
        {actions
          .filter((a) => a.kind === 'rate_analysis' && a.target in ratings)
          .map((a) => (
            <AnalysisRating
              key={a.target}
              value={ratings[a.target] ?? null}
              onRate={(rating) => onRate(a.target, rating)}
            />
          ))}
        {(details.length > 0 || links.length > 0) && (
          <div className="row-actions flex flex-wrap items-center gap-2">
            {links.map((a) => (
              <Button
                type="button"
                key={a.kind + a.target}
                variant={a.kind === 'ask' ? 'primary' : 'secondary'}
                size="sm"
                className={a.kind === 'ask' ? 'primary' : undefined}
                onPress={() => onFollow(a)}
              >
                {a.label}
              </Button>
            ))}
            {details.length > 0 && (
              <Button
                type="button"
                variant="ghost"
                size="sm"
                aria-expanded={expanded}
                aria-controls={detailId}
                className="h-auto min-h-8 max-w-full gap-1 py-1 text-xs whitespace-normal text-muted"
                onPress={() => setExpanded(!expanded)}
              >
                {expanded ? '收起详情' : detailLabel}
                <ChevronDown
                  className={`size-3.5 shrink-0 ${expanded ? 'rotate-180' : ''}`}
                  aria-hidden="true"
                />
              </Button>
            )}
          </div>
        )}
        {details.length > 0 && (
          <div
            id={detailId}
            hidden={!expanded}
            className="flex flex-wrap gap-x-8 gap-y-2 border-t border-separator pt-3"
          >
            {expanded && details.map((b, i) => <Block key={i} block={b} />)}
          </div>
        )}
      </div>
    </article>
  )
}

/** 收件人评价自动分析的结论，可以改选。 */
function AnalysisRating({ value, onRate }: { value: Rating | null; onRate: (r: Rating) => void }) {
  const options: [Rating, string][] = [
    ['ACCURATE', '准确'],
    ['INACCURATE', '不准确'],
  ]
  return (
    <div
      role="group"
      aria-label="评价自动分析"
      className="flex flex-wrap items-center gap-2 text-xs text-muted"
    >
      <span>{value ? '已记录你的评价：' : '自动分析的结论准确吗？'}</span>
      {options.map(([key, label]) => (
        <Button
          key={key}
          type="button"
          size="sm"
          variant={value === key ? 'primary' : 'secondary'}
          aria-pressed={value === key}
          onPress={() => onRate(key)}
        >
          {label}
        </Button>
      ))}
    </div>
  )
}

function Block({ block }: { block: MessageBlock }) {
  if (block.type === 'table') {
    return (
      <div className="message-block flex w-full min-w-0 flex-col gap-1.5">
        <p className="block-title m-0 text-xs font-semibold text-foreground">{block.title}</p>
        <div className="bi-table-wrap bi-inbox-table" {...SCROLLABLE}>
          <table className="grid compact" aria-label={block.title}>
            <thead>
              <tr>
                {(block.columns ?? []).map((c) => (
                  <th scope="col" key={c}>
                    {c}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {(block.rows ?? []).map((r, i) => (
                <tr key={i}>
                  {r.map((cell, j) => (
                    <td key={j} className="bi-num text-xs">
                      {cell}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    )
  }
  if (block.type === 'kpi') {
    return (
      <p className="message-block kpi m-0 flex min-w-0 flex-wrap items-baseline gap-x-2">
        <span className="block-title text-xs text-muted">{block.title}</span>
        <strong className="bi-num text-[15px] font-semibold text-foreground">{block.text}</strong>
      </p>
    )
  }
  return (
    <p className={`message-block ${block.type} m-0 w-full text-[13px] leading-relaxed text-muted`}>
      {block.title && (
        <span className="block-title font-medium text-foreground">{block.title}</span>
      )}
      {block.title && block.text ? '：' : ''}
      <span>{block.text}</span>
    </p>
  )
}
