import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { verifyEvidence } from './ci-evidence.mjs'

const required = ['RealDatabaseTest', 'DirectSourcesTest', 'PostgresIntegrationTest', 'PostgresLearningTest',
  'ApiContractTest', 'CompilerSnapshotTest', 'DialogueTest', 'AgentApiTest', 'QuestionEvaluationTest']
const messages = (...lines) => lines.flatMap((line, i) => [
  { pickle: { id: 'p' + i, uri: 'demo.feature', location: { line } } },
  { testCase: { id: 'c' + i, pickleId: 'p' + i } }, { testCaseStarted: { testCaseId: 'c' + i } },
]).map(item => JSON.stringify(item)).join('\n')
const suite = (tests, skipped = 0) => `<testsuite name="sample" errors="0" tests="${tests}" skipped="${skipped}" failures="0">`

function reports(t, changes = {}) {
  const dir = mkdtempSync(join(tmpdir(), 'bi-evidence-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const files = {
    'expected-scenarios/expected.ndjson': messages(3, 7),
    'cucumber-report-1/cucumber-report/report.ndjson': messages(3),
    'cucumber-report-2/cucumber-report/report.ndjson': messages(7),
    ...Object.fromEntries(required.map(name => [`app-tests-a/surefire-reports/TEST-sample.${name}.xml`, suite(2)])),
    ...changes,
  }
  for (const [name, content] of Object.entries(files)) {
    if (content === null) continue
    mkdirSync(dirname(join(dir, name)), { recursive: true })
    writeFileSync(join(dir, name), content)
  }
  return dir
}

test('报告齐全时通过，后端未改动时不要求后端报告', t => {
  assert.deepEqual(verifyEvidence(reports(t), true), { scenarios: 2, classes: required.length })
  const web = Object.fromEntries(required.map(name => [`app-tests-a/surefire-reports/TEST-sample.${name}.xml`, null]))
  assert.deepEqual(verifyEvidence(reports(t, web), false), { scenarios: 2, classes: 0 })
  assert.throws(() => verifyEvidence(reports(t, web), true), /未通过必验测试/)
})

test('必验测试缺少报告或全部跳过时拒绝', t => {
  const file = 'app-tests-a/surefire-reports/TEST-sample.RealDatabaseTest.xml'
  for (const content of [null, suite(2, 2), suite(0)]) {
    assert.throws(() => verifyEvidence(reports(t, { [file]: content }), true), /RealDatabaseTest/)
  }
})

test('缺少分片、重复执行或没有场景清单时拒绝', t => {
  const shard = 'cucumber-report-2/cucumber-report/report.ndjson'
  for (const content of [null, messages(3), messages(7, 7), messages(9)]) {
    assert.throws(() => verifyEvidence(reports(t, { [shard]: content }), true), /重复或缺少场景/)
  }
  assert.throws(() => verifyEvidence(reports(t, { 'expected-scenarios/expected.ndjson': null }), true), /场景清单/)
})
