import { Button } from '@heroui/react'
import { Undo2 } from 'lucide-react'
import { useState } from 'react'
import { formatTime } from '../lib/datasource'
import { modes, rate, type Mode, type Workspace } from '../lib/hints'
import { BiSelect, ConfirmDialog } from './ui'
import { Field } from './Field'

const descriptions: Record<Mode, string> = {
  OFF: '仅使用基础候选，暂停词义匹配和效果统计。',
  SHADOW: '后台试算业务词义，用户继续看到基础候选。',
  ACTIVE: '向用户展示匹配的指标与口径，点选后按当前权限取数。',
}

export function RecallSettings({
  w,
  busy,
  apply,
}: {
  w: Workspace
  busy: boolean
  apply: (next?: Mode) => Promise<void>
}) {
  const { setting, canManage, tenant, configured, counts } = w.runtime
  const [mode, setMode] = useState(w.mode)
  const [rollback, setRollback] = useState(false)
  const mappings = [...configured, ...w.active.concepts.filter((c) => c.enabled)]
  const indicators = ['匹配次数', '命中次数', '命中率', '组合命中', '候选变化']
  const comparison = counts.map((row) => ({
    mode: row.mode,
    values: [row.checks, row.hits, rate(row.hits, row.checks), row.composed, row.changed],
  }))
  const active = counts.find((x) => x.mode === 'ACTIVE')
  return (
    <section aria-label="业务词义召回" className="flex min-w-0 flex-col gap-4 text-sm">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h4 className="m-0 font-semibold">
            租户 {tenant} · 当前{w.mode === 'ACTIVE' ? '已启用' : modes[w.mode]}
          </h4>
          <p className="my-1 text-xs text-muted">
            {setting.actor && setting.changedAt
              ? setting.actor + ' 于 ' + formatTime(setting.changedAt) + ' 更新'
              : '沿用部署默认模式'}{' '}
            · 可见映射 {mappings.length} 条，其中 {mappings.filter((m) => m.topic).length}{' '}
            条配置了组合主题
          </p>
        </div>
        {canManage && setting.previous && (
          <Button
            variant="secondary"
            size="sm"
            isDisabled={busy}
            aria-haspopup="dialog"
            onPress={() => setRollback(true)}
          >
            <Undo2 className="h-4 w-4" aria-hidden="true" />
            回退到{modes[setting.previous]}
          </Button>
        )}
      </div>
      {rollback && canManage && setting.previous && (
        <ConfirmDialog
          title="回退召回模式"
          name={`租户 ${tenant} · ${modes[w.mode]} → ${modes[setting.previous]}`}
          description="从本租户下一次问数起生效。业务词义目录和已发布的映射保持不变。"
          action="确认回退"
          busy={busy}
          onClose={() => setRollback(false)}
          onConfirm={() => void apply().then(() => setRollback(false))}
        />
      )}
      {canManage ? (
        <div className="flex flex-wrap items-start gap-3">
          <div className="w-full sm:max-w-sm">
            <Field label="召回模式" hint={descriptions[mode]}>
              {(id, desc) => (
                <BiSelect
                  id={id}
                  aria-describedby={desc}
                  value={mode}
                  disabled={busy}
                  onChange={(event) => setMode(event.target.value as Mode)}
                >
                  {(['OFF', 'SHADOW', 'ACTIVE'] as const).map((key) => (
                    <option key={key} value={key}>
                      {modes[key]}
                    </option>
                  ))}
                </BiSelect>
              )}
            </Field>
          </div>
          <Button
            className="mt-5"
            variant="primary"
            size="sm"
            isDisabled={busy || mode === w.mode}
            onPress={() => apply(mode)}
          >
            应用模式
          </Button>
        </div>
      ) : (
        <p className="m-0 text-muted">{descriptions[w.mode]} 模式由租户管理员调整。</p>
      )}
      <p className="m-0 text-xs text-muted">
        切换和回退对本租户下一次问数生效。恢复词义目录请在「版本历史」中创建回滚提案。
      </p>
      {!mappings.some((m) => m.topic) && (
        <p className="m-0 rounded-xl bg-surface-secondary p-3">
          当前可见范围内没有组合主题。请在概念中选择业务域、目标指标和组合主题，通过回放与审批后生效。
        </p>
      )}
      <section aria-label="近 30 天召回效果" className="border-t border-separator pt-4">
        <h4 className="m-0 font-semibold">近 30 天召回效果</h4>
        <p className="mt-1 mb-3 text-xs text-muted">
          仅统计进入词义匹配的首轮澄清。影子模式的命中只用于对照，采纳和反馈仅统计实际展示的建议。
        </p>
        {counts.length === 0 ? (
          <p className="m-0 rounded-xl bg-surface-secondary p-4 text-muted">
            尚无召回记录。产生新的问数后可点击「刷新概念」查看。
          </p>
        ) : (
          <>
            <div className="bi-num sm:hidden">
              {comparison.map((row) => (
                <div className="mb-3 border-t border-separator pt-2" key={row.mode}>
                  <strong className="font-medium">{modes[row.mode]}</strong>
                  <dl className="my-2 grid grid-cols-3 gap-3">
                    {indicators.map((label, i) => (
                      <div key={label}>
                        <dt className="text-xs text-muted">{label}</dt>
                        <dd className="m-0 break-words">{row.values[i]}</dd>
                      </div>
                    ))}
                  </dl>
                </div>
              ))}
            </div>
            <div className="hidden overflow-x-auto sm:block">
              <table
                aria-label="召回模式效果对比"
                className="bi-num w-full text-right text-sm whitespace-nowrap"
              >
                <thead>
                  <tr className="text-xs text-muted">
                    {['模式', ...indicators].map((t) => (
                      <th className="px-3 py-2 first:text-left" scope="col" key={t}>
                        {t}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {comparison.map((row) => (
                    <tr key={row.mode} className="border-t border-separator">
                      <th className="px-3 py-2 text-left font-medium" scope="row">
                        {modes[row.mode]}
                      </th>
                      {row.values.map((n, i) => (
                        <td className="px-3 py-2" key={i}>
                          {n}
                        </td>
                      ))}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {active && (
              <dl className="my-3 grid gap-3 rounded-xl bg-surface-secondary p-4 sm:grid-cols-3">
                {[
                  [
                    '采纳率',
                    rate(active.adopted, active.hits),
                    active.adopted + ' 次点选后获得回答 / ' + active.hits + ' 次推荐',
                  ],
                  ['已评价回答', active.rated, active.adopted + ' 次采纳中收到的评价'],
                  [
                    '指标误推荐反馈率',
                    rate(active.disputed, active.rated),
                    active.disputed + ' 次指标不符 / ' + active.rated + ' 次评价',
                  ],
                ].map(([title, value, hint]) => (
                  <div key={title}>
                    <dt className="text-xs text-muted">{title}</dt>
                    <dd className="bi-num mx-0 my-1 text-lg font-semibold">{value}</dd>
                    <dd className="m-0 text-xs text-muted">{hint}</dd>
                  </div>
                ))}
              </dl>
            )}
            <p className="my-1 text-xs text-muted">
              命中包含短语、组合和向量建议。指标不符按用户最新的差评原因统计，样本为空时显示「—」。删除会话后同步移除对应统计。
            </p>
          </>
        )}
      </section>
    </section>
  )
}
