const hasCliTags = process.argv.some((arg) => arg === '--tags' || arg.startsWith('--tags='))
// Default lane: deterministic scenarios only. Accessibility scans and real-model scenarios are opt-in.
const defaultTags = 'not @axe and not @external-model'
const selected = process.env.E2E_CUCUMBER_TAGS || (hasCliTags ? undefined : defaultTags)
const tags = selected ? `(${selected}) and not @skip` : 'not @skip'

export default {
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
