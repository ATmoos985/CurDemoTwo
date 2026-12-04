import React, { useState } from 'react';
import { fmtN } from '../../lib/core/util.js';
import { extractPartRule, formatPartRuleTags } from '../../lib/domain/nesting-request-adapter.js';
import { CodeBadge } from '../../components/ui/MagpiePrimitives';
import { NumberInput } from '../../components/ui/NumberInput';
import {
  DirectionMode,
  DraftLine,
  ParsedFileContext,
  PieceSilhouetteSvg,
  applyDirectionMode,
  getDirectionMode
} from './demandCreateTypes';

export interface DemandSpecResultPanelProps {
  draftStats: { validCount: number; totalQty: number; areaM2: number; oversizeCount: number };
  unitLabel: string;
  effectiveTargetWidthMm: number;
  is1D: boolean;
  fixedLen1D: number;
  parsedFile: ParsedFileContext | null;
  onSelectGroup: (fileName: string, groups: any[], idx: number) => void;
  draftLines: DraftLine[];
  onSetDraftLines: React.Dispatch<React.SetStateAction<DraftLine[]>>;
  isPristineDraft: boolean;
  onMarkDirty: () => void;
  onClearDraft: () => void;
  isLineOversize: (ln: DraftLine) => boolean;
  onReset: () => void;
  submitting: boolean;
  mergeTargetId: string;
  onSaveOnly: () => void;
  canWrite?: boolean;
}

export const DemandSpecResultPanel: React.FC<DemandSpecResultPanelProps> = ({
  draftStats,
  unitLabel,
  effectiveTargetWidthMm,
  is1D,
  fixedLen1D,
  parsedFile,
  onSelectGroup,
  draftLines,
  onSetDraftLines,
  isPristineDraft,
  onMarkDirty,
  onClearDraft,
  isLineOversize,
  onReset,
  submitting,
  mergeTargetId,
  onSaveOnly,
  canWrite = true
}) => {
  const [galleryCollapsed, setGalleryCollapsed] = useState(false);
  const [craftExpanded, setCraftExpanded] = useState(false);

  const craftRuleCount = !is1D
    ? draftLines.filter((ln) => Boolean(extractPartRule(ln))).length
    : 0;

  const patchLine = (idx: number, patch: Partial<DraftLine>) => {
    onMarkDirty();
    onSetDraftLines((p) => p.map((x, i) => (i === idx ? { ...x, ...patch } : x)));
  };

  return (
    <section className="dc-pane" aria-label="本次需求识别结果与核对">
      <div className="dc-result-head">
        <div className="dc-result-title">
          <strong>本次需求规格</strong>
          <span className="dc-req-badge" title="至少保留 1 行有效尺寸与数量">
            * 必填
          </span>
          <span className="dc-stat-pill num">
            {draftStats.validCount} 项 · 共 {draftStats.totalQty} {unitLabel}
          </span>
          <span className="dc-stat-pill num">净面积 {draftStats.areaM2.toFixed(2)} m²</span>
          <span className="dc-stat-pill num">参考幅宽 {effectiveTargetWidthMm} mm</span>
          {draftStats.oversizeCount > 0 && (
            <span className="dc-stat-pill warn">{draftStats.oversizeCount} 项超当前幅宽</span>
          )}
        </div>
        <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
          {!is1D && (
            <button
              type="button"
              className={`btn sm ${craftExpanded ? 'soft-accent' : ''}`}
              aria-expanded={craftExpanded}
              onClick={() => setCraftExpanded((v) => !v)}
            >
              单件工艺{craftRuleCount > 0 ? ` (${craftRuleCount})` : ''}
            </button>
          )}
          <button
            type="button"
            className="btn sm"
            disabled={!canWrite}
            onClick={() => {
              onMarkDirty();
              onSetDraftLines((prev) => [
                ...prev,
                {
                  name: `规格 #${prev.length + 1}`,
                  width: is1D ? 400 : 500,
                  length: is1D ? fixedLen1D : 800,
                  quantity: 5,
                  allowRotation: false,
                  allowHalfTurn: false
                }
              ]);
            }}
          >
            ＋ 添加规格行
          </button>
        </div>
      </div>

      {isPristineDraft && draftLines.length > 0 && (
        <div className="dc-sample-banner" data-testid="demand-sample-banner">
          <span>
            <strong>示例规格</strong> · 已预填 2 行演示数据（共 {draftStats.totalQty} {unitLabel}），可直接修改或清空
          </span>
          <button
            type="button"
            className="btn sm"
            data-testid="demand-clear-sample-btn"
            onClick={onClearDraft}
          >
            清空
          </button>
        </div>
      )}

      {parsedFile && parsedFile.groups.length > 1 && (
        <div className="dc-group-bar">
          <span>
            文件 <CodeBadge>{parsedFile.fileName}</CodeBadge> 识别出 {parsedFile.groups.length} 个分组：
          </span>
          {parsedFile.groups.map((g, idx) => (
            <button
              key={idx}
              type="button"
              className={`dc-chip-btn ${parsedFile.groupIndex === idx ? 'on' : ''}`}
              onClick={() => onSelectGroup(parsedFile.fileName, parsedFile.groups, idx)}
            >
              组 {idx + 1} · {g.materialModel || '默认'} [{g.dimension === 'SLITTING_1D' ? '1D' : '2D'}] ({g.demands.length}项)
            </button>
          ))}
        </div>
      )}

      <div className="dc-result-scroll">
        <div className="dc-table-wrap">
          <table className="t">
            <thead>
              <tr>
                <th style={{ width: 42 }}>#</th>
                <th style={{ minWidth: 150 }}>规格 / 裁片名称</th>
                <th style={{ width: 88 }}>形态</th>
                <th style={{ width: 96 }} className="r">
                  宽 (mm) <span className="dc-th-req">*</span>
                </th>
                {!is1D && (
                  <th style={{ width: 96 }} className="r">
                    长 (mm) <span className="dc-th-req">*</span>
                  </th>
                )}
                <th style={{ width: 86 }} className="r">
                  数量 ({unitLabel}) <span className="dc-th-req">*</span>
                </th>
                {!is1D && <th style={{ width: 112 }}>方向规则</th>}
                <th style={{ width: 40 }} />
              </tr>
            </thead>
            <tbody>
              {draftLines.length === 0 ? (
                <tr>
                  <td colSpan={is1D ? 6 : 8} className="empty" style={{ padding: 28 }}>
                    暂无规格行，请拖入文件识别或点击右上角「＋ 添加规格行」填写尺寸与数量
                  </td>
                </tr>
              ) : (
                draftLines.map((ln, idx) => {
                  const isPoly = ln.shape?.type === 'POLYGON';
                  const over = isLineOversize(ln);
                  const ruleTags = !is1D ? formatPartRuleTags(ln) : [];
                  return (
                    <React.Fragment key={idx}>
                      <tr>
                        <td className="num" style={{ color: 'var(--cp-ink-3)' }}>
                          {idx + 1}
                        </td>
                        <td>
                          <input
                            className="dc-cell-in"
                            disabled={!canWrite}
                            value={ln.name}
                            placeholder={`规格 #${idx + 1}`}
                            onChange={(e) => patchLine(idx, { name: e.target.value })}
                          />
                          {ruleTags.length > 0 && (
                            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4, marginTop: 4 }}>
                              {ruleTags.map((tag) => (
                                <span key={tag} className="tag kind num" style={{ fontSize: 10 }}>
                                  {tag}
                                </span>
                              ))}
                            </div>
                          )}
                        </td>
                        <td>
                          <span className={`tag ${isPoly ? 'run' : is1D ? 'kind' : 'ok'}`}>
                            {is1D
                              ? '一维条'
                              : isPoly
                              ? `异形(${ln.shape.vertices?.length || 0}点${ln.shape.holes?.length ? `·${ln.shape.holes.length}孔` : ''})`
                              : '矩形'}
                          </span>
                        </td>
                        <td>
                          <NumberInput
                            min={1}
                            disabled={!canWrite}
                            className="dc-cell-in num-in"
                            style={over ? { borderColor: '#e11d48', color: '#be123c' } : undefined}
                            value={ln.width}
                            onValueChange={(v) => patchLine(idx, { width: v })}
                          />
                        </td>
                        {!is1D && (
                          <td>
                            <NumberInput
                              min={1}
                              disabled={!canWrite}
                              className="dc-cell-in num-in"
                              value={ln.length}
                              onValueChange={(v) => patchLine(idx, { length: v })}
                            />
                          </td>
                        )}
                        <td>
                          <NumberInput
                            min={1}
                            integer
                            disabled={!canWrite}
                            className="dc-cell-in num-in"
                            value={ln.quantity}
                            onValueChange={(v) => patchLine(idx, { quantity: v })}
                          />
                        </td>
                        {!is1D && (
                          <td>
                            <select
                              className="dc-cell-in"
                              disabled={!canWrite}
                              aria-label={`规格 ${idx + 1} 方向规则`}
                              value={getDirectionMode(ln)}
                              onChange={(e) => {
                                const mode = e.target.value as DirectionMode;
                                onMarkDirty();
                                onSetDraftLines((p) =>
                                  p.map((x, i) => (i === idx ? applyDirectionMode(x, mode) : x))
                                );
                              }}
                            >
                              <option value="FIXED">0° 单向</option>
                              <option value="HALF_180">允许 180°</option>
                              <option value="ROTATE_90">允许 90°</option>
                            </select>
                          </td>
                        )}
                        <td style={{ textAlign: 'center' }}>
                          <button
                            type="button"
                            className="dc-del-btn"
                            disabled={!canWrite}
                            title="删除此规格行"
                            aria-label={`删除规格 ${idx + 1}`}
                            onClick={() => {
                              onMarkDirty();
                              onSetDraftLines((p) => p.filter((_, i) => i !== idx));
                            }}
                          >
                            ×
                          </button>
                        </td>
                      </tr>
                      {!is1D && craftExpanded && (
                        <tr>
                          <td />
                          <td colSpan={7} style={{ background: 'var(--panel-header, rgba(148,163,184,0.08))', padding: '6px 10px' }}>
                            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, alignItems: 'center', fontSize: 11.5 }}>
                              <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                <span>角色</span>
                                <select
                                  className="dc-cell-in"
                                  style={{ width: 82 }}
                                  disabled={!canWrite}
                                  value={ln.role ?? ln.rule?.role ?? 'MAIN'}
                                  onChange={(e) => patchLine(idx, { role: e.target.value as 'MAIN' | 'AUXILIARY' })}
                                >
                                  <option value="MAIN">主片</option>
                                  <option value="AUXILIARY">辅片</option>
                                </select>
                              </label>
                              <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                <input
                                  type="checkbox"
                                  disabled={!canWrite}
                                  checked={Boolean(ln.patternMatch ?? ln.rule?.patternMatch)}
                                  onChange={(e) => patchLine(idx, { patternMatch: e.target.checked })}
                                />
                                <span>对花对齐</span>
                              </label>
                              <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                <input
                                  type="checkbox"
                                  disabled={!canWrite}
                                  checked={Boolean(ln.grainLocked ?? ln.rule?.grainLocked)}
                                  onChange={(e) => patchLine(idx, { grainLocked: e.target.checked })}
                                />
                                <span>顺纹锁0°</span>
                              </label>
                              <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                <span>封边mm</span>
                                <NumberInput
                                  min={0}
                                  max={50}
                                  step={0.5}
                                  disabled={!canWrite}
                                  className="dc-cell-in num-in"
                                  style={{ width: 64 }}
                                  value={ln.edgeBandingMm ?? ln.rule?.edgeBandingMm ?? 0}
                                  onValueChange={(v) => patchLine(idx, { edgeBandingMm: v })}
                                />
                              </label>
                              <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                <span>齐套组</span>
                                <input
                                  className="dc-cell-in"
                                  style={{ width: 78 }}
                                  disabled={!canWrite}
                                  placeholder="如 KIT-A"
                                  value={ln.kitGroupId ?? ln.rule?.kitGroupId ?? ''}
                                  onChange={(e) => patchLine(idx, { kitGroupId: e.target.value })}
                                />
                              </label>
                              <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                <span>比例</span>
                                <NumberInput
                                  min={1}
                                  max={100}
                                  integer
                                  disabled={!canWrite}
                                  className="dc-cell-in num-in"
                                  style={{ width: 52 }}
                                  value={ln.kitRatio ?? ln.rule?.kitRatio ?? 1}
                                  onValueChange={(v) => patchLine(idx, { kitRatio: v })}
                                />
                              </label>
                              <label style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
                                <span>倒顺毛组</span>
                                <input
                                  className="dc-cell-in"
                                  style={{ width: 78 }}
                                  disabled={!canWrite}
                                  placeholder="如 G1"
                                  value={ln.grainGroupId ?? ln.rule?.grainGroupId ?? ''}
                                  onChange={(e) => patchLine(idx, { grainGroupId: e.target.value })}
                                />
                              </label>
                            </div>
                          </td>
                        </tr>
                      )}
                    </React.Fragment>
                  );
                })
              )}
            </tbody>
          </table>
        </div>

        {draftLines.length > 0 && (
          <div className={`dc-gallery-box is-compact ${galleryCollapsed ? 'is-collapsed' : ''}`}>
            <div className="dc-gallery-head">
              <span>几何轮廓缩略图（{draftLines.length} 种规格）</span>
              <button
                type="button"
                className="dc-tpl-link"
                onClick={() => setGalleryCollapsed((v) => !v)}
              >
                {galleryCollapsed ? '展开图廊' : '收起图廊'}
              </button>
            </div>
            {!galleryCollapsed && (
              <div className="dc-gallery-grid">
                {draftLines.map((ln, idx) => {
                  const over = isLineOversize(ln);
                  return (
                    <div
                      key={idx}
                      className={`dc-piece-card ${over ? 'is-oversize' : ''}`}
                      title={over ? `宽度超过当前目标幅宽 ${effectiveTargetWidthMm} mm` : ln.name}
                    >
                      <div className="dc-piece-svg-wrap">
                        <PieceSilhouetteSvg line={ln} is1D={is1D} oversize={over} />
                      </div>
                      <div className="dc-piece-meta">
                        <span className="dc-piece-name">{ln.name || `规格 #${idx + 1}`}</span>
                        <span className="dc-piece-qty num">×{ln.quantity}</span>
                      </div>
                      <div className="dc-piece-dim num">
                        <span>
                          {fmtN(ln.width, 0)}×{fmtN(is1D ? fixedLen1D : ln.length, 0)}
                        </span>
                        {over && <span className="over-flag">超宽</span>}
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        )}
      </div>

      <div className="dc-result-foot">
        <div className="dc-foot-left">
          <button type="button" className="mp-ghost-btn" onClick={onReset}>
            重置示例
          </button>
          <span className="num">
            共 {draftStats.validCount} 项 · {draftStats.totalQty} {unitLabel} · {draftStats.areaM2.toFixed(2)} m²
          </span>
        </div>
        <div className="dc-foot-right">
          <button
            type="button"
            className="btn"
            disabled={!canWrite || submitting || draftStats.validCount === 0}
            title={!canWrite ? '当前角色仅只读，需 ADMIN 或 PLANNER 权限' : undefined}
            onClick={onSaveOnly}
          >
            仅保存至需求库
          </button>
          <button
            type="submit"
            className="btn pri"
            disabled={!canWrite || submitting || draftStats.validCount === 0}
            title={!canWrite ? '当前角色仅只读，需 ADMIN 或 PLANNER 权限' : undefined}
          >
            {submitting
              ? '正在建档进入工作台…'
              : mergeTargetId
              ? '追加并去搭切排程 →'
              : '保存并去搭切排程 →'}
          </button>
        </div>
      </div>
    </section>
  );
};
