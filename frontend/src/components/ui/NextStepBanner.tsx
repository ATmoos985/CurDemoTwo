import React from 'react';

export interface NextStepAction {
  label: string;
  href?: string;
  onClick?: () => void;
  testId?: string;
  title?: string;
}

export interface NextStepBannerProps {
  tone?: 'success' | 'info' | 'warn';
  badge?: string;
  title: string;
  description?: React.ReactNode;
  primaryAction?: NextStepAction;
  secondaryActions?: NextStepAction[];
  onDismiss?: () => void;
  testId?: string;
  className?: string;
  style?: React.CSSProperties;
}

const TONE_TOKENS: Record<
  NonNullable<NextStepBannerProps['tone']>,
  { accentVar: string; tagClass: string; defaultBadge: string }
> = {
  success: {
    accentVar: 'var(--ok, #10b981)',
    tagClass: 'ok',
    defaultBadge: '已完成'
  },
  info: {
    accentVar: 'var(--cp-accent, #5b61f6)',
    tagClass: 'kind',
    defaultBadge: '下一步'
  },
  warn: {
    accentVar: 'var(--warn, #d97706)',
    tagClass: 'warn',
    defaultBadge: '需关注'
  }
};

function renderActionButton(action: NextStepAction, className: string, key?: React.Key) {
  if (action.href) {
    return (
      <a
        key={key}
        href={action.href}
        className={className}
        title={action.title}
        data-testid={action.testId}
        onClick={action.onClick}
      >
        {action.label}
      </a>
    );
  }
  return (
    <button
      key={key}
      type="button"
      className={className}
      title={action.title}
      data-testid={action.testId}
      onClick={action.onClick}
    >
      {action.label}
    </button>
  );
}

/**
 * 通用「下一步接力条」组件：
 * 用于建单保存、完工记账、验布放行、补片建单等里程碑节点，
 * 依托 Wave 1 `.cp-next-banner` 入场动效与 `.cp-cta-guide` 唯一主动作柔光引导，
 * 通过 CSS `color-mix()` 全面适配浅色/暗色及 6 套主题预设自由换色。
 */
export const NextStepBanner: React.FC<NextStepBannerProps> = ({
  tone = 'success',
  badge,
  title,
  description,
  primaryAction,
  secondaryActions = [],
  onDismiss,
  testId,
  className = '',
  style
}) => {
  const token = TONE_TOKENS[tone];
  const mergedClass = `cp-next-banner ${className}`.trim();

  return (
    <section
      className={mergedClass}
      role="status"
      aria-live="polite"
      data-testid={testId}
      style={{
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        flexWrap: 'wrap',
        gap: '10px 14px',
        padding: '10px 14px',
        borderRadius: 'var(--cp-radius-ctrl, 8px)',
        border: `1px solid color-mix(in srgb, ${token.accentVar} 34%, var(--cp-border, rgba(15, 23, 42, 0.12)))`,
        borderLeft: `3px solid ${token.accentVar}`,
        background: `color-mix(in srgb, ${token.accentVar} 9%, var(--cp-surface, #ffffff))`,
        boxShadow: 'var(--cp-shadow-card)',
        color: 'var(--cp-ink)',
        ...style
      }}
    >
      <div
        style={{
          display: 'flex',
          flexDirection: 'column',
          gap: 3,
          minWidth: 220,
          flex: '1 1 320px'
        }}
      >
        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            flexWrap: 'wrap',
            gap: 8
          }}
        >
          <span className={`tag ${token.tagClass}`}>{badge ?? token.defaultBadge}</span>
          <strong style={{ fontSize: 13, fontWeight: 650, color: 'var(--cp-ink)' }}>
            {title}
          </strong>
        </div>
        {description && (
          <div style={{ fontSize: 12, color: 'var(--cp-ink-2)', lineHeight: 1.45 }}>
            {description}
          </div>
        )}
      </div>

      <div
        style={{
          display: 'inline-flex',
          alignItems: 'center',
          flexWrap: 'wrap',
          gap: 8,
          flexShrink: 0
        }}
      >
        {secondaryActions.map((act, idx) =>
          renderActionButton(act, 'btn sm', `${act.label}-${idx}`)
        )}
        {primaryAction && renderActionButton(primaryAction, 'btn sm pri cp-cta-guide')}
        {onDismiss && (
          <button
            type="button"
            className="btn sm"
            aria-label="收起下一步提示"
            title="收起提示"
            onClick={onDismiss}
            style={{ paddingInline: 8 }}
          >
            ×
          </button>
        )}
      </div>
    </section>
  );
};
