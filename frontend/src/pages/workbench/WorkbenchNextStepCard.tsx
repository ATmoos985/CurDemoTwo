import React from 'react';

export interface WorkbenchNextStepCardProps {
  schemeId: string;
  taskId?: string | null;
  openRemaining: number;
  unitLabel: string;
  onContinueRemaining: () => void;
}

/**
 * 方案确认落库后的常驻「下一步接力卡」：
 * - 固定停靠在右栏吸底区正上方，绝不随上方参数与方案列表滚动丢失；
 * - 持有绿色语义左边框与全右栏唯一主动作按钮（btn pri cp-cta-guide），引导用户直达结果管理导出/打印工单；
 * - 若订单仍有剩余未排件数，同步提供一键「继续排剩余 N 件」接力入口；排齐时提供「方案与交付」/「新建下一张订单」。
 */
export const WorkbenchNextStepCard: React.FC<WorkbenchNextStepCardProps> = ({
  schemeId,
  taskId,
  openRemaining,
  unitLabel,
  onContinueRemaining
}) => {
  const resultsHref = schemeId
    ? `#/results/${encodeURIComponent(schemeId)}`
    : taskId
    ? `#/results?taskId=${encodeURIComponent(taskId)}`
    : '#/results';
  const allSchemesHref = taskId
    ? `#/results?taskId=${encodeURIComponent(taskId)}`
    : '#/results';
  const hasRemaining = openRemaining > 0;

  return (
    <div
      className="wb-next-card wb-confirm-banner"
      role="region"
      aria-label="方案已落库下一步接力"
      data-testid="wb-next-step-card"
      style={{
        flex: 'none',
        margin: '0 10px 8px',
        padding: '10px 11px',
        borderRadius: 'var(--cp-radius-ctrl, 9px)',
        border:
          '1px solid color-mix(in srgb, var(--ok, #10b981) 30%, var(--cp-border, rgba(15, 23, 42, 0.08)))',
        borderLeft: '3.5px solid var(--ok, #10b981)',
        background:
          'color-mix(in srgb, var(--ok, #10b981) 8%, var(--cp-surface, #ffffff))',
        color: 'var(--cp-ink, #18181b)',
        display: 'flex',
        flexDirection: 'column',
        gap: 7
      }}
    >
      <div className="wb-confirm-head" style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
        <span className="tag ok">已落库</span>
        <b
          className="num"
          style={{
            fontSize: 12,
            color: 'var(--cp-ink, #18181b)',
            overflow: 'hidden',
            textOverflow: 'ellipsis',
            whiteSpace: 'nowrap'
          }}
          title={schemeId}
        >
          {schemeId}
        </b>
        <span className="sp" />
        <span
          className="num wb-confirm-rem"
          style={{
            fontSize: 11,
            fontWeight: 600,
            color: hasRemaining ? 'var(--warn, #d97706)' : 'var(--ok, #059669)',
            whiteSpace: 'nowrap'
          }}
        >
          {hasRemaining ? `余 ${openRemaining} ${unitLabel}` : '已全部排齐'}
        </span>
      </div>

      <div
        style={{
          fontSize: 11.5,
          lineHeight: 1.4,
          color: 'var(--cp-ink-2, #52525b)'
        }}
      >
        {hasRemaining
          ? `方案已入账，剩余 ${openRemaining} ${unitLabel}可继续排产，或先前往结果页导出 / 打印工单。`
          : '本单方案已正式落库，可立即前往结果页导出 CAM / 打印车间派工单。'}
      </div>

      <a
        className="btn pri cp-cta-guide"
        href={resultsHref}
        data-wb-primary-cta="1"
        style={{
          width: '100%',
          justifyContent: 'center',
          height: 34,
          fontSize: 12.5,
          fontWeight: 600,
          textDecoration: 'none'
        }}
      >
        查看结果 · 导出 / 打印工单 →
      </a>

      <div style={{ display: 'flex', gap: 6, width: '100%' }}>
        {hasRemaining ? (
          <>
            <button
              type="button"
              className="btn sm"
              style={{ flex: 1, justifyContent: 'center' }}
              onClick={onContinueRemaining}
            >
              继续排剩余 {openRemaining} {unitLabel}
            </button>
            <a
              className="btn sm"
              href="#/demands"
              style={{ justifyContent: 'center', whiteSpace: 'nowrap' }}
            >
              新建订单
            </a>
          </>
        ) : (
          <>
            <a
              className="btn sm"
              href={allSchemesHref}
              style={{ flex: 1, justifyContent: 'center' }}
            >
              方案与交付
            </a>
            <a
              className="btn sm"
              href="#/demands"
              style={{ flex: 1, justifyContent: 'center' }}
            >
              新建下一张订单
            </a>
          </>
        )}
      </div>
    </div>
  );
};
