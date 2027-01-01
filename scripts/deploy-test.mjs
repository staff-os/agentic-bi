#!/usr/bin/env node
/**
 * 把主线已发布的镜像部署到测试机，验收不通过时自动恢复原版本和数据库。
 *
 *   node scripts/deploy-test.mjs deploy [提交，默认 origin/main]
 *   node scripts/deploy-test.mjs rollback | status | evidence
 *
 * 测试机取 Git 配置 bi.testHost，没有时用 bi.preprHost。部署目录可用 BI_TEST_DIR 指定，
 * 首次部署的端口可用 BI_TEST_PORT 指定，默认 8092。
 */
import { execFile, execFileSync, spawnSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { closeSync, createReadStream, mkdirSync, mkdtempSync, openSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs'
import { isIPv4 } from 'node:net'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { pipeline } from 'node:stream/promises'
import { pathToFileURL } from 'node:url'
import { promisify } from 'node:util'

const images = ['staff-os/agentic-bi-api', 'staff-os/agentic-bi-web']
const INDEX = 'application/vnd.oci.image.index.v1+json'
const MANIFEST = 'application/vnd.oci.image.manifest.v1+json'
const run = promisify(execFile)

export function target(host, dir, port = '8092') {
  if (!/^[1-9][0-9]{3,4}$/.test(port) || Number(port) > 65535) throw new Error('端口须在 1000 到 65535 之间')
  if (!/^[A-Za-z0-9][A-Za-z0-9._@-]*$/.test(host ?? '')) throw new Error('请先设置测试机：git config bi.testHost SSH别名')
  if (!/^\/[A-Za-z0-9._/-]+$/.test(dir) || dir.split('/').includes('..') || dir.split('/').filter(Boolean).length < 2) {
    throw new Error('部署目录必须是至少两级的绝对路径')
  }
  // 目录名是 Compose 项目名的前一部分，须符合 Compose 的命名规则。
  if (!/^[a-z0-9][a-z0-9_-]*$/.test(dir.split('/').filter(Boolean).pop())) throw new Error('部署目录名只能用小写字母、数字、下划线和连字符')
  return { host, dir, port }
}

/** 从多平台索引中选出 linux/amd64，跳过构建证明。 */
export function pickPlatform(index) {
  const found = (index.manifests ?? []).filter(m => m.platform?.os === 'linux' && m.platform.architecture === 'amd64')
  if (found.length !== 1) throw new Error('镜像没有唯一的 linux/amd64 版本')
  return found[0].digest
}

export async function verify(file, digest) {
  const hash = createHash('sha256')
  await pipeline(createReadStream(file), hash)
  if ('sha256:' + hash.digest('hex') !== digest) throw new Error('镜像内容校验不一致 ' + digest)
}

// curl 沿用系统代理设置。令牌只用于匿名读取公开镜像。
async function curl(url, args = []) {
  const { stdout } = await run('curl', ['-fsSL', '--retry', '3', '--retry-all-errors', '--connect-timeout', '15', ...args, url],
    { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 })
  return stdout
}

async function download(name, tag, dir) {
  const { token } = JSON.parse(await curl('https://ghcr.io/token?scope=repository:' + name + ':pull'))
  const auth = ['-H', 'Authorization: Bearer ' + token]
  const manifests = 'https://ghcr.io/v2/' + name + '/manifests/'
  const digest = pickPlatform(JSON.parse(await curl(manifests + tag, [...auth, '-H', 'Accept: ' + INDEX])))
  const blobs = join(dir, 'blobs/sha256')
  mkdirSync(blobs, { recursive: true })
  const save = async (url, item, extra = []) => {
    const file = join(blobs, item.slice(7))
    await curl(url, [...auth, ...extra, '-o', file])
    await verify(file, item)
    return file
  }
  const file = await save(manifests + digest, digest, ['-H', 'Accept: ' + MANIFEST])
  const manifest = JSON.parse(readFileSync(file, 'utf8'))
  await Promise.all([manifest.config, ...manifest.layers].map(blob => save('https://ghcr.io/v2/' + name + '/blobs/' + blob.digest, blob.digest)))
  writeFileSync(join(dir, 'oci-layout'), JSON.stringify({ imageLayoutVersion: '1.0.0' }))
  writeFileSync(join(dir, 'index.json'), JSON.stringify({ schemaVersion: 2, mediaType: INDEX, manifests: [{
    mediaType: MANIFEST, digest, size: readFileSync(file).length,
    annotations: { 'io.containerd.image.name': 'ghcr.io/' + name + ':' + tag, 'org.opencontainers.image.ref.name': tag },
  }] }))
}

function ssh(host, command, stdin = 'ignore') {
  const result = spawnSync('ssh', ['-T', '-o', 'BatchMode=yes', host, command], { stdio: [stdin, 'inherit', 'inherit'] })
  if (result.error) throw result.error
  return result.status
}

/** 把本地目录打包后经 SSH 交给远端命令。 */
function send(host, cwd, names, command) {
  const temp = mkdtempSync(join(tmpdir(), 'bi-send-'))
  try {
    // 归档写在工作目录下的相对路径，避免 tar 把 Windows 盘符当成主机名。
    const archive = join(temp, 'data.tar')
    const out = openSync(archive, 'w')
    try { execFileSync('tar', ['-cf', '-', ...names], { cwd, stdio: ['ignore', out, 'inherit'] }) } finally { closeSync(out) }
    const input = openSync(archive, 'r')
    try { return ssh(host, command, input) } finally { closeSync(input) }
  } finally { rmSync(temp, { recursive: true, force: true }) }
}

/** 版本可回退，操作脚本始终来自操作者当前提交。恢复点的格式不会随运行版本切换。 */
export function launchCommand(dir, revision, command, prepare = '') {
  if (!/^[0-9a-f]{40}$/.test(revision)) throw new Error('控制脚本需要完整提交号')
  const slot = dir + '/controllers/' + revision
  return 'set -e; umask 077; mkdir -p ' + dir + '/controllers; ' +
    'stage=$(mktemp -d ' + dir + '/controllers/.incoming.XXXXXXXX); ' +
    'trap \'rm -f "$stage/release.sh" "$stage/smoke.py"; rmdir "$stage" 2>/dev/null || true\' EXIT; ' +
    'tar -xf - -C "$stage"; ' +
    // 上传中断时原控制脚本仍可用。同一提交并发上传时只使用完整的目录。
    'if [ ! -d ' + slot + ' ]; then mv -T "$stage" ' + slot + ' 2>/dev/null || test -d ' + slot + '; fi; ' +
    prepare + 'bash ' + slot + '/release.sh ' + command
}

function operate({ host, dir }, stage, command, prepare = '') {
  const revision = execFileSync('git', ['rev-parse', 'HEAD'], { encoding: 'utf8' }).trim()
  for (const name of ['release.sh', 'smoke.py']) {
    const source = execFileSync('git', ['show', revision + ':deploy/test/' + name])
    writeFileSync(join(stage, name), source)
  }
  return send(host, stage, ['release.sh', 'smoke.py'], launchCommand(dir, revision, command, prepare))
}

async function deploy({ host, dir, port }, ref) {
  const git = (...args) => execFileSync('git', args, { encoding: 'utf8' }).trim()
  git('fetch', '-q', '--no-tags', 'origin', 'main')
  const sha = git('rev-parse', '--verify', '--end-of-options', ref + '^{commit}')
  // 只部署主线提交，它们通过检查后才会有对应镜像。
  try { git('merge-base', '--is-ancestor', sha, 'origin/main') } catch { throw new Error(sha + ' 不在 origin/main 上') }
  const tag = 'sha-' + sha
  await Promise.all(images.map(async name => {
    if (ssh(host, 'docker image inspect ghcr.io/' + name + ':' + tag + ' >/dev/null 2>&1') === 0) return
    console.log('[测试环境] 下载并传输 ' + name)
    const temp = mkdtempSync(join(tmpdir(), 'bi-image-'))
    try {
      await download(name, tag, temp)
      if (send(host, temp, ['.'], 'docker load') !== 0) throw new Error('测试机无法载入 ' + name)
    } finally { rmSync(temp, { recursive: true, force: true }) }
  }))
  const root = git('rev-parse', '--show-toplevel')
  const temp = mkdtempSync(join(tmpdir(), 'bi-release-'))
  try {
    // 用被部署提交自己的编排。早于本功能的提交用当前文件。
    for (const [from, to] of [['deploy/test/docker-compose.yml', 'docker-compose.yml'], ['deploy/nginx.quickstart.conf', 'nginx.conf']]) {
      const saved = spawnSync('git', ['show', sha + ':' + from], { cwd: root })
      writeFileSync(join(temp, to), saved.status === 0 ? saved.stdout : readFileSync(join(root, from)))
    }
    const release = dir + '/releases/' + sha
    const listen = 'BI_TEST_PORT=' + port + (isIPv4(host) ? ' BI_TEST_LISTEN=' + host : '') + ' '
    const staged = send(host, temp, ['docker-compose.yml', 'nginx.conf'],
      'set -e; umask 077; mkdir -p ' + release + '; tar -xf - -C ' + release + '; chmod 644 ' + release + '/nginx.conf')
    if (staged !== 0) throw new Error('测试机无法接收发布编排')
    const code = operate({ host, dir }, temp, 'deploy ' + sha, listen)
    if (code === 3) throw new Error('新版本没有通过验收，已恢复原版本')
    if (code !== 0) throw new Error('部署失败，退出码 ' + code)
  } finally { rmSync(temp, { recursive: true, force: true }) }
}

function configuredTarget() {
  const config = key => spawnSync('git', ['config', '--get', key], { encoding: 'utf8' }).stdout.trim()
  const host = config('bi.testHost') || config('bi.preprHost')
  return host && target(host, process.env.BI_TEST_DIR || '/opt/staffos-test/bi-accept', process.env.BI_TEST_PORT || undefined)
}

/** 用本地提交中的探针只读查询，旧环境没有证据时沿用原交付流程。 */
export function deploymentEvidence() {
  try {
    const place = configuredTarget()
    if (!place) return { state: 'not_checked' }
    const input = execFileSync('git', ['show', 'HEAD:deploy/test/smoke.py'])
    const response = execFileSync('ssh', ['-T', '-o', 'BatchMode=yes', '-o', 'ConnectTimeout=5', place.host,
      'cd ' + place.dir + ' && python3 -IB - --evidence'], {
      input, stdio: ['pipe', 'pipe', 'pipe'], encoding: 'utf8', timeout: 30000, maxBuffer: 16384,
    })
    return JSON.parse(response)
  } catch { return { state: 'unavailable' } }
}

// 注册表返回多平台索引，Docker 实例的 Image 字段也可能是平台清单或其配置摘要。
export async function publishedImage(part, digest, image) {
  if (!/^sha256:[0-9a-f]{64}$/.test(digest)) return false
  if (image === digest) return true
  const name = 'staff-os/agentic-bi-' + part
  const { token } = JSON.parse(await curl('https://ghcr.io/token?scope=repository:' + name + ':pull'))
  const manifest = async (id, accept) => {
    const data = await curl('https://ghcr.io/v2/' + name + '/manifests/' + id,
      ['-H', 'Authorization: Bearer ' + token, '-H', 'Accept: ' + accept])
    if ('sha256:' + createHash('sha256').update(data).digest('hex') !== id) throw new Error('镜像清单校验不一致')
    return JSON.parse(data)
  }
  const index = await manifest(digest, INDEX + ', ' + MANIFEST)
  if (!index.manifests) return image === index.config.digest
  const platform = pickPlatform(index)
  return image === platform || image === (await manifest(platform, MANIFEST)).config.digest
}

async function main([command, ref = 'origin/main', ...rest]) {
  if (!['deploy', 'rollback', 'status', 'evidence'].includes(command) || rest.length) {
    throw new Error('用法：node scripts/deploy-test.mjs deploy [提交] | rollback | status | evidence')
  }
  if (command === 'evidence') {
    const proof = deploymentEvidence()
    console.log(JSON.stringify(proof))
    if (proof.state !== 'verified') process.exitCode = 2
    return
  }
  const place = configuredTarget()
  if (!place) throw new Error('请先设置测试机：git config bi.testHost SSH别名')
  if (command === 'deploy') return deploy(place, ref)
  const temp = mkdtempSync(join(tmpdir(), 'bi-control-'))
  try {
    const code = operate(place, temp, command)
    if (code !== 0) throw new Error(command + ' 失败，退出码 ' + code)
  } finally { rmSync(temp, { recursive: true, force: true }) }
}

if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) {
  main(process.argv.slice(2)).catch(error => { console.error('[测试环境] ' + error.message); process.exitCode = 1 })
}
