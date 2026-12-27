import { Button } from '@heroui/react'
import { useState } from 'react'
import { api } from '../../lib/api'
import {
  providers,
  type Provider,
  type ManagedModel,
  type ModelOverview,
  type ModelDraft,
} from '../../lib/models'
import { Field } from '../Field'
import { BiDialog, BiSelect } from '../ui'

export function ModelForm({
  initial,
  revision,
  close,
  saved,
}: {
  initial: ManagedModel | null
  revision: number
  close: () => void
  saved: (data: ModelOverview) => void
}) {
  const [provider, setProvider] = useState<Provider>(initial?.provider ?? 'OpenAI')
  const [url, setUrl] = useState(initial?.url ?? providers.OpenAI.url)
  const [key, setKey] = useState('')
  const [clear, setClear] = useState(false)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  const [error, setError] = useState('')
  const [enabled, setEnabled] = useState(initial?.enabled ?? true)
  const title = initial ? '编辑模型' : '新增模型'
  async function send(form: HTMLFormElement, test: boolean) {
    const values = new FormData(form)
    const data: ModelDraft = {
      provider,
      name: String(values.get('name')).trim(),
      url: url.trim(),
      model: String(values.get('model')).trim(),
      timeout: Number(values.get('timeout')),
      enabled,
      apiKey: key.trim(),
      clearKey: clear,
    }
    setError('')
    setMessage('')
    setBusy(true)
    try {
      if (test) {
        const result = await api.models.test(initial?.id ?? '', data)
        setMessage('连接成功，耗时 ' + result.elapsedMs + ' ms')
      } else {
        saved(await api.models.save(revision, initial?.id ?? '', data))
      }
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <BiDialog
      wide
      title={title}
      busy={busy}
      subtitle="使用兼容 Chat Completions 的接口。测试连接只发送固定的测试消息。"
      onClose={close}
      footer={
        <div className="flex w-full flex-wrap items-center gap-2">
          <Button
            type="submit"
            form="bi-model-editor"
            name="action"
            value="test"
            size="sm"
            variant="secondary"
            className="shrink-0"
            isDisabled={busy}
          >
            测试连接
          </Button>
          {error && (
            <p role="alert" className="text-xs text-danger">
              {error}
            </p>
          )}
          {(busy || message) && (
            <p role="status" className="text-xs text-muted">
              {busy ? '正在处理…' : message}
            </p>
          )}
          <Button
            size="sm"
            className="ml-auto"
            variant="secondary"
            onPress={close}
            isDisabled={busy}
          >
            取消
          </Button>
          <Button type="submit" form="bi-model-editor" size="sm" isDisabled={busy}>
            保存模型
          </Button>
        </div>
      }
    >
      <form
        id="bi-model-editor"
        aria-label={title}
        className="flex min-w-0 flex-col gap-5 text-sm"
        onChange={() => {
          setMessage('')
          setError('')
        }}
        onSubmit={(e) => {
          e.preventDefault()
          const button = (e.nativeEvent as SubmitEvent).submitter
          if (!busy) void send(e.currentTarget, button?.getAttribute('value') === 'test')
        }}
      >
        <fieldset className="flex min-w-0 flex-col gap-3" disabled={busy}>
          <legend className="mb-3 font-semibold">基本信息</legend>
          <div className="bi-form-grid-2">
            <Field label="供应商">
              {(id) => (
                <BiSelect
                  id={id}
                  value={provider}
                  onChange={(e) => {
                    const p = e.target.value as Provider
                    setProvider(p)
                    setUrl(providers[p].url)
                    setKey('')
                    setClear(false)
                  }}
                >
                  {Object.entries(providers).map(([k, v]) => (
                    <option key={k} value={k}>
                      {v.name}
                    </option>
                  ))}
                </BiSelect>
              )}
            </Field>
            <Field label="显示名称">
              {(id) => (
                <input
                  id={id}
                  name="name"
                  defaultValue={initial?.name}
                  placeholder="工作台中显示的名称"
                  required
                  maxLength={60}
                />
              )}
            </Field>
          </div>
          <div className="bi-form-grid-2">
            <Field label="模型名称">
              {(id) => (
                <input
                  id={id}
                  name="model"
                  defaultValue={initial?.model}
                  placeholder="填写服务端模型 ID"
                  required
                  maxLength={150}
                />
              )}
            </Field>
            <Field label="超时时间（秒）">
              {(id) => (
                <input
                  id={id}
                  type="number"
                  name="timeout"
                  min={1}
                  max={120}
                  required
                  defaultValue={initial?.timeout ?? 25}
                />
              )}
            </Field>
          </div>
          <div className="bi-choice-group">
            <label className="bi-choice">
              <input
                type="checkbox"
                checked={enabled}
                onChange={(e) => setEnabled(e.target.checked)}
              />
              在工作台启用
            </label>
          </div>
          {initial?.enabled && !enabled && (
            <p className="text-xs text-muted">停用后，使用此模型的默认配置将改为规则引擎。</p>
          )}
        </fieldset>
        <fieldset
          className="flex min-w-0 flex-col gap-3 border-t border-separator pt-2"
          disabled={busy}
        >
          <legend className="pr-3 font-semibold">连接设置</legend>
          <Field
            label="API 地址"
            hint={
              provider === 'Qwen'
                ? '请从百炼控制台复制对应地域和业务空间的兼容接口地址。'
                : provider === 'Ollama'
                  ? 'localhost 指后端所在主机或容器。'
                  : '填写服务根地址、/v1 地址或完整的 /chat/completions 地址。'
            }
          >
            {(id, h) => (
              <input
                id={id}
                aria-describedby={h}
                type="url"
                autoComplete="off"
                value={url}
                onChange={(e) => setUrl(e.target.value)}
                required
                maxLength={500}
                placeholder="https://example.com/v1"
              />
            )}
          </Field>
          <Field
            label="API Key"
            hint={
              initial?.hasKey
                ? '留空保留原密钥。变更地址时，请重新输入或清除原密钥。'
                : '免鉴权服务可以留空。密钥由后端加密保存。'
            }
          >
            {(id, h) => (
              <input
                id={id}
                aria-describedby={h}
                type="password"
                autoComplete="new-password"
                value={key}
                onChange={(e) => setKey(e.target.value)}
                disabled={clear}
                maxLength={4096}
                placeholder={initial?.hasKey && !clear ? '••••••••' : '输入 API Key'}
              />
            )}
          </Field>
          {initial?.hasKey && (
            <div className="bi-choice-group">
              <label className="bi-choice">
                <input
                  type="checkbox"
                  checked={clear}
                  onChange={(e) => {
                    setClear(e.target.checked)
                    setKey('')
                  }}
                />
                清除原密钥
              </label>
            </div>
          )}
        </fieldset>
      </form>
    </BiDialog>
  )
}
