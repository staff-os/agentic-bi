import { Button, Card } from '@heroui/react'
import { Check, Sparkles, X } from 'lucide-react'
import { useCallback, useEffect, useState } from 'react'
import { api } from '../lib/api'
import {
  aliasStep,
  checkSummary,
  isAlias,
  mentioned,
  settlementStatus,
  sourceOf,
  type CheckCase,
  type CheckReport,
  type SettlementCard,
  type Word,
} from '../lib/settlement'
import { Field } from './Field'
import { EmptyState, StatusChip } from './ui'

const LINK =
  'link cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-accent hover:underline disabled:cursor-default disabled:text-muted'

const TONE = {
  PENDING: 'warning',
  VERIFYING: 'warning',
  ACTIVE: 'success',
  REJECTED: 'danger',
  REVOKED: 'default',
} as const

function Cases({ title, cases }: { title: string; cases: CheckCase[] }) {
  if (cases.length === 0) return null
  return (
    <div className="flex flex-col gap-1">
      <h4 className="m-0 text-xs font-semibold text-foreground">{title}</h4>
      <ul className="m-0 flex list-none flex-col gap-2 p-0">
        {cases.map((c) => (
          <li key={c.question} className="flex flex-col gap-0.5 text-xs text-muted">
            <strong className="font-medium text-foreground">{c.question}</strong>
            <span>现在：{c.before}</span>
            <span>生效后：{c.after}</span>
          </li>
        ))}
      </ul>
    </div>
  )
}

function CheckResult({ report }: { report: CheckReport }) {
  return (
    <section
      aria-label="检查结果"
      className="flex flex-col gap-2 rounded-xl border border-separator px-3 py-2 text-xs"
    >
      <p className="bi-num m-0 font-medium text-foreground">检查结果：{checkSummary(report)}</p>
      {(report.blockers.length > 0 || report.warnings.length > 0) && (
        <ul className="m-0 flex list-none flex-col gap-1 p-0">
          {report.blockers.map((b) => (
            <li key={b} className="text-danger">
              {b}
            </li>
          ))}
          {report.warnings.map((w) => (
            <li key={w} className="text-warning-soft-foreground">
              {w}
            </li>
          ))}
        </ul>
      )}
      <Cases title="会变错的问题" cases={report.broken} />
      <Cases title="理解会改变的问题" cases={report.changed} />
    </section>
  )
}

function CardItem({
  card: c,
  onChanged,
  onOpenMetric,
}: {
  card: SettlementCard
  onChanged: () => void
  onOpenMetric?: (key: string) => void
}) {
  const [note, setNote] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const act = async (action: 'check' | 'confirm' | 'reject') => {
    setBusy(true)
    setError(null)
    try {
      await api.cardAction(c.id, action, note)
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
      // 确认被拦下时，服务端也会更新检查结果。
      onChanged()
    }
  }

  const alias = isAlias(c)
  const step = aliasStep(c)
  const metric = c.proposal.metric
  const often = mentioned(c)
  return (
    <li className="card" aria-label={c.title}>
      <Card className="flex h-full flex-col justify-between gap-3 rounded-2xl border border-border bg-surface p-5 shadow-xs">
        <div className="flex flex-col gap-2">
          <div className="flex items-start justify-between gap-2">
            <h3 className="m-0 text-sm font-semibold text-foreground">{c.title}</h3>
            <StatusChip color={TONE[c.status]}>{settlementStatus(c.status)}</StatusChip>
          </div>
          <p className="m-0 text-xs text-muted">
            状态：<strong className="text-foreground">{settlementStatus(c.status)}</strong> · 提出人{' '}
            {c.proposedBy}
            {often && ` · ${often}`}
          </p>
          <p className="evidence m-0 rounded-xl bg-surface-secondary/60 px-3 py-2 text-xs leading-relaxed text-foreground">
            来源：{sourceOf(c)}
          </p>
          {c.status === 'PENDING' && !alias && (
            <p className="m-0 text-xs text-muted">
              确认后会在指标目录生成一份口径草稿，由你提交，再由另一位管理员评审。
            </p>
          )}
          {c.reviewedBy && (
            <p className="m-0 text-xs text-muted">
              处理人 {c.reviewedBy}
              {c.reviewNote && `：${c.reviewNote}`}
            </p>
          )}
          {c.status === 'PENDING' && c.check && <CheckResult report={c.check} />}
          {c.status === 'PENDING' && alias && step === 'explain' && (
            <Field label="确认理由">
              {(id) => (
                <textarea
                  id={id}
                  className="bi-input w-full"
                  rows={2}
                  maxLength={500}
                  value={note}
                  disabled={busy}
                  onChange={(e) => setNote(e.target.value)}
                />
              )}
            </Field>
          )}
          {error && (
            <p role="alert" className="m-0 text-xs text-danger">
              {error}
            </p>
          )}
        </div>
        <div className="flex flex-wrap items-center gap-2 pt-1">
          {c.status === 'PENDING' && (
            <>
              {alias && (
                <Button
                  type="button"
                  variant={step === 'check' ? 'primary' : 'secondary'}
                  size="sm"
                  isDisabled={busy}
                  onPress={() => void act('check')}
                >
                  {step === 'check' ? '检查影响' : '重新检查'}
                </Button>
              )}
              {(!alias || step === 'explain' || step === 'ready') && (
                <Button
                  type="button"
                  variant="primary"
                  size="sm"
                  className="gap-1"
                  isDisabled={busy || (alias && step === 'explain' && note.trim() === '')}
                  onPress={() => void act('confirm')}
                >
                  <Check className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>{alias ? '确认生效' : '转入指标评审'}</span>
                </Button>
              )}
              <Button
                type="button"
                variant="danger-soft"
                size="sm"
                className="gap-1"
                isDisabled={busy}
                onPress={() => void act('reject')}
              >
                <X className="h-3.5 w-3.5" aria-hidden="true" />
                <span>驳回</span>
              </Button>
            </>
          )}
          {c.status !== 'PENDING' && c.caliber && metric && onOpenMetric && (
            <Button
              type="button"
              variant="secondary"
              size="sm"
              onPress={() => onOpenMetric(metric)}
            >
              查看口径 {c.caliber}
            </Button>
          )}
        </div>
      </Card>
    </li>
  )
}

/** Words in use beyond the catalog's own names, which can be taken back. */
function WordsInUse({ words, onChanged }: { words: Word[]; onChanged: () => void }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const act = async (w: Word, action: 'revoke' | 'share') => {
    setBusy(true)
    setError(null)
    try {
      await api.cardAction(w.id, action)
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
      onChanged()
    }
  }
  if (words.length === 0) return null
  return (
    <div className="flex flex-col gap-2">
      <h4 className="m-0 text-[13px] font-semibold text-foreground">在用的业务用词</h4>
      {error && (
        <p role="alert" className="m-0 text-xs text-danger">
          {error}
        </p>
      )}
      <div className="bi-table-wrap">
        <table className="bi-table" aria-label="在用的业务用词">
          <thead>
            <tr>
              <th scope="col">用词</th>
              <th scope="col">含义</th>
              <th scope="col">范围</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            {words.map((w) => (
              <tr key={w.id}>
                <td className="text-xs font-medium text-foreground">{w.text}</td>
                <td className="text-xs text-muted">{w.meaning}</td>
                <td className="text-xs">{w.shared ? '所有租户' : '本租户'}</td>
                <td>
                  <span className="flex gap-3 whitespace-nowrap">
                    {w.shareable && (
                      <button
                        type="button"
                        className={LINK}
                        disabled={busy}
                        aria-label={`设为所有租户共用「${w.text}」`}
                        onClick={() => void act(w, 'share')}
                      >
                        设为共用
                      </button>
                    )}
                    {w.revocable ? (
                      <button
                        type="button"
                        className={LINK}
                        disabled={busy}
                        aria-label={`撤销「${w.text}」`}
                        onClick={() => void act(w, 'revoke')}
                      >
                        撤销
                      </button>
                    ) : (
                      <span className="text-xs text-muted">由平台管理员维护</span>
                    )}
                  </span>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  )
}

/** Proposals from conversations: words are checked and confirmed here, calibers move on to review. */
export function SettlementCards({
  onOpenMetric,
  onError,
}: {
  onOpenMetric?: (key: string) => void
  onError: (message: string) => void
}) {
  const [cards, setCards] = useState<SettlementCard[] | null>(null)
  const [words, setWords] = useState<Word[]>([])
  const load = useCallback(() => {
    api.cards().then(setCards, (e: Error) => onError(e.message))
    api.words().then(setWords, (e: Error) => onError(e.message))
  }, [onError])
  useEffect(load, [load])
  return (
    <section className="flex flex-col gap-3">
      <h3 className="m-0 flex items-center gap-2 text-base font-semibold tracking-tight text-foreground">
        <Sparkles className="h-4 w-4 text-accent" aria-hidden="true" />
        <span>对话沉淀卡片</span>
      </h3>
      {cards?.length === 0 && <EmptyState title="暂无待处理的沉淀卡片。" />}
      <ul className="cards m-0 grid list-none gap-3 p-0 md:grid-cols-2">
        {(cards ?? []).map((c) => (
          <CardItem key={c.id} card={c} onChanged={load} onOpenMetric={onOpenMetric} />
        ))}
      </ul>
      <WordsInUse words={words} onChanged={load} />
    </section>
  )
}
