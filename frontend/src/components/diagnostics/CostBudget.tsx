import { Button } from '@heroui/react'
import { useEffect, useState } from 'react'
import {
  amount,
  readBudget,
  setBudget,
  budgetStatus,
  blockedReason,
  type BudgetSummary,
  type BudgetPolicy,
} from '../../lib/costBudget'
import {
  diagnosticsCacheSession,
  getDiagnosticsCache,
  setDiagnosticsCache,
} from '../../lib/diagnosticsCache'
import { Field } from '../Field'
import { BiDialog } from '../ui'

function BudgetForm({
  policy,
  onClose,
  onSave,
}: {
  policy: BudgetPolicy
  onClose: () => void
  onSave: (s: BudgetSummary) => void
}) {
  const [busy, pending] = useState(false)
  const [error, fail] = useState('')
  const [enabled, toggle] = useState(policy.enabled)
  const [allow, setAllow] = useState(policy.allowRules)
  const fields = [
    ['monthlyLimit', '每月上限（元）', 0.000001, 999999999, 0.000001],
    ['warnPercent', '预警比例（%）', 1, 100, 1],
    ['inputLimit', '单次输入上限', 1, 2000000, 1],
    ['outputLimit', '单次输出上限', 1, 1000000, 1],
  ] as const
  return (
    <BiDialog
      title="调整预算"
      subtitle="变更立即生效，已结算和已预留的金额不会清零。"
      busy={busy}
      onClose={onClose}
      action={{ label: '保存预算', form: 'bi-budget-form', error }}
    >
      <form
        id="bi-budget-form"
        className="text-sm"
        onSubmit={(e) => {
          e.preventDefault()
          if (busy) return
          const data = new FormData(e.currentTarget)
          const draft: BudgetPolicy = { ...policy, enabled, allowRules: enabled && allow }
          for (const [key] of fields) draft[key] = Number(data.get(key))
          pending(true)
          fail('')
          void setBudget(draft).then(onSave, (err: unknown) => {
            fail(err instanceof Error ? err.message : '保存失败，请刷新重试')
            pending(false)
          })
        }}
      >
        <fieldset disabled={busy} className="min-w-0">
          <legend className="mb-3 font-semibold">当月额度和单次 Token 上限</legend>
          <div className="bi-choice-group mb-4">
            <label className="bi-choice">
              <input type="checkbox" checked={enabled} onChange={(e) => toggle(e.target.checked)} />
              启用月度预算
            </label>
          </div>
          <div className="bi-form-grid-2">
            {fields.map(([key, label, min, max, step]) => (
              <Field label={label} key={key}>
                {(id) => (
                  <input
                    id={id}
                    name={key}
                    type="number"
                    className="bi-num"
                    min={min}
                    max={max}
                    step={step}
                    required
                    defaultValue={policy[key]}
                  />
                )}
              </Field>
            ))}
          </div>
          <p className="mt-2 text-xs leading-5 text-muted">
            每次调用前按两个上限和该模型版本单价预留。请先到「模型运行」设置单价，单次预留高于剩余额度时不发送请求。
          </p>
          <div className="bi-choice-group mt-4">
            <label className="bi-choice">
              <input
                type="checkbox"
                checked={allow && enabled}
                disabled={!enabled}
                onChange={(e) => setAllow(e.target.checked)}
              />
              预算不足时允许规则解析
            </label>
          </div>
          <p className="mb-0 mt-2 text-xs leading-5 text-muted">
            勾选后，遇到额度不足、缺价或用量不明等预算保护，问数可回退本地规则。仍按原权限和条件检查，无法确定时需要澄清。
          </p>
          {!enabled && policy.enabled && (
            <p className="text-sm text-danger">
              关闭后，后续调用不再受此预算限制，关闭期间的用量不补记。
            </p>
          )}
        </fieldset>
      </form>
    </BiDialog>
  )
}

function Summary({ data, save }: { data: BudgetSummary; save: (s: BudgetSummary) => void }) {
  const [open, show] = useState(false)
  const p = data.policy
  const kpis = [
    ['每月上限', p.enabled ? amount(p.monthlyLimit) : '未启用'],
    ['已结算估价', amount(data.spent)],
    ['预留中', amount(data.reserved)],
    ['可用余额', p.enabled ? amount(data.remaining) : '—'],
  ]
  const items = [
    ['预算版本', 'v' + p.revision],
    ['预警线', p.warnPercent + '%'],
    ['单次输入上限', p.inputLimit + ' Token'],
    ['单次输出上限', p.outputLimit + ' Token'],
    ['已结算', data.settled + ' 次'],
    ['在途', data.inFlight + ' 次'],
    ['待核实', data.unknown + ' 次'],
    ['已拦截', data.blocked + ' 次'],
  ]
  const status = budgetStatus(data.status)
  const warning = p.enabled && data.status !== 'NORMAL'
  return (
    <section aria-label="模型成本预算" className="flex min-w-0 flex-col gap-4 text-sm">
      <div className="rounded-xl border border-separator bg-surface p-4">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
          <div>
            <h3 className="m-0 text-sm font-semibold">模型成本预算</h3>
            <p className="bi-num m-0 mt-1 text-xs text-muted">
              {data.period} · 北京时间自然月 · 不随页面统计时段变化
            </p>
          </div>
          <Button variant="secondary" size="sm" onPress={() => show(true)}>
            调整预算
          </Button>
        </div>
        <dl className="m-0 grid grid-cols-2 gap-4 lg:grid-cols-4">
          {kpis.map(([k, v]) => (
            <div key={k} className="min-w-0">
              <dt className="text-xs text-muted">{k}</dt>
              <dd className="bi-num m-0 mt-1 wrap-anywhere text-xl font-semibold">{v}</dd>
            </div>
          ))}
        </dl>
        <div className="mt-4 flex flex-wrap items-center gap-x-5 gap-y-2 border-t border-separator pt-3 text-xs">
          <strong role="status" className={warning ? 'text-danger' : 'text-foreground'}>
            {status}
          </strong>
          <span>{p.enabled && p.allowRules ? '允许回退本地规则' : '未授权预算回退'}</span>
          <span>本月最近一次拦截 · {blockedReason(data.lastBlock)}</span>
        </div>
        {data.unknown > 0 && (
          <p className="mb-0 text-xs text-danger">
            供应商未返回完整用量或超过单次约定。未知用量保留原预留，本月预算启用时暂停后续调用。
          </p>
        )}
      </div>
      <div className="rounded-xl border border-separator bg-surface p-4">
        <h3 className="m-0 text-sm font-semibold">预算执行</h3>
        <dl className="m-0 mt-4 grid grid-cols-2 gap-4 lg:grid-cols-4">
          {items.map(([k, v]) => (
            <div key={k}>
              <dt className="text-xs text-muted">{k}</dt>
              <dd className="bi-num m-0 mt-1">{v}</dd>
            </div>
          ))}
        </dl>
        <div className="mt-4 space-y-1 border-t border-separator pt-3 text-xs leading-5 text-muted">
          <p className="m-0">
            仅统计启用期间的问数、归因、意图识别、单表推理与向量调用。连接测试不计入。每次重试和备用调用单独预留，会话删除不撤销已发生费用。
          </p>
          <p className="m-0">
            单次输入按请求字节数加安全余量做准入检查，向量仅预留输入。使用调用时的价格和供应商上报的分项用量结算，实际费用以供应商账单为准。
          </p>
        </div>
      </div>
      {open && (
        <BudgetForm
          policy={p}
          onClose={() => show(false)}
          onSave={(s) => {
            show(false)
            save(s)
          }}
        />
      )}
    </section>
  )
}

function BudgetPanel() {
  const cacheKey = 'budget'
  const [data, set] = useState<BudgetSummary | undefined>(() =>
    getDiagnosticsCache<BudgetSummary>(cacheKey),
  )
  const [error, failed] = useState(false)
  useEffect(() => {
    const request = new AbortController()
    const epoch = diagnosticsCacheSession()
    void readBudget(request.signal).then(
      (s) => {
        if (!request.signal.aborted) {
          setDiagnosticsCache(cacheKey, s, epoch)
          set(s)
        }
      },
      () => {
        if (!request.signal.aborted) failed(true)
      },
    )
    return () => request.abort()
  }, [])
  if (error)
    return (
      <p role="alert" className="text-sm text-danger">
        无法读取模型成本预算，请刷新重试。
      </p>
    )
  if (!data)
    return (
      <span role="status" className="text-xs text-muted">
        正在核对预算…
      </span>
    )
  return (
    <Summary
      data={data}
      save={(next) => {
        setDiagnosticsCache(cacheKey, next)
        set(next)
      }}
    />
  )
}

export function CostBudget({ revision }: { revision: number }) {
  return <BudgetPanel key={revision} />
}
