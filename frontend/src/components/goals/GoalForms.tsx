import { amount as formatAmount } from '../../lib/goalProgress'
import { Button } from '@heroui/react'
import { useRef, useState } from 'react'
import { Field } from '../Field'
import { BiDialog, BiSelect } from '../ui'
import {
  goals,
  goalKey,
  type GoalCandidate,
  type GoalHistory,
  type GoalGrant,
  type GoalPreview,
} from '../../lib/goals'

export function goalProblem(e: unknown) {
  return e instanceof Error ? e.message : '请求失败，请刷新后重试。'
}
export function useGoalAction() {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const lock = useRef(false)
  const request = useRef<{ name: string; key: string } | null>(null)
  async function run(name: string, task: (key: string) => Promise<void>) {
    if (lock.current) return
    if (request.current?.name !== name) request.current = { name, key: goalKey() }
    lock.current = true
    setError('')
    setBusy(true)
    try {
      await task(request.current.key)
      request.current = null
    } catch (e) {
      setError(goalProblem(e))
    } finally {
      lock.current = false
      setBusy(false)
    }
  }
  return { busy, error, run }
}

type Actions = { close: () => void; done: (id: string) => void }

export function NewGoal({ choices, close, done }: Actions & { choices: GoalCandidate[] }) {
  const [index, setIndex] = useState(0)
  const [month, setMonth] = useState('')
  const c = choices[index]
  const { busy, error, run } = useGoalAction()
  return (
    <BiDialog
      title="新建月度目标"
      subtitle="先确定计划范围。新建后可授权录入和复核人员。"
      onClose={close}
    >
      {c ? (
        <form
          className="flex flex-col gap-5"
          onSubmit={(e) => {
            e.preventDefault()
            void run(month + ':' + index, async (key) => {
              const p = await goals.create(month, c, key)
              done(p.planId)
            })
          }}
        >
          <div className="bi-form-grid-2">
            <Field label="目标月份">
              {(id) => (
                <input
                  type="month"
                  required
                  id={id}
                  value={month}
                  onChange={(e) => setMonth(e.target.value)}
                />
              )}
            </Field>
            <Field label="实际指标与组织维度">
              {(id) => (
                <BiSelect id={id} value={index} onChange={(e) => setIndex(Number(e.target.value))}>
                  {choices.map((x, n) => (
                    <option value={n} key={n}>
                      {x.metricName} · {x.orgName}（{x.metricKey}）
                    </option>
                  ))}
                </BiSelect>
              )}
            </Field>
          </div>
          <div className="text-sm">
            <span className="text-muted">人民币元 · 可用组织编码</span>
            <p className="mt-1 break-words">{c.orgIds.join('、')}</p>
          </div>
          {error && (
            <p role="alert" className="notice bad">
              {error}
            </p>
          )}
          <div className="flex justify-end">
            <Button size="sm" type="submit" isDisabled={busy}>
              创建计划
            </Button>
          </div>
        </form>
      ) : (
        <p>没有符合要求的指标。请检查人民币可加金额和组织编码目录。</p>
      )}
    </BiDialog>
  )
}

const permissions = { MANAGE: '管理与录入', REVIEW: '复核', READ: '查看' }
export function GrantGoal({
  history: h,
  user,
  close,
  done,
}: Actions & { history: GoalHistory; user: string }) {
  const [items, setItems] = useState(h.grants)
  const [type, setType] = useState<GoalGrant['principalType']>('USER')
  const [who, setWho] = useState('')
  const [permission, setPermission] = useState<GoalGrant['permission']>('MANAGE')
  const [org, setOrg] = useState('*')
  const [expires, setExpires] = useState('')
  const { busy, error, run } = useGoalAction()
  const entry: GoalGrant = {
    principalType: type,
    principalId: who.trim(),
    permission,
    orgId: permission === 'READ' ? org : '*',
  }
  const duplicate = items.some(
    (x) =>
      x.principalType === type &&
      x.principalId === entry.principalId &&
      x.permission === permission &&
      x.orgId === entry.orgId,
  )
  return (
    <BiDialog
      title="计划授权"
      subtitle="请使用账号或用户组的稳定标识。授权不会扩大用户已有的数据权限。"
      onClose={close}
      wide
    >
      <div className="flex flex-col gap-4">
        <form
          className="flex flex-col gap-3"
          onSubmit={(e) => {
            e.preventDefault()
            if (!entry.principalId || duplicate) return
            setItems([
              ...items,
              { ...entry, expiresAt: expires ? new Date(expires).toISOString() : null },
            ])
            setWho('')
            setExpires('')
          }}
        >
          <fieldset>
            <legend className="mb-2 font-semibold">新增成员</legend>
            <div className="bi-form-grid-3">
              <Field label="主体类型">
                {(id) => (
                  <BiSelect
                    id={id}
                    value={type}
                    onChange={(e) => setType(e.target.value as GoalGrant['principalType'])}
                  >
                    <option value="USER">用户</option>
                    <option value="GROUP">用户组</option>
                  </BiSelect>
                )}
              </Field>
              <Field label="成员标识">
                {(id) => (
                  <input
                    required
                    id={id}
                    value={who}
                    maxLength={128}
                    onChange={(e) => setWho(e.target.value)}
                  />
                )}
              </Field>
              <Field label="计划权限">
                {(id) => (
                  <BiSelect
                    id={id}
                    value={permission}
                    onChange={(e) => setPermission(e.target.value as GoalGrant['permission'])}
                  >
                    {Object.entries(permissions).map(([k, v]) => (
                      <option key={k} value={k}>
                        {v}
                      </option>
                    ))}
                  </BiSelect>
                )}
              </Field>
              <Field label="组织范围">
                {(id) => (
                  <BiSelect
                    id={id}
                    disabled={permission !== 'READ'}
                    value={entry.orgId}
                    onChange={(e) => setOrg(e.target.value)}
                  >
                    <option value="*">全部组织</option>
                    {h.orgIds.map((org) => (
                      <option key={org}>{org}</option>
                    ))}
                  </BiSelect>
                )}
              </Field>
              <Field label="到期时间" hint="按本机时区，留空为长期有效。">
                {(id, desc) => (
                  <input
                    id={id}
                    aria-describedby={desc}
                    type="datetime-local"
                    value={expires}
                    onChange={(e) => setExpires(e.target.value)}
                  />
                )}
              </Field>
            </div>
          </fieldset>
          <div>
            <Button
              type="submit"
              size="sm"
              variant="outline"
              isDisabled={busy || !entry.principalId || duplicate}
            >
              加入授权列表
            </Button>
            {duplicate && <span className="ml-2 text-xs text-muted">成员权限已存在</span>}
          </div>
        </form>
        <div className="bi-table-wrap">
          <table className="bi-table" aria-label="授权列表">
            <thead>
              <tr>
                <th>成员</th>
                <th>权限</th>
                <th>组织</th>
                <th>到期时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              {items.map((g, i) => (
                <tr key={i}>
                  <td>
                    {g.principalType === 'GROUP' ? '组 · ' : ''}
                    {g.principalId}
                  </td>
                  <td>{permissions[g.permission]}</td>
                  <td>{g.orgId === '*' ? '全部' : g.orgId}</td>
                  <td className="bi-num">
                    {g.expiresAt ? new Date(g.expiresAt).toLocaleString() : '长期'}
                  </td>
                  <td>
                    {g.principalType === 'USER' &&
                    g.principalId === user &&
                    g.permission === 'MANAGE' ? (
                      '本人'
                    ) : (
                      <button
                        className="bi-link-btn"
                        disabled={busy}
                        onClick={() => setItems(items.filter((_, n) => n !== i))}
                      >
                        移除
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {error && (
          <p className="notice bad" role="alert">
            {error}
          </p>
        )}
        <div className="flex justify-end">
          <Button
            size="sm"
            isDisabled={busy || !!who.trim()}
            onPress={() =>
              void run(JSON.stringify(items), async (key) => {
                await goals.grant(h.plan, items, key)
                done(h.plan.planId)
              })
            }
          >
            保存授权
          </Button>
        </div>
      </div>
    </BiDialog>
  )
}

const problems: Record<string, string> = {
  INVALID_SIZE: '文件为空或超过限制',
  INVALID_CODE: '组织编码格式无效',
  INVALID_AMOUNT: '金额须非负且最多两位小数',
  DUPLICATE: '记录重复',
  INVALID_PARENT: '上级编码不可用',
  UNKNOWN_ORG: '组织未在目录中',
  INCOMPLETE_TREE: '合计行须覆盖所有组织',
  OVER_ALLOCATED: '下级合计超过上级目标',
  OUTSIDE_MONTH: '日期不在计划月份',
  INVALID_DATE: '日期格式错误',
  INCOMPLETE_OR_INVALID_CURVE: '曲线缺日、下降或月末不等于目标',
  INVALID_HEADER: '列头不正确',
  TOO_MANY_ROWS: '超过一万行',
  INVALID_COLUMNS: '需要三列',
  INVALID_UTF8_CSV: '请使用 UTF-8 CSV 文件',
  EMPTY: '缺少数据行',
}

export function ImportGoal({ history: h, close, done }: Actions & { history: GoalHistory }) {
  const [lines, setLines] = useState<File | null>(null)
  const [curve, setCurve] = useState<File | null>(null)
  const [batch, setBatch] = useState('')
  const [reason, setReason] = useState('')
  const [preview, setPreview] = useState<GoalPreview>()
  const { busy, error, run } = useGoalAction()
  const sample = '\uFEFForgCode,parentCode,amount\n' + h.orgIds.map((k) => k + ',,').join('\n')
  return (
    <BiDialog
      title="导入目标"
      subtitle={h.plan.month + ' · ' + h.metricName + ' · 人民币元'}
      wide
      onClose={close}
    >
      <form
        className="flex flex-col gap-4"
        onSubmit={(e) => {
          e.preventDefault()
          const previewId = preview?.previewId
          if (!lines || !preview?.valid || !previewId || !batch.trim() || !reason.trim()) return
          void run(JSON.stringify([previewId, batch, reason]), async (key) => {
            await goals.commit(
              h.plan,
              { lines, curve },
              { previewId, sourceBatch: batch.trim(), reason: reason.trim() },
              key,
            )
            done(h.plan.planId)
          })
        }}
      >
        <fieldset disabled={busy}>
          <legend className="mb-2 font-semibold">上传文件</legend>
          <div className="bi-form-grid-2">
            <Field label="月度目标 CSV" hint="列名 orgCode,parentCode,amount。金额最多两位小数。">
              {(id, desc) => (
                <input
                  id={id}
                  aria-describedby={desc}
                  type="file"
                  required
                  accept=".csv"
                  onChange={(e) => {
                    setLines(e.target.files?.[0] ?? null)
                    setPreview(undefined)
                  }}
                />
              )}
            </Field>
            <Field
              label="累计曲线 CSV（可选）"
              hint="列名 orgCode,date,cumulative。逐日累计，月末等于目标。"
            >
              {(id, desc) => (
                <input
                  id={id}
                  aria-describedby={desc}
                  type="file"
                  accept=".csv"
                  onChange={(e) => {
                    setCurve(e.target.files?.[0] ?? null)
                    setPreview(undefined)
                  }}
                />
              )}
            </Field>
          </div>
        </fieldset>
        <div className="flex flex-wrap items-center gap-4">
          <Button
            size="sm"
            type="button"
            variant="outline"
            isDisabled={!lines || busy}
            onPress={() => {
              if (lines)
                void run('preview', async () => {
                  setPreview(undefined)
                  setPreview(await goals.preview(h.plan.planId, lines, curve))
                })
            }}
          >
            校验并预览
          </Button>
          <a
            className="bi-link-btn"
            href={'data:text/csv;charset=utf-8,' + encodeURIComponent(sample)}
            download="月度目标.csv"
          >
            下载组织模板
          </a>
          <span className="text-xs text-muted">UTF-8，每份最多 5 MB / 1 万行</span>
        </div>
        {preview && !preview.valid && (
          <ul role="alert" className="notice bad">
            {preview.errors.map((x, i) => (
              <li key={i}>
                {x.file === 'curve' ? '曲线' : '目标'} {x.row ? '第 ' + x.row + ' 行' : ''} ·{' '}
                {x.field} · {problems[x.code] ?? x.code}
              </li>
            ))}
          </ul>
        )}
        {preview?.valid && (
          <>
            <p role="status" className="bi-num text-sm">
              校验通过，共 {preview.summary.count} 行。下方最多显示 20 行，10 分钟内有效。
            </p>
            <div className="bi-table-wrap">
              <table className="bi-table bi-goals-amounts" aria-label="目标导入预览">
                <thead>
                  <tr>
                    <th>组织</th>
                    <th>上级</th>
                    <th>目标（元）</th>
                  </tr>
                </thead>
                <tbody>
                  {preview.summary.examples.map((x) => (
                    <tr key={x.orgCode}>
                      <td>{x.orgCode}</td>
                      <td>{x.parentCode || '—'}</td>
                      <td className="bi-num">{formatAmount(x.amount)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {Object.entries(preview.summary.unallocated).map(([org, amount]) => (
              <p key={org} className="bi-num">
                {org} 未分配 {formatAmount(amount)} 元
              </p>
            ))}
            <fieldset disabled={busy}>
              <legend className="mb-2 font-semibold">版本依据</legend>
              <div className="bi-form-grid-2">
                <Field label="来源批次" hint="请填写脱敏编号。">
                  {(id, desc) => (
                    <input
                      id={id}
                      aria-describedby={desc}
                      required
                      maxLength={96}
                      value={batch}
                      onChange={(e) => setBatch(e.target.value)}
                    />
                  )}
                </Field>
                <Field label="制定或调整理由">
                  {(id) => (
                    <input
                      id={id}
                      required
                      maxLength={256}
                      value={reason}
                      onChange={(e) => setReason(e.target.value)}
                    />
                  )}
                </Field>
              </div>
            </fieldset>
            <div className="flex justify-end">
              <Button size="sm" type="submit" isDisabled={busy || !reason.trim() || !batch.trim()}>
                确认导入草稿
              </Button>
            </div>
          </>
        )}
        {error && (
          <p role="alert" className="notice bad">
            {error}
          </p>
        )}
      </form>
    </BiDialog>
  )
}
