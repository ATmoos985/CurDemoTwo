import React, { useCallback, useEffect, useMemo, useState } from 'react';
import '../styles/theme-magpie-results.css';
import { requestJSON, fmtN, toast } from '../lib/core/util.js';
import { csvCell } from '../lib/domain/report-model.js';
import { SegmentedControl, CodeBadge, SegmentedOption } from '../components/ui/MagpiePrimitives';
import { DataTable } from '../components/ui/PagePrimitives';
import { SvgIcon } from '../components/ui/LayoutIcons';
import { NumberInput } from '../components/ui/NumberInput';
import { OperationFeedbackCard } from '../components/OperationFeedbackCard';
import { AuthSession, LOCAL_FALLBACK_SESSION } from '../utils/authClient';
import { runBusyTask } from '../utils/asyncActions';
import { downloadProductionSummary, downloadTextFile, formatExportError } from '../utils/exportApiClient';

export interface CostSummaryTotals {
  totalReports: number;
  totalConsumedAreaM2: number;
  netGoodAreaM2: number;
  recoveredRemnantAreaM2: number;
  wasteAreaM2: number;
  totalMaterialCost: number;
  recoveredResidualValue: number;
  netEffectiveCost: number;
  wasteCost: number;
  avgCostPerGoodSqm: number;
}

export interface CostBreakdownRow {
  taskId?: string;
  taskName?: string;
  materialModel?: string;
  reportCount?: number;
  totalReports?: number;
  consumedAreaM2?: number;
  totalConsumedAreaM2?: number;
  netGoodAreaM2?: number;
  recoveredRemnantAreaM2?: number;
  wasteAreaM2?: number;
  materialCost?: number;
  totalMaterialCost?: number;
  recoveredResidualValue?: number;
  netEffectiveCost?: number;
  wasteCost?: number;
  avgCostPerGoodSqm?: number;
}

export interface CostSummaryResponse {
  currency: string;
  defaultUnitPricePerSqm: number;
  remnantResidualFactor: number;
  summary: CostSummaryTotals;
  byTask: CostBreakdownRow[];
  byMaterialModel: CostBreakdownRow[];
}

export interface ProcurementSuggestionItem {
  materialModel: string;
  demandAreaM2: number;
  requiredWithBufferAreaM2: number;
  availableRollAreaM2: number;
  availableRemnantAreaM2: number;
  netAvailableAreaM2: number;
  shortageAreaM2: number;
  recommendedWidthMm: number;
  recommendedLengthM: number;
  recommendedRolls: number;
  alertLevel: string;
  pendingTaskCount: number;
  activeBatches: string[];
}

export interface ProcurementSuggestionsResponse {
  safetyBufferPct: number;
  defaultRollLengthM: number;
  totalModels: number;
  shortageModels: number;
  items: ProcurementSuggestionItem[];
}

export function normalizeAlertLevel(level?: string): { label: string; tagClass: string; priority: number } {
  const key = String(level || '').trim().toUpperCase();
  if (key === 'CRITICAL' || key === 'URGENT' || key === 'HIGH' || key === 'SHORTAGE') {
    return { label: key === 'CRITICAL' ? '紧急缺料' : '高危缺口', tagClass: 'err', priority: 3 };
  }
  if (key === 'WARNING' || key === 'WARN' || key === 'MEDIUM' || key === 'LOW_STOCK') {
    return { label: '库存偏紧', tagClass: 'warn', priority: 2 };
  }
  return { label: '库存充足', tagClass: 'ok', priority: 1 };
}

export function computeWasteSharePct(summary?: CostSummaryTotals | null): number {
  if (!summary || !Number(summary.totalMaterialCost)) return 0;
  return Number(((Number(summary.wasteCost || 0) / Number(summary.totalMaterialCost)) * 100).toFixed(2));
}

function readRowMetric(row: CostBreakdownRow, primary: keyof CostBreakdownRow, alt?: keyof CostBreakdownRow): number {
  const v = row[primary] ?? (alt ? row[alt] : undefined);
  return Number.isFinite(Number(v)) ? Number(v) : 0;
}

export function buildCostSummaryCsvText(
  cost: CostSummaryResponse,
  dimension: 'task' | 'model'
): string {
  const rows = dimension === 'task' ? cost.byTask || [] : cost.byMaterialModel || [];
  const header = [
    dimension === 'task' ? '任务编号' : '品号型号',
    ...(dimension === 'task' ? ['任务名称'] : []),
    '有效报工数(单)',
    '累计耗料面积(m²)',
    '净良品面积(m²)',
    '回收料头面积(m²)',
    '废料面积(m²)',
    `原料总投入(${cost.currency || 'CNY'})`,
    `回收残值抵扣(${cost.currency || 'CNY'})`,
    `净有效成本(${cost.currency || 'CNY'})`,
    `废料损失(${cost.currency || 'CNY'})`,
    `单方良品成本(${cost.currency || 'CNY'}/m²)`
  ];
  const body = rows.map((row) => [
    dimension === 'task' ? row.taskId || '—' : row.materialModel || '—',
    ...(dimension === 'task' ? [row.taskName || '—'] : []),
    readRowMetric(row, 'totalReports', 'reportCount'),
    readRowMetric(row, 'totalConsumedAreaM2', 'consumedAreaM2'),
    readRowMetric(row, 'netGoodAreaM2'),
    readRowMetric(row, 'recoveredRemnantAreaM2'),
    readRowMetric(row, 'wasteAreaM2'),
    readRowMetric(row, 'totalMaterialCost', 'materialCost'),
    readRowMetric(row, 'recoveredResidualValue'),
    readRowMetric(row, 'netEffectiveCost'),
    readRowMetric(row, 'wasteCost'),
    readRowMetric(row, 'avgCostPerGoodSqm')
  ]);
  return '\uFEFF' + [header, ...body].map((r) => r.map(csvCell).join(',')).join('\r\n');
}

export function buildProcurementCsvText(proc: ProcurementSuggestionsResponse): string {
  const header = [
    '品号型号',
    '预警等级',
    '待排需求面积(m²)',
    `含${proc.safetyBufferPct}%缓冲总需求(m²)`,
    '在库可用母卷(m²)',
    '可用料头面积(m²)',
    '净可用库存(m²)',
    '缺口面积(m²)',
    '建议采购门幅(mm)',
    '标准卷长(m)',
    '建议采购卷数(卷)',
    '关联待排任务数(单)',
    '当前在库缸号批次'
  ];
  const body = (proc.items || []).map((it) => [
    it.materialModel,
    normalizeAlertLevel(it.alertLevel).label,
    it.demandAreaM2,
    it.requiredWithBufferAreaM2,
    it.availableRollAreaM2,
    it.availableRemnantAreaM2,
    it.netAvailableAreaM2,
    it.shortageAreaM2,
    it.recommendedWidthMm,
    it.recommendedLengthM,
    it.recommendedRolls,
    it.pendingTaskCount,
    (it.activeBatches || []).join(' / ')
  ]);
  return '\uFEFF' + [header, ...body].map((r) => r.map(csvCell).join(',')).join('\r\n');
}

export const CostAnalyticsPage: React.FC<{
  auth?: AuthSession;
  initialCostData?: CostSummaryResponse | null;
}> = ({
  auth: _auth = LOCAL_FALLBACK_SESSION,
  initialCostData = null
}) => {
  const [viewTab, setViewTab] = useState<'cost' | 'procurement'>('cost');
  const [costDimension, setCostDimension] = useState<'task' | 'model'>('task');
  const [paramsOpen, setParamsOpen] = useState<boolean>(false);
  const [exportBusy, setExportBusy] = useState<boolean>(false);
  const [exportError, setExportError] = useState<{
    title: string;
    message: string;
    traceId?: string;
  } | null>(null);

  // 可调核算口径参数（支持实时重算）
  const [unitPrice, setUnitPrice] = useState<number>(25);
  const [residualFactor, setResidualFactor] = useState<number>(0.7);
  const [safetyBufferPct, setSafetyBufferPct] = useState<number>(15);
  const [defaultRollLengthM, setDefaultRollLengthM] = useState<number>(50);

  const [costData, setCostData] = useState<CostSummaryResponse | null>(initialCostData);
  const [procData, setProcData] = useState<ProcurementSuggestionsResponse | null>(null);
  const [loading, setLoading] = useState<boolean>(!initialCostData);
  const [error, setError] = useState<string | null>(null);

  const fetchAnalytics = useCallback(
    async (params: {
      unitPrice: number;
      residualFactor: number;
      safetyBufferPct: number;
      defaultRollLengthM: number;
    }) => {
      setLoading(true);
      setError(null);
      try {
        const costQuery = new URLSearchParams({
          defaultUnitPricePerSqm: String(Math.max(0, Number(params.unitPrice) || 25)),
          remnantResidualFactor: String(
            Math.max(0, Math.min(1, Number(params.residualFactor) || 0))
          )
        });
        const procQuery = new URLSearchParams({
          safetyBufferPct: String(Math.max(0, Number(params.safetyBufferPct) || 0)),
          defaultRollLengthM: String(Math.max(1, Number(params.defaultRollLengthM) || 50))
        });

        const [costRes, procRes] = await Promise.all([
          requestJSON('/api/v2/analytics/cost-summary?' + costQuery.toString()),
          requestJSON('/api/v2/analytics/procurement-suggestions?' + procQuery.toString())
        ]);
        setCostData(costRes);
        setProcData(procRes);
      } catch (err: any) {
        const msg = err?.message || '读取成本与备料分析失败';
        setError(msg);
        toast(msg, true);
      } finally {
        setLoading(false);
      }
    },
    []
  );

  useEffect(() => {
    fetchAnalytics({ unitPrice, residualFactor, safetyBufferPct, defaultRollLengthM });
  }, []);

  const handleRecalculate = (e: React.FormEvent) => {
    e.preventDefault();
    fetchAnalytics({ unitPrice, residualFactor, safetyBufferPct, defaultRollLengthM });
  };

  const handleExportCsv = () => {
    if (viewTab === 'cost' && costData) {
      downloadTextFile(buildCostSummaryCsvText(costData, costDimension), `实绩成本核算-${costDimension === 'task' ? '按任务' : '按品号'}.csv`, 'text/csv;charset=utf-8');
      toast('已导出实绩成本明细 CSV');
    } else if (viewTab === 'procurement' && procData) {
      downloadTextFile(buildProcurementCsvText(procData), `跨订单采购备料建议-缓冲${procData.safetyBufferPct}pct.csv`, 'text/csv;charset=utf-8');
      toast('已导出采购备料建议 CSV');
    }
  };

  const handleDownloadSummary = (format: 'pdf' | 'xlsx') => {
    if (exportBusy) return;
    setExportError(null);
    void runBusyTask(
      setExportBusy,
      async () => {
        const res = await downloadProductionSummary(format);
        toast(`已下载汇总报表：${res.fileName}`);
      },
      (_m, err) => setExportError(formatExportError(err))
    );
  };

  const tabOptions: SegmentedOption<'cost' | 'procurement'>[] = useMemo(
    () => [
      {
        value: 'cost',
        label: '实绩成本与废料核算',
        count: costData?.summary?.totalReports
      },
      {
        value: 'procurement',
        label: '跨订单采购备料预警',
        count: procData?.shortageModels,
        accent: (procData?.shortageModels || 0) > 0 ? 'amber' : 'emerald'
      }
    ],
    [costData?.summary?.totalReports, procData?.shortageModels]
  );

  const summary = costData?.summary;
  const currency = costData?.currency || 'CNY';
  const wasteSharePct = computeWasteSharePct(summary);
  const activeCostRows = useMemo(
    () => (costDimension === 'task' ? costData?.byTask || [] : costData?.byMaterialModel || []),
    [costData, costDimension]
  );

  const shortageCards = useMemo(
    () =>
      (procData?.items || [])
        .filter((it) => Number(it.shortageAreaM2) > 0 || normalizeAlertLevel(it.alertLevel).priority >= 2)
        .sort((a, b) => Number(b.shortageAreaM2) - Number(a.shortageAreaM2)),
    [procData]
  );

  return (
    <div className="react-page">
      <div className="mp-page-shell">
        <div className="mp-page-head">
          <div className="mp-page-title-block">
            <h1>成本与备料</h1>
            <span className="mp-page-summary num">
              基于已过账实绩报工与在库可用量核算（不含未报工预览方案）· 货币口径 {currency}
            </span>
          </div>
          <div className="mp-toolbar-actions">
            <button
              type="button"
              className="mp-ghost-btn"
              data-testid="cost-export-summary-pdf-btn"
              disabled={exportBusy}
              onClick={() => handleDownloadSummary('pdf')}
            >
              生产汇总 PDF
            </button>
            <button
              type="button"
              className="mp-ghost-btn"
              data-testid="cost-export-summary-xlsx-btn"
              disabled={exportBusy}
              onClick={() => handleDownloadSummary('xlsx')}
            >
              多维汇总 Excel
            </button>
            <button
              type="button"
              className={`mp-ghost-btn mp-cost-cfg-toggle ${paramsOpen ? 'on' : ''}`}
              aria-expanded={paramsOpen}
              aria-controls="cost-params-panel"
              onClick={() => setParamsOpen((prev) => !prev)}
            >
              <SvgIcon><path d="M2.5 4.5h7.5M12.5 4.5h1M2.5 8h3M8 8h5.5M2.5 11.5h6.5M11.5 11.5h2" /><circle cx="11.2" cy="4.5" r="1.3" /><circle cx="6.8" cy="8" r="1.3" /><circle cx="10.2" cy="11.5" r="1.3" /></SvgIcon>
              <span>核算口径</span>
            </button>
            <a className="mp-ghost-btn" href="#/reconciliation">
              复检与对账
            </a>
          </div>
        </div>

        {error && (
          <div className="mp-demand-card mp-cost-error-card" role="alert">
            <strong>分析接口异常：</strong> {error}
          </div>
        )}

        {exportError && (
          <div style={{ marginBottom: 12 }}>
            <OperationFeedbackCard
              tone="err"
              testId="export-error-banner"
              title={exportError.title}
              message={exportError.message}
              traceId={exportError.traceId}
              actions={[{ label: '关闭提示', onClick: () => setExportError(null) }]}
            />
          </div>
        )}

        <section className="mp-cost-kpi-grid" aria-label="成本与备料关键指标">
          {[
            { label: '累计净有效成本（扣残值）', val: summary ? `${fmtN(summary.netEffectiveCost, 2)} ${currency}` : '—', sub: `单方良品 ${summary ? `${fmtN(summary.avgCostPerGoodSqm, 2)} ${currency}/m²` : '—'}`, cls: '' },
            { label: '原料总投入 / 有效报工', val: summary ? `${fmtN(summary.totalMaterialCost, 2)} ${currency}` : '—', sub: summary ? `${fmtN(summary.totalConsumedAreaM2, 2)} m² · ${summary.totalReports} 单` : '—', cls: '' },
            { label: '废料损失金额 / 占比', val: summary ? `${fmtN(summary.wasteCost, 2)} ${currency}` : '—', sub: summary ? `废料 ${fmtN(summary.wasteAreaM2, 2)} m²（占投入 ${wasteSharePct}%）` : '—', cls: wasteSharePct >= 15 ? 'is-err' : '' },
            { label: '回收料头残值抵扣', val: summary ? `-${fmtN(summary.recoveredResidualValue, 2)} ${currency}` : '—', sub: summary ? `可复用回收 ${fmtN(summary.recoveredRemnantAreaM2, 2)} m²` : '—', cls: 'is-ok' },
            { label: '跨订单缺料预警型号', val: procData ? `${procData.shortageModels} / ${procData.totalModels} 个` : '—', sub: `安全缓冲 +${procData?.safetyBufferPct ?? safetyBufferPct}%`, cls: (procData?.shortageModels || 0) > 0 ? 'is-err' : 'is-ok' },
          ].map((k) => (
            <article key={k.label} className="mp-demand-card mp-cost-kpi-card">
              <span className="mp-cost-kpi-label">{k.label}</span>
              <strong className={`mp-cost-kpi-value num ${k.cls}`.trim()}>{k.val}</strong>
              <span className="mp-cost-kpi-sub num">{k.sub}</span>
            </article>
          ))}
        </section>

        {paramsOpen && (
          <form id="cost-params-panel" className="mp-demand-card mp-cost-params-card" onSubmit={handleRecalculate}>
            <div className="mp-cost-params-head">
              <div className="mp-cost-params-title">
                <strong>核算口径与备料安全系数</strong>
                <span className="mp-page-summary">修改参数后点击「按口径重算」即时刷新只读核算，不改动库存或报工实绩</span>
              </div>
              <button type="button" className="mp-ghost-btn mp-ghost-sm" onClick={() => setParamsOpen(false)}>收起</button>
            </div>
            <div className="mp-cost-params-grid">
              {[
                { label: `默认面料单价 (${currency}/m²)`, min: 0, max: undefined, fallback: 25, val: unitPrice, onChange: setUnitPrice },
                { label: '料头残值折算系数 (0~1)', min: 0, max: 1, fallback: 0.7, val: residualFactor, onChange: setResidualFactor },
                { label: '采购安全缓冲率 (%)', min: 0, max: 200, fallback: 15, val: safetyBufferPct, onChange: setSafetyBufferPct },
                { label: '标准采购卷长 (m/卷)', min: 1, max: undefined, fallback: 50, val: defaultRollLengthM, onChange: setDefaultRollLengthM },
              ].map((f) => (
                <label key={f.label} className="mp-cost-param-field">
                  <span>{f.label}</span>
                  <NumberInput className="field num" min={f.min} max={f.max} fallback={f.fallback} value={f.val} onValueChange={f.onChange} />
                </label>
              ))}
              <div className="mp-cost-params-actions">
                <button type="submit" className="btn pri" disabled={loading}>{loading ? '核算中…' : '按口径重算'}</button>
              </div>
            </div>
          </form>
        )}

        <div className="mp-filter-toolbar">
          <SegmentedControl<'cost' | 'procurement'>
            options={tabOptions}
            value={viewTab}
            onChange={(next) => setViewTab(next)}
            ariaLabel="成本与备料子视图"
          />
          <div className="mp-toolbar-actions">
            {viewTab === 'cost' && (
              <SegmentedControl<'task' | 'model'>
                size="sm"
                ariaLabel="成本归集维度"
                value={costDimension}
                onChange={(next) => setCostDimension(next)}
                options={[
                  { value: 'task', label: '按任务 / 订单归集', count: costData?.byTask?.length },
                  { value: 'model', label: '按品号型号归集', count: costData?.byMaterialModel?.length }
                ]}
              />
            )}
            <button
              type="button"
              className="btn pri"
              data-testid="cost-detail-csv-btn"
              disabled={loading || (viewTab === 'cost' ? !costData : !procData)}
              onClick={handleExportCsv}
            >
              导出当前明细 CSV
            </button>
          </div>
        </div>

        {loading && !costData && !procData ? (
          <div className="mp-empty-card">
            <div className="loading">正在拉取实绩成本台账与跨订单备料缺口…</div>
          </div>
        ) : viewTab === 'cost' ? (
          <div className="mp-demand-card">
            <div className="mp-cost-card-head">
              <strong>
                {costDimension === 'task' ? '按任务 / 订单实绩成本分解' : '按品号型号实绩成本分解'}
              </strong>
              <span className="mp-page-summary num">
                净有效成本 = 原料总投入 − 回收料头残值抵扣（单价 {costData?.defaultUnitPricePerSqm ?? unitPrice}{' '}
                {currency}/m² · 残值系数 {costData?.remnantResidualFactor ?? residualFactor}）
              </span>
            </div>
            <DataTable<CostBreakdownRow>
              wrapClassName="mp-table-scroll"
              style={{ minWidth: 980 }}
              rows={activeCostRows}
              rowKey={(row, idx) => row.taskId || row.materialModel || idx}
              empty={
                <div className="muted" style={{ textAlign: 'center', padding: 18 }}>
                  暂无可核算的已过账实绩报工记录。完成现场裁切报工后将自动归集。
                </div>
              }
              columns={[
                {
                  key: 'dim',
                  header: costDimension === 'task' ? '任务编号 / 名称' : '品号型号',
                  render: (row) =>
                    costDimension === 'task' ? (
                      <div style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
                        <CodeBadge>{row.taskId || '—'}</CodeBadge>
                        <span style={{ fontSize: 12 }}>{row.taskName || '未命名任务'}</span>
                      </div>
                    ) : (
                      <CodeBadge>{row.materialModel || '未分类品号'}</CodeBadge>
                    )
                },
                { key: 'cnt', header: '报工数 (单)', className: 'num', render: (r) => readRowMetric(r, 'totalReports', 'reportCount') },
                { key: 'cons', header: '耗料面积 (m²)', className: 'num', render: (r) => fmtN(readRowMetric(r, 'totalConsumedAreaM2', 'consumedAreaM2'), 2) },
                { key: 'good', header: '净良品 (m²)', className: 'num', render: (r) => fmtN(readRowMetric(r, 'netGoodAreaM2'), 2) },
                { key: 'rem', header: '回收料头 (m²)', className: 'num', render: (r) => fmtN(readRowMetric(r, 'recoveredRemnantAreaM2'), 2) },
                { key: 'waste', header: '废料面积 (m²)', className: 'num', render: (r) => fmtN(readRowMetric(r, 'wasteAreaM2'), 2) },
                { key: 'mcost', header: `原料投入 (${currency})`, className: 'num', render: (r) => fmtN(readRowMetric(r, 'totalMaterialCost', 'materialCost'), 2) },
                {
                  key: 'rval',
                  header: `残值抵扣 (${currency})`,
                  className: 'num',
                  render: (r) => <span style={{ color: 'var(--ok, #059669)' }}>-{fmtN(readRowMetric(r, 'recoveredResidualValue'), 2)}</span>
                },
                { key: 'net', header: `净有效成本 (${currency})`, className: 'num', render: (r) => <strong>{fmtN(readRowMetric(r, 'netEffectiveCost'), 2)}</strong> },
                {
                  key: 'wcost',
                  header: `废料损失 (${currency})`,
                  className: 'num',
                  render: (r) => <span style={{ color: 'var(--err, #dc2626)' }}>{fmtN(readRowMetric(r, 'wasteCost'), 2)}</span>
                },
                { key: 'avg', header: `单方良品 (${currency}/m²)`, className: 'num', render: (r) => fmtN(readRowMetric(r, 'avgCostPerGoodSqm'), 2) }
              ]}
            />
          </div>
        ) : (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            {shortageCards.length > 0 && (
              <div className="mp-cost-alert-grid" aria-label="高危缺料预警卡片">
                {shortageCards.map((item) => {
                  const badge = normalizeAlertLevel(item.alertLevel);
                  return (
                    <article
                      key={item.materialModel}
                      className={`mp-demand-card mp-cost-alert-card ${badge.tagClass === 'err' ? 'is-err' : 'is-warn'}`}
                    >
                      <div className="mp-cost-alert-top">
                        <CodeBadge>{item.materialModel}</CodeBadge>
                        <span className={`tag ${badge.tagClass}`}>{badge.label}</span>
                      </div>
                      <div className="mp-cost-alert-shortage num">净缺口 {fmtN(item.shortageAreaM2, 2)} m²</div>
                      <div className="mp-cost-alert-plan num">
                        建议补采：门幅 {fmtN(item.recommendedWidthMm, 0)} mm × {fmtN(item.recommendedLengthM, 1)} m ×{' '}
                        <strong>{item.recommendedRolls} 卷</strong>
                      </div>
                      <div className="mp-cost-alert-meta">
                        涉及待排任务 {item.pendingTaskCount} 单 · 现有缸号：
                        {item.activeBatches?.length ? item.activeBatches.join('、') : '无在库批次'}
                      </div>
                    </article>
                  );
                })}
              </div>
            )}

            <div className="mp-demand-card">
              <div className="mp-cost-card-head">
                <strong>跨订单全品号备料核算与采购建议表</strong>
                <span className="mp-page-summary num">
                  共 {procData?.totalModels ?? 0} 个品号 · 缺料 {procData?.shortageModels ?? 0} 个 · 默认卷长{' '}
                  {procData?.defaultRollLengthM ?? defaultRollLengthM} m
                </span>
              </div>
              <DataTable<ProcurementSuggestionItem>
                wrapClassName="mp-table-scroll"
                style={{ minWidth: 940 }}
                rows={procData?.items || []}
                rowKey={(item) => item.materialModel}
                empty={
                  <div className="muted" style={{ textAlign: 'center', padding: 18 }}>
                    当前没有待排需求型号的备料数据。
                  </div>
                }
                columns={[
                  { key: 'model', header: '品号型号', render: (it) => <CodeBadge>{it.materialModel}</CodeBadge> },
                  {
                    key: 'alert',
                    header: '预警状态',
                    render: (it) => {
                      const b = normalizeAlertLevel(it.alertLevel);
                      return <span className={`tag ${b.tagClass}`}>{b.label}</span>;
                    }
                  },
                  { key: 'dem', header: '待排需求 (m²)', className: 'num', render: (it) => fmtN(it.demandAreaM2, 2) },
                  { key: 'buf', header: '含缓冲需求 (m²)', className: 'num', render: (it) => fmtN(it.requiredWithBufferAreaM2, 2) },
                  { key: 'roll', header: '可用母卷 (m²)', className: 'num', render: (it) => fmtN(it.availableRollAreaM2, 2) },
                  { key: 'rem', header: '可用料头 (m²)', className: 'num', render: (it) => fmtN(it.availableRemnantAreaM2, 2) },
                  { key: 'net', header: '净可用库存 (m²)', className: 'num', render: (it) => fmtN(it.netAvailableAreaM2, 2) },
                  {
                    key: 'short',
                    header: '缺口面积 (m²)',
                    className: 'num',
                    render: (it) => (
                      <span style={{ fontWeight: it.shortageAreaM2 > 0 ? 700 : 400, color: it.shortageAreaM2 > 0 ? 'var(--err, #dc2626)' : undefined }}>
                        {fmtN(it.shortageAreaM2, 2)}
                      </span>
                    )
                  },
                  {
                    key: 'rec',
                    header: '建议采购规格',
                    className: 'num',
                    render: (it) =>
                      it.recommendedRolls > 0
                        ? `${fmtN(it.recommendedWidthMm, 0)}mm × ${fmtN(it.recommendedLengthM, 0)}m × ${it.recommendedRolls}卷`
                        : '暂无需补采'
                  },
                  { key: 'tasks', header: '待排任务 (单)', className: 'num', render: (it) => it.pendingTaskCount }
                ]}
              />
            </div>
          </div>
        )}
      </div>
    </div>
  );
};
