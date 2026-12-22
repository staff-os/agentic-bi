import { Alert, Button } from '@heroui/react'
import { BadgeCheck } from 'lucide-react'
import { useCallback, useEffect, useState, type ReactNode } from 'react'
import { api, ApiError } from '../lib/api'
import { reasonLabel, type AnswerFeedback } from '../lib/conversation'
import { formatTime } from '../lib/datasource'
import {
  prettyQuery,
  publishable,
  VERIFIED_STATUS,
  WORDING_LABEL,
  type VerifiedQuestion,
  type VerifiedTrial,
  type WordingKind,
} from '../lib/verified'
import { Field } from './Field'
import { ResultTable } from './ResultTable'
import { BiDialog, StatusChip } from './ui'

const LINK =
  'link cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-accent hover:underline disabled:cursor-default disabled:text-muted'

function ErrorNote({ children }: { children: ReactNode }) {
  return (
    <Alert status="danger" role="alert">
      <Alert.Content>
        <Alert.Description>{children}</Alert.Description>
      </Alert.Content>
    </Alert>
  )
}

/** What a question was understood as and what it computes, for a person to agree with. */
function TrialResult({ trial }: { trial: VerifiedTrial }) {
  return (
    <section aria-label="试算结果" className="flex flex-col gap-2">
      <p className="m-0 text-xs text-muted">
        理解为：
        <strong className="font-medium text-foreground">{trial.conditions.join(' · ')}</strong>
        {trial.engine && ` （${trial.engine}）`}
      </p>
      {trial.notes.map((n) => (
        <p key={n} className="warning m-0 text-xs" role="note">
          {n}
        </p>
      ))}
      <ResultTable result={trial.result} />
      <details className="text-xs text-muted">
        <summary className="cursor-pointer">语义查询</summary>
        <pre className="mono m-0 mt-2 max-h-60 overflow-auto rounded-xl bg-surface-secondary px-3 py-2 text-xs whitespace-pre-wrap text-foreground">
          {prettyQuery(trial.query)}
        </pre>
      </details>
    </section>
  )
}

/** Corrects a down-rated question: write it properly, check the result, publish the reading. */
export function CorrectionDialog({
  feedback,
  onClose,
  onPublished,
}: {
  feedback: AnswerFeedback
  onClose: () => void
  onPublished: (questions: VerifiedQuestion[]) => void
}) {
  const [question, setQuestion] = useState(feedback.standalone)
  const [trial, setTrial] = useState<VerifiedTrial | null>(null)
  const [chosen, setChosen] = useState<WordingKind[]>([])
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const run = async () => {
    setBusy(true)
    setError(null)
    setTrial(null)
    try {
      const t = await api.questions.previewVerified(feedback, question.trim())
      setTrial(t)
      setChosen(publishable(t))
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  const publish = async () => {
    if (!trial) return
    setBusy(true)
    setError(null)
    try {
      onPublished(
        await api.questions.publishVerified(feedback, {
          question: trial.question,
          query: trial.query,
          modelVersion: trial.modelVersion,
          wordings: chosen,
        }),
      )
    } catch (e) {
      // 语义模型或问句已变化，旧的试算结果不能再作为确认依据。
      if (e instanceof ApiError && e.status === 409) setTrial(null)
      setError((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <BiDialog
      title="修正为已验证问句"
      subtitle="写出正确的问法并核对试算结果。发布后本租户再问同一句，会直接使用这次的理解，并按提问人自己的权限取数。"
      wide
      onClose={onClose}
      footer={
        <>
          <Button type="button" variant="ghost" size="sm" onPress={onClose}>
            取消
          </Button>
          <Button
            type="button"
            variant="primary"
            size="sm"
            isDisabled={busy || !trial || chosen.length === 0}
            onPress={() => void publish()}
          >
            确认并发布
          </Button>
        </>
      }
    >
      <div className="flex flex-col gap-4">
        <dl className="props m-0">
          <div>
            <dt>原问题</dt>
            <dd>{feedback.question}</dd>
          </div>
          <div>
            <dt>当时理解为</dt>
            <dd>{feedback.understood}</dd>
          </div>
          <div>
            <dt>差评原因</dt>
            <dd>
              {reasonLabel(feedback.reason)}
              {feedback.comment && `：${feedback.comment}`}
            </dd>
          </div>
        </dl>
        <form
          className="bi-field-action-row"
          aria-label="修正问句"
          onSubmit={(e) => {
            e.preventDefault()
            void run()
          }}
        >
          <Field label="修正后的问句">
            {(id) => (
              <input
                id={id}
                className="bi-input w-full"
                value={question}
                maxLength={200}
                disabled={busy}
                onChange={(e) => {
                  setQuestion(e.target.value)
                  setTrial(null)
                }}
              />
            )}
          </Field>
          <Button
            type="submit"
            variant="secondary"
            size="sm"
            isDisabled={busy || question.trim() === ''}
          >
            {busy && !trial ? '试算中…' : '解析并试算'}
          </Button>
        </form>
        {error && <ErrorNote>{error}</ErrorNote>}
        {trial && (
          <>
            <TrialResult trial={trial} />
            <fieldset className="m-0 border-0 p-0">
              <legend className="mb-1.5 text-xs font-semibold text-foreground">
                哪些问法按此理解
              </legend>
              <div className="bi-choice-group flex-wrap">
                {trial.wordings.map((w) => (
                  <label key={w.kind} className="bi-choice">
                    <input
                      type="checkbox"
                      checked={chosen.includes(w.kind)}
                      disabled={busy || Boolean(w.problem)}
                      onChange={(e) =>
                        setChosen((now) =>
                          e.target.checked ? [...now, w.kind] : now.filter((k) => k !== w.kind),
                        )
                      }
                    />
                    <span>
                      {WORDING_LABEL[w.kind]}「{w.text}」
                      {w.problem && <span className="text-muted">（不能发布：{w.problem}）</span>}
                    </span>
                  </label>
                ))}
              </div>
            </fieldset>
          </>
        )}
      </div>
    </BiDialog>
  )
}

/** Runs an entry under the current calibers before it is used again. */
function ReviewDialog({
  entry,
  onClose,
  onConfirmed,
}: {
  entry: VerifiedQuestion
  onClose: () => void
  onConfirmed: () => void
}) {
  const [trial, setTrial] = useState<VerifiedTrial | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const load = useCallback(() => {
    api.questions.reviewVerified(entry.id).then(setTrial, (e: Error) => setError(e.message))
  }, [entry.id])
  useEffect(load, [load])

  const confirm = async () => {
    if (!trial) return
    setBusy(true)
    setError(null)
    try {
      await api.questions.confirmVerified(entry.id, trial.modelVersion)
      onConfirmed()
    } catch (e) {
      setError((e as Error).message)
      if (e instanceof ApiError && e.status === 409) {
        setTrial(null)
        load()
      }
      setBusy(false)
    }
  }

  return (
    <BiDialog
      title={`复核「${entry.question}」`}
      subtitle="以下结果按当前口径计算。确认后，本租户再问这句会重新使用它。"
      wide
      onClose={onClose}
      footer={
        <>
          <Button type="button" variant="ghost" size="sm" onPress={onClose}>
            取消
          </Button>
          <Button
            type="button"
            variant="primary"
            size="sm"
            isDisabled={busy || !trial}
            onPress={() => void confirm()}
          >
            确认生效
          </Button>
        </>
      }
    >
      <div className="flex flex-col gap-4">
        {error && <ErrorNote>{error}</ErrorNote>}
        {trial ? (
          <TrialResult trial={trial} />
        ) : (
          !error && <p className="m-0 text-xs text-muted">试算中…</p>
        )}
      </div>
    </BiDialog>
  )
}

/** The tenant's verified questions and the built-in ones. */
export function VerifiedQuestionList() {
  const [rows, setRows] = useState<VerifiedQuestion[] | null>(null)
  const [reviewing, setReviewing] = useState<VerifiedQuestion | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const load = useCallback(
    () => api.questions.verified().then(setRows, (e: Error) => setError(e.message)),
    [],
  )
  useEffect(() => void load(), [load])

  const disable = async (id: string) => {
    setBusy(true)
    setError(null)
    try {
      await api.questions.disableVerified(id)
      await load()
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <section aria-labelledby="verified-questions" className="mt-8 flex flex-col gap-3">
      <h3
        id="verified-questions"
        className="m-0 flex items-center gap-2 text-base font-semibold tracking-tight text-foreground"
      >
        <BadgeCheck className="h-4 w-4 text-accent" aria-hidden="true" />
        <span>已验证问句</span>
      </h3>
      {error && <ErrorNote>{error}</ErrorNote>}
      {rows && rows.length === 0 && (
        <p className="m-0 rounded-xl border border-separator bg-surface px-4 py-3 text-xs text-muted">
          还没有已验证问句，可以从差评中修正并发布。
        </p>
      )}
      {rows && rows.length > 0 && (
        <div className="bi-table-wrap">
          <table className="bi-table" aria-label="已验证问句">
            <thead>
              <tr>
                <th scope="col">问句</th>
                <th scope="col">指标</th>
                <th scope="col">状态</th>
                <th scope="col">核对人</th>
                <th scope="col">核对时间</th>
                <th scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((v) => (
                <tr key={v.id}>
                  <td className="text-xs font-medium text-foreground">{v.question}</td>
                  <td className="text-xs text-muted">{v.metrics.join('、')}</td>
                  <td className="text-xs">
                    {v.status === 'ACTIVE' ? (
                      VERIFIED_STATUS.ACTIVE
                    ) : (
                      <StatusChip color={v.status === 'NEEDS_REVIEW' ? 'warning' : 'default'}>
                        {VERIFIED_STATUS[v.status]}
                      </StatusChip>
                    )}
                  </td>
                  <td className="text-xs">{v.verifiedBy}</td>
                  <td className="bi-num text-xs text-muted">
                    {v.lastVerified ? formatTime(v.lastVerified) : '—'}
                  </td>
                  <td>
                    {v.shared ? (
                      <span className="text-xs text-muted">内置，由部署配置维护</span>
                    ) : (
                      <span className="flex gap-3 whitespace-nowrap">
                        {v.status !== 'ACTIVE' && (
                          <button
                            type="button"
                            className={LINK}
                            aria-label={`${v.status === 'DISABLED' ? '重新启用' : '复核'}「${v.question}」`}
                            onClick={() => setReviewing(v)}
                          >
                            {v.status === 'DISABLED' ? '重新启用' : '复核'}
                          </button>
                        )}
                        {v.status !== 'DISABLED' && (
                          <button
                            type="button"
                            className={LINK}
                            disabled={busy}
                            aria-label={`停用「${v.question}」`}
                            onClick={() => void disable(v.id)}
                          >
                            停用
                          </button>
                        )}
                      </span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {reviewing && (
        <ReviewDialog
          key={reviewing.id}
          entry={reviewing}
          onClose={() => setReviewing(null)}
          onConfirmed={() => {
            setReviewing(null)
            void load()
          }}
        />
      )}
    </section>
  )
}
