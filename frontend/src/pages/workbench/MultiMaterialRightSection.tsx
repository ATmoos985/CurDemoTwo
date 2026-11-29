import React from 'react';
import type { MultiMaterialRunSummary, SavedScheme2D } from '../../store/studioTypes';
import { fmtN } from '../../lib/core/util.js';
import type { AuthSession } from '../../utils/authClient';
import { RoleGuardedButton } from '../../components/RoleGuardedAction';

export interface MultiMaterialRightSectionProps {
  auth?: AuthSession | null;
  is2D: boolean;
  runningSolve: boolean;
  activeScheme2D: SavedScheme2D | null;
  setActiveScheme2D: (id: string) => void;
  multiMaterialSummary: MultiMaterialRunSummary | null;
  multiSchemes2D: SavedScheme2D[];
  showMultiMaterialPanel: boolean;
  onGenerateMultiMaterialDrafts?: () => void;
  generatingMultiMaterialDrafts?: boolean;
  onExportMultiMaterialCsv?: () => void;
}

export const MultiMaterialRightSection: React.FC<MultiMaterialRightSectionProps> = ({
  auth,
  is2D,
  runningSolve,
  activeScheme2D,
  setActiveScheme2D,
  multiMaterialSummary,
  multiSchemes2D,
  showMultiMaterialPanel,
  onGenerateMultiMaterialDrafts,
  generatingMultiMaterialDrafts = false,
  onExportMultiMaterialCsv
}) => {
  return (
    <>
      {is2D && multiMaterialSummary && (
        <div className="wb-multi-summary-card" role="region" aria-label="多料联排总览">
          <div className="wb-multi-summary-head">
            <span>多料联排总览</span>
            <span className="tag kind num">{multiMaterialSummary.elapsedMs}ms</span>
            <span className="sp" />
            {onGenerateMultiMaterialDrafts && (
              <RoleGuardedButton
                type="button"
                className="btn sm"
                auth={auth}
                capability="PLAN_WRITE"
                disabled={generatingMultiMaterialDrafts || runningSolve}
                onClick={onGenerateMultiMaterialDrafts}
                title="执行多料头+多母卷连续接力并生成同批组待确认草案（不锁扣库存）"
                data-testid="generate-multi-drafts-btn"
              >
                {generatingMultiMaterialDrafts ? '生成中…' : '生成联排草案组'}
              </RoleGuardedButton>
            )}
            {onExportMultiMaterialCsv && (
              <button
                type="button"
                className="btn sm"
                onClick={onExportMultiMaterialCsv}
                title="导出料头接力与多母卷比选明细 CSV"
              >
                导出联排 CSV
              </button>
            )}
          </div>

          <div className="wb-multi-summary-grid num">
            <div className="wb-multi-kpi">
              <small>料头接力</small>
              <b>
                {multiMaterialSummary.placedByRemnants}
                <em>件</em>
              </b>
            </div>
            <div className="wb-multi-kpi">
              <small>推荐母卷</small>
              <b>
                {multiMaterialSummary.placedByRoll}
                <em>件</em>
              </b>
            </div>
            <div className="wb-multi-kpi is-save">
              <small>预计节料</small>
              <b>
                {fmtN(multiMaterialSummary.totalSavedAreaM2, 2)}
                <em>m²</em>
              </b>
            </div>
          </div>

          <div className="wb-multi-summary-foot num">
            <span>
              共 {multiMaterialSummary.remnantCount} 块料头 ·{' '}
              {multiMaterialSummary.feasibleRollCount} 卷可齐套母卷
            </span>
            {multiMaterialSummary.unplacedPieces > 0 ? (
              <span className="tag warn">余 {multiMaterialSummary.unplacedPieces} 件未排</span>
            ) : (
              <span className="tag ok">全单可排齐</span>
            )}
          </div>

          {multiMaterialSummary.warnings.length > 0 && (
            <ul className="wb-multi-warn-list">
              {multiMaterialSummary.warnings.slice(0, 3).map((w, idx) => (
                <li key={idx}>{w}</li>
              ))}
            </ul>
          )}
        </div>
      )}

      {showMultiMaterialPanel && multiSchemes2D.length > 0 && (
        <div className="wb-right-section" role="region" aria-label="多料联排候选方案列表">
          <div className="wb-right-section-head">
            <span>点击切换料头 / 母卷画布预览</span>
            <span className="num">{multiSchemes2D.length} 料</span>
          </div>
          <div className="wb-multi-scheme-list">
            {multiSchemes2D.map((s) => {
              const isSelected = activeScheme2D?.id === s.id;
              const isRemnant = s.multiMaterialRole === 'REMNANT_RELAY';
              const isRecRoll = s.multiMaterialRole === 'ROLL_RECOMMENDED';
              const cardHeading = isRemnant ? s.title : s.strategyName;
              return (
                <button
                  key={s.id}
                  type="button"
                  className={`wb-multi-scheme-item ${isSelected ? 'on' : ''}`}
                  aria-pressed={isSelected}
                  onClick={() => setActiveScheme2D(s.id)}
                >
                  <div className="wb-multi-scheme-top">
                    <span className="wb-multi-scheme-name" title={cardHeading}>
                      {cardHeading}
                    </span>
                    {isRecRoll && <span className="tag ok">推荐</span>}
                    {isRemnant && <span className="tag kind">料头</span>}
                    {s.confirmedSchemeId && <span className="tag run">已选定</span>}
                  </div>
                  <div className="wb-multi-scheme-meta num">
                    <span>
                      {isRemnant
                        ? `${fmtN(s.widthMm, 0)}×${fmtN(s.canvasLengthMm, 0)} mm`
                        : `W${fmtN(s.widthMm, 0)} · 切 ${fmtN(s.occupiedLengthMm, 0)} mm`}
                    </span>
                    <span>
                      排入 <b>{s.placedCount}</b> 件 · <b>{s.utilizationPct}%</b>
                    </span>
                  </div>
                  {(s.allocatedSummary ||
                    (!isRemnant && (s.windowStartY || 0) > 0) ||
                    s.batchNo ||
                    s.color) && (
                    <div className="wb-multi-scheme-sub num">
                      {isRemnant && s.allocatedSummary ? s.allocatedSummary : ''}
                      {!isRemnant && (s.windowStartY || 0) > 0
                        ? `起切 Y=${fmtN(s.windowStartY || 0, 1)}mm`
                        : ''}
                      {s.batchNo ? ` · 缸号 ${s.batchNo}` : ''}
                      {s.color ? ` · ${s.color}` : ''}
                    </div>
                  )}
                </button>
              );
            })}
          </div>
        </div>
      )}
    </>
  );
};
