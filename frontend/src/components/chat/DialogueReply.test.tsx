import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { DialogueText } from './DialogueReply'

function display(text: string, metric?: string) {
  const root = document.createElement('div')
  root.innerHTML = renderToStaticMarkup(<DialogueText payload={{ text, metric }} />)
  return root
}

describe('口径回答排版', () => {
  const text = [
    '客单价 · 默认口径 v12 · 元',
    '每笔订单的平均金额',
    '计算方式为签约金额求和 ÷ 订单数。仅统计已签约合同',
    '数据来自合同、订单。',
    '可用维度为大区、行业。',
  ].join('\n')

  it('保留复合计算、适用条件和全部来源', () => {
    const root = display(text, 'avg')
    expect(root.querySelector('strong')?.textContent).toBe('客单价')
    expect([...root.querySelectorAll('dd')].map((el) => el.textContent)).toEqual([
      '签约金额求和 ÷ 订单数。仅统计已签约合同',
      '元',
      '合同、订单。',
      '大区、行业。',
    ])
  })

  it('不补写未提供的单位', () => {
    const root = display(text.replace(' · 元', ''), 'avg')
    expect(root.querySelector('.bi-definition')).toBeTruthy()
    expect(root.textContent).not.toContain('结果单位')
  })

  it('普通对话、非标准口径和权限变更提示保留原文', () => {
    expect(display(text).textContent).toBe(text)
    for (const value of [text + '\n补充说明', '数据目录或权限已更新，请重新提问。', '仅有标题']) {
      expect(display(value, 'avg').textContent).toBe(value)
    }
  })
})
