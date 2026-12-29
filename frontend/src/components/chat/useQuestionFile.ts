import { useEffect, useState } from 'react'
import { api, ApiError } from '../../lib/api'
import type { QuestionFile } from '../../lib/questionFiles'

/** 历史消息只保留文件标识和名称。核对归属与有效期后才允许继续提问。 */
export function useQuestionFile(key: string | undefined) {
  const [loaded, setLoaded] = useState<QuestionFile>()
  const [failure, setFailure] = useState<{ key: string; message: string }>()
  const file = key && loaded?.key === key ? loaded : undefined
  const problem = key && failure?.key === key ? failure.message : undefined

  useEffect(() => {
    if (!key) return
    let current = true
    const check = () => {
      api.questionFiles.get(key).then(
        (result) => {
          if (!current) return
          setFailure(undefined)
          setLoaded(result)
        },
        (e) => {
          if (!current) return
          setFailure({
            key,
            message:
              e instanceof ApiError && e.status === 404
                ? '文件已过期或不可用，请重新上传。'
                : e instanceof ApiError && e.status === 429
                  ? e.message
                  : '暂时无法检查文件，请重试。',
          })
        },
      )
    }
    if (!file) check()
    const timer = file
      ? window.setTimeout(
          () => setFailure({ key, message: '文件已过期，请重新上传。' }),
          Date.parse(file.expiresAt) - Date.now(),
        )
      : undefined
    window.addEventListener('focus', check)
    return () => {
      current = false
      window.removeEventListener('focus', check)
      window.clearTimeout(timer)
    }
  }, [key, file])

  return {
    file: problem ? undefined : file,
    notice: problem ?? (key && !file ? '正在检查文件…' : undefined),
    setLoaded,
  }
}
