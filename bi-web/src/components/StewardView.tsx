import { useCallback, useEffect, useState } from 'react'
import { api } from '../lib/api'
import type { SettlementCard } from '../lib/types'

const STATUS: Record<string, string> = {
  PENDING: '待确认',
  VERIFYING: '回放验证中',
  ACTIVE: '已生效',
  REJECTED: '已驳回',
  ROLLED_BACK: '已回滚',
}

/** The data steward's queue of caliber and alias proposals from conversations. */
export function StewardView() {
  const [cards, setCards] = useState<SettlementCard[]>([])
  const [error, setError] = useState<string | null>(null)
  const load = useCallback(() => {
    api.cards().then(setCards, (e: Error) => setError(e.message))
  }, [])
  useEffect(load, [load])

  const act = async (id: string, action: 'confirm' | 'activate' | 'reject' | 'rollback') => {
    setError(null)
    try {
      await api.cardAction(id, action)
      load()
    } catch (e) {
      setError((e as Error).message)
    }
  }

  return (
    <main className="steward">
      <h2>口径治理</h2>
      {error && <p role="alert">{error}</p>}
      {cards.length === 0 && <p>暂无待处理的沉淀卡片。</p>}
      <ul className="cards">
        {cards.map((c) => (
          <li key={c.id} className="card" aria-label={c.title}>
            <h3>{c.title}</h3>
            <p>
              状态：<strong>{STATUS[c.status] ?? c.status}</strong> · 提出人 {c.proposedBy}
            </p>
            <p className="evidence">来源：{c.evidence}</p>
            {c.replay && <p>回放：最大变化 {(c.replay.maxAbsChange * 100).toFixed(2)}%</p>}
            {c.status === 'PENDING' && (
              <>
                <button type="button" onClick={() => void act(c.id, 'confirm')}>
                  确认
                </button>
                <button type="button" onClick={() => void act(c.id, 'reject')}>
                  驳回
                </button>
              </>
            )}
            {c.status === 'VERIFYING' && (
              <button type="button" onClick={() => void act(c.id, 'activate')}>
                发布生效
              </button>
            )}
            {c.status === 'ACTIVE' && (
              <button type="button" onClick={() => void act(c.id, 'rollback')}>
                回滚
              </button>
            )}
          </li>
        ))}
      </ul>
    </main>
  )
}
