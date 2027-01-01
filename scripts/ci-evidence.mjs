#!/usr/bin/env node
/**
 * CI 汇总时核对本轮报告：关键测试确实执行过，八个浏览器分片合起来正好是默认场景清单。
 * 任务成功只说明没有失败，不能说明测试没有被跳过或遗漏。规则与预检共用。
 *
 *   node scripts/ci-evidence.mjs 报告目录 [--backend]
 */
import { readdirSync, readFileSync, realpathSync } from 'node:fs'
import { basename, join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { requireTests, scenarios, summarizeTests, verifySelection } from './pre-pr-run.mjs'

/** 目录结构为每个上传产物一个子目录。没有运行后端任务时不核对后端测试。 */
export function verifyEvidence(dir, backend) {
  const files = readdirSync(dir, { recursive: true, withFileTypes: true })
    .filter(entry => entry.isFile()).map(entry => join(entry.parentPath, entry.name))
  const text = file => readFileSync(file, 'utf8')
  const expected = files.filter(file => basename(file) === 'expected.ndjson')
  if (expected.length !== 1) throw new Error('缺少唯一的默认场景清单')
  const planned = scenarios(text(expected[0]))
  verifySelection(planned, files.filter(file => basename(file) === 'report.ndjson').flatMap(file => scenarios(text(file))))
  const classes = {}
  if (backend) {
    for (const file of files) {
      const name = basename(file).match(/^TEST-(.+)\.xml$/)?.[1]
      if (name) classes[name] = summarizeTests(text(file))
    }
    requireTests(classes)
  }
  return { scenarios: planned.length, classes: Object.keys(classes).length }
}

if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) {
  const [dir, flag, ...rest] = process.argv.slice(2)
  if (!dir || rest.length || (flag && flag !== '--backend')) throw new Error('用法：node scripts/ci-evidence.mjs 报告目录 [--backend]')
  const found = verifyEvidence(dir, flag === '--backend')
  console.log(`浏览器场景 ${found.scenarios} 个，无遗漏无重复。` + (flag ? `后端测试类 ${found.classes} 个，必验测试均已执行。` : '后端未改动，不核对后端测试。'))
}
