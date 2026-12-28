import { Button } from '@heroui/react'
import { Activity, Copy, RefreshCw } from 'lucide-react'
import { useEffect, useState } from 'react'
import { ApiError, lookupDiagnostic } from '../../lib/api'
import { diagnosticUi, validId, type OperationSummary } from '../../lib/diagnostics'
import { BiDialog } from '../ui'

export const labels: Record<string, string> = {
  ASK: '问数',
  CONFIRM: '确认计划',
  REANALYZE: '重新分析',
  EDIT: '调整计划',
  RUNNING: '处理中',
  COMPLETED: '已完成',
  FAILED: '失败',
  STOPPED: '已停止',
  REJECTED: '未接收',
  TIMEOUT: '已超时',
  DIALOGUE: '对话回复',
  DATA: '已返回数据',
  REPORT: '已生成报告',
  CLARIFICATION: '需要澄清',
  CONFIRMATION: '等待确认计划',
  OUT_OF_SCOPE: '超出范围',
  QUALITY_HELD: '因数据质量暂停',
  REVIEW_BLOCKED: '审查未通过',
  EMPTY: '无数据',
  SAVED: '已保存',
  SENT: '已推送，等待页面确认',
  RECEIVED: '浏览器已接收',
  RENDERED: '页面已显示',
  ROUTE: '识别意图',
  BIND: '匹配业务口径',
  MODEL: '调用模型',
  PLAN: '分析计划',
  NODE: '执行分析步骤',
  REVIEW: '核验结论',
  COMPILE: '编译查询',
  CACHE: '查找缓存',
  SHARE: '登记结果访问权',
  CONNECT: '获取连接',
  EXECUTE: '数据库执行',
  STORE: '暂存结果',
  QUALITY: '核对数据质量',
  VALUES: '核对可选值',
  PERSIST: '保存事件',
  DISPATCH: '派发任务',
  HIT: '已命中',
  MISS: '未命中',
  BYPASS: '已绕过',
  ONLY_MISS: '仅查缓存，未命中',
  UNAVAILABLE: '不可用',
  MISSING_TERMINAL: '未收到结束事件',
  NODE_FAILED: '分析步骤失败',
  QUERY_TIMEOUT: '查询超时',
  MODEL_TIMEOUT: '模型响应超时',
  CONFLICT: '请求冲突',
  RATE_LIMITED: '超过访问频率限制',
  PERMISSION_DENIED: '权限不足',
  INTERNAL: '内部处理异常',
  INVALID_QUERY: '查询条件无效',
  INVALID_REQUEST: '请求无效',
  NOT_FOUND: '未找到对象',
  RESULT_TOO_LARGE: '结果超出限制',
}

function Code({ id }: { id: string }) {
  const [notice, setNotice] = useState('')
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(id)
      setNotice('已复制')
    } catch {
      setNotice('请选中编号手动复制')
    }
  }
  return (
    <div className="flex flex-wrap items-center gap-2 text-xs text-muted">
      <span>诊断编号</span>
      <code aria-label="诊断编号" className="mono select-all wrap-anywhere text-foreground">
        {id}
      </code>
      <Button
        size="sm"
        isIconOnly
        variant="ghost"
        aria-label="复制诊断编号"
        onPress={() => void copy()}
      >
        <Copy className="size-3.5" aria-hidden="true" />
      </Button>
      <span role="status">{notice}</span>
    </div>
  )
}

function Summary({ data }: { data: OperationSummary }) {
  const {
    status,
    outcome,
    delivery,
    entry,
    reason,
    startedAt,
    elapsedMs,
    stages,
    firstMs,
    renderMs,
    cache,
    mode,
    fallback,
    late,
  } = data
  const facts = [
    ['处理状态', labels[status] ?? '未知'],
    ['业务结果', labels[outcome] ?? '尚未确认'],
    ['页面交付', delivery === 'FAILED' ? '页面显示失败' : (labels[delivery] ?? '尚未确认')],
  ]
  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-baseline gap-x-3 gap-y-1">
        <strong>{labels[entry] ?? '处理记录'}</strong>
        <time dateTime={startedAt} className="bi-num text-xs text-muted">
          {new Date(startedAt).toLocaleString()}
        </time>
        <span className="ml-auto text-xs text-muted">
          服务端耗时 <b className="bi-num text-foreground">{elapsedMs} ms</b>
        </span>
      </div>
      <dl className="m-0 grid grid-cols-1 gap-3 rounded-lg bg-surface-secondary p-3 sm:grid-cols-3">
        {facts.map(([label, value]) => (
          <div key={label}>
            <dt className="text-xs text-muted">{label}</dt>
            <dd className="m-0 mt-1 font-medium">{value}</dd>
          </div>
        ))}
      </dl>
      {data.traceId && /^[0-9a-f]{32}$/.test(data.traceId) && (
        <div className="flex flex-wrap items-center gap-2 text-xs text-muted">
          <span>追踪编号</span>
          <code className="mono select-all break-all text-foreground">{data.traceId}</code>
          <span>{data.sampled ? '已采样，接收情况以采集器为准' : '未采样，保留本地摘要'}</span>
        </div>
      )}
      {(reason || fallback || late || cache || mode) && (
        <div className="flex flex-wrap gap-3 text-xs text-muted">
          {reason && <span>原因 · {labels[reason] ?? reason}</span>}
          {mode && <span>{mode === 'recovery' ? '断线恢复' : '实时交付'}</span>}
          {cache && <span>缓存 · {labels[cache] ?? '未知'}</span>}
          {fallback && <span>已回退</span>}
          {late && reason !== 'MISSING_TERMINAL' && <span>超时后收到结果</span>}
        </div>
      )}
      <section aria-label="阶段耗时">
        <h4 className="m-0 text-[13px] font-semibold">处理阶段</h4>
        {stages.length > 1 && (
          <p className="mt-1 mb-0 text-xs text-muted">阶段可能并行或嵌套，各项耗时不能直接相加。</p>
        )}
        {stages.length === 0 ? (
          <p className="text-xs text-muted">暂无阶段记录</p>
        ) : (
          <ol className="mt-3 mb-0 ml-1 list-none border-l border-separator pl-4">
            {stages.map(({ stage, elapsedMs, done, failed }, index) => (
              <li
                key={index}
                className="relative flex flex-wrap items-center gap-2 pb-2.5 text-[13px] last:pb-0"
              >
                <span
                  aria-hidden="true"
                  className={`absolute top-2 -left-[19.5px] size-1.5 rounded-full ${done ? 'bg-muted' : 'bg-foreground'}`}
                />
                <span>{labels[stage] ?? '其他阶段'}</span>
                {failed && <span className="text-xs text-danger">失败</span>}
                {!failed && !done && (
                  <span className="text-xs text-muted">
                    {status === 'RUNNING' ? '进行中' : '未完成'}
                  </span>
                )}
                <span className="bi-num ml-auto text-xs text-muted">{elapsedMs} ms</span>
              </li>
            ))}
          </ol>
        )}
      </section>
      {(firstMs != null || renderMs != null) && (
        <p className="m-0 flex flex-wrap gap-4 border-t border-separator pt-3 text-xs text-muted">
          {firstMs != null && (
            <span>
              提交到首屏 <b className="bi-num text-foreground">{firstMs} ms</b>
            </span>
          )}
          {renderMs != null && (
            <span>
              提交到完整显示 <b className="bi-num text-foreground">{renderMs} ms</b>
            </span>
          )}
        </p>
      )}
    </div>
  )
}

// 每次查询独立挂载。换编号、重试或关闭弹窗时，旧请求不能覆盖新结果。
function Result({ id }: { id: string }) {
  const [data, setData] = useState<OperationSummary>()
  const [error, setError] = useState('')
  useEffect(() => {
    const abort = new AbortController()
    void lookupDiagnostic(id, abort.signal).then(
      (summary) => {
        if (abort.signal.aborted) return
        if (summary?.operationId !== id) {
          setError('未能核对返回的诊断编号，请刷新重试。')
          return
        }
        setData(summary)
      },
      (err) => {
        if (abort.signal.aborted) return
        setError(
          err instanceof ApiError && [403, 404].includes(err.status)
            ? '没有可查看的记录。请核对编号、有效期和权限。'
            : '暂时无法加载处理过程，请刷新重试。',
        )
      },
    )
    return () => abort.abort()
  }, [id])
  if (error)
    return (
      <p className="m-0 text-sm text-danger" role="alert">
        {error}
      </p>
    )
  return data ? (
    <Summary data={data} />
  ) : (
    <span role="status" className="text-xs text-muted">
      正在加载处理过程…
    </span>
  )
}

export function RecordView({ id }: { id: string }) {
  const [revision, setRevision] = useState(0)
  return (
    <div className="flex min-w-0 flex-col gap-3 text-sm">
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-separator pb-3">
        <Code id={id} />
        <Button size="sm" variant="ghost" onPress={() => setRevision((n) => n + 1)}>
          <RefreshCw className="size-3.5" aria-hidden="true" />
          刷新
        </Button>
      </div>
      <Result key={revision} id={id} />
    </div>
  )
}

export function OperationButton({ id }: { id?: string }) {
  const [open, setOpen] = useState(false)
  if (!diagnosticUi || !id || !validId(id)) return null
  return (
    <>
      <button
        type="button"
        aria-haspopup="dialog"
        className="inline-flex cursor-pointer items-center gap-1 rounded-md border-0 bg-transparent px-1 py-1 text-xs text-muted hover:bg-surface-secondary hover:text-foreground focus-visible:outline-2 focus-visible:outline-accent"
        onClick={() => setOpen(true)}
      >
        <Activity aria-hidden="true" className="size-3.5" />
        查看处理过程
      </button>
      {open && (
        <BiDialog title="处理过程" onClose={() => setOpen(false)}>
          <RecordView key={id} id={id} />
        </BiDialog>
      )}
    </>
  )
}
