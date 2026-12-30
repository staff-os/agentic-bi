import type { AssetRef, TimeBinding } from './ontology'

export type Term = { key: string; name: string }
export type QueryPilots = {
  revision: number
  language: 'OFF' | 'SHADOW' | 'ACTIVE'
  multiFact: boolean
  temporal: boolean
  businessChatMode: 'OFF' | 'SHADOW' | 'ACTIVE'
}
export type BusinessAction =
  | { action: 'select'; option: string }
  | { action: 'setAsOf'; asOf: string }
  | { action: 'confirm' | 'cancel' | 'adjust' }
export type BusinessCard = {
  originSeq: number
  parentCardSeq?: number
  title: string
  descriptions: string[]
  options: ValueOption[]
  precision?: 'DATE' | 'TIMESTAMP' | 'PERIOD'
  expiresAt: string
  actionable: boolean
}
export type BusinessControls = {
  activeSeq?: number
  original: (seq: number) => string | undefined
  blocked: boolean
  submit: (cardSeq: number, action: BusinessAction) => void
}
export type FactCalculation = 'DIFFERENCE' | 'RATIO'
export type FactGrain = 'day' | 'week' | 'month' | 'quarter' | 'year'
export interface ObjectCard {
  ref: AssetRef
  label: string
  key: string
  grain: string
  timeRole: string
  metrics: Term[]
  groups: Term[]
  properties: string[]
}
export interface PathCard {
  ref: AssetRef
  label: string
  mode: TimeBinding['mode']
  source: AssetRef
  target: AssetRef
  precision?: 'DATE' | 'TIMESTAMP' | null
  groups: Term[]
}
export interface BusinessCatalog {
  objects: ObjectCard[]
  paths: PathCard[]
}
export interface BusinessSelection {
  session: string
  datasets: string[]
  measures: { asset: AssetRef; metric: string }[]
  groupKey: string | null
  filterKey: string | null
  option: string | null
  relation: AssetRef | null
  relations?: AssetRef[]
  calculation?: FactCalculation | null
  grain?: FactGrain | null
  asOf: string | null
  start: string
  end: string
}

/** 跨事实的两条路径必须指向同一目标版本，且归属时点类型完全一致。 */
export function alignedPaths(paths: PathCard[], first: PathCard, peer: ObjectCard) {
  return paths.filter(
    (p) =>
      p.source.id === peer.ref.id &&
      p.source.revision === peer.ref.revision &&
      p.target.id === first.target.id &&
      p.target.revision === first.target.revision &&
      p.target.kind === first.target.kind &&
      p.mode === first.mode &&
      p.precision === first.precision &&
      p.groups.some((g) => first.groups.some((d) => d.key === g.key)),
  )
}
export interface ValueOption {
  id: string
  label: string
}
export interface Prepared {
  id: string
  title: string
  descriptions: string[]
  expires: string
}

export function commonGroups(selected: ObjectCard[]) {
  return (
    selected[0]?.groups.filter((g) =>
      selected.every((a) => a.groups.some((k) => k.key === g.key)),
    ) ?? []
  )
}

export function businessApi(call: <T>(path: string, init?: RequestInit) => Promise<T>) {
  const post = <T>(op: string, data: unknown) =>
    call<T>('/api/v1/ontology/explore/' + op, { method: 'POST', body: JSON.stringify(data) })
  return {
    act: (session: string, cardSeq: number, choice: BusinessAction, datasets: string[]) =>
      call<{ accepted: boolean; operationId: string }>(
        `/api/v1/sessions/${encodeURIComponent(session)}/business-actions`,
        { method: 'POST', body: JSON.stringify({ cardSeq, ...choice, datasets }) },
      ),
    settings: () => call<QueryPilots>('/api/v1/ontology/explore/pilots'),
    configure: (settings: QueryPilots) =>
      call<QueryPilots>('/api/v1/ontology/explore/pilots', {
        method: 'PUT',
        body: JSON.stringify(settings),
      }),
    interpret: (session: string, text: string, datasets: string[]) =>
      post<Prepared>('interpret', { session, text, datasets }),
    catalog: (datasets: string[]) => post<BusinessCatalog>('catalog', { datasets }),
    values: (q: BusinessSelection) => post<ValueOption[]>('values', q),
    prepare: (q: BusinessSelection) => post<Prepared>('prepare', q),
    execute: (session: string, id: string, datasets: string[]) =>
      post<undefined>('execute', { session, id, datasets }),
  }
}
