import { Button } from '@heroui/react'
import { AlertTriangle, RotateCcw } from 'lucide-react'
import { Component, type ReactNode } from 'react'

interface Props {
  title?: string
  compact?: boolean
  resetKey?: string | number
  failureAction?: ReactNode
  onFailure?: () => void
  children: ReactNode
}

interface State {
  error: Error | null
}

/**
 * Catches unexpected React render errors so a failing view, chart or widget degrades gracefully
 * instead of blanking the entire workspace.
 */
export class ErrorBoundary extends Component<Props, State> {
  override state: State = { error: null }

  static getDerivedStateFromError(error: Error): State {
    return { error }
  }

  override componentDidCatch() {
    this.props.onFailure?.()
  }

  override componentDidUpdate(prevProps: Props) {
    if (this.state.error && prevProps.resetKey !== this.props.resetKey) {
      this.setState({ error: null })
    }
  }

  private reset = () => {
    this.setState({ error: null })
  }

  override render() {
    if (!this.state.error) {
      return this.props.children
    }
    const title = this.props.title ?? '页面渲染异常'
    const message = this.state.error.message || '发生了未预期的界面错误，请重试。'
    if (this.props.compact) {
      return (
        <div
          role="alert"
          className="flex flex-col items-start justify-center gap-2 rounded-lg border border-border bg-surface p-4 text-sm text-foreground"
        >
          <div className="flex items-center gap-2 font-medium text-danger">
            <AlertTriangle className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{title}</span>
          </div>
          <p className="m-0 text-xs text-muted">{message}</p>
          {this.props.failureAction}
          <Button type="button" variant="secondary" size="sm" onPress={this.reset}>
            <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
            <span>重试</span>
          </Button>
        </div>
      )
    }
    return (
      <div
        role="alert"
        className="mx-auto my-12 flex max-w-md flex-col items-center gap-3 rounded-xl border border-border bg-surface p-6 text-center text-foreground"
      >
        <AlertTriangle className="h-6 w-6 text-danger" aria-hidden="true" />
        <h2 className="m-0 text-base font-semibold">{title}</h2>
        <p className="m-0 text-sm text-muted">{message}</p>
        <Button type="button" variant="secondary" size="sm" onPress={this.reset}>
          <RotateCcw className="h-4 w-4" aria-hidden="true" />
          <span>重新加载模块</span>
        </Button>
      </div>
    )
  }
}
