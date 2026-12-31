// npm 会消费第一层 --，直接调用脚本时则保留它。只在分隔符前识别编排器参数。
export function cucumberArgs(args: string[]) {
  const separator = args.indexOf('--')
  const before = separator < 0 ? args : args.slice(0, separator)
  const after = separator < 0 ? [] : args.slice(separator + 1)
  return {
    headed: before.includes('--headed'),
    forward: [...before.filter((arg) => arg !== '--headed'), ...after],
  }
}
