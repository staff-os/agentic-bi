#!/usr/bin/env node
/**
 * Ratchet ("no new violations", from agent-studio's check_no_new_* guards): counts escape hatches
 * in the repository at the PR's base commit and at HEAD, and fails if any count grew. Existing ones
 * may stay; new code may not add more. Lower a count by deleting them; it can never go up.
 *
 *   node scripts/no-new-violations.mjs <base-ref>
 */
import { execFileSync } from 'node:child_process'

const RULES = [
  { id: 'java-suppress-warnings', glob: '*.java', pattern: '@SuppressWarnings', why: 'fix the warning instead' },
  { id: 'java-disabled-test', glob: '*.java', pattern: '@Disabled', why: 'delete or fix the test' },
  { id: 'spotbugs-suppress', glob: '*.java', pattern: '@SuppressFBWarnings', why: 'fix the finding' },
  { id: 'checkstyle-off', glob: '*.java', pattern: 'CHECKSTYLE.OFF', why: 'follow the rule' },
  { id: 'jdbc-outside-engine', glob: 'bi-agent-runtime/**/*.java', pattern: 'java.sql.', why: 'go through the query engine' },
  { id: 'ts-eslint-disable', glob: '*.ts*', pattern: 'eslint-disable', why: 'fix the lint error' },
  { id: 'ts-any', glob: '*.ts*', pattern: ': any', why: 'type it' },
  { id: 'ts-ignore', glob: '*.ts*', pattern: '@ts-', why: 'fix the type error' },
  { id: 'e2e-skip', glob: '*.feature', pattern: '@skip', why: 'no placeholder scenarios' },
]

const base = process.argv[2]
if (!base) {
  console.error('usage: no-new-violations.mjs <base-ref>')
  process.exit(2)
}

function count(ref, rule) {
  // Options before the pattern; the base commit or, for HEAD, the working tree with new files.
  const args = ['grep', '-c', '-F', ...(ref ? [] : ['--untracked']), '-e', rule.pattern]
  if (ref) args.push(ref)
  args.push('--', rule.glob)
  try {
    const out = execFileSync('git', args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] })
    return out
      .split('\n')
      .filter((l) => l && !l.includes('/node_modules/') && !l.includes('no-new-violations'))
      .reduce((sum, l) => sum + Number(l.slice(l.lastIndexOf(':') + 1)), 0)
  } catch {
    return 0 // git grep exits 1 when nothing matches
  }
}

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
