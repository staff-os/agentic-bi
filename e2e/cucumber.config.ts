const hasCliTags = process.argv.some((arg) => arg === '--tags' || arg.startsWith('--tags='))
// Default lane: deterministic scenarios only. Accessibility scans and real-model scenarios are opt-in.
const defaultTags = 'not @axe and not @external-model'
const selected = process.env.E2E_CUCUMBER_TAGS || (hasCliTags ? undefined : defaultTags)
const tags = selected ? `(${selected}) and not @skip` : 'not @skip'

const standard = {
  format: [
    'progress',
    'summary',
    'html:./cucumber-report/report.html',
    'message:./cucumber-report/report.ndjson',
  ],
  import: ['features/**/*.ts'],
  paths: ['features/**/*.feature'],
  tags,
}

export default standard

// 仅在显式指定 triage 时选择地图文件，不能收窄默认回归范围。
const selectedFiles = process.env.BI_TRIAGE_FILES?.split(',') ?? []
if (selectedFiles.some((file) => !/^features\/(?:[a-z0-9-]+\/)*[a-z0-9-]+\.feature$/.test(file))) {
  throw Error('验收路径须来自仓库的功能地图')
}
export const triage = {
  ...standard,
  paths: selectedFiles.length ? selectedFiles : ['features/triage-not-selected.feature'],
  tags: '(' + defaultTags + ') and not @skip',
}
