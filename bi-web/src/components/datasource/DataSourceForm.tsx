import { useMemo, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import { Field } from '../Field'
import {
  SSL_LABEL,
  connectionFingerprint,
  emptyForm,
  formFrom,
  schemaHint,
  storedPasswordFits,
  toDraft,
  typeNote,
  validateForm,
  type DataSourceView,
  type FormErrors,
  type FormState,
  type SslMode,
  type TestResult,
  type TypeView,
} from '../../lib/datasource'

interface Props {
  types: TypeView[]
  editing?: DataSourceView
  onCancel: () => void
  onSaved: (s: DataSourceView) => void
}

/** Create flow (type, then connection) and the edit form of a data source. */
export function DataSourceForm({ types, editing, onCancel, onSaved }: Props) {
  const [type, setType] = useState<TypeView | null>(
    () => (editing && types.find((t) => t.type === editing.type)) || null,
  )
  const [importing, setImporting] = useState(false)
  if (!type) {
    return <TypePicker types={types} onPick={setType} onCancel={onCancel} />
  }
  const canImport = !editing && Boolean(type.snapshots?.length)
  if (canImport && (importing || !type.direct))
    return (
      <SnapshotForm
        type={type}
        onCancel={() => {
          setImporting(false)
          setType(null)
        }}
        onSaved={onSaved}
      />
    )
  if (type.type === 'FILE') return <FileForm onCancel={() => setType(null)} onSaved={onSaved} />
  return (
    <ConnectionForm
      key={type.type}
      type={type}
      editing={editing}
      onBack={editing ? onCancel : () => setType(null)}
      onImport={canImport ? () => setImporting(true) : undefined}
      onSaved={onSaved}
    />
  )
}

function SnapshotForm({
  type,
  onCancel,
  onSaved,
}: Pick<Props, 'onCancel' | 'onSaved'> & { type: TypeView }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function pull(key: string) {
    setBusy(true)
    try {
      onSaved(await api.dataSources.pull(key, 0))
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <section className="type-group">
      <div className="bi-inline-row">
        <h2>导入 {type.label} 快照</h2>
        <button type="button" disabled={busy} onClick={onCancel}>
          返回类型选择
        </button>
      </div>
      <p className="muted">
        选择管理员配置的数据，最多导入 1
        万行。建模和问数使用最近一次成功同步的快照，可从详情页刷新。
      </p>
      <div className="type-cards">
        {type.snapshots?.map((s) => (
          <button
            type="button"
            className="type-card"
            key={s.key}
            disabled={busy}
            onClick={() => void pull(s.key)}
          >
            <strong>{s.name}</strong>
            <span className="muted">
              {s.key} · {busy ? '正在导入…' : '导入快照'}
            </span>
          </button>
        ))}
      </div>
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
    </section>
  )
}

function FileForm({ onCancel, onSaved }: Pick<Props, 'onCancel' | 'onSaved'>) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  return (
    <>
      <div className="page-head">
        <h2>导入 Excel / CSV</h2>
        <button type="button" onClick={onCancel} disabled={busy}>
          上一步
        </button>
      </div>
      <div className="form-layout">
        <form
          aria-label="导入文件"
          onSubmit={(event) => {
            event.preventDefault()
            const data = new FormData(event.currentTarget)
            const file = data.get('file')
            if (!(file instanceof File) || !file.size || file.size > 5 * 1024 * 1024) {
              setError('请选择不超过 5 MB 的文件')
              return
            }
            setBusy(true)
            setError('')
            api.dataSources
              .upload(data)
              .then(onSaved, (e: Error) => setError(e.message))
              .finally(() => setBusy(false))
          }}
        >
          <fieldset disabled={busy}>
            <legend>文件快照</legend>
            <div className="bi-form-grid-2">
              <Field label="显示名称">
                {(id) => (
                  <input id={id} name="name" required maxLength={64} placeholder="例如设备流量" />
                )}
              </Field>
              <Field label="标识" hint="以小写字母开头，可用数字和下划线">
                {(id, h) => (
                  <input
                    id={id}
                    name="key"
                    required
                    aria-describedby={h}
                    pattern="[a-z][a-z0-9_]{1,39}"
                    placeholder="network_stats"
                  />
                )}
              </Field>
            </div>
            <Field
              label="选择文件"
              hint="支持 UTF-8 CSV、XLSX 和 XLS，读取首个工作表。首行为唯一列名，日期用 YYYY-MM-DD，带时间时用 YYYY-MM-DD HH:mm:ss。"
            >
              {(id, h) => (
                <input
                  id={id}
                  aria-describedby={h}
                  type="file"
                  name="file"
                  required
                  accept=".xlsx,.xls,.csv"
                />
              )}
            </Field>
            <p className="text-xs text-muted">
              上限为 5 MB、1 万行数据、100 列和 25
              万个单元格。请先将公式转为值。导入后可以预览表并创建数据集。
            </p>
          </fieldset>
          {error && (
            <p role="alert" className="text-danger">
              {error}
            </p>
          )}
          <button className="primary" disabled={busy} type="submit">
            {busy ? '正在导入…' : '导入并预览'}
          </button>
        </form>
      </div>
    </>
  )
}

function TypePicker({
  types,
  onPick,
  onCancel,
}: {
  types: TypeView[]
  onPick: (t: TypeView) => void
  onCancel: () => void
}) {
  const groups = useMemo(() => {
    const m = new Map<string, { label: string; items: TypeView[] }>()
    for (const t of types) {
      const g = m.get(t.group) ?? { label: t.groupLabel, items: [] }
      g.items.push(t)
      m.set(t.group, g)
    }
    return [...m.entries()]
  }, [types])
  return (
    <>
      <div className="page-head">
        <h2>新建数据源</h2>
        <button type="button" onClick={onCancel}>
          取消
        </button>
      </div>
      <ol className="steps" aria-label="步骤">
        <li aria-current="step">选择类型</li>
        <li>填写连接信息</li>
      </ol>
      {groups.map(([group, g]) => (
        <section key={group} className="type-group" aria-label={g.label}>
          <h3>{g.label}</h3>
          <div className="type-cards">
            {g.items.map((t) => (
              <button
                type="button"
                key={t.type}
                className="type-card"
                disabled={!t.available}
                onClick={() => onPick(t)}
              >
                <strong>{t.label}</strong>
                <span className="muted">{typeNote(t)}</span>
              </button>
            ))}
          </div>
        </section>
      ))}
    </>
  )
}

function ConnectionForm({
  type,
  editing,
  onBack,
  onImport,
  onSaved,
}: {
  type: TypeView
  editing?: DataSourceView
  onBack: () => void
  onImport?: () => void
  onSaved: (s: DataSourceView) => void
}) {
  const [form, setForm] = useState<FormState>(() => (editing ? formFrom(editing) : emptyForm(type)))
  const [errors, setErrors] = useState<FormErrors>({})
  const [test, setTest] = useState<{ result: TestResult; fingerprint: string } | null>(null)
  const [busy, setBusy] = useState<'test' | 'save' | null>(null)
  const [failure, setFailure] = useState<string | null>(null)

  const set = <K extends keyof FormState>(k: K, v: FormState[K]) => {
    setForm((f) => ({ ...f, [k]: v }))
    setErrors((e) => ({ ...e, [k]: undefined }))
  }
  const fingerprint = connectionFingerprint(form)
  const connectionUnchanged =
    editing !== undefined &&
    form.password === '' &&
    fingerprint === connectionFingerprint(formFrom(editing))
  const tested = test !== null && test.result.ok && test.fingerprint === fingerprint
  const canSave = busy === null && (tested || connectionUnchanged)

  const check = (): boolean => {
    const e = validateForm(form, type, editing !== undefined)
    setErrors(e)
    return Object.keys(e).length === 0
  }

  const fail = (e: unknown) => {
    if (e instanceof ApiError && typeof e.details.field === 'string') {
      setErrors({ [e.details.field]: e.message })
    }
    setFailure((e as Error).message)
  }

  const runTest = async () => {
    setFailure(null)
    if (!check()) return
    setBusy('test')
    try {
      const result = await api.dataSources.testDraft(toDraft(form, type), editing?.key)
      setTest({ result, fingerprint })
    } catch (e) {
      fail(e)
    } finally {
      setBusy(null)
    }
  }

  const save = async () => {
    setFailure(null)
    if (!check()) return
    setBusy('save')
    try {
      const draft = toDraft(form, type)
      const saved = editing
        ? await api.dataSources.update(editing.key, editing.version, draft)
        : await api.dataSources.create(draft)
      onSaved(saved)
    } catch (e) {
      fail(e)
    } finally {
      setBusy(null)
    }
  }

  const text = (
    k: keyof FormState,
    label: string,
    opts: { hint?: string; type?: string; placeholder?: string; disabled?: boolean } = {},
  ) => (
    <Field label={label} error={errors[k]} hint={opts.hint}>
      {(id, describedBy) => (
        <input
          id={id}
          type={opts.type ?? 'text'}
          value={form[k]}
          placeholder={opts.placeholder}
          disabled={opts.disabled}
          aria-invalid={errors[k] ? true : undefined}
          aria-describedby={describedBy}
          autoComplete={opts.type === 'password' ? 'new-password' : 'off'}
          onChange={(e) => set(k, e.target.value)}
        />
      )}
    </Field>
  )

  return (
    <>
      <div className="page-head">
        <h2>{editing ? `编辑数据源：${editing.name}` : `新建 ${type.label} 数据源`}</h2>
        <button type="button" onClick={onBack}>
          {editing ? '取消' : '上一步'}
        </button>
      </div>
      {!editing && (
        <ol className="steps" aria-label="步骤">
          <li>选择类型</li>
          <li aria-current="step">填写连接信息</li>
        </ol>
      )}
      {onImport && (
        <div className="bi-inline-row">
          <span className="muted">管理员为该类型配置了快照，不直连也可以使用。</span>
          <button type="button" onClick={onImport}>
            改为导入快照
          </button>
        </div>
      )}
      <div className="form-layout">
        <form
          aria-label="连接信息"
          onSubmit={(e) => {
            e.preventDefault()
            void save()
          }}
        >
          <fieldset>
            <legend>基本信息</legend>
            {text('name', '显示名称', { placeholder: '例如：销售数仓' })}
            {text('key', '标识', {
              hint: editing ? '标识创建后不可修改' : '数据集通过标识引用数据源，创建后不可修改',
              placeholder: '例如：sales_dw',
              disabled: editing !== undefined,
            })}
            {text('description', '描述', { placeholder: '数据内容、负责人等，可选' })}
          </fieldset>
          <fieldset>
            <legend>连接</legend>
            {type.needsHost && (
              <div className="row">
                {text('host', '主机', { placeholder: '域名或 IP' })}
                {text('port', '端口', { type: 'number' })}
              </div>
            )}
            {text('database', type.needsHost ? '数据库' : '内存库名称')}
            {type.supportsSchema && text('schema', 'Schema', { hint: schemaHint(type) })}
            <div className="row">
              {text('username', '用户名', { hint: '建议使用只读账号' })}
              {text('password', '密码', {
                type: 'password',
                placeholder: !editing?.hasPassword
                  ? ''
                  : storedPasswordFits(form, editing)
                    ? '已保存，留空则不修改'
                    : '主机、端口或用户名已修改，请重新输入',
              })}
            </div>
          </fieldset>
          <details>
            <summary>高级选项</summary>
            {type.needsHost && (
              <Field label="SSL 模式">
                {(id) => (
                  <select
                    id={id}
                    value={form.sslMode}
                    onChange={(e) => set('sslMode', e.target.value as SslMode)}
                  >
                    {type.sslModes.map((m) => (
                      <option key={m} value={m}>
                        {SSL_LABEL[m]}
                      </option>
                    ))}
                  </select>
                )}
              </Field>
            )}
            <div className="row">
              {text('connectTimeoutSeconds', '连接超时（秒）', { type: 'number' })}
              {text('maxPoolSize', '连接池大小', { type: 'number' })}
            </div>
            {type.params.length > 0 && (
              <Field
                label="连接参数"
                error={errors.params}
                hint={`每行一个 名称=值。可用：${type.params.join('、')}`}
              >
                {(id, describedBy) => (
                  <textarea
                    id={id}
                    rows={3}
                    value={form.params}
                    aria-describedby={describedBy}
                    onChange={(e) => set('params', e.target.value)}
                  />
                )}
              </Field>
            )}
          </details>

          {test && <TestPanel result={test.result} stale={test.fingerprint !== fingerprint} />}
          {failure && (
            <p role="alert" className="error">
              {failure}
            </p>
          )}

          <div className="actions">
            <button type="button" disabled={busy !== null} onClick={() => void runTest()}>
              {busy === 'test' ? '测试中…' : '测试连接'}
            </button>
            <button type="submit" className="primary" disabled={!canSave}>
              {busy === 'save' ? '保存中…' : '保存'}
            </button>
            {!canSave && busy === null && <span className="muted">连接信息测试通过后才能保存</span>}
          </div>
        </form>
        <aside className="help" aria-label="接入说明">
          <h3>接入说明</h3>
          <ul>
            <li>平台始终以只读方式连接，并在每次查询前校验权限。</li>
            <li>若数据库开启了访问白名单，请将平台服务器的出口 IP 加入白名单。</li>
            <li>密码加密存储，保存后不会再显示。</li>
          </ul>
          {type.grantExample && (
            <>
              <h4>创建只读账号示例</h4>
              <pre>{type.grantExample}</pre>
            </>
          )}
        </aside>
      </div>
    </>
  )
}

function TestPanel({ result, stale }: { result: TestResult; stale: boolean }) {
  if (result.ok) {
    return (
      <div role="status" className="test-result ok">
        <strong>{result.title}</strong>
        <span>
          {result.product} {result.version} · 耗时 {result.latencyMs} ms
        </span>
        {stale && <span className="warn">连接信息已修改，请重新测试。</span>}
      </div>
    )
  }
  return (
    <div role="alert" className="test-result bad">
      <strong>{result.title}</strong>
      <span>{result.hint}</span>
      {result.detail && (
        <details>
          <summary>原始报错</summary>
          <pre>{result.detail}</pre>
        </details>
      )}
    </div>
  )
}
