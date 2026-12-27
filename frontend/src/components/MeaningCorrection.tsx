import { Button } from '@heroui/react'
import { useState } from 'react'
import { api } from '../lib/api'
import type { CorrectionForm } from '../lib/learning'
import { BiDialog, BiSelect } from './ui'
import { Field } from './Field'

export function MeaningCorrection({ sessionId, seq }: { sessionId: string; seq: number }) {
  const [form, set] = useState<CorrectionForm>()
  const [phrase, word] = useState('')
  const [metric, choose] = useState('')
  const [consent, agree] = useState(false)
  const [message, notice] = useState('')
  const [error, fail] = useState('')
  const [busy, working] = useState(false)
  async function act(fn: () => Promise<void>) {
    if (busy) return
    working(true)
    notice('')
    fail('')
    try {
      await fn()
    } catch (e) {
      fail((e as Error).message)
    } finally {
      working(false)
    }
  }
  function close() {
    set(undefined)
    word('')
    choose('')
    agree(false)
    fail('')
  }
  const alert = error && (
    <span role="alert" className="text-xs text-danger">
      {error}
    </span>
  )
  return (
    <>
      <Button
        size="sm"
        type="button"
        variant="ghost"
        className="self-start text-xs text-muted"
        isDisabled={busy}
        onPress={() => void act(async () => set(await api.learning.form(sessionId, seq)))}
      >
        纠正业务词
      </Button>
      {message && (
        <span role="status" className="text-xs text-muted">
          {message}
        </span>
      )}
      {!form && alert}
      {form && (
        <BiDialog
          title="纠正业务词"
          busy={busy}
          onClose={close}
          subtitle="只提交一个业务短语和你想看的指标。管理员核实并通过回放与审批后，才可能影响其他人的问数。"
          footer={
            <>
              {form.submitted && (
                <Button
                  size="sm"
                  type="button"
                  variant="ghost"
                  isDisabled={busy}
                  onPress={() =>
                    void act(async () => {
                      await api.learning.withdraw(sessionId, seq)
                      close()
                      notice('已撤回纠正')
                    })
                  }
                >
                  撤回纠正
                </Button>
              )}
              <Button size="sm" variant="secondary" type="button" onPress={close}>
                取消
              </Button>
              <Button
                size="sm"
                type="button"
                variant="primary"
                isDisabled={busy || !metric || !phrase.trim() || !consent}
                onPress={() =>
                  void act(async () => {
                    await api.learning.correct(sessionId, seq, phrase.trim(), metric, consent)
                    close()
                    notice('已记录词义纠正')
                  })
                }
              >
                {form.submitted ? '更新纠正' : '提交纠正'}
              </Button>
            </>
          }
        >
          <div className="flex flex-col gap-4 text-sm">
            {form.submitted && (
              <p className="m-0 text-xs text-muted">
                已提交过纠正。更新会替换旧证据，撤回不会回滚已发布版本。
              </p>
            )}
            <Field
              label="原问中的业务短语"
              hint="填写 2–16 个汉字，不含个人信息、时间、筛选条件或完整问句。"
            >
              {(id) => (
                <input
                  id={id}
                  className="bi-input w-full"
                  value={phrase}
                  maxLength={16}
                  onChange={(e) => word(e.target.value)}
                />
              )}
            </Field>
            <Field label="实际想看的指标">
              {(id) => (
                <BiSelect id={id} value={metric} onChange={(e) => choose(e.target.value)}>
                  <option value="">请选择</option>
                  {form.metrics.map((m) => (
                    <option key={m.key} value={m.key}>
                      {m.name} · {m.unit}
                    </option>
                  ))}
                </BiSelect>
              )}
            </Field>
            {!form.metrics.length && <p>当前查询范围内没有可用于纠正的其他指标。</p>}
            <div className="bi-choice-group">
              <label className="bi-choice">
                <input
                  type="checkbox"
                  checked={consent}
                  onChange={(e) => agree(e.target.checked)}
                />
                我确认短语已脱敏，允许本租户管理员用于词义治理
              </label>
            </div>
            {alert}
          </div>
        </BiDialog>
      )}
    </>
  )
}
