#!/usr/bin/env node
/**
 * Cross-platform text hygiene check for bi-platform.
 * Verifies every tracked/untracked non-binary text file:
 *   1. Uses Unix LF line endings (except *.cmd files, which .gitattributes pins to CRLF).
 *   2. Ends with a trailing newline when non-empty.
 *
 * Usage:
 *   node scripts/check-text-hygiene.mjs          # check only (exits 1 on violations)
 *   node scripts/check-text-hygiene.mjs --fix    # normalize CRLF -> LF and add missing EOF newline
 */
import { execFileSync } from 'node:child_process'
import { existsSync, readFileSync, statSync, writeFileSync } from 'node:fs'
import { extname } from 'node:path'

const fix = process.argv.includes('--fix')
const isCI = process.env.GITHUB_ACTIONS === 'true'

const BINARY_EXTENSIONS = new Set([
  '.png', '.jpg', '.jpeg', '.gif', '.webp', '.ico', '.svg',
  '.pdf', '.doc', '.docx', '.xls', '.xlsx', '.ppt', '.pptx',
  '.jar', '.zip', '.tar', '.gz', '.tgz', '.7z', '.rar',
  '.woff', '.woff2', '.ttf', '.eot', '.otf',
  '.mp4', '.webm', '.mp3', '.wav', '.exe', '.dll', '.so', '.dylib',
])

const CRLF_ALLOWED_EXTENSIONS = new Set(['.cmd', '.bat'])

function listFiles() {
  const out = execFileSync(
    'git',
    ['ls-files', '-z', '--cached', '--others', '--exclude-standard'],
    { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 },
  )
  return out.split('\0').filter(Boolean)
}

function isBinaryBuffer(buf) {
  const sampleLen = Math.min(buf.length, 8192)
  for (let i = 0; i < sampleLen; i++) {
    if (buf[i] === 0) return true
  }
  return false
}

const files = listFiles()
const issues = []
let fixedCount = 0

for (const file of files) {
  if (!existsSync(file)) continue
  const stat = statSync(file)
  if (!stat.isFile() || stat.size === 0) continue

  const ext = extname(file).toLowerCase()
  if (BINARY_EXTENSIONS.has(ext)) continue

  const buf = readFileSync(file)
  if (isBinaryBuffer(buf)) continue

  const allowCrlf = CRLF_ALLOWED_EXTENSIONS.has(ext)
  const hasCrlf = !allowCrlf && buf.includes(Buffer.from('\r\n'))
  const missingEofNewline = buf[buf.length - 1] !== 0x0a // '\n'

  if (!hasCrlf && !missingEofNewline) continue

  if (fix) {
    let text = buf.toString('utf8')
    if (hasCrlf) {
      text = text.replace(/\r\n/g, '\n')
    }
    if (!text.endsWith('\n')) {
      text += allowCrlf ? '\r\n' : '\n'
    }
    writeFileSync(file, text, 'utf8')
    fixedCount++
    console.log(`fixed: ${file}`)
  } else {
    const reasons = []
    if (hasCrlf) reasons.push('contains CRLF line endings (expected LF)')
    if (missingEofNewline) reasons.push('missing trailing newline at end of file')
    issues.push({ file, reason: reasons.join('; ') })
  }
}

if (fix) {
  console.log(`Text hygiene fix complete (${fixedCount} file(s) updated).`)
  process.exit(0)
}

if (issues.length > 0) {
  for (const { file, reason } of issues) {
    if (isCI) {
      console.error(`::error file=${file}::${reason}`)
    } else {
      console.error(`FAIL ${file}: ${reason}`)
    }
  }
  console.error(
    `\n${issues.length} file(s) failed text hygiene check. Run "node scripts/check-text-hygiene.mjs --fix" to fix.`,
  )
  process.exit(1)
}

console.log(`ok   text-hygiene (${files.length} files checked)`)
