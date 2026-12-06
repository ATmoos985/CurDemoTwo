import React, { useEffect, useMemo, useRef, useState } from 'react';
import { fmtM, fmtN, toast } from '../../lib/core/util.js';
import { OptimizationSession } from '../../lib/domain/job-client.js';
import { rectangle } from '../../lib/canvas/nesting-scene.js';
import { markerExample } from '../../lib/nesting/marker-demo.js';
import { showcaseScene } from '../../lib/model/showcase.js';
import { CadCanvasView } from '../../components/CadCanvasView';
import type { BoardZone } from '../../components/WorkbenchBoardCanvas';
import { CodeBadge, SegmentedControl } from '../../components/ui/MagpiePrimitives';
import { LOCAL_FALLBACK_SESSION } from '../../utils/authClient';
import { InspectionCanvasWorkspace } from '../inspection/InspectionCanvasWorkspace';
import { defectKey, withoutSubmitted } from '../inspection/inspectionTypes';
import { useRollDefectWorkspace } from '../inspection/useRollDefectWorkspace';

type SandboxPresetKey = 'curtain' | 'garment';
type SandboxSubView = 'inspect' | 'result';

interface SandboxPreset {
  key: SandboxPresetKey;
  label: string;
  rollId: string;
  rollModel: string;
  width: number;
  totalLength: number;
  bedLengthMm: number;
  defects: any[];
}

const SANDBOX_PRESETS: Record<SandboxPresetKey, SandboxPreset> = {
  curtain: {
    key: 'curtain',
    label: '窗帘宽幅卷 (2000mm×12m)',
    rollId: 'SANDBOX-CURTAIN-2000',
    rollModel: '演示窗帘胚布-2000',
    width: 2000,
    totalLength: 12000,
    bedLengthMm: 3600,
    defects: [
      {
        id: 'SB-C1',
        x: 160,
        y: 420,
        w: 180,
        h: 140,
        margin: 20,
        defectType: 'STAIN',
        typeName: '污渍 / 斑点',
        detectionSource: '示例预置',
        description: '左前区油污禁入区'
      },
      {
        id: 'SB-C2',
        x: 1180,
        y: 1580,
        w: 150,
        h: 120,
        margin: 20,
        defectType: 'HOLE',
        typeName: '破洞',
        detectionSource: '示例预置',
        description: '中右破洞禁入区'
      },
      {
        id: 'SB-C3',
        x: 520,
        y: 2560,
        w: 220,
        h: 100,
        margin: 20,
        defectType: 'WEFT_DEFECT',
        typeName: '跳纱',
        detectionSource: '示例预置',
        description: '试排区尾段跳纱'
      }
    ]
  },
  garment: {
    key: 'garment',
    label: '服装精纺卷 (1600mm×10m)',
    rollId: 'SANDBOX-GARMENT-1600',
    rollModel: '演示服装面料-1600',
    width: 1600,
    totalLength: 10000,
    bedLengthMm: 3200,
    defects: [
      {
        id: 'SB-G1',
        x: 420,
        y: 520,
        w: 150,
        h: 110,
        margin: 20,
        defectType: 'WEFT_DEFECT',
        typeName: '跳纱',
        detectionSource: '示例预置',
        description: '前段跳纱织疵'
      },
      {
        id: 'SB-G2',
        x: 980,
        y: 1680,
        w: 140,
        h: 130,
        margin: 20,
        defectType: 'SLUB',
        typeName: '粗节',
        detectionSource: '示例预置',
        description: '中右粗节织疵'
      }
    ]
  }
};

function createInitialSandboxRoll(key: SandboxPresetKey) {
  const preset = SANDBOX_PRESETS[key];
  return {
    rollId: preset.rollId,
    rollModel: preset.rollModel,
    width: preset.width,
    totalLength: preset.totalLength,
    usedLength: 0,
    inspectionStatus: 'PENDING',
    defects: structuredClone(preset.defects),
    voidedDefects: [] as any[]
  };
}

function buildSandboxSolveRequest(key: SandboxPresetKey, defectsInBed: any[]) {
  const preset = SANDBOX_PRESETS[key];
  const exclusions = defectsInBed.map((d, idx) => ({
    id: idx + 1,
    x: Number(d.x) || 0,
    y: Number(d.y) || 0,
    shape: rectangle(Math.max(1, Number(d.w) || 20), Math.max(1, Number(d.h) || 20)),
    clearance: Math.max(0, Number(d.margin ?? 20))
  }));

  if (key === 'curtain') {
    return {
      schemaVersion: '2.0',
      clientRequestId: `demo-insp-curtain-${Date.now()}`,
      problemType: 'NESTING_2D',
      allowFallback: true,
      requireComplete: false,
      problem: {
        schemaVersion: '1',
        unit: 'mm',
        engine: 'auto',
        timeLimitSeconds: 6,
        material: {
          id: preset.rollId,
          shape: rectangle(preset.width, preset.bedLengthMm),
          continuesAfterRegion: false,
          exclusions
        },
        parts: [
          { id: 1, name: '主帘裁片', shape: rectangle(1020, 1550), quantity: 2, allowRotation: false },
          { id: 2, name: '通幅窗幔长条', shape: rectangle(1960, 420), quantity: 1, allowRotation: false },
          { id: 3, name: '飘窗短帘', shape: rectangle(700, 960), quantity: 2, allowRotation: false },
          { id: 4, name: '抱枕方片', shape: rectangle(420, 420), quantity: 4, allowRotation: false },
          { id: 5, name: '立体绑带', shape: rectangle(140, 520), quantity: 6, allowRotation: false },
          { id: 6, name: '修边补条', shape: rectangle(150, 300), quantity: 6, allowRotation: false }
        ],
        process: {
          mode: 'GUILLOTINE',
          feedMode: 'SHEET',
          startCorner: 'left-bottom',
          firstStageOrientation: 'horizontal',
          trimStart: 0,
          minReusableWidth: 200,
          minReusableHeight: 300,
          kerf: 0,
          objective: 'MAXIMIZE_PIECE_AREA',
          pieceGap: 0
        }
      }
    };
  }

  const baseMarker = markerExample(preset.width, 'GARMENT_SHIRT', { M: 2, L: 1 });
  return {
    schemaVersion: '2.0',
    clientRequestId: `demo-insp-garment-${Date.now()}`,
    problemType: 'NESTING_2D',
    allowFallback: true,
    requireComplete: false,
    problem: {
      schemaVersion: '1',
      unit: 'mm',
      engine: 'auto',
      timeLimitSeconds: 8,
      material: {
        id: preset.rollId,
        shape: rectangle(preset.width, preset.bedLengthMm),
        continuesAfterRegion: false,
        exclusions
      },
      parts: baseMarker.parts.map((pt: any) => ({ ...pt, allowHalfTurn: true })),
      process: {
        mode: 'CONTOUR',
        feedMode: 'SHEET',
        startCorner: 'left-top',
        firstStageOrientation: 'none',
        trimStart: 0,
        minReusableWidth: 0,
        minReusableHeight: 0,
        kerf: 0,
        objective: 'MAXIMIZE_PIECE_AREA',
        pieceGap: 0
      }
    }
  };
}

export const ShowcaseInspectionSandbox: React.FC = () => {
  const [presetKey, setPresetKey] = useState<SandboxPresetKey>('curtain');
  const [subView, setSubView] = useState<SandboxSubView>('inspect');
  const [roll, setRoll] = useState<any>(() => createInitialSandboxRoll('curtain'));
  const [pending, setPending] = useState<any[]>([]);
  const [history, setHistory] = useState<any[][]>([]);

  const [solving, setSolving] = useState<boolean>(false);
  const [solveStatus, setSolveStatus] = useState<string>('支持标记疵点、调整外扩缓冲并一键真机避疵试排');
  const [solveError, setSolveError] = useState<string | null>(null);
  const [solvedRequest, setSolvedRequest] = useState<any>(null);
  const [solvedResult, setSolvedResult] = useState<any>(null);
  const [solveElapsedMs, setSolveElapsedMs] = useState<number | null>(null);
  const [vertical, setVertical] = useState<boolean>(true);
  const [showPath, setShowPath] = useState<boolean>(false);

  const ws = useRollDefectWorkspace({
    roll,
    pending,
    setPending,
    history,
    setHistory,
    onReachedEnd: () => toast('沙盒跑布已到达卷尾')
  });

  const resultCanvasRef = useRef<any>(null);
  const sessionRef = useRef<any>(null);
  const runTokenRef = useRef<number>(0);

  const preset = SANDBOX_PRESETS[presetKey];

  useEffect(() => {
    sessionRef.current = new (OptimizationSession as any)(undefined, 120);
    return () => {
      runTokenRef.current++;
      sessionRef.current?.cancel();
    };
  }, []);

  const switchPreset = (nextKey: SandboxPresetKey) => {
    runTokenRef.current++;
    sessionRef.current?.cancel();
    setSolving(false);
    ws.setRunning(false);
    setPresetKey(nextKey);
    setRoll(createInitialSandboxRoll(nextKey));
    setPending([]);
    setHistory([]);
    ws.setPos(0);
    ws.setSel(null);
    ws.setOverview(false);
    setSubView('inspect');
    setSolvedRequest(null);
    setSolvedResult(null);
    setSolveError(null);
    setSolveElapsedMs(null);
    setSolveStatus('已切换示例卷，可框选疵点或直接真机避疵试排');
  };

  const handleSaveToSandboxRoll = () => {
    if (!pending.length) return;
    const submitted = structuredClone(pending);
    const promoted = submitted.map((d: any, idx: number) => ({
      ...d,
      id: d.id || `SB-U-${Date.now()}-${idx}`
    }));
    setRoll((prev: any) => ({ ...prev, defects: [...(prev.defects || []), ...promoted] }));
    setPending((prev) => withoutSubmitted(prev, submitted));
    ws.setSel(null);
    toast(`已入档 ${promoted.length} 处示例疵点（仅沙盒内存演示，不改正式库存）`);
  };

  const handleVoidDefect = () => {
    if (ws.sel == null) return;
    const target = ws.allDefects[ws.sel];
    if (!target?.saved) return;
    if (!ws.voidReason.trim()) {
      toast('请填写作废原因', true);
      return;
    }
    setRoll((prev: any) => ({
      ...prev,
      defects: (prev.defects || []).filter((d: any) => d.id !== target.id),
      voidedDefects: [
        ...(prev.voidedDefects || []),
        { defect: target, reason: ws.voidReason.trim(), voidedAt: new Date().toLocaleTimeString('zh-CN') }
      ]
    }));
    ws.setSel(null);
    ws.setVoidReason('');
    toast('已在沙盒中作废该疵点并留痕');
  };

  const defectsInBed = useMemo(
    () => ws.allDefects.filter((d) => Number(d.y) < preset.bedLengthMm),
    [ws.allDefects, preset.bedLengthMm]
  );

  const handleSolveWithDefects = async () => {
    if (solving) return;
    ws.setRunning(false);
    const mine = ++runTokenRef.current;
    const req = buildSandboxSolveRequest(presetKey, defectsInBed);
    setSolvedRequest(req);
    setSolvedResult(null);
    setSolveError(null);
    setSolving(true);
    setSubView('result');
    setShowPath(false);
    setSolveStatus(`正在按 ${defectsInBed.length} 处试排区疵点求解…`);
    const t0 = performance.now();
    try {
      const response = await sessionRef.current.solve(req, {
        onProgress: (j: any) => {
          if (mine === runTokenRef.current) {
            setSolveStatus(j.state === 'QUEUED' ? '排队中…' : '计算避疵方案中…');
          }
        }
      });
      if (mine !== runTokenRef.current) return;
      const elapsed = Math.max(1, Math.round(performance.now() - t0));
      setSolvedResult(response.result);
      setSolveElapsedMs(elapsed);
      const placed = response.result?.layout?.placements?.length ?? 0;
      setSolveStatus(`避疵试排完成 · 排入 ${placed} 件 · 避让 ${defectsInBed.length} 处疵点 · ${elapsed} ms`);
    } catch (e: any) {
      if (mine !== runTokenRef.current) return;
      if (e.name !== 'AbortError') {
        setSolveError(e.message || '试排失败');
        setSolveStatus('避疵试排未完成');
      }
    } finally {
      if (mine === runTokenRef.current) {
        setSolving(false);
      }
    }
  };

  const inspectionZones: BoardZone[] = useMemo(
    () => [
      {
        id: 'sandbox-trial-bed',
        startY: 0,
        lengthMm: preset.bedLengthMm,
        kind: 'planned',
        label: `避疵试排区 0~${fmtM(preset.bedLengthMm)} m`
      }
    ],
    [preset.bedLengthMm]
  );

  const resultScene = useMemo(() => {
    if (!solvedRequest) return null;
    return showcaseScene(solvedRequest, solvedResult, 0);
  }, [solvedRequest, solvedResult]);

  const resultMetric = useMemo(() => {
    const metrics = solvedResult?.metrics || [];
    return (
      metrics.find((m: any) => m.name === 'processingAreaUtilization') ||
      metrics.find((m: any) => m.name === 'usableAreaUtilization') ||
      metrics[0] ||
      null
    );
  }, [solvedResult]);

  return (
    <div className="mp-sc-garment-host" data-testid="showcase-inspection-sandbox">
      <div className="mp-insp-page">
        <div className="mp-insp-head inspection-head">
          <h1>疵点记录与避让沙盒</h1>

          <select
            className="field mp-insp-roll-select"
            aria-label="选择演示验布母卷"
            value={presetKey}
            onChange={(e) => switchPreset(e.target.value as SandboxPresetKey)}
          >
            {Object.values(SANDBOX_PRESETS).map((item) => (
              <option key={item.key} value={item.key}>
                {item.label}
              </option>
            ))}
          </select>

          <SegmentedControl<SandboxSubView>
            size="sm"
            ariaLabel="切换验布标记与避疵试排视图"
            value={subView}
            onChange={setSubView}
            options={[
              { value: 'inspect', label: '跑布与疵点打标', count: ws.allDefects.length },
              { value: 'result', label: '避疵试排预览', count: solvedResult?.layout?.placements?.length }
            ]}
          />

          <CodeBadge>{`零写库 · 试排窗 0~${fmtM(preset.bedLengthMm)}m (${defectsInBed.length} 疵)`}</CodeBadge>

          <span className="sp" />

          <div className="mp-toolbar-actions">
            <button type="button" className="mp-ghost-btn" onClick={() => switchPreset(presetKey)}>
              重置示例疵点
            </button>
            <button
              type="button"
              className="btn"
              disabled={!pending.length}
              onClick={handleSaveToSandboxRoll}
            >
              入档本次标记{pending.length ? ` (${pending.length})` : ''}
            </button>
            <button
              type="button"
              className="btn pri"
              data-testid="sandbox-solve-defects-btn"
              disabled={solving}
              onClick={() => void handleSolveWithDefects()}
            >
              {solving ? '避疵试排中…' : '用当前疵点真机试排 →'}
            </button>
          </div>
        </div>

        {subView === 'inspect' ? (
          <InspectionCanvasWorkspace
            auth={LOCAL_FALLBACK_SESSION}
            roll={roll}
            pending={pending}
            allDefects={ws.allDefects}
            historyLength={history.length}
            pos={ws.pos}
            posInputText={ws.posInputText}
            onSetPosInputText={ws.setPosInputText}
            onUpdatePos={ws.handleUpdatePos}
            step={ws.step}
            onSetStep={ws.setStep}
            speed={ws.speed}
            onSetSpeed={ws.setSpeed}
            running={ws.running}
            onToggleRunning={ws.handleToggleRunning}
            tool={ws.tool}
            onSetTool={ws.setTool}
            overview={ws.overview}
            onSetFollowMode={ws.handleSetFollowMode}
            onSetOverviewMode={ws.handleSetOverviewMode}
            panelCollapsed={ws.panelCollapsed}
            onTogglePanelCollapsed={() => ws.setPanelCollapsed((c) => !c)}
            saving={false}
            pointerText={ws.pointerText}
            sel={ws.sel}
            onSelectIndex={ws.setSel}
            selectedDefect={ws.selectedDefect}
            editable={ws.editable}
            inCutArea={false}
            voidReason={ws.voidReason}
            onSetVoidReason={ws.setVoidReason}
            onVoidDefect={handleVoidDefect}
            fRight={ws.fRight}
            setFRight={ws.setFRight}
            fY={ws.fY}
            setFY={ws.setFY}
            fW={ws.fW}
            setFW={ws.setFW}
            fH={ws.fH}
            setFH={ws.setFH}
            fType={ws.fType}
            setFType={ws.setFType}
            fMargin={ws.fMargin}
            setFMargin={ws.setFMargin}
            onUndo={ws.handleUndo}
            onRemoveSelected={ws.handleRemoveSelected}
            onApplyManualDefect={ws.handleApplyManualDefect}
            onJumpToDefectRow={ws.handleJumpToDefectRow}
            canvasRef={ws.canvasRef}
            inspectionDefects={ws.inspectionDefects}
            inspectionZones={inspectionZones}
            emptyDemands={ws.emptyDemands}
            emptyPlaced={ws.emptyPlaced}
            selectedDefectKey={ws.selectedDefectKey}
            onCanvasInteract={ws.handleCanvasInteract}
            onCanvasCursor={ws.handleCanvasCursor}
            onCanvasDefectSelect={ws.handleCanvasDefectSelect}
            onCanvasDefectDraw={ws.handleCanvasDefectDraw}
            onCanvasDefectEdit={ws.handleCanvasDefectEdit}
            footerHint="纯示例演示沙盒：支持画布框选、精确坐标录入与作废留痕，点右上角「用当前疵点真机试排」即可验证绕疵效果，绝不写入正式库存。"
          />
        ) : (
          <div className="mp-detail-split" style={{ flex: 1, minHeight: 0, padding: 12 }}>
            <section className="pane mp-cad-card mp-demo-canvas-card">
              <div className="mp-cad-head">
                <span className="mp-cad-title">
                  {presetKey === 'curtain' ? '窗帘直刀避疵排料图' : '服装异形避疵排料图'}
                </span>
                <span className="mp-cad-sub">{solveStatus}</span>
                <span className="sp" />
                <button
                  type="button"
                  className="mp-cad-btn"
                  onClick={() => resultCanvasRef.current?.fit()}
                >
                  适合窗口
                </button>
                <button
                  type="button"
                  className="mp-cad-btn"
                  onClick={() => {
                    const next = !vertical;
                    setVertical(next);
                    resultCanvasRef.current?.setOptions({ vertical: next });
                  }}
                >
                  横 / 竖
                </button>
                {presetKey === 'curtain' && (
                  <button
                    type="button"
                    className="mp-cad-btn"
                    aria-pressed={showPath}
                    onClick={() => {
                      const next = !showPath;
                      setShowPath(next);
                      resultCanvasRef.current?.setOptions({ showPath: next });
                    }}
                  >
                    刀序
                  </button>
                )}
              </div>
              <div className="demo-canvas" aria-label="避疵试排画布">
                <CadCanvasView
                  scene={resultScene}
                  vertical={vertical}
                  showPath={showPath}
                  showDimensions={true}
                  minHeight={360}
                  ariaLabel="避疵试排画布"
                  canvasRefOut={resultCanvasRef}
                />
              </div>
            </section>

            <aside className="pane mp-float-card mp-detail-side">
              <div className="mp-detail-side-body">
                <div className="mp-side-section">
                  <div className="sec">避疵试排摘要</div>
                  {solveError ? (
                    <div className="error-box" role="alert">
                      {solveError}
                    </div>
                  ) : (
                    <div className="metric">
                      <div>
                        <small>已排裁片</small>
                        <b>
                          {solvedResult?.layout?.placements?.length ?? 0}
                          <em>件</em>
                        </b>
                      </div>
                      <div>
                        <small>加工区占用率</small>
                        <b>
                          {resultMetric ? fmtN(resultMetric.value, 1) : '—'}
                          <em>%</em>
                        </b>
                      </div>
                    </div>
                  )}
                  <div className="kv" style={{ marginTop: 8 }}>
                    <div>试排区间</div>
                    <div className="num">
                      {fmtN(preset.width)} × {fmtN(preset.bedLengthMm)} mm
                    </div>
                    <div>生效疵点</div>
                    <div className="num">{defectsInBed.length} 处（含安全外扩）</div>
                    <div>求解耗时</div>
                    <div className="num">{solveElapsedMs != null ? `${solveElapsedMs} ms` : '—'}</div>
                  </div>
                </div>

                <div className="mp-side-section">
                  <div className="sec">本次传入避让疵点 ({defectsInBed.length})</div>
                  {defectsInBed.length > 0 ? (
                    <div className="mp-table-scroll">
                      <table className="t">
                        <thead>
                          <tr>
                            <th>类型</th>
                            <th>X / Y mm</th>
                            <th>宽×长 mm</th>
                            <th>外扩</th>
                          </tr>
                        </thead>
                        <tbody>
                          {defectsInBed.map((d: any, idx: number) => (
                            <tr key={defectKey(d) || idx}>
                              <td>{d.typeName || d.defectType}</td>
                              <td className="num">
                                {fmtN(d.x, 0)} / {fmtN(d.y, 0)}
                              </td>
                              <td className="num">
                                {fmtN(d.w, 0)}×{fmtN(d.h, 0)}
                              </td>
                              <td className="num">{fmtN(d.margin ?? 0, 0)} mm</td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  ) : (
                    <div className="mp-empty-inline">试排窗内当前无疵点，可返回打标页新增后重试。</div>
                  )}
                </div>

                <div style={{ display: 'flex', gap: 8, marginTop: 10 }}>
                  <button type="button" className="btn sm" onClick={() => setSubView('inspect')}>
                    ← 返回调整疵点
                  </button>
                  <button
                    type="button"
                    className="btn pri sm"
                    disabled={solving}
                    onClick={() => void handleSolveWithDefects()}
                  >
                    重新试排
                  </button>
                </div>
              </div>
            </aside>
          </div>
        )}
      </div>
    </div>
  );
};
