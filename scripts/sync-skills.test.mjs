import test from 'node:test'
import assert from 'node:assert/strict'
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import { differences, sync } from './sync-skills.mjs'

test('副本漂移、缺失和多余都能发现，个人技能与 Codex 配置不受影响', t => {
  const root = mkdtempSync(join(tmpdir(), 'bi-skills-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  const put = (path, body) => {
    mkdirSync(dirname(join(root, path)), { recursive: true })
    writeFileSync(join(root, path), body)
  }
  put('.agents/skills/bi-a/SKILL.md', 'a')
  put('.agents/skills/bi-a/references/map.md', 'map')
  put('.agents/skills/bi-a/agents/openai.yaml', 'codex')
  put('.claude/skills/mine/SKILL.md', 'mine')
  assert.deepEqual(differences(root).write.sort(), ['bi-a/SKILL.md', 'bi-a/references/map.md'])
  sync(root)
  const clean = () => { const d = differences(root); return !d.write.length && !d.remove.length }
  assert.ok(clean())
  assert.ok(!existsSync(join(root, '.claude/skills/bi-a/agents')))
  put('.claude/skills/bi-a/SKILL.md', '直接改了副本')
  put('.claude/skills/bi-old/SKILL.md', '源稿已删除')
  assert.deepEqual(differences(root).write, ['bi-a/SKILL.md'])
  assert.deepEqual(differences(root).remove, ['bi-old/SKILL.md'])
  sync(root)
  assert.ok(clean())
  assert.equal(readFileSync(join(root, '.claude/skills/mine/SKILL.md'), 'utf8'), 'mine')
})
