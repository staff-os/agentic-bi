export interface LineageTarget {
  kind: string
  key: string
  table?: string
  column?: string
  widget?: string
  version?: number
}

export interface LineageEntry extends LineageTarget {
  name: string
}
export interface LineageResult {
  complete: boolean
  graph: ImpactNetwork
}

export interface ImpactTarget {
  type: 'metric' | 'dataset' | 'field'
  key: string
  version: number
}

export interface ImpactItem {
  id: string
  kind: string
  key: string
  name: string
  paths: string[]
}

export interface ImpactNode {
  id: string
  kind: string
  name: string
}

export interface ImpactNetwork {
  nodes: ImpactNode[]
  routes: string[][]
}

export interface ImpactPreview {
  currentGraph?: ImpactNetwork | null
  draftGraph?: ImpactNetwork | null
  focusId?: string
  previewId: string
  modelVersion: number
  checkedAt: number
  engine: string
  reason: string
  complete: boolean
  items: ImpactItem[]
}

export interface ImpactResult {
  id: string
  state: 'OK' | 'REVIEW' | 'EXISTING' | 'REGRESSION'
  detail: string
}

export const impactNames: Record<string, string> = {
  source: '数据源',
  table: '物理表',
  column: '物理列',
  all: '全局概览',
  dataset: '数据集',
  field: '字段',
  caliber: '口径版本',
  widget: '图表',
  dashboard: '已发布看板',
  draft: '看板草稿',
  verified: '已验证问句',
  metric: '关联指标',
  schedule: '经营报告',
  analysis: '自助分析',
  alert: '告警',
  subscription: '订阅',
}

export function groupImpact(items: ImpactItem[]) {
  const groups = new Map<string, ImpactItem[]>()
  for (const item of items) {
    const group = groups.get(item.kind) ?? []
    group.push(item)
    groups.set(item.kind, group)
  }
  return Array.from(groups)
}
