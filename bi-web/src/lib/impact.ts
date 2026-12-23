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

export interface ImpactPreview {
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
