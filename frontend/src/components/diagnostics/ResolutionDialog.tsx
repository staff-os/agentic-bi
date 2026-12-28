import { useState } from 'react'
import { deskApi, type DeskRow } from '../../lib/operationDesk'
import { ApiError } from '../../lib/api'
import { Field } from '../Field'
import { BiDialog, BiSelect } from '../ui'

const decisions: Record<string, string> = {
  CORRECT: '已核对无误',
  WRONG: '已核实错查',
  INSUFFICIENT: '证据不足',
  CLAIM: '由我认领',
  CLOSED: '确认已处理',
  REOPEN: '重新打开并由我处理',
}
const basis: Record<string, string> = {
  OWNER_CHECK: '业务负责人已核实',
  CONTROL_REPORT: '已核对控制报表',
  NO_EVIDENCE: '材料缺失或无法核对',
  INVESTIGATING: '开始排查',
  VERIFIED_RECOVERY: '已用新样本验证恢复',
  RECHECK: '需要再次排查',
}
export function ResolutionDialog({
  item,
  onClose,
  onSaved,
}: {
  item: DeskRow
  onClose: () => void
  onSaved: () => void
}) {
  const [decision, setDecision] = useState('')
  const [source, choose] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, fail] = useState('')
  const options: string[] = []
  if (item.eligible) options.push('CORRECT', 'WRONG', 'INSUFFICIENT')
  const h = item.handling
  if (h.decision === 'CLOSED') options.push('REOPEN')
  else if (h.mine) options.push('CLOSED')
  else if (item.issue && !h.revision) options.push('CLAIM')
  const derived: Record<string, string> = {
    CLAIM: 'INVESTIGATING',
    CLOSED: 'VERIFIED_RECOVERY',
    REOPEN: 'RECHECK',
    INSUFFICIENT: 'NO_EVIDENCE',
  }
  const method = derived[decision] ?? source
  const savingCase = ['CLOSED', 'CLAIM', 'REOPEN'].includes(decision)
  const prior = item.review
  const save = async () => {
    if (busy || !decision || !method) return
    setBusy(true)
    fail('')
    try {
      await deskApi.followup(item.id, savingCase ? h.revision : prior.revision, decision, method)
      onSaved()
    } catch (err) {
      fail(err instanceof ApiError ? err.message : '未能保存，请稍后重试')
      setBusy(false)
    }
  }
  return (
    <BiDialog
      title="处理记录"
      subtitle="复核与异常处理分别记录。结论不会更改原回答或自动化准入。"
      onClose={onClose}
      busy={busy}
      action={
        options.length
          ? { label: '保存记录', disabled: !decision || !method, onPress: () => void save(), error }
          : undefined
      }
    >
      <div className="flex flex-col gap-4 text-sm">
        <div className="rounded-lg bg-surface-secondary p-3 text-xs leading-6">
          <div className="break-all">
            诊断编号 <code className="mono">{item.id}</code>
          </div>
          {prior.revision > 0 && (
            <div>
              最近复核 · {decisions[prior.decision]} · {basis[prior.basis]} ·{' '}
              {prior.at && new Date(prior.at).toLocaleString('zh-CN')}
            </div>
          )}
          {h.revision > 0 && (
            <div>
              异常处理 ·{' '}
              {h.decision === 'CLOSED' ? '已处理' : h.mine ? '我在处理' : '其他管理员处理中'} ·{' '}
              {basis[h.basis]}
            </div>
          )}
        </div>
        {options.length > 0 ? (
          <Field label="登记事项">
            {(id) => (
              <BiSelect
                id={id}
                value={decision}
                onChange={(e) => {
                  setDecision(e.target.value)
                  choose('')
                  fail('')
                }}
              >
                <option value="">请选择</option>
                {options.map((v) => (
                  <option key={v} value={v}>
                    {decisions[v]}
                  </option>
                ))}
              </BiSelect>
            )}
          </Field>
        ) : (
          <p>该异常已由其他管理员认领。</p>
        )}
        {decision && !derived[decision] && (
          <Field label="核对依据">
            {(id) => (
              <BiSelect id={id} value={source} onChange={(e) => choose(e.target.value)}>
                <option value="">请先完成核对</option>
                <option value="OWNER_CHECK">{basis.OWNER_CHECK}</option>
                <option value="CONTROL_REPORT">{basis.CONTROL_REPORT}</option>
              </BiSelect>
            )}
          </Field>
        )}
        {decision === 'CLOSED' && (
          <p className="m-0 text-xs text-muted">
            保存即确认已用新样本验证恢复。不能仅因不再收到告警而关闭。
          </p>
        )}
        {decision === 'WRONG' && (
          <p className="m-0 text-xs text-danger">
            请核实原口径和业务结果，差评不能单独作为错查依据。
          </p>
        )}
      </div>
    </BiDialog>
  )
}
