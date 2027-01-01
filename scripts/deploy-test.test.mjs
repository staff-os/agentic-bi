import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, utimesSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { launchCommand, pickPlatform, target, verify } from './deploy-test.mjs'

const A = 'a'.repeat(40), B = 'b'.repeat(40)
const temp = t => {
  const dir = mkdtempSync(join(tmpdir(), 'bi-deploy-test-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  return dir
}

test('主机和目录会拼进远端命令，只接受安全的写法', () => {
  assert.deepEqual(target('10.0.0.1', '/opt/a/b'), { host: '10.0.0.1', dir: '/opt/a/b', port: '8092' })
  for (const port of ['80', '70000', '8093;id', '']) assert.throws(() => target('h', '/opt/a', port), undefined, port)
  for (const [host, dir] of [['', '/opt/a'], ['-oProxyCommand=x', '/opt/a'], ['h;id', '/opt/a'], ['h', 'opt/a'], ['h', '/'], ['h', '/opt'],
    ['h', '/opt/../etc'], ['h', '/opt/a b'], ['h', '/opt/$(id)'], ['h', '/opt/Accept'], ['h', '/opt/a.b']]) assert.throws(() => target(host, dir), undefined, host + ' ' + dir)
})

test('只取唯一的 linux/amd64 镜像，内容必须与摘要一致', async t => {
  const amd = { digest: 'sha256:1', platform: { os: 'linux', architecture: 'amd64' } }
  assert.equal(pickPlatform({ manifests: [{ digest: 'x', platform: { os: 'unknown', architecture: 'unknown' } }, amd] }), 'sha256:1')
  assert.throws(() => pickPlatform({ manifests: [] }))
  assert.throws(() => pickPlatform({ manifests: [amd, amd] }))
  const file = join(temp(t), 'blob')
  writeFileSync(file, 'data')
  await verify(file, 'sha256:' + createHash('sha256').update('data').digest('hex'))
  await assert.rejects(verify(file, 'sha256:' + '0'.repeat(64)), /校验不一致/)
})

/** 用替身代替 docker 和验收脚本，只验证发布脚本自己的状态变化。 */
function release(t, name = '') {
  const root = join(temp(t), name)
  mkdirSync(root, { recursive: true })
  const bin = join(root, 'bin')
  mkdirSync(bin)
  const fake = (name, body) => { writeFileSync(join(bin, name), '#!/bin/sh\n' + body); chmodSync(join(bin, name), 0o755) }
  fake('docker', `echo "$BI_TEST_SHA $*" >> "$CALLS"
case "$*" in
  *"image inspect"*revision*)
    case "$*" in
      *:sha-*) [ -z "$WRONG_REVISION" ] || { echo wrong; exit 0; }; echo "\${*##*:sha-}";;
      *) running=$(cat "$PROBE_SHA"); [ "$running" != "$WRONG_RUNNING_REVISION" ] || { echo wrong; exit 0; }; echo "$running";;
    esac;;
  *"image inspect"*Id*|"inspect --format"*Image*) echo "sha256:1111111111111111111111111111111111111111111111111111111111111111";;
  *"ps -q bi-"*) echo "$BI_TEST_SHA" > "$PROBE_SHA"; echo container;;
  *"sha256sum /usr/share"*) echo "$BI_TEST_SHA" > "$PROBE_SHA"; echo "2222222222222222222222222222222222222222222222222222222222222222  /usr/share/nginx/html/index.html";;
  *"copy (select"*flyway_schema_history*) printf '1\t1\tBase\tV1__base.sql\t%s\n' "\${MIGRATIONS:-1}";;
  *"from flyway_schema_history"*) echo "1|1|Base|V1__base.sql|\${MIGRATIONS:-1}";;
  *"pg_restore --data-only"*)
    [ -z "$BROKEN_LEGACY" ] || exit 1
    echo 'COPY public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) FROM stdin;'
    printf '1\t1\tBase\tSQL\tV1__base.sql\t1\tbi\t2026-01-01\t1\tt\n'
    printf '%s\n' '\\.';;
  *pg_dump*) echo dump;;
esac
exit 0
`)
  fake('python3', 'case " $BROKEN " in *" $(cat "$PROBE_SHA") "*) echo probe_failed; exit 1;; esac\nexit 0\n')
  for (const sha of [A, B]) {
    mkdirSync(join(root, 'releases', sha), { recursive: true })
    writeFileSync(join(root, 'releases', sha, 'release.sh'), readFileSync('deploy/test/release.sh'))
  }
  const calls = join(root, 'calls')
  return {
    root,
    calls: () => readFileSync(calls, 'utf8'),
    state: name => existsSync(join(root, name)) ? readFileSync(join(root, name), 'utf8').trim() : '',
    run: (sha, args, env = {}) => {
      writeFileSync(calls, '')
      return spawnSync('bash', [join(root, 'releases', sha, 'release.sh'), ...args],
        { encoding: 'utf8', env: { ...process.env, PATH: bin + ':' + process.env.PATH, CALLS: calls, PROBE_SHA: join(root, 'probe-sha'), ...env } })
    },
  }
}
const linux = { skip: process.platform !== 'linux' && '需要 Linux 的 flock 和 GNU 工具' }

test('只读回执核对本轮日志、实际容器、首页、时效和恢复状态', linux, t => {
  const root = temp(t)
  const script = `
import contextlib
import fcntl
import hashlib
import io
import json
import os
from pathlib import Path
import runpy
import sys
import time
from unittest.mock import patch

root = Path(sys.argv[1])
smoke = runpy.run_path("deploy/test/smoke.py")
scope = smoke["accept"].__globals__
sha = "a" * 40
os.environ["BI_TEST_SHA"] = sha
report = root / "checks" / ("123-" + sha + ".log")
report.parent.mkdir()
(root / "current").write_text(sha)
(root / "env").write_text("BI_TEST_LISTEN=127.0.0.1\\nBI_TEST_PORT=8092\\nBI_TEST_PROJECT=isolated\\n")
site = smoke["Site"](smoke["read_env"](root / "env"))
read = lambda: smoke["inspect_site"](root)["state"]
assert read() == "missing"
(root / "lock").touch()
with (root / "lock").open() as lock:
    fcntl.flock(lock, fcntl.LOCK_EX)
    assert read() == "in_progress"
assert read() == "missing"
images = {name: {"image": name, "started": "first", "container": "test"} for name in ("bi-api","bi-web","bi-meta")}
index = hashlib.sha256(b"page").hexdigest()

def invalid():
    try:
        read()
    except RuntimeError:
        return
    raise AssertionError("失效回执通过")

with patch.dict(scope, check=lambda *_: None, runtime=lambda _: images), patch.object(
        smoke["Site"], "request", return_value=(200, b"page")) as request:
    with report.open("w", encoding="utf8") as output, contextlib.redirect_stdout(output):
        for part in ("api", "web"):
            print(f"[测试环境] {sha} {part} bi-{part}")
        smoke["accept"](site, index, report)
    assert read() == "verified"
    request.assert_called_once_with("GET", "/")
    (root / "pending").touch()
    assert read() == "in_progress"
    (root / "pending").unlink()
    with patch("time.time", return_value=time.time() + 86401):
        assert read() == "stale"
    (root / "current").write_text("b" * 40)
    invalid()
    (root / "current").write_text(sha)
    images["bi-api"]["started"] = "restarted"
    invalid()
    images["bi-api"]["started"] = "first"
    request.return_value = (200, b"changed")
    invalid()
    request.return_value = (200, b"page")
    data = root / "acceptance.json"
    proof = json.loads(data.read_bytes())
    data.write_text(json.dumps(dict(proof, port=8099)))
    invalid()
    data.write_text(json.dumps(dict(proof, checks=["homepage"])))
    original = report.read_text().splitlines()[:-1]
    original.append("acceptance_sha256=" + hashlib.sha256(data.read_bytes()).hexdigest())
    report.write_text("\\n".join(original))
    invalid()
`
  const result = spawnSync('python3', ['-B', '-c', script, root], { encoding: 'utf8' })
  assert.equal(result.status, 0, result.stderr)
})

test('当前版本切回旧版后仍使用操作者提交的控制脚本', linux, t => {
  const root = temp(t), local = temp(t)
  mkdirSync(join(root, 'releases', A), { recursive: true })
  writeFileSync(join(root, 'current'), A + '\n')
  writeFileSync(join(root, 'releases', A, 'release.sh'), 'exit 42\n')
  writeFileSync(join(local, 'release.sh'), 'printf "%s\\n" "$1 控制脚本正确"\n')
  writeFileSync(join(local, 'smoke.py'), '')
  const archive = spawnSync('tar', ['-cf', '-', 'release.sh', 'smoke.py'], { cwd: local })
  assert.equal(archive.status, 0)
  const result = spawnSync('bash', ['-c', launchCommand(root, B, 'rollback')], { input: archive.stdout, encoding: 'utf8' })
  assert.equal(result.status, 0, result.stderr)
  assert.match(result.stdout, /rollback 控制脚本正确/)
  assert.equal(readFileSync(join(root, 'current'), 'utf8').trim(), A)
})

test('验收账号创建后中断时只重置本环境专用的临时账号', linux, () => {
  const script = `
import runpy
smoke = runpy.run_path("deploy/test/smoke.py")
account = dict(username=smoke["ANALYST"], displayName=smoke["ANALYST_NAME"], roles=["analyst"],
               clearance=0, enabled=True, temporaryPassword=True)
class Site(smoke["Site"]):
    env = {"BI_TEST_ANALYST_PASSWORD": "permanent-fixture"}
    resets = 0
    def data(self, method, path, body=None, token=None, status=200):
        if path == smoke["ACCOUNTS"]:
            return [account]
        if path.endswith("/password"):
            assert method == "POST" and token == "admin-fixture"
            self.resets += 1
            return {"password": "temporary-fixture"}
        return {"roles": ["analyst"]}
    def login(self, username, password, temporary=None):
        assert password == "permanent-fixture" and temporary == "temporary-fixture"
        return "analyst-fixture"
    def request(self, method, path, body=None, token=None, status=200, content_type=None):
        assert status == 403
site = Site.__new__(Site)
assert site.analyst("admin-fixture") == "analyst-fixture" and site.resets == 1
account["roles"] = ["admin"]
try:
    site.analyst("admin-fixture")
except RuntimeError:
    assert site.resets == 1
else:
    raise AssertionError("非验收账号不得重置密码")
`
  const result = spawnSync('python3', ['-B', '-c', script], { encoding: 'utf8' })
  assert.equal(result.status, 0, result.stderr)
})

test('首次部署生成密钥且不输出，失败时不记录为当前版本', linux, t => {
  const env = release(t)
  assert.equal(env.run(A, ['deploy', A], { BROKEN: A }).status, 4)
  assert.equal(env.state('current'), '')
  const ok = env.run(A, ['deploy', A])
  assert.equal(ok.status, 0, ok.stderr)
  assert.equal(env.state('current'), A)
  const secret = env.state('env').match(/BI_JWT_SECRET=(\S{32,})/)[1]
  assert.ok(!(ok.stdout + ok.stderr).includes(secret))
  assert.equal(env.run(A, ['deploy', 'main']).status, 1)
})

test('升级失败时恢复原版本和升级前的数据库', linux, t => {
  const env = release(t)
  env.run(A, ['deploy', A])
  const failed = env.run(B, ['deploy', B], { BROKEN: B })
  assert.equal(failed.status, 3, failed.stderr)
  assert.equal(env.state('current'), A)
  const calls = env.calls()
  assert.ok(calls.indexOf('pg_dump') < calls.indexOf(B + ' compose'), '必须先备份再启动新版本')
  assert.match(calls, new RegExp(B + ' compose[\\s\\S]*dropdb[\\s\\S]*pg_restore[\\s\\S]*' + A + ' compose .* up '))
  assert.equal(env.run(B, ['deploy', B], { BROKEN: A + ' ' + B }).status, 1)
  assert.match(env.state('pending'), new RegExp('^' + A))
  assert.equal(env.run(B, ['deploy', B]).status, 0)
  assert.equal(env.state('pending'), '')
})

test('镜像提交不符时不启动候选或备份数据库', linux, t => {
  const env = release(t)
  env.run(A, ['deploy', A])
  assert.equal(env.run(B, ['deploy', B], { WRONG_REVISION: '1' }).status, 1)
  assert.equal(env.state('current'), A)
  assert.doesNotMatch(env.calls(), /pg_dump|compose/)
})

test('运行镜像标记错误时即使容器 ID 匹配也不能完成升级', linux, t => {
  const env = release(t)
  assert.equal(env.run(A, ['deploy', A]).status, 0)
  const failed = env.run(B, ['deploy', B], { WRONG_RUNNING_REVISION: B })
  assert.equal(failed.status, 3, failed.stderr)
  assert.match(failed.stderr, /运行中的 api 镜像与目标版本不一致/)
  assert.equal(env.state('current'), A)
})

test('不同部署目录使用不同的容器项目', linux, t => {
  const projects = [release(t, 'bi-accept'), release(t, 'bi-accept')].map(env => {
    assert.equal(env.run(A, ['deploy', A]).status, 0)
    const used = new Set([...env.calls().matchAll(/compose -p (\S+)/g)].map(m => m[1]))
    assert.equal(used.size, 1)
    const [name] = used
    // 项目名记录在环境自己的配置里，再次部署和回滚不会变。
    env.run(B, ['deploy', B])
    env.run(B, ['rollback'])
    assert.ok([...env.calls().matchAll(/compose -p (\S+)/g)].every(m => m[1] === name))
    return name
  })
  assert.match(projects[0], /^bi-accept-[0-9a-f]{10}$/)
  assert.notEqual(projects[0], projects[1], '目录名相同但上级目录不同时也必须隔离')
})

test('部署中断后先恢复升级前的数据，再继续部署', linux, t => {
  const env = release(t)
  env.run(A, ['deploy', A])
  const saved = join(env.root, 'backups', 'interrupted.dump')
  writeFileSync(saved, 'dump')
  writeFileSync(join(env.root, 'pending'), [A, saved, '', '', ''].join('\n'))
  writeFileSync(join(env.root, 'current'), B + '\n')
  assert.equal(env.run(B, ['deploy', B]).status, 0)
  assert.match(env.calls(), /dropdb[\s\S]*pg_restore[\s\S]*pg_dump/)
  assert.equal(env.state('pending'), '')
  env.run(A, ['deploy', A])
  assert.doesNotMatch(env.calls(), /dropdb/)
})

test('回滚没有通过验收时恢复回滚前的版本和数据', linux, t => {
  const env = release(t)
  env.run(A, ['deploy', A])
  env.run(B, ['deploy', B])
  const failed = env.run(B, ['rollback'], { BROKEN: A })
  assert.equal(failed.status, 3, failed.stderr)
  assert.equal(env.state('current'), B)
  assert.equal(env.state('previous'), A)
  assert.match(env.calls(), new RegExp('dropdb[\\s\\S]*' + B + ' compose .* up '))
  assert.equal(env.state('pending'), '')
})

test('清理旧版本时保留当前、上一个和刚上传的版本', linux, t => {
  const env = release(t)
  const old = 'c'.repeat(40), waiting = 'd'.repeat(40), dir = sha => join(env.root, 'releases', sha)
  for (const sha of [old, waiting]) mkdirSync(dir(sha))
  const past = new Date(Date.now() - 2 * 3600_000)
  env.run(A, ['deploy', A])
  for (const sha of [old, A]) utimesSync(dir(sha), past, past)
  assert.equal(env.run(B, ['deploy', B]).status, 0)
  assert.deepEqual([old, waiting, A, B].map(sha => existsSync(dir(sha))), [false, true, true, true])
  assert.match(env.calls(), new RegExp('image rm .*' + old))
})

test('每套环境使用自己的镜像标签，清理时不影响同机其他环境', linux, t => {
  const compose = readFileSync('deploy/test/docker-compose.yml', 'utf8')
  for (const part of ['api', 'web']) assert.ok(compose.includes('agentic-bi-' + part + ':${BI_TEST_PROJECT:?BI_TEST_PROJECT must be set}-${BI_TEST_SHA:?BI_TEST_SHA must be set}'))
  const env = release(t, 'bi-accept'), old = 'c'.repeat(40)
  mkdirSync(join(env.root, 'releases', old))
  env.run(A, ['deploy', A])
  const project = env.state('env').match(/BI_TEST_PROJECT=(\S+)/)[1]
  const name = 'ghcr.io/staff-os/agentic-bi-api:'
  assert.ok(env.calls().includes('image tag ' + name + 'sha-' + A + ' ' + name + project + '-' + A))
  utimesSync(join(env.root, 'releases', old), new Date(0), new Date(0))
  env.run(B, ['deploy', B])
  // 先删自己的标签。镜像仍被其他容器使用时，docker 会拒绝删除剩下的最后一个标签。
  const own = env.calls().indexOf('image rm ' + name + project + '-' + old), shared = env.calls().indexOf('image rm ' + name + 'sha-' + old)
  assert.ok(own >= 0 && shared === -1)
})

test('回滚只在表结构变化时恢复数据库，且不能连续回滚', linux, t => {
  const env = release(t)
  env.run(A, ['deploy', A])
  env.run(B, ['deploy', B])
  assert.equal(env.state('previous'), A)
  assert.equal(env.run(B, ['rollback']).status, 0)
  assert.doesNotMatch(env.calls(), /dropdb/)
  assert.equal(env.state('current'), A)
  assert.equal(env.run(A, ['rollback']).status, 1)
  env.run(B, ['deploy', B])
  assert.equal(env.run(B, ['rollback'], { MIGRATIONS: '2' }).status, 0)
  assert.match(env.calls(), /dropdb/)
})

test('旧备份迁移条数相同也按实际校验和判断是否恢复数据', linux, t => {
  const env = release(t)
  assert.equal(env.run(A, ['deploy', A]).status, 0)
  const legacyUpgrade = () => {
    assert.equal(env.run(B, ['deploy', B]).status, 0)
    writeFileSync(env.state('previous-dump') + '.migrations', '1\n')
  }
  legacyUpgrade()
  const unreadable = env.run(B, ['rollback'], { BROKEN_LEGACY: '1' })
  assert.equal(unreadable.status, 1)
  assert.match(unreadable.stderr, /无法从旧备份核对迁移历史/)
  assert.equal(env.state('current'), B)
  assert.doesNotMatch(env.calls(), /dropdb/)
  assert.equal(env.run(B, ['rollback']).status, 0)
  assert.doesNotMatch(env.calls(), /dropdb/)
  legacyUpgrade()
  assert.equal(env.run(B, ['rollback'], { MIGRATIONS: '2' }).status, 0)
  assert.match(env.calls(), /dropdb/)
})
