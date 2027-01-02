#!/usr/bin/env node
/**
 * Ratchet ("no new violations"): counts escape hatches
 * in the repository at the PR's base commit and at HEAD, and fails if any count grew. Existing ones
 * may stay; new code may not add more. Lower a count by deleting them; it can never go up.
 *
 *   node scripts/no-new-violations.mjs <base-ref>
 */
import { execFileSync } from 'node:child_process'
import { realpathSync } from 'node:fs'
import { pathToFileURL } from 'node:url'

export const RULES = [
  { id: 'java-suppress-warnings', glob: '*.java', pattern: '@SuppressWarnings', why: 'fix the warning instead' },
  { id: 'java-disabled-test', glob: '*.java', pattern: '@Disabled', why: 'delete or fix the test' },
  { id: 'spotbugs-suppress', glob: '*.java', pattern: '@SuppressFBWarnings', why: 'fix the finding' },
  { id: 'checkstyle-off', glob: '*.java', pattern: 'CHECKSTYLE.OFF', why: 'follow the rule' },
  { id: 'jdbc-outside-engine', glob: 'backend/bi-agent/**/*.java', pattern: 'java.sql.', why: 'go through the query engine' },
  { id: 'java-new-query', glob: 'backend/*/src/main/**/*.java', pattern: 'new ([[:alnum:]_.]+\\.)?SemanticQuery[[:space:]]*\\(', regex: true, why: '修改已有查询请使用 query.edit()' },
  { id: 'java-new-frame', glob: 'backend/*/src/main/**/*.java', pattern: 'new ([[:alnum:]_.]+\\.)?QuestionFrame[[:space:]]*\\(', regex: true, why: '修改已有追问条件请使用 frame.edit()' },
  { id: 'ts-eslint-disable', glob: '*.ts*', pattern: 'eslint-disable', why: 'fix the lint error' },
  { id: 'ts-any', glob: '*.ts*', pattern: ': any', why: 'type it' },
  { id: 'ts-ignore', glob: '*.ts*', pattern: '@ts-', why: 'fix the type error' },
  { id: 'e2e-skip', glob: '*.feature', pattern: '@skip', why: 'no placeholder scenarios' },
]

/** ref 为空时统计工作区，含未跟踪的新文件。 */
export function count(ref, rule) {
  // Options before the pattern; the base commit or, for HEAD, the working tree with new files.
  const args = ['grep', '-c', rule.regex ? '-E' : '-F', ...(ref ? [] : ['--untracked']), '-e', rule.pattern]
  if (ref) args.push(ref)
  args.push('--', rule.glob)
  try {
    const out = execFileSync('git', args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] })
    return out
      .split('\n')
      .filter((l) => l && !l.includes('/node_modules/') && !l.includes('no-new-violations'))
      .reduce((sum, l) => sum + Number(l.slice(l.lastIndexOf(':') + 1)), 0)
  } catch (error) {
    // 只有无匹配时才记零，基线缺失、权限和读取错误必须中止预检。
    if (error.status === 1) return 0
    throw error
  }
}

function main(ref) {
  if (!ref) {
    console.error('usage: no-new-violations.mjs <base-ref>')
    process.exit(2)
  }
  const base = execFileSync('git', ['rev-parse', '--verify', '--end-of-options', ref + '^{commit}'], {
    encoding: 'utf8',
  }).trim()

  let failed = false
  for (const rule of RULES) {
    const before = count(base, rule)
    const after = count(null, rule)
    const mark = after > before ? 'FAIL' : 'ok  '
    console.log(`${mark} ${rule.id.padEnd(24)} ${String(before).padStart(4)} -> ${String(after).padStart(4)}`)
    if (after > before) {
      failed = true
      console.error(`     ${rule.id}: ${after - before} new "${rule.pattern}" (${rule.why})`)
    }
  }
  process.exit(failed ? 1 : 0)
}

if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) main(process.argv[2])
