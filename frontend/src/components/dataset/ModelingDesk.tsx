import { Button } from '@heroui/react'
import { ChevronRight, Clock3, Plus, RefreshCw } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { api, ApiError } from '../../lib/api'
import type { Options } from '../../lib/dataset'
import { formatTime } from '../../lib/datasource'
import { planStates, running, type ModelingPlan } from '../../lib/modelingPlans'
import { PageHeader } from '../ui'
import { PlanSetup } from './PlanSetup'
import { PlanReview } from './PlanReview'
import '../../styles/modeling-plans.css'

interface Props {
  options: Options
  initialSource: string
  onBack: () => void
  onOpen: (key: string) => void
  onReconcile: () => void
}
type Job = () => Promise<ModelingPlan>

function unavailable(e: unknown) {
  return e instanceof ApiError && [401, 403, 404].includes(e.status)
}

export default function ModelingDesk({
  options,
  initialSource,
  onBack,
  onOpen,
  onReconcile,
}: Props) {
  const [plan, setPlan] = useState<ModelingPlan>()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [revision, refresh] = useState(0)
  const [recent, setRecent] = useState<ModelingPlan[]>([])
  const [recentError, setRecentError] = useState('')
  const pending = useRef(false)
  const poll = useRef<AbortController | null>(null)
  const status = plan?.state
  const current = plan?.id
  const sourceName = (key: string) => options.dataSources.find((s) => s.key === key)?.name ?? key

  useEffect(() => {
    const controller = new AbortController()
    api.modeling.recent(controller.signal).then(
      (list) => {
        if (!controller.signal.aborted) {
          setRecent(list)
          setRecentError('')
        }
      },
      (e: Error) => {
        if (!controller.signal.aborted) {
          setRecent([])
          setRecentError(e.message)
          if (unavailable(e)) setPlan(undefined)
        }
      },
    )
    return () => controller.abort()
  }, [revision, current, status])

  // 同一任务的读取串行执行。切换、取消和恢复时立即丢弃旧请求，避免旧进度覆盖新终态。
  useEffect(() => {
    if (!plan || busy || error || !running(plan.state)) return
    const controller = new AbortController()
    poll.current = controller
    const timer = window.setTimeout(() => {
      api.modeling.get(plan.id, controller.signal).then(
        (next) => {
          if (!controller.signal.aborted) setPlan(next)
        },
        (e: Error) => {
          if (controller.signal.aborted) return
          setError(e.message)
          if (unavailable(e)) {
            setPlan(undefined)
            setRecent([])
          }
        },
      )
    }, 1000)
    return () => {
      controller.abort()
      window.clearTimeout(timer)
    }
  }, [plan, busy, error])

  async function run(job: Job) {
    if (pending.current) return
    pending.current = true
    poll.current?.abort()
    setError('')
    setBusy(true)
    try {
      setPlan(await job())
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
      if (unavailable(e)) {
        setPlan(undefined)
        setRecent([])
      }
    } finally {
      setBusy(false)
      pending.current = false
      refresh((n) => n + 1)
    }
  }
  function open(id: string) {
    void run(() => api.modeling.get(id))
  }
  function reset() {
    poll.current?.abort()
    setPlan(undefined)
    setError('')
  }
  return (
    <>
      <PageHeader
        title="整库建模"
        backLabel="返回数据集"
        onBack={onBack}
        subtitle="从同一数据源识别业务表。每张主表独立建模，确认后只保存草稿。"
        actions={
          plan && (
            <Button size="sm" variant="outline" isDisabled={busy} onPress={reset}>
              <Plus size={15} aria-hidden="true" />
              新建分析
            </Button>
          )
        }
      />
      <div className="bi-plan-desk">
        <div className="bi-plan-main">
          {error && (
            <div className="bi-plan-error" role="alert">
              {error}{' '}
              {plan && (
                <button
                  type="button"
                  className="link"
                  disabled={busy}
                  onClick={() => open(plan.id)}
                >
                  刷新任务
                </button>
              )}
            </div>
          )}
          {busy && (
            <p role="status" className="bi-plan-note">
              正在提交请求，请稍候…
            </p>
          )}
          {plan ? (
            <PlanReview
              key={plan.id + ':' + plan.state + ':' + plan.signature}
              plan={plan}
              options={options}
              busy={busy || !!error}
              onOpen={onOpen}
              onReconcile={onReconcile}
              submit={(job) => void run(job)}
            />
          ) : (
            <PlanSetup
              options={options}
              initialSource={initialSource}
              busy={busy}
              start={(job) => void run(job)}
            />
          )}
        </div>
        <aside className="bi-plan-card bi-plan-history" aria-label="最近建模任务">
          <div className="bi-plan-row">
            <h3>
              <Clock3 size={15} aria-hidden="true" />
              最近任务
            </h3>
            <Button
              variant="ghost"
              size="sm"
              isIconOnly
              isDisabled={busy}
              aria-label="刷新最近任务"
              onPress={() => refresh((n) => n + 1)}
            >
              <RefreshCw size={14} aria-hidden="true" />
            </Button>
          </div>
          {recentError ? (
            <p role="alert" className="bi-plan-error">
              {recentError}
            </p>
          ) : recent.length === 0 ? (
            <p className="bi-plan-note">分析后可从这里继续查看最近的任务。</p>
          ) : (
            <ul>
              {recent.map((item) => (
                <li key={item.id}>
                  <button
                    type="button"
                    className="bi-plan-history-button"
                    aria-current={item.id === current ? 'true' : undefined}
                    disabled={busy}
                    onClick={() => open(item.id)}
                  >
                    <span>
                      <strong>{sourceName(item.dataSource)}</strong>
                      <span className="bi-plan-note bi-num">
                        {planStates[item.state]}
                        {item.state !== 'STALE' && ' · ' + item.tables.length + ' 张表'}
                      </span>
                      <span className="bi-plan-note bi-num">
                        {formatTime(item.createdAt)} · {item.id.slice(-6)}
                      </span>
                    </span>
                    <ChevronRight size={15} aria-hidden="true" />
                  </button>
                </li>
              ))}
            </ul>
          )}
        </aside>
      </div>
    </>
  )
}
