import { useState } from 'react'
import { Button } from '@heroui/react'
import { apiUrl } from '../../lib/portal'

export function McpAccess() {
  const [notice, setNotice] = useState('')
  const url = new URL(apiUrl('/api/v1/mcp'), window.location.origin).href
  return (
    <details className="my-5 rounded-xl border border-border bg-surface p-4 text-sm">
      <summary className="cursor-pointer font-semibold">通过 MCP 连接外部助手</summary>
      <p className="my-2 text-xs text-muted">
        选择 Streamable HTTP，使用本人的 BI
        访问令牌。工具沿用当前账号的数据权限，归因计划需要在问数工作台确认。
      </p>
      <div className="bi-inline-row flex-wrap">
        <code className="mono break-all">{url}</code>
        <Button
          size="sm"
          variant="secondary"
          onPress={() => {
            if (!navigator.clipboard) {
              setNotice('请手动复制地址')
              return
            }
            navigator.clipboard.writeText(url).then(
              () => setNotice('地址已复制'),
              () => setNotice('请手动复制地址'),
            )
          }}
        >
          复制地址
        </Button>
        <span role="status" className="text-xs text-muted">
          {notice}
        </span>
      </div>
    </details>
  )
}
