import { describe, expect, it } from 'vitest'
import {
  actionLabel,
  changeText,
  connectionFingerprint,
  databaseLabel,
  emptyForm,
  everyText,
  formFrom,
  formatTime,
  parseParams,
  mergeText,
  refreshResultText,
  refreshScheduleText,
  schemaHint,
  storedPasswordFits,
  syncText,
  toDraft,
  typeNote,
  validateForm,
  type DataSourceView,
  type SnapshotRefreshView,
  type TypeView,
} from './datasource'

const mysql: TypeView = {
  type: 'MYSQL',
  label: 'MySQL',
  group: 'RELATIONAL',
  groupLabel: '关系型数据库',
  defaultPort: 3306,
  available: true,
  direct: true,
  versions: '5.7 / 8.x',
  needsHost: true,
  supportsSchema: false,
  sslModes: ['PREFERRED', 'REQUIRED', 'DISABLED'],
  params: ['serverTimezone'],
  grantExample: 'GRANT SELECT',
}
const postgres: TypeView = {
  ...mysql,
  type: 'POSTGRESQL',
  defaultPort: 5432,
  supportsSchema: true,
  defaultSchema: 'public',
}
const sqlserver: TypeView = {
  ...postgres,
  type: 'SQLSERVER',
  defaultPort: 1433,
  defaultSchema: 'dbo',
  sslModes: ['REQUIRED', 'DISABLED'],
}
const oracle: TypeView = {
  ...postgres,
  type: 'ORACLE',
  defaultPort: 1521,
  defaultSchema: undefined,
}
const h2: TypeView = {
  ...mysql,
  type: 'H2',
  defaultPort: 0,
  needsHost: false,
  sslModes: [],
  params: [],
}

describe('datasource forms', () => {
  it('starts from the type defaults', () => {
    expect(emptyForm(mysql)).toMatchObject({ port: '3306', schema: '', sslMode: 'PREFERRED' })
    expect(emptyForm(postgres).schema).toBe('public')
    expect(emptyForm(h2).port).toBe('')
    expect(emptyForm(sqlserver)).toMatchObject({ port: '1433', schema: 'dbo', sslMode: 'REQUIRED' })
  })

  it('says how a type is reached', () => {
    const snapshots = [{ key: 'stock', name: '库存' }]
    expect(typeNote({ ...sqlserver, versions: '2016+', snapshots })).toBe('2016+')
    expect(typeNote({ ...mysql, type: 'ORACLE', direct: false, snapshots })).toBe('导入快照')
    expect(typeNote({ ...mysql, type: 'HIVE', direct: false })).toBe('待管理员配置快照')
    expect(typeNote({ ...oracle, direct: false })).toBe('待管理员安装驱动')
    expect(schemaHint(postgres)).toBe('默认 public')
    expect(schemaHint(sqlserver)).toContain('默认 dbo，须与账号的默认 Schema 一致')
  })

  it('asks for an Oracle service and leaves the schema to the account', () => {
    expect(emptyForm(oracle)).toMatchObject({ port: '1521', schema: '' })
    expect(databaseLabel(oracle)).toBe('服务名')
    expect(databaseLabel(mysql)).toBe('数据库')
    expect(schemaHint(oracle)).toContain('账号同名的 Schema')
    const form = { ...emptyForm(oracle), database: 'pdb1.example.com' }
    expect(validateForm(form, oracle, true).database).toBeUndefined()
    expect(validateForm(form, mysql, true).database).toBeTruthy()
    expect(validateForm({ ...form, database: 'pdb/x' }, oracle, true).database).toBeTruthy()
    expect(toDraft(form, oracle).settings.schema).toBeNull()
  })

  it('builds the request body and leaves an empty password out', () => {
    const form = {
      ...emptyForm(mysql),
      key: ' sales ',
      name: ' 销售库 ',
      host: 'db.example.com',
      database: 'sales',
      username: 'reader',
      params: 'serverTimezone = Asia/Shanghai\n# comment\n\n',
    }
    const draft = toDraft(form, mysql)
    expect(draft).toEqual({
      key: 'sales',
      name: '销售库',
      description: undefined,
      type: 'MYSQL',
      settings: {
        host: 'db.example.com',
        port: 3306,
        database: 'sales',
        schema: null,
        username: 'reader',
        sslMode: 'PREFERRED',
        connectTimeoutSeconds: 10,
        maxPoolSize: 8,
        params: { serverTimezone: 'Asia/Shanghai' },
      },
    })
    expect(toDraft({ ...form, password: 'pw' }, mysql).password).toBe('pw')
    const embedded = toDraft({ ...emptyForm(h2), database: 'warehouse', port: '', host: 'x' }, h2)
    expect(embedded.settings).toMatchObject({ host: null, port: null, sslMode: null })
    expect(toDraft({ ...emptyForm(postgres), schema: ' ' }, postgres).settings.schema).toBeNull()
  })

  it('rejects malformed parameters', () => {
    expect(() => parseParams('justtext')).toThrow('名称=值')
    expect(parseParams('a=b=c')).toEqual({ a: 'b=c' })
  })

  it('validates what the server would refuse', () => {
    const bad = validateForm(
      {
        ...emptyForm(mysql),
        key: 'Bad',
        port: '70000',
        connectTimeoutSeconds: '0',
        maxPoolSize: '99',
        description: 'x'.repeat(501),
        params: 'oops',
      },
      mysql,
      false,
    )
    expect(Object.keys(bad).sort()).toEqual(
      [
        'connectTimeoutSeconds',
        'database',
        'description',
        'host',
        'key',
        'maxPoolSize',
        'name',
        'params',
        'port',
        'username',
      ].sort(),
    )
    expect(
      validateForm({ ...emptyForm(postgres), schema: 'bad schema' }, postgres, true).schema,
    ).toBeTruthy()
    expect(validateForm({ ...emptyForm(h2), name: 'x'.repeat(65) }, h2, true).name).toBe(
      '最长 64 个字符',
    )
    const good = {
      ...emptyForm(mysql),
      key: 'sales',
      name: '销售',
      host: 'h',
      database: 'sales',
      username: 'u',
    }
    expect(validateForm(good, mysql, false)).toEqual({})
    expect(validateForm({ ...good, key: '' }, mysql, true)).toEqual({})
  })

  it('round-trips a saved source into the edit form', () => {
    const view: DataSourceView = {
      key: 'sales',
      name: '销售',
      description: null,
      type: 'MYSQL',
      typeLabel: 'MySQL',
      builtIn: false,
      address: 'h:3306/sales',
      settings: {
        host: 'h',
        port: 3306,
        database: 'sales',
        schema: null,
        username: 'u',
        sslMode: 'REQUIRED',
        connectTimeoutSeconds: null,
        maxPoolSize: null,
        params: { serverTimezone: 'UTC' },
      },
      hasPassword: true,
      status: 'OK',
      syncState: 'IDLE',
      usageCount: 0,
      createdBy: 'sam',
      createdAt: '',
      updatedBy: 'sam',
      updatedAt: '',
      version: 1,
    }
    const form = formFrom(view)
    expect(form).toMatchObject({ password: '', sslMode: 'REQUIRED', params: 'serverTimezone=UTC' })
    expect(form.connectTimeoutSeconds).toBe('10')
    expect(storedPasswordFits({ ...form, database: 'other', host: ' h ' }, view)).toBe(true)
    expect(storedPasswordFits({ ...form, host: 'elsewhere' }, view)).toBe(false)
    expect(storedPasswordFits({ ...form, port: '3307' }, view)).toBe(false)
    expect(storedPasswordFits({ ...form, username: 'root' }, view)).toBe(false)
    expect(formFrom({ ...view, settings: { params: {} } })).toMatchObject({
      host: '',
      port: '',
      sslMode: 'PREFERRED',
    })
  })

  it('fingerprints only the connection, not the name', () => {
    const a = emptyForm(mysql)
    expect(connectionFingerprint({ ...a, name: 'x', key: 'y', description: 'z' })).toBe(
      connectionFingerprint(a),
    )
    expect(connectionFingerprint({ ...a, host: 'other' })).not.toBe(connectionFingerprint(a))
  })
})

describe('datasource labels', () => {
  it('formats times, syncs and actions', () => {
    expect(formatTime(null)).toBe('—')
    expect(formatTime('not a date')).toBe('not a date')
    expect(formatTime('2026-12-15T08:05:00')).toBe('2026-12-15 08:05')
    expect(syncText(null)).toBe('尚未同步')
    const base = { at: '2026-12-15T08:05:00', tables: 3, columns: 20, millis: 5, truncated: false }
    expect(syncText({ ...base, added: 0, removed: 0, changed: 0 })).toBe(
      '2026-12-15 08:05 · 3 张表 · 20 个字段 · 无变化',
    )
    expect(syncText({ ...base, added: 1, removed: 2, changed: 3, truncated: true })).toBe(
      '2026-12-15 08:05 · 3 张表 · 20 个字段 · 新增 1 / 删除 2 / 变更 3 · 表数量超过上限，仅同步了前一部分',
    )
    expect(actionLabel('datasource.sync')).toBe('同步元数据')
    expect(actionLabel('other.thing')).toBe('other.thing')
  })
})

describe('外部快照刷新', () => {
  const manual: SnapshotRefreshView = {
    everySeconds: 0,
    ok: true,
    automatic: false,
    failures: 0,
    lastAt: '2026-12-15T02:00:00Z',
  }

  it('周期使用能整除的最大单位', () => {
    expect([86400, 21600, 5400, 45].map(everyText)).toEqual([
      '每 1 天',
      '每 6 小时',
      '每 90 分钟',
      '每 45 秒',
    ])
  })
  it('区分未开启与下次执行时间', () => {
    expect(refreshScheduleText(manual)).toContain('未开启定时刷新')
    const nextAt = '2026-12-15T03:00:00Z'
    expect(refreshScheduleText({ ...manual, everySeconds: 3600, nextAt })).toBe(
      `每 1 小时自动刷新 · 下次 ${formatTime(nextAt)}`,
    )
    expect(refreshScheduleText({ ...manual, everySeconds: 3600 })).toBe('每 1 小时自动刷新')
  })
  it('说明最近一次刷新的方式和结果', () => {
    expect(refreshResultText({ ...manual, lastAt: null })).toBe('导入后尚未刷新')
    expect(refreshResultText(manual)).toContain('手动刷新成功')
    expect(refreshResultText({ ...manual, ok: false, automatic: true })).toContain('自动刷新失败')
    expect(actionLabel('datasource.snapshot')).toBe('刷新外部快照')
  })

  it('says whether a full check found rows the increments missed', () => {
    const at = '2026-12-14T01:00:00Z'
    const merge = { rows: 45001, changed: 2, fullAt: at, nextFullAt: at, corrected: 0 }
    expect(mergeText(merge)).toContain('共 45,001 行，最近一次变化 2 行')
    expect(mergeText(merge)).toContain('没有遗漏')
    expect(mergeText({ ...merge, corrected: 3 })).toContain('修正了增量漏掉的 3 行')
  })
})

describe('structure changes', () => {
  it('names the table and column that changed', () => {
    expect(changeText({ table: 'refunds', kind: 'ADDED', columns: [] })).toBe('新增表 refunds')
    expect(changeText({ table: 'old', kind: 'REMOVED', columns: [] })).toBe('删除表 old')
    expect(
      changeText({
        table: 'orders',
        kind: 'CHANGED',
        columns: [
          { name: 'amount', kind: 'CHANGED', from: 'INT', to: 'VARCHAR' },
          { name: 'channel', kind: 'ADDED', from: null, to: 'VARCHAR' },
          { name: 'area', kind: 'REMOVED', from: 'VARCHAR', to: null },
        ],
      }),
    ).toBe('表 orders：字段 amount 由 INT 变为 VARCHAR；新增字段 channel（VARCHAR）；删除字段 area')
    expect(changeText({ table: 'orders', kind: 'CHANGED', columns: [] })).toContain('顺序或主键')
  })

  it('names every data source action in Chinese', () => {
    expect(actionLabel('datasource.sync-schedule.update')).toBe('修改定时同步')
    expect(actionLabel('datasource.file-restore')).toBe('恢复历史文件')
  })
})
