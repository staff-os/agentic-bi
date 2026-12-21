import { Button } from '@heroui/react'
import { Layers, PlugZap, RefreshCw } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { embeddingDraft, type EmbeddingView, type EmbeddingDraft } from '../../lib/models'
import { Field } from '../Field'
import { BiDialog } from '../ui'

export function EmbeddingPanel() {
  const [saved, setSaved] = useState<EmbeddingView | null>(null)
  const [draft, setDraft] = useState<EmbeddingDraft | null>(null)
  const [busy, setBusy] = useState('')
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [confirm, setConfirm] = useState(false)
  function load(data: EmbeddingView) {
    setSaved(data)
    setDraft(embeddingDraft(data))
  }
  useEffect(() => {
    let live = true
    api.embedding.get().then(
      (view) => {
        if (live) load(view)
      },
      (e: Error) => {
        if (live) setError(e.message)
      },
    )
    return () => {
      live = false
    }
  }, [])
  function patch(changes: Partial<EmbeddingDraft>) {
    setError('')
    setNotice('')
    if (draft) setDraft({ ...draft, ...changes })
  }
  async function act(action: 'save' | 'reset' | 'test' | 'reload' | 'disable') {
    if (busy) return
    setBusy(action)
    setError('')
    setNotice('')
    try {
      if (action === 'reload') {
        load(await api.embedding.get())
        return
      }
      if (!saved || !draft) return
      const data = {
        ...draft,
        url: draft.url.trim(),
        model: draft.model.trim(),
        apiKey: draft.apiKey.trim(),
      }
      if (action === 'test') {
        const probe = await api.embedding.test(saved.revision, data)
        setNotice('连接成功 · ' + probe.dimensions + ' 维 · 耗时 ' + probe.elapsedMs + ' ms')
      } else if (action === 'reset') {
        load(await api.embedding.reset(saved.revision))
        setNotice('已清除本租户的向量模型配置')
      } else {
        const view = await api.embedding.save(
          saved.revision,
          action === 'disable' ? { ...embeddingDraft(saved), enabled: false } : data,
        )
        load(view)
        setNotice(
          view.enabled
            ? '已启用 ' +
                view.model +
                ' · ' +
                view.dimensions +
                ' 维，下一次语义检索将自动建立索引。'
            : '已停用外部向量模型，当前使用本地检索。',
        )
      }
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy('')
      setConfirm(false)
    }
  }
  const custom = saved?.source === 'custom'
  return (
    <section
      aria-label="向量模型配置"
      className="max-w-4xl rounded-2xl border border-border bg-surface p-5 shadow-2xs"
    >
      <div className="mb-4 flex flex-wrap items-start justify-between gap-3 border-b border-separator pb-4">
        <div>
          <h3 className="flex items-center gap-2 text-base font-semibold">
            <Layers size={17} />
            语义检索模型
          </h3>
          <p className="mt-1.5 text-xs leading-relaxed text-muted">
            用于指标目录搜索和问数候选推荐。每个租户独立配置，不影响对话模型。
          </p>
        </div>
        <Button size="sm" variant="ghost" isDisabled={!!busy} onPress={() => void act('reload')}>
          <RefreshCw size={14} />
          重新加载
        </Button>
      </div>
      {!saved && !error && <p role="status">加载中…</p>}
      {saved && draft && (
        <>
          <div className="mb-5 flex flex-wrap items-center gap-3 rounded-xl bg-surface-secondary px-4 py-3">
            <span className="text-xs text-muted">当前生效</span>
            <strong className="break-all">
              {saved.enabled ? saved.model || '部署模型' : '本地文本向量'}
            </strong>
            {saved.enabled && saved.dimensions > 0 && (
              <span className="bi-num text-[var(--bi-teal)]">{saved.dimensions} 维</span>
            )}
            <span className="text-xs text-muted">
              {saved.source === 'deployment'
                ? '来自部署配置'
                : custom
                  ? saved.enabled
                    ? '租户配置'
                    : '租户配置已停用'
                  : '未配置外部服务'}
            </span>
            {custom && saved.enabled && (
              <Button
                size="sm"
                className="ml-auto"
                variant="secondary"
                isDisabled={!!busy}
                onPress={() => void act('disable')}
              >
                停用向量模型
              </Button>
            )}
          </div>
          <form
            aria-label="向量服务连接"
            className="flex flex-col gap-4"
            onSubmit={(e) => {
              e.preventDefault()
              void act(
                (e.nativeEvent as SubmitEvent).submitter?.getAttribute('value') === 'test'
                  ? 'test'
                  : 'save',
              )
            }}
          >
            <fieldset disabled={!!busy} className="flex min-w-0 flex-col gap-4">
              <legend className="mb-3 font-semibold">兼容 Embeddings 的接口</legend>
              <Field
                label="API 地址"
                hint="可填写服务根地址、以 /v1 结尾的地址或完整的 /embeddings 接口。"
              >
                {(id, h) => (
                  <input
                    id={id}
                    className="bi-input w-full"
                    type="url"
                    autoComplete="off"
                    required
                    maxLength={500}
                    value={draft.url}
                    onChange={(e) => patch({ url: e.target.value })}
                    aria-describedby={h}
                    placeholder="https://example.com/v1"
                  />
                )}
              </Field>
              <div className="bi-form-grid-2">
                <Field label="模型名称">
                  {(id) => (
                    <input
                      id={id}
                      className="bi-input"
                      value={draft.model}
                      required
                      maxLength={150}
                      onChange={(e) => patch({ model: e.target.value })}
                      placeholder="例如 bge-m3"
                    />
                  )}
                </Field>
                <Field label="超时时间（秒）">
                  {(id) => (
                    <input
                      id={id}
                      className="bi-input"
                      type="number"
                      min={1}
                      max={120}
                      required
                      value={draft.timeout || ''}
                      onChange={(e) => patch({ timeout: Number(e.target.value) })}
                    />
                  )}
                </Field>
              </div>
              <Field
                label="API Key"
                hint={
                  saved.hasKey
                    ? '留空保留原密钥。更改接口地址时须重新填写或清除原密钥。'
                    : '免鉴权服务可留空，填写的密钥将加密保存。'
                }
              >
                {(id, h) => (
                  <input
                    id={id}
                    className="bi-input"
                    type="password"
                    autoComplete="new-password"
                    aria-describedby={h}
                    value={draft.apiKey}
                    placeholder={saved.hasKey && !draft.clearKey ? '••••••••' : '选填'}
                    disabled={draft.clearKey}
                    maxLength={4096}
                    onChange={(e) => patch({ apiKey: e.target.value })}
                  />
                )}
              </Field>
              <div className="bi-choice-group flex-wrap">
                <label className="bi-choice">
                  <input
                    type="checkbox"
                    checked={draft.enabled}
                    onChange={(e) => patch({ enabled: e.target.checked })}
                  />
                  保存后启用
                </label>
                {saved.hasKey && (
                  <label className="bi-choice">
                    <input
                      type="checkbox"
                      checked={draft.clearKey}
                      onChange={(e) => patch({ clearKey: e.target.checked, apiKey: '' })}
                    />
                    清除原密钥
                  </label>
                )}
              </div>
            </fieldset>
            <p className="text-xs leading-relaxed text-muted">
              测试只发送两条固定样例。启用后，服务将接收用户可见的指标描述、关联名称和搜索词。请求失败时自动使用本地检索。
            </p>
            <div className="flex flex-wrap items-center gap-2 border-t border-separator pt-4">
              <Button type="submit" size="sm" isDisabled={!!busy}>
                {busy === 'save' ? '保存中…' : '保存配置'}
              </Button>
              <Button
                type="submit"
                value="test"
                name="action"
                size="sm"
                variant="secondary"
                isDisabled={!!busy}
              >
                <PlugZap size={14} />
                {busy === 'test' ? '测试中…' : '测试连接'}
              </Button>
              {custom && (
                <Button
                  size="sm"
                  type="button"
                  className="ml-auto"
                  variant="ghost"
                  isDisabled={!!busy}
                  onPress={() => setConfirm(true)}
                >
                  清除配置
                </Button>
              )}
            </div>
          </form>
          {confirm && (
            <BiDialog
              title="清除向量模型配置"
              onClose={() => setConfirm(false)}
              footer={
                <>
                  <Button size="sm" variant="secondary" onPress={() => setConfirm(false)}>
                    取消
                  </Button>
                  <Button size="sm" isDisabled={!!busy} onPress={() => void act('reset')}>
                    确认清除
                  </Button>
                </>
              }
            >
              删除本租户的地址和密钥后，将恢复
              {saved.deploymentAvailable ? '部署模型' : '本地文本向量'}。
            </BiDialog>
          )}
        </>
      )}
      {error && (
        <p className="mt-3 text-danger" role="alert">
          {error}
        </p>
      )}
      {notice && (
        <p className="bi-num mt-3 text-[var(--bi-teal)]" role="status">
          {notice}
        </p>
      )}
    </section>
  )
}
