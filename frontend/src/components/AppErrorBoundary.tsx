import React from 'react';

export interface AppErrorBoundaryProps {
  children?: React.ReactNode;
  resetKey?: string;
  scopeLabel?: string;
  onReset?: () => void;
}

export interface AppErrorBoundaryState {
  hasError: boolean;
  errorMessage: string;
}

/**
 * 顶层与路由级 React 错误边界：
 * 拦截子组件渲染异常，避免单模块故障击穿整个工业工作台造成白屏，
 * 支持路由切换（resetKey 变更）自动复位与一键重试/回退工作台。
 */
export class AppErrorBoundary extends React.Component<AppErrorBoundaryProps, AppErrorBoundaryState> {
  constructor(props: AppErrorBoundaryProps) {
    super(props);
    this.state = { hasError: false, errorMessage: '' };
  }

  static getDerivedStateFromError(error: unknown): AppErrorBoundaryState {
    const rawMsg =
      error instanceof Error
        ? error.message
        : typeof error === 'string'
        ? error
        : '页面渲染发生未知异常';
    return {
      hasError: true,
      errorMessage: rawMsg ? String(rawMsg).slice(0, 260) : '页面渲染发生未知异常'
    };
  }

  componentDidCatch(error: Error, info: React.ErrorInfo): void {
    if (typeof console !== 'undefined' && typeof console.error === 'function') {
      console.error(
        `[CutPlan ErrorBoundary:${this.props.scopeLabel || 'root'}]`,
        error,
        info?.componentStack
      );
    }
  }

  componentDidUpdate(prevProps: AppErrorBoundaryProps): void {
    if (this.state.hasError && prevProps.resetKey !== this.props.resetKey) {
      this.setState({ hasError: false, errorMessage: '' });
    }
  }

  handleReset = (): void => {
    this.setState({ hasError: false, errorMessage: '' });
    this.props.onReset?.();
  };

  handleBackToWorkbench = (): void => {
    this.setState({ hasError: false, errorMessage: '' });
    if (typeof window !== 'undefined') {
      window.location.hash = '#/workbench';
    }
    this.props.onReset?.();
  };

  render(): React.ReactNode {
    if (!this.state.hasError) {
      return this.props.children;
    }

    const scope = this.props.scopeLabel || '当前模块';
    return (
      <div
        className="react-page"
        role="alert"
        aria-live="assertive"
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          minHeight: 280,
          padding: 24
        }}
      >
        <div
          className="card"
          style={{
            maxWidth: 520,
            width: '100%',
            padding: '20px 24px',
            display: 'flex',
            flexDirection: 'column',
            gap: 12
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <span className="dot bad" aria-hidden="true" />
            <strong style={{ fontSize: 15 }}>{scope}渲染异常，已安全隔离</strong>
          </div>
          <p style={{ margin: 0, fontSize: 13, color: 'var(--cp-ink-2, #475569)', lineHeight: 1.6 }}>
            本次界面异常不会影响后端已落库的母卷库存与排程方案。可尝试重新渲染当前模块，或返回排料工作台继续作业。
          </p>
          {this.state.errorMessage && (
            <pre
              style={{
                margin: 0,
                padding: '8px 10px',
                fontSize: 12,
                borderRadius: 6,
                background: 'var(--surface-2, #f1f5f9)',
                color: 'var(--cp-ink, #0f172a)',
                whiteSpace: 'pre-wrap',
                wordBreak: 'break-word'
              }}
            >
              {this.state.errorMessage}
            </pre>
          )}
          <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', marginTop: 4 }}>
            <button type="button" className="btn pri" onClick={this.handleReset}>
              重试当前页面
            </button>
            <button type="button" className="btn" onClick={this.handleBackToWorkbench}>
              返回排料工作台
            </button>
          </div>
        </div>
      </div>
    );
  }
}
