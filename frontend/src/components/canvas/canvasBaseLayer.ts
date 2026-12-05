import type { MutableRefObject } from 'react';
import Konva from '../../vendor/konva';
import { round1 } from './canvasGeometry';
import {
  buildBaseSignature,
  ensureHatchTiles,
  makeShapeNode,
  resolveEffectiveTrimBounds,
  type BoardCanvasLiveProps,
  type BoardCanvasRefs,
  type DragFeedbackState,
  type ValidateRollPlacementFn
} from './canvasKonvaHelpers';
import type { CameraController } from './canvasCamera';
import { renderStagingArea } from './canvasStagingArea';
import { hitTestBatchPieces, shouldUseFastBatch } from './canvasBatchPieces';

export interface RenderBaseLayerParams {
  refs: BoardCanvasRefs;
  propsRef: MutableRefObject<BoardCanvasLiveProps>;
  cam: CameraController;
  validateRollPlacement: ValidateRollPlacementFn;
  setDragFeedback: (fb: DragFeedbackState | null) => void;
}

export function renderBaseLayer(params: RenderBaseLayerParams): void {
  const { refs, propsRef, cam, validateRollPlacement, setDragFeedback } = params;
  const stagingGroup = refs.stagingGroupRef.current;
  const rollGroup = refs.baseRollGroupRef.current;
  const host = refs.hostRef.current;
  if (!Konva || !stagingGroup || !rollGroup || !host) return;

  const p = propsRef.current;
  const sig = buildBaseSignature({
    rollTitle: p.rollTitle,
    rollWidthMm: p.rollWidthMm,
    rollLengthMm: p.rollLengthMm,
    occupiedLengthMm: p.occupiedLengthMm,
    trimStartMm: p.trimStartMm,
    trimEdgesMm: p.trimEdgesMm,
    demands: p.demands,
    zones: p.zones,
    rollShape: p.rollShape,
    showStaging: p.showStaging,
    showDimensions: p.showDimensions,
    interactivePieces: p.interactivePieces,
    vertical: p.vertical,
    tool: p.tool,
    renderStyle: p.renderStyle,
    dark: p.darkTheme
  });
  if (sig === refs.lastBaseSigRef.current) {
    return;
  }
  refs.lastBaseSigRef.current = sig;

  if (refs.rollSheetRef) {
    refs.rollSheetRef.current = null;
  }
  stagingGroup.destroyChildren();
  rollGroup.destroyChildren();
  refs.baseScaleNodesRef.current = [];
  refs.pieceNodeMapRef.current = refs.pieceNodeMapRef.current.filter((it) => it.layerKind !== 'base');

  ensureHatchTiles(refs.hatchCacheRef.current);
  cam.syncAllRollGroupsTransform();
  rollGroup.draggable(p.tool === 'pan');

  // 1.1 左侧待排区
  renderStagingArea({
    refs,
    propsRef,
    host,
    stagingGroup,
    getRollWorldRect: cam.getRollWorldRect,
    validateRollPlacement,
    setDragFeedback
  });

  // 1.2 母卷顶部拖动手柄条
  const handleGroup = new Konva.Group();
  const handleBg = new Konva.Rect({
    fill: p.darkTheme ? '#0f172a' : '#f8fafc',
    stroke: p.darkTheme ? '#334155' : '#94a3b8',
    strokeWidth: 1.1,
    strokeScaleEnabled: false,
    cornerRadius: 3
  });
  const handleTitle = new Konva.Text({
    text: `${p.rollTitle} · ${Math.round(p.rollWidthMm)}×${Math.round(p.rollLengthMm)} mm`,
    fill: p.darkTheme ? '#f8fafc' : '#18181b',
    fontStyle: '600',
    wrap: 'none',
    fontFamily: '-apple-system, BlinkMacSystemFont, "Inter", "PingFang SC", "Microsoft YaHei", sans-serif',
    listening: false
  });
  const handleHint = new Konva.Text({
    text: '拖动整卷',
    fill: p.darkTheme ? '#94a3b8' : '#8e929b',
    wrap: 'none',
    fontFamily: '-apple-system, BlinkMacSystemFont, "Inter", "PingFang SC", "Microsoft YaHei", sans-serif',
    listening: false
  });
  handleGroup.add(handleBg, handleTitle, handleHint);
  handleGroup.on('mouseenter', () => {
    if (propsRef.current.tool === 'pan') host.style.cursor = 'grab';
  });
  handleGroup.on('mouseleave', () => {
    host.style.cursor =
      propsRef.current.tool === 'defect' || propsRef.current.tool === 'measure'
        ? 'crosshair'
        : '';
  });
  rollGroup.add(handleGroup);

  const syncHandleBar = () => {
    const s = Math.max(0.002, refs.camRef.current.scale);
    const isVert = propsRef.current.vertical;
    const barH = 26 / s;
    const gap = 8 / s;
    const padX = 10 / s;
    handleTitle.fontSize(11.5 / s);
    handleHint.fontSize(10.5 / s);
    const titleW = handleTitle.width();
    const hintW = handleHint.width();
    const baseSpan = isVert ? p.rollWidthMm : p.rollLengthMm;
    const showHint = baseSpan * s >= (titleW + hintW) * s + 34 && propsRef.current.tool === 'pan';
    const barW = Math.max(
      baseSpan,
      titleW + padX * 2 + (showHint ? hintW + 14 / s : 0)
    );

    if (isVert) {
      handleGroup.rotation(0);
      const hx = propsRef.current.showStaging ? 0 : (p.rollWidthMm - barW) / 2;
      handleGroup.position({ x: hx, y: -(barH + gap) });
    } else {
      handleGroup.rotation(90);
      const hy = propsRef.current.showStaging ? 0 : (p.rollLengthMm - barW) / 2;
      handleGroup.position({ x: p.rollWidthMm + barH + gap, y: hy });
    }
    handleBg.position({ x: 0, y: 0 });
    handleBg.size({ width: barW, height: barH });
    handleBg.cornerRadius(3 / s);
    handleTitle.position({ x: padX, y: 7 / s });
    handleHint.visible(showHint);
    if (showHint) {
      handleHint.position({ x: barW - hintW - padX, y: 7.5 / s });
    }
  };
  syncHandleBar();
  refs.baseScaleNodesRef.current.push(syncHandleBar);

  // 1.3 母卷纸面（支持带内孔 POLYGON/RECTANGLE 真镂空 + 工程线框双边）
  const sheetFill = p.darkTheme ? '#111c2e' : '#ffffff';
  const sheetStroke = p.darkTheme ? '#475569' : '#334155';
  const rollSheet = makeShapeNode(Konva, p.rollShape ?? undefined, p.rollWidthMm, p.rollLengthMm, {
    fill: sheetFill,
    stroke: sheetStroke,
    strokeWidth: 1.5
  });
  if (refs.rollSheetRef) {
    refs.rollSheetRef.current = rollSheet;
  }
  rollSheet.on('mouseenter', () => {
    const t = propsRef.current.tool;
    if (t === 'pan') host.style.cursor = 'grab';
    else if (t === 'measure' || t === 'defect') host.style.cursor = 'crosshair';
  });
  rollSheet.on('mouseleave', () => {
    host.style.cursor =
      propsRef.current.tool === 'defect' || propsRef.current.tool === 'measure'
        ? 'crosshair'
        : '';
  });
  rollSheet.on('click tap', (e: any) => {
    const cur = propsRef.current;
    if (cur.tool !== 'measure' && cur.tool !== 'defect' && shouldUseFastBatch(cur.placedPieces)) {
      const pt = refs.stageRef.current?.getPointerPosition();
      const local = pt ? cam.stageToRollLocal(pt) : null;
      if (local && hitTestBatchPieces(cur.placedPieces, local.x, local.y)) {
        // 批量直绘模式下由上层 stage.on('click tap') / pointerup 统一命中并选中裁片，不阻断冒泡也不误清选
        return;
      }
    }
    e.cancelBubble = true;
    cur.onSelectPiece?.(null);
    cur.onSelectLeftover?.(null);
  });
  rollSheet.on('contextmenu', (e: any) => {
    const cur = propsRef.current;
    if (!cur.onContextMenu && !cur.onContextInspect) return;
    e.evt.preventDefault();
    const pt = refs.stageRef.current?.getPointerPosition();
    const local = pt ? cam.stageToRollLocal(pt) : null;
    if (local && shouldUseFastBatch(cur.placedPieces)) {
      if (hitTestBatchPieces(cur.placedPieces, local.x, local.y)) {
        // 批量直绘模式下放行冒泡至 stage.on('contextmenu') 分发 piece 右键菜单
        return;
      }
    }
    e.cancelBubble = true;
    const lx = local ? round1(local.x) : 0;
    const ly = local ? round1(local.y) : 0;
    cur.onContextMenu?.({
      kind: 'empty',
      clientX: e.evt.clientX,
      clientY: e.evt.clientY,
      localX: lx,
      localY: ly
    });
    if (local) cur.onContextInspect?.({ x: lx, y: ly });
  });
  rollGroup.add(rollSheet);
  if (Array.isArray(p.rollShape?.holes)) {
    for (const ring of p.rollShape.holes) {
      if (!Array.isArray(ring) || ring.length < 3) continue;
      rollGroup.add(
        new Konva.Line({
          points: ring.flatMap((pt) => [pt.x, pt.y]),
          closed: true,
          fill: p.darkTheme ? 'rgba(239, 68, 68, 0.08)' : 'rgba(239, 68, 68, 0.05)',
          stroke: p.darkTheme ? '#f87171' : '#dc2626',
          strokeWidth: 1.2,
          dash: [5, 3],
          strokeScaleEnabled: false,
          listening: false
        })
      );
    }
  }

  // 1.4 内部米线参考
  const meterStep =
    p.rollLengthMm > 60000
      ? 10000
      : p.rollLengthMm > 20000
      ? 5000
      : p.rollLengthMm > 10000
      ? 2000
      : 1000;
  for (let y = meterStep; y < p.rollLengthMm; y += meterStep) {
    rollGroup.add(
      new Konva.Line({
        points: [0, y, p.rollWidthMm, y],
        stroke: p.darkTheme ? 'rgba(148, 163, 184, 0.09)' : 'rgba(15, 23, 42, 0.06)',
        strokeWidth: 1,
        strokeScaleEnabled: false,
        listening: false
      })
    );
  }

  // 1.5 分区
  for (const z of p.zones) {
    const zy = Math.max(0, z.startY);
    const zh = Math.max(0, Math.min(p.rollLengthMm - zy, z.lengthMm));
    if (zh <= 0.1) continue;
    if (z.kind === 'window') {
      rollGroup.add(
        new Konva.Rect({
          x: 0,
          y: zy,
          width: p.rollWidthMm,
          height: zh,
          fill: 'rgba(16, 185, 129, 0.04)',
          stroke: 'rgba(16, 185, 129, 0.55)',
          strokeWidth: 1.3,
          dash: [6, 4],
          strokeScaleEnabled: false,
          listening: false
        })
      );
    } else {
      const isCut = z.kind === 'cut';
      const isPlanned = z.kind === 'planned';
      rollGroup.add(
        new Konva.Rect({
          x: 0,
          y: zy,
          width: p.rollWidthMm,
          height: zh,
          ...(isPlanned
            ? { fill: 'rgba(91, 97, 246, 0.08)' }
            : {
                fillPatternImage: isCut ? refs.hatchCacheRef.current.cut : refs.hatchCacheRef.current.used
              }),
          stroke: isPlanned ? 'rgba(91, 97, 246, 0.5)' : '#94a3b8',
          strokeWidth: 1.1,
          dash: isPlanned ? [5, 4] : undefined,
          strokeScaleEnabled: false,
          listening: false
        })
      );
      if (z.label) {
        const zTxt = new Konva.Text({
          text: z.label,
          fill: isPlanned ? '#4338ca' : '#475569',
          fontStyle: '600',
          wrap: 'none',
          ellipsis: true,
          fontFamily: '-apple-system, BlinkMacSystemFont, "PingFang SC", sans-serif',
          listening: false
        });
        rollGroup.add(zTxt);
        const syncZoneTxt = () => {
          const s = Math.max(0.002, refs.camRef.current.scale);
          const isVert = propsRef.current.vertical;
          const visible = isVert
            ? zh * s >= 18 && p.rollWidthMm * s >= 52
            : zh * s >= 48 && p.rollWidthMm * s >= 20;
          zTxt.visible(visible);
          zTxt.fontSize(10.5 / s);
          zTxt.rotation(isVert ? 0 : 90);
          if (isVert) {
            zTxt.width(Math.max(10, p.rollWidthMm - 14 / s));
            zTxt.position({ x: 7 / s, y: zy + 5 / s });
          } else {
            zTxt.width(Math.max(10, zh - 12 / s));
            zTxt.position({ x: p.rollWidthMm - 6 / s, y: zy + 6 / s });
          }
        };
        syncZoneTxt();
        refs.baseScaleNodesRef.current.push(syncZoneTxt);
      }
    }
  }

  // 1.6 首端切头修边区
  if (p.trimStartMm > 0) {
    const trimH = Math.min(p.trimStartMm, p.rollLengthMm);
    rollGroup.add(
      new Konva.Rect({
        x: 0,
        y: 0,
        width: p.rollWidthMm,
        height: trimH,
        fillPatternImage: refs.hatchCacheRef.current.trim,
        stroke: '#94a3b8',
        strokeWidth: 1,
        dash: [4, 4],
        strokeScaleEnabled: false,
        listening: false
      })
    );
    const trimLabel = new Konva.Text({
      text: `切头修边 ${Math.round(p.trimStartMm)} mm`,
      fill: '#64748b',
      fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Consolas, monospace',
      listening: false
    });
    rollGroup.add(trimLabel);
    const syncTrimLabel = () => {
      const s = Math.max(0.002, refs.camRef.current.scale);
      const isVert = propsRef.current.vertical;
      trimLabel.visible(trimH * s >= 14);
      trimLabel.fontSize(10 / s);
      trimLabel.rotation(isVert ? 0 : 90);
      if (isVert) {
        trimLabel.position({ x: 8 / s, y: Math.max(2 / s, (trimH - 11 / s) / 2) });
      } else {
        trimLabel.position({ x: p.rollWidthMm - 8 / s, y: 4 / s });
      }
    };
    syncTrimLabel();
    refs.baseScaleNodesRef.current.push(syncTrimLabel);
  }

  // 1.6b 四边契约修边禁入带与安全排料区虚线框（纯几何 trimEdgesMm 渲染）
  const tb = resolveEffectiveTrimBounds(p.rollWidthMm, p.rollLengthMm, p.trimStartMm, p.trimEdgesMm);
  if (tb.left > 0.05 || tb.right > 0.05 || tb.top > 0.05 || tb.bottom > 0.05) {
    const bandFill = p.darkTheme ? 'rgba(245, 158, 11, 0.14)' : 'rgba(245, 158, 11, 0.12)';
    const bandStroke = p.darkTheme ? 'rgba(251, 191, 36, 0.55)' : 'rgba(217, 119, 6, 0.52)';
    const drawTrimBand = (x: number, y: number, w: number, h: number) => {
      if (w <= 0.05 || h <= 0.05) return;
      rollGroup.add(
        new Konva.Rect({
          x,
          y,
          width: w,
          height: h,
          fill: bandFill,
          listening: false
        })
      );
    };
    if (tb.left > 0.05) drawTrimBand(0, 0, Math.min(tb.left, p.rollWidthMm), p.rollLengthMm);
    if (tb.right > 0.05) {
      const rw = Math.min(tb.right, p.rollWidthMm);
      drawTrimBand(Math.max(0, p.rollWidthMm - rw), 0, rw, p.rollLengthMm);
    }
    if (tb.top > p.trimStartMm + 0.05) {
      const extraTop = Math.min(tb.top, p.rollLengthMm) - Math.max(0, p.trimStartMm);
      drawTrimBand(0, Math.max(0, p.trimStartMm), p.rollWidthMm, extraTop);
    }
    if (tb.bottom > 0.05) {
      const bh = Math.min(tb.bottom, p.rollLengthMm);
      drawTrimBand(0, Math.max(0, p.rollLengthMm - bh), p.rollWidthMm, bh);
    }
    const safeW = Math.max(0, tb.maxX - tb.minX);
    const safeH = Math.max(0, tb.maxY - tb.minY);
    if (safeW > 1 && safeH > 1) {
      rollGroup.add(
        new Konva.Rect({
          x: tb.minX,
          y: tb.minY,
          width: safeW,
          height: safeH,
          stroke: bandStroke,
          strokeWidth: 1.2,
          dash: [5, 4],
          strokeScaleEnabled: false,
          listening: false
        })
      );
      const parts: string[] = [];
      if (tb.left > 0) parts.push(`L${round1(tb.left)}`);
      if (tb.right > 0) parts.push(`R${round1(tb.right)}`);
      if (tb.top > 0) parts.push(`T${round1(tb.top)}`);
      if (tb.bottom > 0) parts.push(`B${round1(tb.bottom)}`);
      const safeTag = new Konva.Text({
        text: `契约修边 ${parts.join('/')}`,
        fill: p.darkTheme ? '#fbbf24' : '#b45309',
        fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Consolas, monospace',
        listening: false
      });
      rollGroup.add(safeTag);
      const syncSafeTag = () => {
        const s = Math.max(0.002, refs.camRef.current.scale);
        const isVert = propsRef.current.vertical;
        safeTag.visible(safeW * s >= 72 && safeH * s >= 24);
        safeTag.fontSize(9.5 / s);
        safeTag.rotation(isVert ? 0 : 90);
        if (isVert) {
          safeTag.position({ x: tb.minX + 6 / s, y: tb.minY + 4 / s });
        } else {
          safeTag.position({ x: tb.maxX - 4 / s, y: tb.minY + 6 / s });
        }
      };
      syncSafeTag();
      refs.baseScaleNodesRef.current.push(syncSafeTag);
    }
  }

  // 1.7 实占长度标记线
  if (p.occupiedLengthMm > 0 && p.occupiedLengthMm <= p.rollLengthMm) {
    rollGroup.add(
      new Konva.Line({
        points: [0, p.occupiedLengthMm, p.rollWidthMm, p.occupiedLengthMm],
        stroke: '#10b981',
        strokeWidth: 1.4,
        dash: [6, 4],
        strokeScaleEnabled: false,
        listening: false
      })
    );
    const occTag = new Konva.Text({
      text: `实占 ${round1(p.occupiedLengthMm)} mm`,
      fill: p.darkTheme ? '#34d399' : '#047857',
      fontStyle: '600',
      fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Consolas, monospace',
      listening: false
    });
    rollGroup.add(occTag);
    const syncOcc = () => {
      const s = Math.max(0.002, refs.camRef.current.scale);
      const isVert = propsRef.current.vertical;
      occTag.fontSize(10.5 / s);
      occTag.rotation(isVert ? 0 : 90);
      if (isVert) {
        occTag.position({ x: p.rollWidthMm + 8 / s, y: p.occupiedLengthMm - 6 / s });
      } else {
        occTag.position({ x: -8 / s, y: p.occupiedLengthMm - 4 / s });
      }
    };
    syncOcc();
    refs.baseScaleNodesRef.current.push(syncOcc);
  }

  // 1.8 外廓 CAD 工程尺寸标注线（延伸线 + 双箭头 + 等宽读数）
  if (p.showDimensions) {
    const dimColor = p.darkTheme ? '#64748b' : '#475569';
    const dimTextColor = p.darkTheme ? '#94a3b8' : '#334155';
    const dimGrp = new Konva.Group({ listening: false });
    const extW1 = new Konva.Line({ stroke: dimColor, strokeWidth: 1, strokeScaleEnabled: false });
    const extW2 = new Konva.Line({ stroke: dimColor, strokeWidth: 1, strokeScaleEnabled: false });
    const lineW = new Konva.Line({ stroke: dimColor, strokeWidth: 1, strokeScaleEnabled: false });
    const txtW = new Konva.Text({
      text: `${round1(p.rollWidthMm)} mm`,
      fill: dimTextColor,
      fontStyle: '600',
      fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Consolas, monospace'
    });
    const extH1 = new Konva.Line({ stroke: dimColor, strokeWidth: 1, strokeScaleEnabled: false });
    const extH2 = new Konva.Line({ stroke: dimColor, strokeWidth: 1, strokeScaleEnabled: false });
    const lineH = new Konva.Line({ stroke: dimColor, strokeWidth: 1, strokeScaleEnabled: false });
    const txtH = new Konva.Text({
      text: `${round1(p.rollLengthMm)} mm`,
      fill: dimTextColor,
      fontStyle: '600',
      fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Consolas, monospace'
    });
    dimGrp.add(extW1, extW2, lineW, txtW, extH1, extH2, lineH, txtH);
    rollGroup.add(dimGrp);

    const syncCadDims = () => {
      const s = Math.max(0.002, refs.camRef.current.scale);
      const isVert = propsRef.current.vertical;
      const wPx = p.rollWidthMm * s;
      const hPx = p.rollLengthMm * s;
      dimGrp.visible(wPx >= 48 || hPx >= 48);
      if (!dimGrp.visible()) return;

      const off = 16 / s;
      const tick = 5 / s;
      const fz = 10 / s;

      // 宽度尺寸置于底端外侧（避免遮挡顶部拖动手柄条）
      const wy = p.rollLengthMm + off;
      extW1.points([0, p.rollLengthMm + 3 / s, 0, wy + tick]);
      extW2.points([p.rollWidthMm, p.rollLengthMm + 3 / s, p.rollWidthMm, wy + tick]);
      lineW.points([0, wy, p.rollWidthMm, wy]);
      txtW.fontSize(fz);
      txtW.visible(wPx >= 56);
      txtW.rotation(isVert ? 0 : 90);
      if (isVert) {
        txtW.position({ x: p.rollWidthMm / 2 - txtW.width() / 2, y: wy + 4 / s });
      } else {
        txtW.position({ x: p.rollWidthMm / 2 + fz * 0.5, y: wy + 6 / s });
      }

      // 长度尺寸置于左侧外侧（纵向 X<0, 注意避开待排区）或右侧外侧
      const hx = -(p.showStaging ? 14 / s : off);
      extH1.points([-3 / s, 0, hx - tick, 0]);
      extH2.points([-3 / s, p.rollLengthMm, hx - tick, p.rollLengthMm]);
      lineH.points([hx, 0, hx, p.rollLengthMm]);
      txtH.fontSize(fz);
      txtH.visible(hPx >= 56 && !p.showStaging);
      txtH.rotation(isVert ? -90 : 0);
      if (isVert) {
        txtH.position({ x: hx - fz * 1.25, y: p.rollLengthMm / 2 + txtH.width() / 2 });
      } else {
        txtH.position({ x: hx - txtH.width() - 6 / s, y: p.rollLengthMm / 2 - fz * 0.6 });
      }
    };
    syncCadDims();
    refs.baseScaleNodesRef.current.push(syncCadDims);
  }

  const fitSig = `${p.rollWidthMm}x${p.rollLengthMm}-${p.vertical ? 'V' : 'H'}-${p.showStaging ? 'S' : 'N'}-${p.demands.map((d) => d.key).join(',')}`;
  if (!refs.didInitialFitRef.current || fitSig !== refs.lastFitSigRef.current) {
    refs.lastFitSigRef.current = fitSig;
    refs.didInitialFitRef.current = true;
    cam.fitView();
  } else {
    cam.applyCameraImmediate();
  }
}
