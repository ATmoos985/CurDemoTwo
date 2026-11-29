import React from 'react';
import { CodeBadge } from '../../components/ui/MagpiePrimitives';
import { RoleGuardedButton } from '../../components/RoleGuardedAction';
import { fmtN } from '../../lib/core/util.js';
import type { AuthSession } from '../../utils/authClient';
import type { CutPlanResponse } from './cutPlanUtils';

export interface GarmentCutPlanResultSectionProps {
  auth?: AuthSession | null;
  result: CutPlanResponse;
  fabricWidthMm: number;
  ratioSizes: string[];
  sizeTotalByKey: Record<string, number>;
  auditSummary: {
    balanced: boolean;
    exactCount: number;
    overcutCount: number;
    overcutTotal: number;
    shortageCount: number;
    shortageTotal: number;
  } | null;
  dispatching: boolean;
  onExportCsv: () => void;
  onSendToWorkbench: () => void;
}

export const GarmentCutPlanResultSection: React.FC<GarmentCutPlanResultSectionProps> = ({
  auth,
  result,
  fabricWidthMm,
  ratioSizes,
  sizeTotalByKey,
  auditSummary,
  dispatching,
  onExportCsv,
  onSendToWorkbench
}) => {
  return (
    <>
      <section className="mp-float-card mp-cutplan-table-card">
        <div className="pane-h">
          <span>
            分床配比明细（{result.styleName} · {result.colorName}）
          </span>
          <span className="sub num">
            共 {result.layCount} 床 · 门幅 {fmtN(fabricWidthMm)} mm
          </span>
          <div className="mp-cutplan-card-actions">
            <button type="button" className="btn sm" onClick={onExportCsv}>
              导出分床 CSV
            </button>
            <RoleGuardedButton
              type="button"
              className="btn sm soft-accent"
              auth={auth}
              capability="PLAN_WRITE"
              disabled={dispatching}
              onClick={onSendToWorkbench}
            >
              {dispatching ? '生成中…' : '生成待排需求族并转工作台 →'}
            </RoleGuardedButton>
          </div>
        </div>

        <div className="mp-table-scroll">
          <table className="t">
            <thead>
              <tr>
                <th>床次</th>
                <th>铺布层数（层）</th>
                {ratioSizes.map((sz) => (
                  <th key={sz}>{sz} 配比</th>
                ))}
                <th>单唛件数（件）</th>
                <th>本床产出（件）</th>
                <th>预估唛架长（mm）</th>
                <th>耗布长（m）</th>
                <th>耗布面积（m²）</th>
              </tr>
            </thead>
            <tbody>
              {result.lays.map((lay) => (
                <tr key={lay.layNo}>
                  <td>
                    <CodeBadge>第 {lay.layNo} 床</CodeBadge>
                  </td>
                  <td className="num">{fmtN(lay.plies)} 层</td>
                  {ratioSizes.map((sz) => {
                    const count = lay.ratio?.[sz] ?? 0;
                    return (
                      <td key={sz} className="num">
                        {count > 0 ? (
                          <span className="mp-cutplan-ratio-hit">{count}</span>
                        ) : (
                          <span className="muted">0</span>
                        )}
                      </td>
                    );
                  })}
                  <td className="num">{fmtN(lay.garmentsPerMarker)} 件</td>
                  <td className="num">{fmtN(lay.layGarments)} 件</td>
                  <td className="num">{fmtN(lay.estimatedMarkerLengthMm, 1)} mm</td>
                  <td className="num">{fmtN(lay.fabricLengthM, 2)} m</td>
                  <td className="num">{fmtN(lay.fabricAreaM2, 2)} m²</td>
                </tr>
              ))}
            </tbody>
            <tfoot>
              <tr>
                <td>合计</td>
                <td className="num">{fmtN(result.totalPlies)} 层</td>
                {ratioSizes.map((sz) => (
                  <td key={sz} className="num">
                    {fmtN(sizeTotalByKey[sz] ?? 0)} 件
                  </td>
                ))}
                <td className="num">—</td>
                <td className="num">{fmtN(result.totalPlannedGarments)} 件</td>
                <td className="num">—</td>
                <td className="num">{fmtN(result.totalFabricLengthM, 2)} m</td>
                <td className="num">{fmtN(result.totalFabricAreaM2, 2)} m²</td>
              </tr>
            </tfoot>
          </table>
        </div>
      </section>

      <section className="mp-float-card mp-cutplan-table-card">
        <div className="pane-h">
          <span>尺码守恒核对明细</span>
          <span className="sub">
            {auditSummary?.balanced
              ? `无欠裁 · 精准守恒 ${auditSummary.exactCount} 项 · 超裁合计 +${auditSummary.overcutTotal} 件`
              : `存在短缺 -${auditSummary?.shortageTotal ?? 0} 件，请适当放宽单床层数或单唛件数后重算`}
          </span>
        </div>
        <div className="mp-table-scroll">
          <table className="t">
            <thead>
              <tr>
                <th>尺码</th>
                <th>订单需求（件）</th>
                <th>分床计划（件）</th>
                <th>偏差（件）</th>
                <th>守恒核对结论</th>
              </tr>
            </thead>
            <tbody>
              {result.sizeAudit.map((row) => {
                const cls = row.delta === 0 ? 'ok' : row.delta > 0 ? 'warn' : 'err';
                const label =
                  row.delta === 0
                    ? '精准守恒'
                    : row.delta > 0
                    ? `允许超裁 (+${row.delta} 件)`
                    : `存在短缺 (${row.delta} 件)`;
                return (
                  <tr key={row.size}>
                    <td>
                      <CodeBadge>{row.size}</CodeBadge>
                    </td>
                    <td className="num">{fmtN(row.ordered)} 件</td>
                    <td className="num">{fmtN(row.planned)} 件</td>
                    <td className="num">{row.delta > 0 ? `+${row.delta}` : row.delta}</td>
                    <td>
                      <span className={`tag ${cls}`}>{label}</span>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </section>
    </>
  );
};
