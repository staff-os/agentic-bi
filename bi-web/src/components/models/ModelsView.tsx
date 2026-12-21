import { Button } from '@heroui/react'
import { Cpu, Plus, RefreshCw, Trash2, Pencil, PlugZap } from 'lucide-react'
import { useState, useEffect } from 'react'
import { api } from '../../lib/api'
import {
  providers,
  connection,
  type ManagedModel,
  type ModelOverview,
  type ModelOptions,
  type Routing,
} from '../../lib/models'
import { Field } from '../Field'
import { BiDialog, BiSelect, PageHeader, PageShell } from '../ui'
import { EmbeddingPanel } from './EmbeddingPanel'
import { ModelForm } from './ModelForm'

export function ModelsView() {
  const [embedding, setEmbedding] = useState(false)
  const [data, setData] = useState<ModelOverview | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [editing, setEditing] = useState<ManagedModel | 'new' | null>(null)
  const [removing, setRemoving] = useState<ManagedModel | null>(null)
  useEffect(() => {
    let active = true
    api.models.list().then(
      (x) => {
        if (active) setData(x)
      },
      (e: Error) => {
        if (active) setError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [])
  async function run(work: () => Promise<ModelOverview>, message: string) {
    setBusy(true)
    setNotice('')
    setError('')
    try {
      setData(await work())
      setNotice(message)
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  async function test(m: ManagedModel) {
    setBusy(true)
    setNotice('')
    setError('')
    try {
      const result = await api.models.test(m.id, connection(m))
      setNotice(m.name + ' 连接成功，耗时 ' + result.elapsedMs + ' ms')
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <PageShell ariaLabel="大模型管理" className="text-sm">
      <PageHeader
        title="大模型管理"
        subtitle="配置问数、归因和语义检索使用的模型。保存后从下一次请求开始生效。"
        actions={
          !embedding && (
            <>
              <Button
                size="sm"
                variant="ghost"
                isDisabled={busy}
                onPress={() => void run(api.models.list, '已刷新配置和调用统计')}
              >
                <RefreshCw size={14} />
                刷新
              </Button>
              <Button size="sm" isDisabled={!data || busy} onPress={() => setEditing('new')}>
                <Plus size={15} />
                新增模型
              </Button>
            </>
          )
        }
      />
      <div
        role="group"
        aria-label="模型类型"
        className="mb-5 inline-flex rounded-xl bg-surface-secondary p-1"
      >
        <Button
          size="sm"
          variant={embedding ? 'ghost' : 'secondary'}
          aria-pressed={!embedding}
          onPress={() => setEmbedding(false)}
        >
          对话模型
        </Button>
        <Button
          size="sm"
          variant={embedding ? 'secondary' : 'ghost'}
          aria-pressed={embedding}
          onPress={() => setEmbedding(true)}
        >
          向量模型（Embedding）
        </Button>
      </div>
      {embedding ? (
        <EmbeddingPanel />
      ) : (
        <>
          {error && (
            <p role="alert" className="mb-3 text-danger">
              {error}
            </p>
          )}
          {notice && (
            <p role="status" className="mb-3 text-sm text-foreground">
              {notice}
            </p>
          )}
          {!data && !error && <p role="status">加载中…</p>}
          {data && (
            <>
              <RoutingForm
                key={data.revision}
                options={data.options}
                busy={busy}
                save={(route) =>
                  void run(() => api.models.route(data.revision, route), '默认模型已更新')
                }
              />
              <section aria-label="已配置模型" className="mt-7">
                <div className="mb-3 flex flex-wrap items-baseline justify-between gap-2">
                  <h3 className="text-base font-semibold">
                    模型与调用统计{' '}
                    <span className="bi-num ml-1 text-sm text-muted">{data.models.length}</span>
                  </h3>
                  <p className="text-xs text-muted">累计请求包含重试，连接测试不计入统计。</p>
                </div>
                <div className="divide-y divide-separator rounded-xl border border-border bg-surface">
                  {!data.models.length && (
                    <div className="flex flex-col items-center gap-2 px-5 py-10 text-center">
                      <Cpu aria-hidden="true" className="mb-1 text-muted" size={26} />
                      <h4 className="font-semibold">还没有添加模型</h4>
                      <p className="text-xs text-muted">
                        添加模型后，可在这里查看调用次数、平均耗时、Token 用量和失败率。
                      </p>
                      <Button
                        size="sm"
                        variant="secondary"
                        className="mt-2"
                        onPress={() => setEditing('new')}
                      >
                        添加第一个模型
                      </Button>
                    </div>
                  )}
                  {data.models.map((m) => {
                    const u = m.usage
                    const stats = [
                      ['请求次数', String(u.calls)],
                      ['平均耗时', u.calls ? Math.round(u.elapsedMs / u.calls) + ' ms' : '—'],
                      [
                        'Token 用量',
                        u.reported
                          ? u.tokens.toLocaleString() + (u.reported < u.calls ? ' *' : '')
                          : '—',
                      ],
                      ['失败率', u.calls ? ((100 * u.failures) / u.calls).toFixed(1) + '%' : '—'],
                    ]
                    return (
                      <article
                        aria-label={m.name}
                        key={m.id}
                        className="flex min-w-0 flex-col gap-4 px-5 py-4"
                      >
                        <div className="flex flex-wrap items-center justify-between gap-3">
                          <div className="min-w-0">
                            <div className="flex flex-wrap items-center gap-2">
                              <h4 className="m-0 font-semibold break-all">{m.name}</h4>
                              <span className="inline-flex items-center gap-1.5 text-xs text-muted">
                                <span
                                  className={
                                    'h-1.5 w-1.5 rounded-full ' +
                                    (m.enabled ? 'bg-[var(--bi-teal)]' : 'bg-muted')
                                  }
                                />
                                {m.enabled ? '已启用' : '已停用'}
                              </span>
                            </div>
                            <p className="mt-1 text-xs break-all text-muted">
                              {providers[m.provider].name} · <span className="mono">{m.model}</span>{' '}
                              · {m.timeout} 秒 · {m.hasKey ? '密钥已加密' : '未设密钥'}
                            </p>
                          </div>
                          <div className="bi-inline-row flex-wrap">
                            <Button
                              size="sm"
                              variant="ghost"
                              isDisabled={busy}
                              onPress={() => void test(m)}
                            >
                              <PlugZap size={14} />
                              测试连接
                            </Button>
                            <Button
                              size="sm"
                              variant="ghost"
                              isDisabled={busy}
                              onPress={() => setEditing(m)}
                            >
                              <Pencil size={13} />
                              编辑
                            </Button>
                            <Button
                              size="sm"
                              variant="secondary"
                              isDisabled={busy}
                              onPress={() =>
                                void run(
                                  () =>
                                    api.models.save(data.revision, m.id, {
                                      ...connection(m),
                                      enabled: !m.enabled,
                                    }),
                                  m.enabled
                                    ? '已停用，原有引用已改用规则引擎'
                                    : '已启用，可在问数工作台选择',
                                )
                              }
                            >
                              {m.enabled ? '停用' : '启用'}
                            </Button>
                            <Button
                              isIconOnly
                              size="sm"
                              variant="ghost"
                              aria-label={'删除' + m.name}
                              isDisabled={busy}
                              onPress={() => setRemoving(m)}
                            >
                              <Trash2 size={15} />
                            </Button>
                          </div>
                        </div>
                        <dl className="grid grid-cols-2 gap-3 rounded-lg bg-surface-secondary/60 px-4 py-3 sm:grid-cols-4">
                          {stats.map(([key, val]) => (
                            <div key={key}>
                              <dt className="text-xs text-muted">{key}</dt>
                              <dd className="bi-num mt-1 text-base font-medium">{val}</dd>
                            </div>
                          ))}
                        </dl>
                      </article>
                    )
                  })}
                </div>
                {data.models.length > 0 && (
                  <p className="mt-3 text-xs text-muted">
                    失败率按接口请求计算。Token 仅统计服务返回的用量，星号表示部分请求未提供用量。
                  </p>
                )}
              </section>
              {editing && (
                <ModelForm
                  initial={editing === 'new' ? null : editing}
                  revision={data.revision}
                  close={() => setEditing(null)}
                  saved={(next) => {
                    setData(next)
                    setEditing(null)
                    setError('')
                    setNotice('模型已保存')
                  }}
                />
              )}
              {removing && (
                <BiDialog
                  title="删除模型"
                  onClose={() => setRemoving(null)}
                  footer={
                    <>
                      <Button size="sm" variant="secondary" onPress={() => setRemoving(null)}>
                        取消
                      </Button>
                      <Button
                        size="sm"
                        onPress={() => {
                          setRemoving(null)
                          void run(
                            () => api.models.remove(data.revision, removing.id),
                            '模型已删除',
                          )
                        }}
                      >
                        确认删除
                      </Button>
                    </>
                  }
                >
                  <p className="text-sm break-all">
                    确定删除「{removing.name}
                    」及其调用统计？使用它的默认配置将切换到规则引擎，历史回答保留。
                  </p>
                </BiDialog>
              )}
            </>
          )}
        </>
      )}
    </PageShell>
  )
}

function RoutingForm({
  options,
  busy,
  save,
}: {
  options: ModelOptions
  busy: boolean
  save: (route: Routing) => void
}) {
  const [route, setRoute] = useState(options.routing)
  const keys = ['query', 'analysis', 'fallback'] as const
  const labels = { query: '问数默认模型', analysis: '归因默认模型', fallback: '失败时切换到' }
  const changed = keys.some((k) => route[k] !== options.routing[k])
  return (
    <form
      aria-label="默认模型设置"
      className="rounded-xl border border-border bg-surface p-5"
      onSubmit={(e) => {
        e.preventDefault()
        save(route)
      }}
    >
      <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-base font-semibold">默认模型与降级策略</h3>
        <Button type="submit" size="sm" variant="secondary" isDisabled={!changed || busy}>
          保存默认设置
        </Button>
      </div>
      <div className="bi-form-grid-3">
        {keys.map((k) => (
          <Field key={k} label={labels[k]}>
            {(id) => (
              <BiSelect
                id={id}
                disabled={busy}
                value={route[k]}
                onChange={(e) => setRoute({ ...route, [k]: e.target.value })}
              >
                {options.models.map((x) => (
                  <option key={x.id} value={x.id}>
                    {x.name}
                  </option>
                ))}
              </BiSelect>
            )}
          </Field>
        ))}
      </div>
      <p className="mt-3 text-xs leading-relaxed text-muted">
        工作台指定的模型优先。备用模型不可用或与当前模型相同时，使用本地规则引擎。
      </p>
    </form>
  )
}
