import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { AppErrorBoundary } from '../AppErrorBoundary';

describe('AppErrorBoundary 错误边界隔离与恢复', () => {
  it('正常子组件原样渲染，不插入错误回退界面', () => {
    const html = renderToStaticMarkup(
      React.createElement(
        AppErrorBoundary,
        { scopeLabel: '业务页面', resetKey: 'workbench' },
        React.createElement('div', { id: 'ok-node' }, '正常工作台内容')
      )
    );
    expect(html).toContain('正常工作台内容');
    expect(html).not.toContain('渲染异常');
  });

  it('捕获异常后生成隔离回退 UI，并支持重试与路由 resetKey 自动复位', () => {
    const derived = AppErrorBoundary.getDerivedStateFromError(new Error('模拟画布几何空指针'));
    expect(derived.hasError).toBe(true);
    expect(derived.errorMessage).toContain('模拟画布几何空指针');

    const onReset = vi.fn();
    const boundary = new AppErrorBoundary({
      scopeLabel: '业务页面',
      resetKey: 'workbench',
      onReset,
      children: React.createElement('div', null, '恢复后的工作台')
    });
    boundary.state = derived;

    const fallbackHtml = renderToStaticMarkup(boundary.render() as React.ReactElement);
    expect(fallbackHtml).toContain('业务页面渲染异常，已安全隔离');
    expect(fallbackHtml).toContain('模拟画布几何空指针');
    expect(fallbackHtml).toContain('重试当前页面');
    expect(fallbackHtml).toContain('返回排料工作台');

    let nextState = boundary.state;
    boundary.setState = ((partial: unknown) => {
      nextState =
        typeof partial === 'function'
          ? { ...nextState, ...(partial as (s: typeof nextState) => Partial<typeof nextState>)(nextState) }
          : { ...nextState, ...(partial as Partial<typeof nextState>) };
      boundary.state = nextState;
    }) as typeof boundary.setState;

    // 路由切换（resetKey 变化）自动复位
    (boundary as unknown as { props: typeof boundary.props }).props = { ...boundary.props, resetKey: 'inventory' };
    boundary.componentDidUpdate({
      scopeLabel: '业务页面',
      resetKey: 'workbench',
      onReset,
      children: React.createElement('div', null, '恢复后的工作台')
    });
    expect(boundary.state.hasError).toBe(false);
    expect(boundary.state.errorMessage).toBe('');

    // 手动重试触发 onReset 并恢复正常渲染
    boundary.state = derived;
    boundary.handleReset();
    expect(boundary.state.hasError).toBe(false);
    expect(onReset).toHaveBeenCalledTimes(1);
    const recoveredHtml = renderToStaticMarkup(boundary.render() as React.ReactElement);
    expect(recoveredHtml).toContain('恢复后的工作台');
  });
});
