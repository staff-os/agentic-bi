import type { AssetRef, TimeBinding } from './ontology'

export type Term = { key: string; name: string }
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
  asOf: string | null
  start: string
  end: string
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
    catalog: (datasets: string[]) => post<BusinessCatalog>('catalog', { datasets }),
    values: (q: BusinessSelection) => post<ValueOption[]>('values', q),
    prepare: (q: BusinessSelection) => post<Prepared>('prepare', q),
    execute: (session: string, id: string, datasets: string[]) =>
      post<undefined>('execute', { session, id, datasets }),
  }
}
