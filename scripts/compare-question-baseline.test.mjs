import { strict as assert } from 'node:assert';
import { test } from 'node:test';
import { compare } from './compare-question-baseline.mjs';

const good = 'a\tanswer\tCORRECT\t' + 'a'.repeat(64);
const missed = 'b\tclarification\tMISSED\t' + 'b'.repeat(64);
const before = [good, missed].join('\n');

test('换行和题目顺序变化不改变对照', () => {
  const report = compare(before, [missed, good].join('\r\n'));
  assert.equal(report.total, 2);
  assert.deepEqual(report.changes, []);
  assert.deepEqual(report.missed, ['b']);
});

test('总分相同时也能发现回退和错查', () => {
  const report = compare(before, before.replace('CORRECT', 'WRONG_ANSWER').replace('MISSED', 'CORRECT'));
  assert.equal(report.correct, 1);
  assert.deepEqual(report.regressions, ['a']);
  assert.deepEqual(report.newWrong, ['a']);
  assert.deepEqual(report.improved, ['b']);
});

test('评分不变仍核对查询摘要和事件类型', () => {
  assert.deepEqual(compare(before, before.replace('a'.repeat(64), 'c'.repeat(64))).changes,
    [{ id: 'a', fields: ['digest'] }]);
  assert.deepEqual(compare(before, before.replace('answer', 'error')).changes,
    [{ id: 'a', fields: ['type'] }]);
});

test('拒绝缺题、重复、同数量换题和无效记录', () => {
  for (const invalid of ['', good, before + '\n' + good, before.replace(/^a/, 'c'), before.slice(0, -1)]) {
    assert.throws(() => compare(before, invalid));
  }
});
