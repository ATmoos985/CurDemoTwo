import { useEffect, useMemo, useRef, useState } from 'react';
import { createUuid, toast } from '../../lib/core/util.js';
import { advance, round, validateDefect } from '../../lib/domain/inspection-model.js';
import type { BoardDefect, WorkbenchBoardHandle } from '../../components/WorkbenchBoardCanvas';
import { defectAttrs, defectKey } from './inspectionTypes';

export interface RollDefectWorkspaceOptions {
  roll: any;
  pending: any[];
  setPending: React.Dispatch<React.SetStateAction<any[]>>;
  history: any[][];
  setHistory: React.Dispatch<React.SetStateAction<any[][]>>;
  disabled?: boolean;
  syncDefaultsOnManualApply?: boolean;
  onPersist?: (roll: any, nextPending: any[], nextPos: number) => void;
  onReachedEnd?: (nextPos: number, roll: any, pending: any[]) => void;
}

export function useRollDefectWorkspace({
  roll,
  pending,
  setPending,
  history,
  setHistory,
  disabled = false,
  syncDefaultsOnManualApply = false,
  onPersist,
  onReachedEnd
}: RollDefectWorkspaceOptions) {
  const [pos, setPos] = useState<number>(0);
  const [posInputText, setPosInputText] = useState<string>('0.000');
  const [step, setStep] = useState<number>(1);
  const [speed, setSpeed] = useState<number>(3);
  const [running, setRunning] = useState<boolean>(false);
  const [tool, setTool] = useState<'mark' | 'select' | 'measure'>('mark');
  const [sel, setSel] = useState<number | null>(null);
  const [overview, setOverview] = useState<boolean>(false);
  const [panelCollapsed, setPanelCollapsed] = useState<boolean>(false);
  const [margin, setMargin] = useState<number>(20);
  const [defaultType, setDefaultType] = useState<string>('STAIN');
  const [pointerText, setPointerText] = useState<string>('距右 / 距卷头 · mm');
  const [voidReason, setVoidReason] = useState<string>('');

  const [fRight, setFRight] = useState<string | number>(0);
  const [fY, setFY] = useState<string | number>(0);
  const [fW, setFW] = useState<string | number>(50);
  const [fH, setFH] = useState<string | number>(50);
  const [fType, setFType] = useState<string>('STAIN');
  const [fMargin, setFMargin] = useState<string | number>(20);

  const canvasRef = useRef<WorkbenchBoardHandle | null>(null);
  const callbacksRef = useRef({ onPersist, onReachedEnd });
  callbacksRef.current = { onPersist, onReachedEnd };

  const allDefects = useMemo(() => {
    if (!roll) return [];
    return [
      ...(roll.defects || []).map((d: any) => ({ ...d, saved: true })),
      ...pending.map((d: any) => ({ ...d, saved: false }))
    ];
  }, [roll, pending]);

  const stateRef = useRef({
    roll,
    pending,
    history,
    pos,
    step,
    speed,
    running,
    tool,
    sel,
    overview,
    margin,
    defaultType,
    disabled
  });
  stateRef.current = {
    roll,
    pending,
    history,
    pos,
    step,
    speed,
    running,
    tool,
    sel,
    overview,
    margin,
    defaultType,
    disabled
  };

  useEffect(() => {
    setPosInputText((pos / 1000).toFixed(3));
  }, [pos]);

  useEffect(() => {
    if (!roll) return;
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
  }, [sel, roll, allDefects.length]);

  useEffect(() => {
    if (!running || !roll) return;
    let last = performance.now();
    const timer = window.setInterval(() => {
      const now = performance.now();
      const st = stateRef.current;
      if (!st.roll) return;
      try {
        const nextPos = advance(st.pos, st.speed, (now - last) / 1000, st.roll.totalLength);
        last = now;
        setPos(nextPos);
        if (nextPos >= st.roll.totalLength) {
          setRunning(false);
          callbacksRef.current.onPersist?.(st.roll, st.pending, nextPos);
          callbacksRef.current.onReachedEnd?.(nextPos, st.roll, st.pending);
        }
      } catch (e: any) {
        if (e?.message) toast(e.message, true);
        setRunning(false);
      }
    }, 100);
    return () => window.clearInterval(timer);
  }, [running, roll?.rollId]);

  const prevOverviewRef = useRef(overview);
  useEffect(() => {
    if (!roll) return;
    const prevOverview = prevOverviewRef.current;
    prevOverviewRef.current = overview;
    if (!overview) {
      canvasRef.current?.followPosition(pos);
    } else if (!prevOverview && overview) {
      canvasRef.current?.fit();
    }
  }, [roll?.rollId, overview, pos]);

  const inspectionDefects: BoardDefect[] = useMemo(() => {
    if (!roll) return [];
    return allDefects.map((d: any) => ({
      id: defectKey(d),
      x: Number(d.x) || 0,
      y: Number(d.y) || 0,
      w: Math.max(0.5, Number(d.w) || 10),
      h: Math.max(0.5, Number(d.h) || 10),
      margin: Number(d.margin ?? 0),
      label: d.typeName || d.defectType || '疵点',
      editable: !d.saved,
      fresh: !d.saved
    }));
  }, [roll, allDefects]);

  const emptyDemands = useMemo(() => [], []);
  const emptyPlaced = useMemo(() => [], []);
  const selectedDefect = sel != null ? allDefects[sel] : null;
  const selectedDefectKey = selectedDefect ? String(defectKey(selectedDefect)) : null;
  const editable = Boolean(selectedDefect && !selectedDefect.saved);

  const handleCanvasInteract = () => {
    const st = stateRef.current;
    if (st.running) {
      setRunning(false);
      callbacksRef.current.onPersist?.(st.roll, st.pending, st.pos);
    }
  };

  const handleCanvasCursor = (pt: { x: number; y: number } | null) => {
    const curRoll = stateRef.current.roll;
    if (!curRoll) return;
    setPointerText(
      pt ? `距右 ${round(curRoll.width - pt.x)} · 距卷头 ${round(pt.y)} mm` : '距右 / 距卷头 · mm'
    );
  };

  const handleCanvasDefectSelect = (key: string) => {
    const st = stateRef.current;
    if (!st.roll) return;
    const list = [
      ...(st.roll.defects || []).map((d: any) => ({ ...d, saved: true })),
      ...st.pending.map((d: any) => ({ ...d, saved: false }))
    ];
    const i = list.findIndex((d) => defectKey(d) === key);
    setSel(i < 0 ? null : i);
  };

  const handleCanvasDefectDraw = (box: { u: number; v: number; du: number; dv: number }) => {
    const st = stateRef.current;
    if (st.disabled || !st.roll) return;
    try {
      const d = validateDefect({ x: box.v, y: box.u, w: box.dv, h: box.du, margin: st.margin }, st.roll);
      const nextHistory = [...st.history.slice(-49), structuredClone(st.pending)];
      const newItem = { ...d, ...defectAttrs(st.defaultType), captureId: createUuid() };
      const nextPending = [...st.pending, newItem];
      setHistory(nextHistory);
      setPending(nextPending);
      setSel((st.roll.defects || []).length + nextPending.length - 1);
      callbacksRef.current.onPersist?.(st.roll, nextPending, st.pos);
    } catch (e: any) {
      toast(e.message, true);
    }
  };

  const handleCanvasDefectEdit = (key: string, box: { u: number; v: number; du: number; dv: number }) => {
    const st = stateRef.current;
    if (st.disabled || !st.roll) return;
    const k = st.pending.findIndex((d: any) => d.captureId === key);
    if (k < 0) return;
    try {
      const next = validateDefect({ ...st.pending[k], x: box.v, y: box.u, w: box.dv, h: box.du }, st.roll);
      if (JSON.stringify(next) !== JSON.stringify(st.pending[k])) {
        const nextHistory = [...st.history.slice(-49), structuredClone(st.pending)];
        const nextPending = st.pending.map((it: any, idx: number) => (idx === k ? next : it));
        setHistory(nextHistory);
        setPending(nextPending);
        callbacksRef.current.onPersist?.(st.roll, nextPending, st.pos);
      }
    } catch (e: any) {
      toast(e.message, true);
    }
  };

  const handleApplyManualDefect = () => {
    if (disabled || !roll) return;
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
      let nextPending: any[];
      let nextSel: number;
      if (sel != null && sel >= savedCount) {
        const k = sel - savedCount;
        nextPending = pending.map((it, idx) => (idx === k ? { ...it, ...item } : it));
        nextSel = sel;
      } else {
        nextPending = [...pending, { ...item, captureId: createUuid() }];
        nextSel = savedCount + nextPending.length - 1;
      }
      setHistory(nextHistory);
      setPending(nextPending);
      setSel(nextSel);
      if (syncDefaultsOnManualApply) {
        setMargin(d.margin);
        setDefaultType(item.defectType);
      }
      callbacksRef.current.onPersist?.(roll, nextPending, pos);
    } catch (e: any) {
      toast(e.message, true);
    }
  };

  const handleUndo = () => {
    const st = stateRef.current;
    if (st.disabled || !st.history.length || !st.roll) return;
    const prev = st.history[st.history.length - 1];
    setHistory((h) => h.slice(0, -1));
    setPending(prev);
    setSel(null);
    callbacksRef.current.onPersist?.(st.roll, prev, st.pos);
  };

  const handleRemoveSelected = () => {
    const st = stateRef.current;
    if (st.disabled || st.sel == null || !st.roll) return;
    const k = st.sel - (st.roll.defects || []).length;
    if (k < 0) return;
    const nextHistory = [...st.history.slice(-49), structuredClone(st.pending)];
    const nextPending = st.pending.filter((_: any, idx: number) => idx !== k);
    setHistory(nextHistory);
    setPending(nextPending);
    setSel(null);
    callbacksRef.current.onPersist?.(st.roll, nextPending, st.pos);
  };

  const handleToggleRunning = () => {
    if (running) {
      setRunning(false);
      callbacksRef.current.onPersist?.(roll, pending, pos);
    } else {
      setOverview(false);
      setRunning(true);
      canvasRef.current?.followPosition(pos);
    }
  };

  const handleSetFollowMode = () => {
    setOverview(false);
    setTimeout(() => canvasRef.current?.followPosition(stateRef.current.pos), 0);
  };

  const handleSetOverviewMode = () => {
    setRunning(false);
    setOverview(true);
    setTimeout(() => canvasRef.current?.fit(), 0);
  };

  const handleJumpToDefectRow = (d: any, i: number) => {
    if (!roll) return;
    setRunning(false);
    setSel(i);
    const nextPos = Math.min(roll.totalLength, d.y + 300);
    setPos(nextPos);
    setOverview(false);
    callbacksRef.current.onPersist?.(roll, pending, nextPos);
    setTimeout(() => canvasRef.current?.followPosition(nextPos), 0);
  };

  const handleUpdatePos = (nextPos: number) => {
    setPos(nextPos);
    callbacksRef.current.onPersist?.(roll, pending, nextPos);
  };

  return {
    pos,
    setPos,
    posInputText,
    setPosInputText,
    step,
    setStep,
    speed,
    setSpeed,
    running,
    setRunning,
    tool,
    setTool,
    sel,
    setSel,
    overview,
    setOverview,
    panelCollapsed,
    setPanelCollapsed,
    pointerText,
    voidReason,
    setVoidReason,
    fRight,
    setFRight,
    fY,
    setFY,
    fW,
    setFW,
    fH,
    setFH,
    fType,
    setFType,
    fMargin,
    setFMargin,
    canvasRef,
    stateRef,
    allDefects,
    selectedDefect,
    selectedDefectKey,
    editable,
    inspectionDefects,
    emptyDemands,
    emptyPlaced,
    handleCanvasInteract,
    handleCanvasCursor,
    handleCanvasDefectSelect,
    handleCanvasDefectDraw,
    handleCanvasDefectEdit,
    handleApplyManualDefect,
    handleUndo,
    handleRemoveSelected,
    handleToggleRunning,
    handleSetFollowMode,
    handleSetOverviewMode,
    handleJumpToDefectRow,
    handleUpdatePos
  };
}
