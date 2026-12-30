// 只读取指定部署目录，不访问容器配置、凭据或用户数据。
import { readFileSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { createHash } from 'node:crypto'
import { createReadStream } from 'node:fs'

const [root, out] = process.argv.slice(2)
if (!root || !out) throw Error('node site.mjs 部署目录 新建快照文件')
const rev = () => readFileSync(join(root, 'DEPLOYED_COMMIT'), 'utf8').trim()
const version = rev()
const index = readFileSync(join(root, 'dist/index.html'))
const asset = index.toString().match(/src=["'][^"']*\/(index-[\w-]+\.js)["']/)?.[1]
const jar = createHash('sha256')
for await (const part of createReadStream(join(root, 'bi-app.jar'))) jar.update(part)
const confirmed = rev()
if (
  !asset ||
  version !== confirmed ||
  !/^[0-9a-f]{40}$/.test(version) ||
  !index.equals(readFileSync(join(root, 'dist/index.html')))
)
  throw Error('部署记录无效或采集期间发生变化')
const data = {
  version,
  confirmed,
  asset,
  jar: jar.digest('hex'),
  index: createHash('sha256').update(index).digest('hex'),
  captured: Date.now(),
}
writeFileSync(out, JSON.stringify(data, null, 2) + '\n', { flag: 'wx', mode: 0o600 })
