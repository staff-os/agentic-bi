import { isDeepStrictEqual } from 'node:util'
import { observation, profiles, read, requireProof, revision } from './evidence.mjs'

// 再次验收时不能偷偷换题或删掉相邻失败的用例。
try {
  const [file, dir, sha] = process.argv.slice(2)
  const spec = read(file)
  const p = profiles[spec.suite]
  requireProof(
    p?.module &&
      p.method === spec.method &&
      p.control === spec.control &&
      p.source === spec.source &&
      spec.expected === 'pass' &&
      isDeepStrictEqual(spec.related, p.related),
    '契约不匹配',
  )
  const results = [spec.suite, ...p.related].map((k) => observation(dir, k))
  requireProof(
    results[0].probe === spec.testDigest && results.every((e) => e.version === revision(sha)),
    '版本或探针不匹配',
  )
  const failed = results.some((e) => e.status !== 'PASS')
  console.log(failed ? '发现回退' : '主用例、反例和关联用例均已通过')
  process.exitCode = failed ? 1 : 0
} catch {
  console.error('回归证据不完整、版本不匹配或测试发生变化')
  process.exitCode = 2
}
