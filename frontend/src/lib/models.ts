export const providers = {
  OpenAI: { name: 'OpenAI', url: 'https://api.openai.com/v1' },
  DeepSeek: { name: 'DeepSeek', url: 'https://api.deepseek.com/v1' },
  Qwen: { name: '通义千问', url: '' },
  Ollama: { name: 'Ollama', url: 'http://localhost:11434/v1' },
  Custom: { name: '自定义兼容接口', url: '' },
}
export type Provider = keyof typeof providers
export type Routing = { query: string; analysis: string; fallback: string }
export type ModelOptions = { models: { id: string; name: string }[]; routing: Routing }
export type Connection = {
  name: string
  provider: Provider
  url: string
  model: string
  timeout: number
  enabled: boolean
}
export type ModelDraft = Connection & { apiKey?: string; clearKey?: boolean }
export type ManagedModel = Connection & {
  id: string
  hasKey: boolean
  usage: { calls: number; failures: number; elapsedMs: number; tokens: number; reported: number }
}
export interface ModelOverview {
  revision: number
  models: ManagedModel[]
  options: ModelOptions
}

export function defaultLabel(options: ModelOptions | null) {
  if (!options) return '系统默认'
  const name = (id: string) => options.models.find((x) => x.id === id)?.name ?? '规则引擎'
  const { query, analysis } = options.routing
  return query === analysis
    ? '默认 · ' + name(query)
    : '问数 ' + name(query) + ' / 归因 ' + name(analysis)
}
export function connection(m: ManagedModel): Connection {
  const { name, provider, url, model, timeout, enabled } = m
  return { name, provider, url, model, timeout, enabled }
}

export interface EmbeddingView {
  revision: number
  source: 'deployment' | 'local' | 'custom'
  url: string
  model: string
  timeout: number
  enabled: boolean
  hasKey: boolean
  dimensions: number
  deploymentAvailable: boolean
}
export type EmbeddingDraft = Pick<EmbeddingView, 'url' | 'model' | 'timeout' | 'enabled'> & {
  apiKey: string
  clearKey: boolean
}
export type EmbeddingProbe = { dimensions: number; elapsedMs: number }
export function embeddingDraft(view: EmbeddingView): EmbeddingDraft {
  return {
    url: view.url,
    model: view.model,
    timeout: view.timeout,
    enabled: view.source === 'custom' ? view.enabled : true,
    apiKey: '',
    clearKey: false,
  }
}
