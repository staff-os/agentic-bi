import { Button } from '@heroui/react'
import { CheckCircle2, Code2, Download, Upload } from 'lucide-react'
import { useState } from 'react'
import { api } from '../../lib/api'
import {
  DUPLICATE_MATCH_LABEL,
  type YamlImportResponse,
  type YamlValidationResult,
} from '../../lib/workbench'

export function YamlBundlePanel({
  isSteward,
  onImported,
}: {
  isSteward: boolean
  onImported: () => void
}) {
  const [yamlText, setYamlText] = useState('')
  const [busy, setBusy] = useState<'export' | 'validate' | 'import' | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [validation, setValidation] = useState<YamlValidationResult | null>(null)
  const [imported, setImported] = useState<YamlImportResponse | null>(null)

  const handleExport = async () => {
    setBusy('export')
    setError(null)
    setImported(null)
    try {
      const res = await api.semanticYaml.exportYaml()
      setYamlText(res.yaml)
      setValidation(null)
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setBusy(null)
    }
  }

  const handleValidate = async () => {
    setBusy('validate')
    setError(null)
    setImported(null)
    try {
      const res = await api.semanticYaml.validate(yamlText)
      setValidation(res)
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setBusy(null)
    }
  }

  const handleImport = async () => {
    setBusy('import')
    setError(null)
    try {
      const res = await api.semanticYaml.importYaml(yamlText)
      setImported(res)
      onImported()
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setBusy(null)
    }
  }

  return (
    <section
      aria-label="YAML 声明式语义包"
      className="flex flex-col gap-3 rounded-xl border border-border bg-surface p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <Code2 className="h-4 w-4 text-[var(--bi-teal)]" aria-hidden="true" />
          <h3 className="m-0 text-sm font-medium text-foreground">
            声明式语义包（semantic-bundle/v1）
          </h3>
        </div>
        <div className="flex flex-wrap gap-2">
          <Button
            type="button"
            size="sm"
            variant="secondary"
            isDisabled={busy !== null}
            onPress={() => void handleExport()}
          >
            <Download className="h-3.5 w-3.5" aria-hidden="true" />
            <span>{busy === 'export' ? '导出中…' : '导出当前空间 YAML'}</span>
          </Button>
          <Button
            type="button"
            size="sm"
            variant="secondary"
            isDisabled={busy !== null || !yamlText.trim()}
            onPress={() => void handleValidate()}
          >
            <CheckCircle2 className="h-3.5 w-3.5" aria-hidden="true" />
            <span>{busy === 'validate' ? '校验中…' : '拓扑校验与 Diff 预览'}</span>
          </Button>
          {isSteward && (
            <Button
              type="button"
              size="sm"
              variant="primary"
              isDisabled={busy !== null || !yamlText.trim()}
              onPress={() => void handleImport()}
            >
              <Upload className="h-3.5 w-3.5" aria-hidden="true" />
              <span>{busy === 'import' ? '导入中…' : '按治理流导入'}</span>
            </Button>
          )}
        </div>
      </div>

      <p className="m-0 text-xs text-muted">
        固定拓扑校验序：logicalViews → datasets → dimensions → metrics →
        ontology。指标与数据集变更不绕过双人评审，仅生成待治理草稿清单。
      </p>

      <div className="field m-0 flex flex-col gap-1.5">
        <label htmlFor="wb-yaml-editor" className="text-xs font-medium text-foreground">
          YAML 语义定义
        </label>
        <textarea
          id="wb-yaml-editor"
          className="mono"
          rows={10}
          value={yamlText}
          placeholder="点击「导出当前空间 YAML」查看标准格式，或粘贴 semantic-bundle/v1 YAML 进行校验与导入…"
          onChange={(e) => {
            setYamlText(e.target.value)
            setValidation(null)
            setImported(null)
          }}
        />
      </div>

      {error && (
        <p role="alert" className="error m-0 text-xs">
          {error}
        </p>
      )}

      {validation && (
        <div className="flex flex-col gap-2.5 rounded-lg border border-border bg-surface-secondary/35 p-3 text-xs">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span
              className={
                validation.valid
                  ? 'font-medium text-[var(--bi-teal)]'
                  : 'font-medium text-[var(--danger)]'
              }
            >
              {validation.valid
                ? '校验通过（可导入）'
                : `校验未通过：发现 ${validation.issues.length} 项问题`}
            </span>
            <span className="mono text-muted">
              拓扑序：{validation.topologicalOrder.join(' → ')}
            </span>
          </div>

          {validation.issues.length > 0 && (
            <ul className="m-0 flex list-none flex-col gap-1 p-0 text-[var(--danger)]">
              {validation.issues.map((i, idx) => (
                <li key={idx}>
                  [{i.kind}:{i.key}] {i.message}
                </li>
              ))}
            </ul>
          )}

          {validation.diffs.length > 0 && (
            <div>
              <div className="mb-1 font-medium text-foreground">
                变更预览（<span className="bi-num">{validation.diffs.length}</span>）
              </div>
              <div className="flex flex-wrap gap-1.5">
                {validation.diffs.slice(0, 12).map((d, idx) => (
                  <span key={`${d.kind}-${d.key}-${idx}`} className="tag">
                    {d.action} · {d.kind}:{d.key}
                  </span>
                ))}
                {validation.diffs.length > 12 && (
                  <span className="text-muted">…等共 {validation.diffs.length} 项</span>
                )}
              </div>
            </div>
          )}

          {validation.duplicates.length > 0 && (
            <div>
              <div className="mb-1 font-medium text-foreground">指标防重提醒</div>
              {validation.duplicates.map((dup) => (
                <div key={dup.metricKey} className="text-muted">
                  <span className="mono text-foreground">{dup.metricKey}</span>：
                  {dup.matches
                    .map((m) => `${m.metricName}(${DUPLICATE_MATCH_LABEL[m.matchType]})`)
                    .join('、')}
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {imported && (
        <div
          role="status"
          className="rounded-lg border border-border bg-surface-secondary/35 p-3 text-xs text-foreground"
        >
          {imported.notices.map((n, idx) => (
            <p key={idx} className="m-0">
              {n}
            </p>
          ))}
        </div>
      )}
    </section>
  )
}
