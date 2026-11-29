import React, { useState } from 'react';
import type { AuthSession } from '../../utils/authClient';
import type { CanvasMode2D } from '../../store/studioTypes';
import { RoleGuardedButton } from '../../components/RoleGuardedAction';

export interface WorkbenchEmptyGuideProps {
  auth?: AuthSession | null;
  loadedTaskId: string | null;
  loadedTaskName: string;
  demandItemCount: number;
  demandPieceCount: number;
  effectiveRollWidthMm: number;
  effectiveRollLengthMm: number;
  canvasMode: CanvasMode2D;
  materialLabel: string;
  onRunSolve: () => void;
  onSwitchRealOrder: () => void;
  onFocusMaterialStep?: () => void;
  onFocusDemandStep?: () => void;
}

/**
 * 2D 工作台空态非遮挡起步引导卡：
 * - 锚定在画布下沿（与有方案后的 .scheme-strip 槽位自然交替），0% 遮挡 CAD 画布与缩放胶囊；
 * - 明确告知当前是「示例纸样试排」还是「真实生产订单」，并给出 3 步微型指引与直达按钮；
 * - 支持一键临时折叠，不占用大画幅空间。
 */
export const WorkbenchEmptyGuide: React.FC<WorkbenchEmptyGuideProps> = ({
  auth,
  loadedTaskId,
  loadedTaskName,
  demandItemCount,
  demandPieceCount,
  effectiveRollWidthMm,
  effectiveRollLengthMm,
  canvasMode,
  materialLabel,
  onRunSolve,
  onSwitchRealOrder,
  onFocusMaterialStep,
  onFocusDemandStep
}) => {
  const [folded, setFolded] = useState(false);
  const isRealOrder = Boolean(loadedTaskId);
  const isMulti = canvasMode === 'MULTI_MATERIAL';
  const hasDemands = demandPieceCount > 0;

  if (folded) {
    return (
      <div
        className="wb-empty-guide"
        role="region"
        aria-label="排料起步指引（已收起）"
        style={{
          flex: 'none',
          display: 'flex',
          alignItems: 'center',
          gap: 8,
          padding: '5px 12px',
          background: 'var(--cp-surface, #ffffff)',
          borderTop: '1px solid var(--cp-divider, rgba(15, 23, 42, 0.06))',
          fontSize: 11.5,
          color: 'var(--cp-ink-2, #52525b)'
        }}
      >
        <span className={`tag ${isRealOrder ? 'ok' : 'kind'}`}>
          {isRealOrder ? '真实生产订单' : '示例纸样试排'}
        </span>
        <span className="num" style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
          {isRealOrder ? loadedTaskName || loadedTaskId : '默认试排示例'} · {demandPieceCount} 件 · W
          {effectiveRollWidthMm}mm
        </span>
        <span className="sp" />
        <RoleGuardedButton
          type="button"
          className="btn sm pri"
          auth={auth}
          capability="PLAN_WRITE"
          disabled={!hasDemands}
          onClick={onRunSolve}
        >
          {isMulti ? '立即开始联排' : '立即开始排版'}
        </RoleGuardedButton>
        <button
          type="button"
          className="wb-tiny-ghost"
          onClick={() => setFolded(false)}
          aria-label="展开起步引导"
        >
          展开指引
        </button>
      </div>
    );
  }

  return (
    <div
      className="wb-empty-guide"
      role="region"
      aria-label="二维排料起步引导"
      data-testid="wb-empty-guide"
      style={{
        flex: 'none',
        margin: '0 10px 10px',
        padding: '10px 12px',
        borderRadius: 'var(--cp-radius-card, 10px)',
        background:
          'color-mix(in srgb, var(--cp-accent, #5b61f6) 4%, var(--cp-surface, #ffffff))',
        border: '1px solid color-mix(in srgb, var(--cp-accent, #5b61f6) 22%, var(--cp-border, rgba(15, 23, 42, 0.09)))',
        boxShadow: 'var(--cp-shadow-card, 0 1px 3px rgba(15, 23, 42, 0.05))',
        display: 'flex',
        flexDirection: 'column',
        gap: 8
      }}
    >
      <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
        <span
          className={`tag ${isRealOrder ? 'ok' : 'kind'}`}
          style={{ flexShrink: 0 }}
        >
          {isRealOrder ? '真实生产订单' : '示例纸样试排'}
        </span>
        <strong
          style={{
            fontSize: 12.5,
            fontWeight: 650,
            color: 'var(--cp-ink, #18181b)',
            minWidth: 0,
            overflow: 'hidden',
            textOverflow: 'ellipsis',
            whiteSpace: 'nowrap'
          }}
        >
          {isRealOrder
            ? `${loadedTaskName || loadedTaskId}`
            : '当前载入默认示例模板，可直接试排或切换真实生产订单'}
        </strong>
        <span
          className="num"
          style={{
            fontSize: 11.5,
            color: 'var(--cp-ink-2, #52525b)',
            whiteSpace: 'nowrap'
          }}
        >
          {demandItemCount} 规格 · 共 {demandPieceCount} 件 ·{' '}
          {isMulti ? '多料联排模式' : `${materialLabel} · W${effectiveRollWidthMm}×L${effectiveRollLengthMm}mm`}
        </span>
        <span className="sp" />
        <button
          type="button"
          className="wb-tiny-ghost"
          onClick={() => setFolded(true)}
          title="临时收起起步引导卡"
        >
          收起
        </button>
      </div>

      <div
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 10,
          flexWrap: 'wrap'
        }}
      >
        <div
          aria-label="三步起步指引"
          style={{
            display: 'inline-flex',
            alignItems: 'center',
            gap: 6,
            flexWrap: 'wrap',
            fontSize: 11.5,
            color: 'var(--cp-ink-2, #52525b)'
          }}
        >
          <button
            type="button"
            onClick={onFocusDemandStep || onSwitchRealOrder}
            style={{
              border: '1px solid var(--cp-border, rgba(15, 23, 42, 0.1))',
              background: 'var(--cp-surface, #ffffff)',
              color: 'var(--cp-ink-2, #52525b)',
              borderRadius: 999,
              padding: '2px 9px',
              fontSize: 11,
              cursor: 'pointer'
            }}
          >
            ① 左侧核对需求
          </button>
          <span style={{ color: 'var(--cp-ink-3, #8e929b)' }} aria-hidden="true">
            →
          </span>
          <button
            type="button"
            onClick={onFocusMaterialStep}
            style={{
              border: '1px solid var(--cp-border, rgba(15, 23, 42, 0.1))',
              background: 'var(--cp-surface, #ffffff)',
              color: 'var(--cp-ink-2, #52525b)',
              borderRadius: 999,
              padding: '2px 9px',
              fontSize: 11,
              cursor: onFocusMaterialStep ? 'pointer' : 'default'
            }}
          >
            ② 顶部选定门幅/母卷
          </button>
          <span style={{ color: 'var(--cp-ink-3, #8e929b)' }} aria-hidden="true">
            →
          </span>
          <span
            style={{
              border:
                '1px solid color-mix(in srgb, var(--cp-accent, #5b61f6) 36%, transparent)',
              background: 'var(--cp-accent-soft, rgba(91, 97, 246, 0.1))',
              color: 'var(--cp-accent-ink, #4338ca)',
              borderRadius: 999,
              padding: '2px 9px',
              fontSize: 11,
              fontWeight: 600
            }}
          >
            ③ 点击开始排版
          </span>
        </div>

        <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
          <button
            type="button"
            className="btn sm"
            onClick={onSwitchRealOrder}
          >
            切换真实订单
          </button>
          <a className="btn sm" href="#/demands">
            去建新订单
          </a>
          <RoleGuardedButton
            type="button"
            className="btn sm pri cp-cta-guide"
            auth={auth}
            capability="PLAN_WRITE"
            disabled={!hasDemands}
            title={hasDemands ? '立即启动自动排料求解' : '当前无待排裁片，请先在左侧载入或新建需求'}
            onClick={onRunSolve}
          >
            {isMulti ? '立即开始联排' : '立即开始排版'}
          </RoleGuardedButton>
        </div>
      </div>
    </div>
  );
};
