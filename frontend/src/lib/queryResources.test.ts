import { expect, it } from 'vitest'
import { canCancel, resourceLabel, resourceState, type Ticket } from './queryResources'

const job: Ticket = {
  ticket: 'local',
  kind: 'PAGE',
  state: 'RUNNING',
  stopping: false,
  at: '',
  waitMs: 0,
  runMs: 0,
  rows: 0,
}
it('只允许尚未请求停止的在途任务取消', () => {
  expect(canCancel(job)).toBe(true)
  expect(canCancel({ ...job, state: 'WAITING' })).toBe(true)
  expect(canCancel({ ...job, stopping: true })).toBe(false)
  expect(canCancel({ ...job, state: 'DONE' })).toBe(false)
  expect(resourceState({ ...job, stopping: true })).toBe('已请求取消')
  expect(resourceState({ ...job, state: 'CANCELLED', stopping: true })).toBe('已取消')
})
it('区分队列拒绝与执行超时，未知状态不能显示成功', () => {
  expect(resourceLabel('REJECTED')).toBe('队列已满')
  expect(resourceLabel('TIMEOUT')).toBe('执行超时')
  expect(resourceLabel('OTHER')).toBe('未知')
})
