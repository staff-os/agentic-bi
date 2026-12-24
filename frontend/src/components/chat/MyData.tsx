import { Alert, Button, Card, Chip } from '@heroui/react'
import { ArrowRight, Database, Layers } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import type { FieldPanel } from '../../lib/analysis'
import type { PinnedDataset } from '../../lib/workspace'
import { EmptyState, PageHeader, PageShell } from '../ui'

/** Metrics shown on a card before 等. */
const SHOWN = 6

/** The datasets I can ask about, each with its metrics and dimensions, and a way to ask. */
export function MyData({ onAsk }: { onAsk: (d: PinnedDataset) => void }) {
  const [panel, setPanel] = useState<FieldPanel | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    api.analysis.fields().then(setPanel, (e: Error) => setError(e.message))
  }, [])

  return (
    <PageShell className="my-data">
      <PageHeader
        title="我的数据"
        subtitle="选择有可用指标的数据集去提问，问题只在所选数据里找指标。"
      />

      {error && (
        <Alert status="danger" className="mb-4" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}

      {panel && panel.datasets.length === 0 && (
        <EmptyState
          icon={<Database className="h-5 w-5" aria-hidden="true" />}
          title="还没有可以提问的数据。"
          description="请联系数据管理员发布或授权数据集后即可在这里查看。"
        />
      )}

      <ul className="data-cards m-0 grid list-none gap-4 p-0 sm:grid-cols-2 lg:grid-cols-3">
        {panel?.datasets.map((d) => {
          const metrics = panel.metrics.filter((m) => m.datasets.includes(d.key))
          const dims = panel.dimensions.filter((x) => x.datasets.includes(d.key))
          return (
            <li key={d.key}>
              <Card className="data-card flex h-full flex-col justify-between rounded-2xl border border-border bg-surface p-5 shadow-xs transition-all duration-150 hover:border-accent/40 hover:shadow-md">
                <article aria-label={d.name} className="flex h-full flex-col justify-between gap-4">
                  <div className="flex flex-col gap-3">
                    <div className="flex items-start justify-between gap-2">
                      <div className="flex items-center gap-2.5">
                        <span
                          aria-hidden="true"
                          className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-accent-soft text-accent-soft-foreground"
                        >
                          <Layers className="h-4 w-4" />
                        </span>
                        <h3 className="m-0 text-base font-semibold tracking-tight text-foreground">
                          {d.name}
                        </h3>
                      </div>
                      <Chip size="sm" variant="soft" color="accent" className="shrink-0">
                        {metrics[0]?.domainName ?? d.domain}
                      </Chip>
                    </div>

                    <p className="muted bi-num m-0 text-xs text-muted">
                      {metrics[0]?.domainName ?? d.domain} · {metrics.length} 个指标 · {dims.length}{' '}
                      个维度
                    </p>

                    <div className="flex flex-col gap-1.5 rounded-xl bg-surface-secondary/70 p-3 text-xs leading-relaxed">
                      <p className="m-0 text-foreground">
                        <span className="muted font-medium text-muted">指标：</span>
                        {metrics.length === 0
                          ? '暂无'
                          : metrics
                              .slice(0, SHOWN)
                              .map((m) => m.name)
                              .join('、') + (metrics.length > SHOWN ? ' 等' : '')}
                      </p>
                      <p className="m-0 text-foreground">
                        <span className="muted font-medium text-muted">维度：</span>
                        {dims.map((x) => x.name).join('、') || '暂无'}
                      </p>
                    </div>
                  </div>

                  <div className="flex flex-wrap items-center justify-end gap-2 pt-1">
                    {metrics.length === 0 && (
                      <p className="m-0 flex-1 text-xs leading-relaxed text-muted">
                        暂无可用指标。请选择其他数据集，或联系数据管理员配置指标和权限。
                      </p>
                    )}
                    <Button
                      type="button"
                      variant="secondary"
                      size="sm"
                      className="gap-1.5"
                      isDisabled={metrics.length === 0}
                      onPress={() => {
                        if (metrics.length > 0) onAsk({ key: d.key, name: d.name })
                      }}
                    >
                      <span>去提问</span>
                      <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
                    </Button>
                  </div>
                </article>
              </Card>
            </li>
          )
        })}
      </ul>
    </PageShell>
  )
}
