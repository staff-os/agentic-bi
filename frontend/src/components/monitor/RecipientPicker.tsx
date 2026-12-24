import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  commonRoutes,
  enterpriseChannels,
  MAX_RECIPIENTS,
  addRecipient,
  removeRecipient,
  type ChannelKey,
  type Recipient,
} from '../../lib/monitor'

/** Recipients as removable chips plus a picker of people in the user directory. */
export function RecipientPicker({
  onRoutes,
  me,
  value,
  channels,
  onChange,
}: {
  onRoutes: (people: Recipient[]) => void
  me: string
  value: string[]
  channels: ChannelKey[]
  onChange: (next: string[]) => void
}) {
  const [people, setPeople] = useState<Recipient[]>([])
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    api.monitor.recipients().then(
      (p) => {
        setPeople(p)
        onRoutes(p)
      },
      (e: Error) => setError(e.message),
    )
  }, [onRoutes])
  const byId = new Map(people.map((p) => [p.user, p]))
  const label = (u: string) => {
    const name = byId.get(u)?.name
    const who = u === me ? `我（${u}）` : name ? `${name}（${u}）` : u
    return who
  }
  const choices = people.filter((p) => !value.includes(p.user))
  const noMail = channels.includes('email')
    ? value.filter((u) => byId.has(u) && !byId.get(u)?.email)
    : []
  return (
    <div className="recipients">
      <div className="chips">
        <div className="chips" role="list" aria-label="收件人">
          {value.map((u) => (
            <span className="chip" role="listitem" key={u}>
              {label(u)}
              <button
                type="button"
                aria-label={`移除收件人 ${u}`}
                onClick={() => onChange(removeRecipient(value, u))}
              >
                ✕
              </button>
            </span>
          ))}
        </div>
        <select
          aria-label="添加收件人"
          value=""
          disabled={choices.length === 0 || value.length >= MAX_RECIPIENTS}
          onChange={(e) => {
            if (e.target.value) onChange(addRecipient(value, e.target.value))
          }}
        >
          <option value="">+ 添加收件人</option>
          {choices.map((p) => (
            <option key={p.user} value={p.user}>
              {p.name}（{p.user}）{p.email ? '' : ' · 无邮箱'}
            </option>
          ))}
        </select>
      </div>
      {error && <p className="error">{error}</p>}
      {noMail.length > 0 && (
        <p className="muted small">{noMail.join('、')} 没有邮箱，只会收到消息中心通知。</p>
      )}
      <p className="muted small">只能选择近 30 天登录过平台的同租户用户。</p>
    </div>
  )
}

/** The channel checkboxes; weekly reports have no inbox message. */
export function ChannelChoice({
  people,
  recipients,
  value,
  inbox = true,
  onChange,
}: {
  people: Recipient[]
  recipients: string[]
  value: ChannelKey[]
  inbox?: boolean
  onChange: (next: ChannelKey[]) => void
}) {
  const available = commonRoutes(recipients, people)
  const toggle = (c: ChannelKey) =>
    onChange(value.includes(c) ? value.filter((x) => x !== c) : [...value, c])
  return (
    <div className="bi-choice-group flex-wrap">
      {inbox && (
        <label className="bi-choice">
          <input
            type="checkbox"
            checked={value.includes('inbox')}
            onChange={() => toggle('inbox')}
          />
          消息中心
        </label>
      )}
      <label className="bi-choice">
        <input type="checkbox" checked={value.includes('email')} onChange={() => toggle('email')} />
        邮件
      </label>
      {(Object.keys(enterpriseChannels) as (keyof typeof enterpriseChannels)[]).map((k) => (
        <label key={k} className="bi-choice">
          <input
            type="checkbox"
            checked={value.includes(k)}
            disabled={!available.includes(k) && !value.includes(k)}
            onChange={() => toggle(k)}
          />
          {enterpriseChannels[k]}
        </label>
      ))}
      <span className="muted small">仅可选择全部收件人均已绑定的企业渠道。</span>
    </div>
  )
}
