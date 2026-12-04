import React, { useEffect, useMemo, useRef, useState } from 'react';
import { createUuid, fmtM, fmtN, toast } from '../../lib/core/util.js';
import { advance, round, validateDefect } from '../../lib/domain/inspection-model.js';
import { OptimizationSession } from '../../lib/domain/job-client.js';
import { rectangle } from '../../lib/canvas/nesting-scene.js';
import { markerExample } from '../../lib/nesting/marker-demo.js';
import { showcaseScene } from '../../lib/model/showcase.js';
import { CadCanvasView } from '../../components/CadCanvasView';
import { BoardDefect, BoardZone, WorkbenchBoardHandle } from '../../components/WorkbenchBoardCanvas';
import { CodeBadge, SegmentedControl } from '../../components/ui/MagpiePrimitives';
import { LOCAL_FALLBACK_SESSION } from '../../utils/authClient';
import { InspectionCanvasWorkspace } from '../inspection/InspectionCanvasWorkspace';
import { defectAttrs, defectKey, withoutSubmitted } from '../inspection/inspectionTypes';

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
  const [pos, setPos] = useState<number>(0);
  const [posInputText, setPosInputText] = useState<string>('0.000');
  const [step, setStep] = useState<number>(1);
  const [speed, setSpeed] = useState<number>(3);
  const [running, setRunning] = useState<boolean>(false);
  const [tool, setTool] = useState<'mark' | 'select' | 'measure'>('mark');
  const [sel, setSel] = useState<number | null>(null);
  const [overview, setOverview] = useState<boolean>(false);
  const [panelCollapsed, setPanelCollapsed] = useState<boolean>(false);
  const [margin] = useState<number>(20);
  const [defaultType] = useState<string>('STAIN');
  const [pointerText, setPointerText] = useState<string>('距右 / 距卷头 · mm');
  const [voidReason, setVoidReason] = useState<string>('');

  const [fRight, setFRight] = useState<string | number>(0);
  const [fY, setFY] = useState<string | number>(0);
  const [fW, setFW] = useState<string | number>(50);
  const [fH, setFH] = useState<string | number>(50);
  const [fType, setFType] = useState<string>('STAIN');
  const [fMargin, setFMargin] = useState<string | number>(20);

  const [solving, setSolving] = useState<boolean>(false);
  const [solveStatus, setSolveStatus] = useState<string>('支持标记疵点、调整外扩缓冲并一键真机避疵试排');
  const [solveError, setSolveError] = useState<string | null>(null);
  const [solvedRequest, setSolvedRequest] = useState<any>(null);
  const [solvedResult, setSolvedResult] = useState<any>(null);
  const [solveElapsedMs, setSolveElapsedMs] = useState<number | null>(null);
  const [vertical, setVertical] = useState<boolean>(true);
  const [showPath, setShowPath] = useState<boolean>(false);

  const inspCanvasRef = useRef<WorkbenchBoardHandle | null>(null);
  const resultCanvasRef = useRef<any>(null);
  const sessionRef = useRef<any>(null);
  const runTokenRef = useRef<number>(0);

  const preset = SANDBOX_PRESETS[presetKey];

  const allDefects = useMemo(
    () => [
      ...(roll.defects || []).map((d: any) => ({ ...d, saved: true })),
      ...pending.map((d: any) => ({ ...d, saved: false }))
    ],
    [roll, pending]
  );

  const stateRef = useRef({ roll, pending, history, pos, speed, running, sel, margin, defaultType });
  stateRef.current = { roll, pending, history, pos, speed, running, sel, margin, defaultType };

  useEffect(() => {
    sessionRef.current = new (OptimizationSession as any)(undefined, 120);
    return () => {
      runTokenRef.current++;
      sessionRef.current?.cancel();
    };
  }, []);

  useEffect(() => {
    setPosInputText((pos / 1000).toFixed(3));
  }, [pos]);

  useEffect(() => {
    const d = sel != null ? allDefects[sel] : null;
    if (d) {
      setFRight(round(roll.width - d.x - d.w));
      setFY(d.y);
      setFW(d.w);
      setFH(d.h);
      setFType(d.defectType || defaultType);
      setFMargin(d.margin ?? margin);
    } else {
      setFRight(0);
      setFY(Math.round(pos));
      setFW(50);
      setFH(50);
      setFType(defaultType);
      setFMargin(margin);
    }
  }, [sel, roll.width, allDefects.length]);

  useEffect(() => {
    if (!running) return;
    let last = performance.now();
    const timer = window.setInterval(() => {
      const now = performance.now();
      const st = stateRef.current;
      try {
        const nextPos = advance(st.pos, st.speed, (now - last) / 1000, st.roll.totalLength);
        last = now;
        setPos(nextPos);
        if (nextPos >= st.roll.totalLength) {
          setRunning(false);
          toast('沙盒跑布已到达卷尾');
        }
      } catch {
        setRunning(false);
      }
    }, 100);
    return () => window.clearInterval(timer);
  }, [running]);

  const prevOverviewRef = useRef(overview);
  useEffect(() => {
    const prevOverview = prevOverviewRef.current;
    prevOverviewRef.current = overview;
    if (!overview) {
      inspCanvasRef.current?.followPosition(pos);
    } else if (!prevOverview && overview) {
      inspCanvasRef.current?.fit();
    }
  }, [overview, pos, roll.rollId]);

  const switchPreset = (nextKey: SandboxPresetKey) => {
    runTokenRef.current++;
    sessionRef.current?.cancel();
    setSolving(false);
    setRunning(false);
    setPresetKey(nextKey);
    setRoll(createInitialSandboxRoll(nextKey));
    setPending([]);
    setHistory([]);
    setPos(0);
    setSel(null);
    setOverview(false);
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
    setSel(null);
    toast(`已入档 ${promoted.length} 处示例疵点（仅沙盒内存演示，不改正式库存）`);
  };

  const handleVoidDefect = () => {
    if (sel == null) return;
    const target = allDefects[sel];
    if (!target?.saved) return;
    if (!voidReason.trim()) {
      toast('请填写作废原因', true);
      return;
    }
    setRoll((prev: any) => ({
      ...prev,
      defects: (prev.defects || []).filter((d: any) => d.id !== target.id),
      voidedDefects: [
        ...(prev.voidedDefects || []),
        { defect: target, reason: voidReason.trim(), voidedAt: new Date().toLocaleTimeString('zh-CN') }
      ]
    }));
    setSel(null);
    setVoidReason('');
    toast('已在沙盒中作废该疵点并留痕');
  };

  const handleApplyManualDefect = () => {
    try {
      const wNum = Number(fW);
      const rightNum = Number(fRight);
      const d = validateDefect(
        { x: round(roll.width - rightNum - wNum), y: Number(fY), w: wNum, h: Number(fH), margin: Number(fMargin) },
        roll
      );
      const item = { ...d, ...defectAttrs(fType) };
      const nextHistory = [...history.slice(-49), structuredClone(pending)];
      const savedCount = (roll.defects || []).length;
      if (sel != null && sel >= savedCount) {
        const k = sel - savedCount;
        setPending(pending.map((it, idx) => (idx === k ? { ...it, ...item } : it)));
      } else {
        const nextPending = [...pending, { ...item, captureId: createUuid() }];
        setPending(nextPending);
        setSel(savedCount + nextPending.length - 1);
      }
      setHistory(nextHistory);
    } catch (e: any) {
      toast(e.message, true);
    }
  };

  const defectsInBed = useMemo(
    () => allDefects.filter((d) => Number(d.y) < preset.bedLengthMm),
    [allDefects, preset.bedLengthMm]
  );

  const handleSolveWithDefects = async () => {
    if (solving) return;
    setRunning(false);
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

  const inspectionDefects: BoardDefect[] = useMemo(
    () =>
      allDefects.map((d: any) => ({
        id: defectKey(d),
        x: Number(d.x) || 0,
        y: Number(d.y) || 0,
        w: Math.max(0.5, Number(d.w) || 10),
        h: Math.max(0.5, Number(d.h) || 10),
        margin: Number(d.margin ?? 0),
        label: d.typeName || d.defectType || '疵点',
        editable: !d.saved,
        fresh: !d.saved
      })),
    [allDefects]
  );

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

  const emptyDemands = useMemo(() => [], []);
  const emptyPlaced = useMemo(() => [], []);
  const selectedDefect = sel != null ? allDefects[sel] : null;
  const selectedDefectKey = selectedDefect ? String(defectKey(selectedDefect)) : null;
  const editable = Boolean(selectedDefect && !selectedDefect.saved);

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
              { value: 'inspect', label: '跑布与疵点打标', count: allDefects.length },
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
            allDefects={allDefects}
            historyLength={history.length}
            pos={pos}
            posInputText={posInputText}
            onSetPosInputText={setPosInputText}
            onUpdatePos={(nextPos) => setPos(nextPos)}
            step={step}
            onSetStep={setStep}
            speed={speed}
            onSetSpeed={setSpeed}
            running={running}
            onToggleRunning={() => {
              if (running) {
                setRunning(false);
              } else {
                setOverview(false);
                setRunning(true);
                inspCanvasRef.current?.followPosition(pos);
              }
            }}
            tool={tool}
            onSetTool={setTool}
            overview={overview}
            onSetFollowMode={() => {
              setOverview(false);
              setTimeout(() => inspCanvasRef.current?.followPosition(stateRef.current.pos), 0);
            }}
            onSetOverviewMode={() => {
              setRunning(false);
              setOverview(true);
              setTimeout(() => inspCanvasRef.current?.fit(), 0);
            }}
            panelCollapsed={panelCollapsed}
            onTogglePanelCollapsed={() => setPanelCollapsed((c) => !c)}
            saving={false}
            pointerText={pointerText}
            sel={sel}
            onSelectIndex={setSel}
            selectedDefect={selectedDefect}
            editable={editable}
            inCutArea={false}
            voidReason={voidReason}
            onSetVoidReason={setVoidReason}
            onVoidDefect={handleVoidDefect}
            fRight={fRight}
            setFRight={setFRight}
            fY={fY}
            setFY={setFY}
            fW={fW}
            setFW={setFW}
            fH={fH}
            setFH={setFH}
            fType={fType}
            setFType={setFType}
            fMargin={fMargin}
            setFMargin={setFMargin}
            onUndo={() => {
              if (!history.length) return;
              setPending(history[history.length - 1]);
              setHistory((h) => h.slice(0, -1));
              setSel(null);
            }}
            onRemoveSelected={() => {
              if (sel == null) return;
              const k = sel - (roll.defects || []).length;
              if (k < 0) return;
              setHistory([...history.slice(-49), structuredClone(pending)]);
              setPending(pending.filter((_, idx) => idx !== k));
              setSel(null);
            }}
            onApplyManualDefect={handleApplyManualDefect}
            onJumpToDefectRow={(d, i) => {
              setRunning(false);
              setSel(i);
              const nextPos = Math.min(roll.totalLength, d.y + 300);
              setPos(nextPos);
              setOverview(false);
              setTimeout(() => inspCanvasRef.current?.followPosition(nextPos), 0);
            }}
            canvasRef={inspCanvasRef}
            inspectionDefects={inspectionDefects}
            inspectionZones={inspectionZones}
            emptyDemands={emptyDemands}
            emptyPlaced={emptyPlaced}
            selectedDefectKey={selectedDefectKey}
            onCanvasInteract={() => setRunning(false)}
            onCanvasCursor={(pt) =>
              setPointerText(
                pt ? `距右 ${round(roll.width - pt.x)} · 距卷头 ${round(pt.y)} mm` : '距右 / 距卷头 · mm'
              )
            }
            onCanvasDefectSelect={(key) => {
              const idx = allDefects.findIndex((d) => defectKey(d) === key);
              setSel(idx < 0 ? null : idx);
            }}
            onCanvasDefectDraw={(box) => {
              try {
                const d = validateDefect(
                  { x: box.v, y: box.u, w: box.dv, h: box.du, margin },
                  roll
                );
                const newItem = { ...d, ...defectAttrs(defaultType), captureId: createUuid() };
                const nextPending = [...pending, newItem];
                setHistory([...history.slice(-49), structuredClone(pending)]);
                setPending(nextPending);
                setSel((roll.defects || []).length + nextPending.length - 1);
              } catch (e: any) {
                toast(e.message, true);
              }
            }}
            onCanvasDefectEdit={(key, box) => {
              const k = pending.findIndex((d: any) => d.captureId === key);
              if (k < 0) return;
              try {
                const next = validateDefect(
                  { ...pending[k], x: box.v, y: box.u, w: box.dv, h: box.du },
                  roll
                );
                setHistory([...history.slice(-49), structuredClone(pending)]);
                setPending(pending.map((it, idx) => (idx === k ? next : it)));
              } catch (e: any) {
                toast(e.message, true);
              }
            }}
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
