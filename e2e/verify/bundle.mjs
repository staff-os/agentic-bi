import { isDeepStrictEqual } from 'node:util'
import { join } from 'node:path'
import { readFileSync } from 'node:fs'
import { digest, comparable } from './evidence.mjs'

const json = (file) => JSON.parse(readFileSync(file, 'utf8'))
const validHash = (value) => typeof value === 'string' && /^[0-9a-f]{64}$/.test(value)

// 只信任固定的用例文件名，不跟随报告中的任意路径。
export function checkBundle(dir) {
  const r = json(join(dir, 'report.json'))
  const keys = { choice: ['offered', 'choice', 'comparison'], roles: ['admin', 'analyst'] }[r.suite]
  if (
    !keys ||
    !validHash(r.artifacts?.jar) ||
    !validHash(r.artifacts?.index) ||
    !Number.isFinite(Date.parse(r.started)) ||
    !(Date.parse(r.finished) >= Date.parse(r.started)) ||
    r.run?.finished !== true ||
    r.run?.other !== false
  )
    throw Error('缺少构建或执行记录')
  for (const key of keys) {
    const { screenshot, ...observed } = r.data[key]
    const png = join(dir, key + '.png')
    if (
      !validHash(screenshot) ||
      digest(png) !== screenshot ||
      !readFileSync(png).subarray(0, 8).equals(Buffer.from('89504e470d0a1a0a', 'hex')) ||
      !isDeepStrictEqual(json(join(dir, key + '.json')), observed)
    )
      throw Error('证据不一致 ' + key)
  }
  return r
}

export function compareDirs(before, after) {
  try {
    const a = checkBundle(before),
      b = checkBundle(after)
    return comparable(a, b) && !isDeepStrictEqual(a.artifacts, b.artifacts)
  } catch {
    return false
  }
}
