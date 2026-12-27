import { Button } from '@heroui/react'
import { Check, RotateCcw, X } from 'lucide-react'
import { useState } from 'react'
import { api } from '../../lib/api'
import { replaySummary } from '../../lib/settlement'
import type { SettlementCard } from '../../lib/types'
import { ConfirmDialog } from '../ui'

export const cardStatus: Record<string, string> = {
  PENDING: '待确认',
  VERIFYING: '评审中',
  REVISED: '内容已修改，评审中',
  DRAFT: '已退回修改',
  ACTIVE: '已生效',
  REJECTED: '已驳回',
  ROLLED_BACK: '已回滚',
}

export function CardDetail({
  card: c,
  user,
  onChanged,
}: {
  card: SettlementCard
  user?: string
  onChanged: () => void
}) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [rollback, setRollback] = useState(false)
  async function act(action: Parameters<typeof api.cardAction>[1]) {
    setBusy(true)
    setError('')
    try {
      await api.cardAction(c.id, action)
      onChanged()
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <ul className="cards m-0 list-none p-0">
      <li className="card flex min-w-0 flex-col gap-4" aria-label={c.title}>
        <div className="flex flex-col gap-2">
          <div className="flex items-start justify-between gap-2">
            <h3 className="m-0 text-sm font-semibold text-foreground">{c.title}</h3>
          </div>
          <p className="m-0 text-xs text-muted">
            状态：
            <strong className="text-foreground">{cardStatus[c.status] ?? c.status}</strong> · 提出人{' '}
            {c.proposedBy}
          </p>
          <p className="evidence m-0 rounded-xl bg-surface-secondary/60 px-3 py-2 text-xs leading-relaxed text-foreground">
            来源：{c.evidence || '原会话已删除'}
          </p>
          {c.replay && <p className="bi-num m-0 text-xs text-muted">{replaySummary(c.replay)}</p>}
          {c.status === 'VERIFYING' && (
            <p className="m-0 text-xs text-muted">
              {c.confirmedBy === user
                ? '你已提交评审，需由另一位数据管理员批准后生效。'
                : `由 ${c.confirmedBy} 提交评审，批准后生效。`}
            </p>
          )}
          {c.status === 'REVISED' && (
            <p className="m-0 text-xs text-muted">
              待评审的口径与这张卡片的描述和回放结果不一致，请在「指标变更」中核对后处理。
            </p>
          )}
          {c.status === 'DRAFT' && (
            <p className="m-0 text-xs text-muted">
              评审未通过或已撤回，提交人 {c.confirmedBy} 可在指标详情中修改后重新提交。
            </p>
          )}
        </div>
        <div className="flex flex-wrap items-center gap-2 pt-1">
          {c.status === 'PENDING' && (
            <>
              <Button
                isDisabled={busy}
                type="button"
                variant="primary"
                size="sm"
                className="gap-1"
                onPress={() => void act('confirm')}
              >
                <Check className="h-3.5 w-3.5" aria-hidden="true" />
                <span>确认</span>
              </Button>
              <Button
                isDisabled={busy}
                type="button"
                variant="danger-soft"
                size="sm"
                className="gap-1"
                onPress={() => void act('reject')}
              >
                <X className="h-3.5 w-3.5" aria-hidden="true" />
                <span>驳回</span>
              </Button>
            </>
          )}
          {c.status === 'VERIFYING' && user && c.confirmedBy !== user && (
            <Button
              isDisabled={busy}
              type="button"
              variant="primary"
              size="sm"
              onPress={() => void act('activate')}
            >
              批准生效
            </Button>
          )}
          {c.status === 'ACTIVE' && c.type === 'METRIC_CALIBER' && (
            <Button
              isDisabled={busy}
              type="button"
              variant="secondary"
              size="sm"
              className="gap-1"
              aria-haspopup="dialog"
              onPress={() => setRollback(true)}
            >
              <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
              <span>回滚</span>
            </Button>
          )}
        </div>

        {rollback && c.status === 'ACTIVE' && c.type === 'METRIC_CALIBER' && (
          <ConfirmDialog
            title="回滚口径"
            name={c.title}
            description="此卡片生效的口径将撤销。问数、看板、订阅和告警将立即使用上一生效版本。"
            action="确认回滚"
            danger
            busy={busy}
            onClose={() => setRollback(false)}
            onConfirm={() => void act('rollback').then(() => setRollback(false))}
          />
        )}
        {error && (
          <p role="alert" className="text-danger">
            {error}
          </p>
        )}
      </li>
    </ul>
  )
}
