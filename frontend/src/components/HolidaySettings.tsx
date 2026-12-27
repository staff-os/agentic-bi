import { Alert, Button } from '@heroui/react'
import { CalendarDays } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../lib/api'
import { formatTime } from '../lib/datasource'
import { holidayProblem, holidaySummary, type HolidayView, type HolidayYear } from '../lib/holidays'
import { Field } from './Field'
import { BiDialog, DeleteDialog } from './ui'

const EXAMPLE = '2026-10-01~2026-10-07,放假,国庆节\n2026-10-10,上班,国庆节'

function Editor({
  current,
  onClose,
  onSaved,
}: {
  current: HolidayYear | null
  onClose: () => void
  onSaved: (view: HolidayView) => void
}) {
  const [year, setYear] = useState(current ? String(current.year) : '')
  const [days, setDays] = useState(current?.days ?? '')
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const save = async () => {
    const problem = holidayProblem(year, days)
    setError(problem)
    if (problem) return
    setBusy(true)
    try {
      onSaved(await api.holidays.save(Number(year), days))
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }
  return (
    <BiDialog
      onClose={onClose}
      title={current ? `修改 ${current.year} 年节假日` : '导入节假日'}
      footer={
        <>
          <Button type="button" variant="secondary" onPress={onClose}>
            取消
          </Button>
          <Button type="submit" form="bi-holiday-editor" variant="primary" isDisabled={busy}>
            {busy ? '正在保存' : '保存'}
          </Button>
        </>
      }
    >
      <form
        id="bi-holiday-editor"
        className="flex flex-col gap-4"
        onSubmit={(e) => {
          e.preventDefault()
          void save()
        }}
      >
        {error && (
          <Alert status="danger" role="alert">
            <Alert.Content>
              <Alert.Description>{error}</Alert.Description>
            </Alert.Content>
          </Alert>
        )}
        <Field label="年份">
          {(id) => (
            <input
              id={id}
              className="bi-input w-full"
              inputMode="numeric"
              maxLength={4}
              placeholder="2026"
              readOnly={current !== null}
              value={year}
              onChange={(e) => setYear(e.target.value)}
            />
          )}
        </Field>
        <Field
          label="放假和调休安排"
          hint="每行一段：日期、放假或上班、节日名称，用逗号分隔。请按当年的官方通知填写，保存会替换这一年的全部内容。"
        >
          {(id, desc) => (
            <textarea
              id={id}
              aria-describedby={desc}
              className="bi-input mono w-full"
              rows={12}
              placeholder={EXAMPLE}
              value={days}
              onChange={(e) => setDays(e.target.value)}
            />
          )}
        </Field>
      </form>
    </BiDialog>
  )
}

/** The holiday calendar questions like 国庆期间 and 上个月工作日 are read with. */
export function HolidaySettings() {
  const [view, setView] = useState<HolidayView | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [editing, setEditing] = useState<{ year: HolidayYear | null } | null>(null)
  const [removing, setRemoving] = useState<number | null>(null)
  useEffect(() => {
    api.holidays.get().then(setView, (e: Error) => setError(e.message))
  }, [])
  const remove = async (year: number) => {
    setError(null)
    try {
      setView(await api.holidays.remove(year))
    } catch (e) {
      setError((e as Error).message)
    }
  }
  return (
    <section aria-labelledby="holiday-settings" className="mt-8 flex flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h3
          id="holiday-settings"
          className="m-0 flex items-center gap-2 text-base font-semibold tracking-tight text-foreground"
        >
          <CalendarDays className="h-4 w-4 text-accent" aria-hidden="true" />
          <span>节假日安排</span>
        </h3>
        {view?.canManage && (
          <Button
            type="button"
            variant="secondary"
            size="sm"
            onPress={() => setEditing({ year: null })}
          >
            导入节假日
          </Button>
        )}
      </div>
      {error && (
        <Alert status="danger" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {view && view.years.length === 0 && (
        <p className="m-0 rounded-xl border border-separator bg-surface px-4 py-3 text-xs text-muted">
          还没有导入。导入后可以问「国庆期间的GMV」「上个月工作日的订单数」。
          {view.canManage ? '' : '节假日由租户管理员导入。'}
        </p>
      )}
      {view && view.years.length > 0 && (
        <div className="bi-table-wrap">
          <table className="bi-table" aria-label="节假日安排">
            <thead>
              <tr>
                <th scope="col">年份</th>
                <th scope="col">安排</th>
                <th scope="col">更新</th>
                {view.canManage && <th scope="col">操作</th>}
              </tr>
            </thead>
            <tbody>
              {view.years.map((y) => (
                <tr key={y.year}>
                  <td className="bi-num text-sm font-medium">{y.year}</td>
                  <td className="text-xs">
                    <details>
                      <summary className="cursor-pointer">{holidaySummary(y.days)}</summary>
                      <pre className="mono mt-2 mb-0 text-xs whitespace-pre-wrap text-muted">
                        {y.days}
                      </pre>
                    </details>
                  </td>
                  <td className="text-xs text-muted">
                    {y.updatedBy} · {formatTime(y.updatedAt)}
                  </td>
                  {view.canManage && (
                    <td>
                      <span className="flex gap-3 whitespace-nowrap">
                        <button
                          type="button"
                          className="link cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-accent hover:underline"
                          aria-label={`修改 ${y.year} 年节假日`}
                          onClick={() => setEditing({ year: y })}
                        >
                          修改
                        </button>
                        <button
                          type="button"
                          className="link cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-danger hover:underline"
                          aria-label={`删除 ${y.year} 年节假日`}
                          aria-haspopup="dialog"
                          onClick={() => setRemoving(y.year)}
                        >
                          删除
                        </button>
                      </span>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {removing !== null && (
        <DeleteDialog
          title="删除节假日安排"
          name={`${removing} 年节假日`}
          onClose={() => setRemoving(null)}
          onConfirm={() => remove(removing)}
        >
          重新导入前，无法按该年的节假日和工作日问数。
        </DeleteDialog>
      )}
      {editing && (
        <Editor
          current={editing.year}
          onClose={() => setEditing(null)}
          onSaved={(next) => {
            setView(next)
            setEditing(null)
          }}
        />
      )}
    </section>
  )
}
