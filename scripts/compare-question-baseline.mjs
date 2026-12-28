import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

// 只比较离线评测的题号、判定、事件类型与查询摘要，禁止输出原句和查询内容。
function parse(text) {
  const rows = new Map();
  for (const line of text.trimEnd().split(/\r?\n/)) {
    const [id, type, outcome, digest, extra] = line.split('\t');
    if (!id || !type || !['CORRECT', 'MISSED', 'WRONG_ANSWER'].includes(outcome) ||
        !/^[0-9a-f]{64}$/.test(digest) || extra !== undefined || rows.has(id)) {
      throw new Error('逐题记录为空、格式无效或存在重复题号');
    }
    rows.set(id, { type, outcome, digest });
  }
  return rows;
}

export function compare(before, after) {
  const original = parse(before);
  const candidate = parse(after);
  if (original.size !== candidate.size || [...original.keys()].some(id => !candidate.has(id))) {
    throw new Error('题号集合不一致，不能比较');
  }
  const changes = [];
  const regressions = [];
  const newWrong = [];
  const improved = [];
  const missed = [];
  const wrong = [];
  for (const [id, old] of original) {
    const next = candidate.get(id);
    if (next.outcome === 'MISSED') missed.push(id);
    if (next.outcome === 'WRONG_ANSWER') wrong.push(id);
    if (old.outcome === 'CORRECT' && next.outcome !== 'CORRECT') regressions.push(id);
    if (old.outcome !== 'CORRECT' && next.outcome === 'CORRECT') improved.push(id);
    if (old.outcome !== 'WRONG_ANSWER' && next.outcome === 'WRONG_ANSWER') newWrong.push(id);
    const fields = ['type', 'outcome', 'digest'].filter(key => old[key] !== next[key]);
    if (fields.length > 0) changes.push({ id, fields });
  }
  return { total: original.size, correct: original.size - missed.length - wrong.length,
    missed, wrong, regressions, newWrong, improved, changes };
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  if (process.argv.length !== 4) {
    throw new Error('请传入基线与候选的两份 rules.tsv');
  }
  const result = compare(...process.argv.slice(2).map(path => readFileSync(path, 'utf8')));
  console.log(JSON.stringify(result, null, 2));
  // 保持行为的迁移阶段，任何变化均需人工复核，即使总分不变。
  if (result.changes.length) process.exitCode = 1;
}
