import assert from 'node:assert/strict'
import { execFileSync, spawnSync } from 'node:child_process'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import test from 'node:test'
import { LIMIT, measure, reason } from './pr-size.mjs'

test('只统计产品代码的新增行，重命名按新路径计算', () => {
  const rows = ['12\t900\tbackend/a/src/main/java/A.java', '500\t0\tbackend/a/src/test/java/ATest.java', '80\t0\tfrontend/src/a.test.tsx',
    '70\t0\tdocs/a.md', '-\t-\tfrontend/logo.bin', '9000\t0\tfrontend/package-lock.json', '5\t1\t', 'old.ts', 'frontend/src/new.ts']
  const result = measure(rows.join('\0') + '\0')
  assert.equal(result.total, 17)
  assert.deepEqual(result.files.map(file => file.path), ['backend/a/src/main/java/A.java', 'frontend/src/new.ts'])
})

test('原因必须写在独立一行，不能留空或敷衍', () => {
  assert.equal(reason('feat: x\n\nLarge-Change: 生成的协议类型必须与服务端同时替换\n'), '生成的协议类型必须与服务端同时替换')
  assert.equal(reason('Large-Change:\n下一行不算原因的内容'), '')
  assert.equal(reason('Large-Change: 太大'), '')
  assert.equal(reason('正文提到 Large-Change: 但不是独立一行的说明'), '')
})

function repository(t) {
  const dir = mkdtempSync(join(tmpdir(), 'bi-pr-size-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  const env = { ...process.env, GIT_CONFIG_GLOBAL: join(dir, '.git/none'), GIT_CONFIG_NOSYSTEM: '1' }
  for (const key of Object.keys(env)) if (/^GIT_(DIR|WORK_TREE|INDEX_FILE|COMMON_DIR|PREFIX)$/.test(key)) delete env[key]
  const git = (...args) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.com', ...args], { cwd: dir, env, encoding: 'utf8' })
  git('init', '-q', '-b', 'main')
  git('commit', '-q', '--allow-empty', '-m', 'base')
  git('switch', '-q', '-c', 'work')
  return {
    git,
    write: (name, lines) => writeFileSync(join(dir, name), 'x\n'.repeat(lines)),
    run: (...args) => spawnSync(process.execPath, [resolve('scripts/pr-size.mjs'), 'main', ...args], { cwd: dir, env, encoding: 'utf8' }),
  }
}

test('超限时失败并列出文件，说明原因后放行', t => {
  const { git, write, run } = repository(t)
  write('a.ts', LIMIT)
  git('add', '.')
  git('commit', '-q', '-m', 'a')
  assert.equal(run().status, 0)
  write('b.ts', 1)
  git('add', '.')
  git('commit', '-q', '-m', 'b')
  const failed = run()
  assert.equal(failed.status, 1)
  assert.match(failed.stderr, /1000 a\.ts[\s\S]*1001 行/)
  git('commit', '-q', '--allow-empty', '-m', 'c\n\nLarge-Change: 两个文件必须同时生效才能运行')
  assert.equal(run().status, 0)
})

test('提交前也统计暂存、未暂存和未跟踪的改动，正式检查只看提交', t => {
  const { git, write, run } = repository(t)
  write('staged.ts', LIMIT - 10)
  git('add', '.')
  assert.equal(run('--pending').status, 0)
  write('staged.ts', LIMIT - 5)
  write('untracked.ts', 5)
  write('untracked.test.ts', 500)
  git('init', '-q', 'nested')
  git('-C', 'nested', 'commit', '-q', '--allow-empty', '-m', 'nested')
  assert.equal(run('--pending').status, 0)
  write('untracked.ts', 6)
  const failed = run('--pending')
  assert.equal(failed.status, 1)
  assert.match(failed.stderr, /1001 行/)
  assert.equal(run().status, 0)
})
