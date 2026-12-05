import type { MutableRefObject } from 'react';
import type {
  BoardContextMenuEvent,
  BoardPlacedPiece,
  BoardPoint,
  BoardShapeGeometry
} from './canvasTypes';
import {
  computeViewportWorldRect,
  round1,
  styleForDemand,
  type CameraState,
  type PieceVisualStyle,
  type WorldRect
} from './canvasGeometry';

export const FAST_BATCH_THRESHOLD = 300;
export const MAX_BATCH_TEMPLATE_CACHE = 512;

export interface Path2DLike {
  rect(x: number, y: number, w: number, h: number): void;
  moveTo(x: number, y: number): void;
  lineTo(x: number, y: number): void;
  closePath(): void;
}

export type Path2DCtor = new () => Path2DLike;

export interface BatchPieceTemplate {
  key: string;
  path2d: Path2DLike | null;
  isPolygon: boolean;
  width: number;
  height: number;
  vertices: BoardPoint[] | null;
  holes: BoardPoint[][] | null;
}

export interface BatchPieceItem {
  piece: BoardPlacedPiece;
  index: number;
  demandKey: string;
  x: number;
  y: number;
  width: number;
  height: number;
  maxX: number;
  maxY: number;
  gapFill: boolean;
  style: PieceVisualStyle;
  template: BatchPieceTemplate;
}

export interface BatchPieceScene {
  items: BatchPieceItem[];
  templates: Map<string, BatchPieceTemplate>;
}

export interface BatchDrawStats {
  totalCount: number;
  visibleCount: number;
  templateCount: number;
  highlightedCount: number;
}

export function shouldUseFastBatch(placedPieces: readonly BoardPlacedPiece[]): boolean {
  return placedPieces.length >= FAST_BATCH_THRESHOLD;
}

/** 根据裁片几何规格生成唯一缓存键，相同 (width, height, polygon vertices, holes) 共享同一 Path2D 模板。 */
export function buildPieceTemplateKey(
  shape: BoardShapeGeometry | undefined,
  width: number,
  height: number
): string {
  const w = round1(width);
  const h = round1(height);
  const holeSig =
    Array.isArray(shape?.holes) && shape.holes.length > 0
      ? `:H:${shape.holes
          .filter((ring) => Array.isArray(ring) && ring.length >= 3)
          .map((ring) => ring.map((pt) => `${round1(pt.x)},${round1(pt.y)}`).join(';'))
          .join('/')}`
      : '';
  if (shape?.type === 'POLYGON' && shape.vertices && shape.vertices.length >= 3) {
    const pts = shape.vertices.map((pt) => `${round1(pt.x)},${round1(pt.y)}`).join(';');
    return `P:${w}x${h}:${pts}${holeSig}`;
  }
  return `R:${w}x${h}${holeSig}`;
}

export function createPieceTemplate(
  shape: BoardShapeGeometry | undefined,
  width: number,
  height: number,
  key: string,
  pathCtor?: Path2DCtor | null
): BatchPieceTemplate {
  const ctor =
    pathCtor !== undefined
      ? pathCtor
      : typeof Path2D === 'function'
      ? (Path2D as unknown as Path2DCtor)
      : null;
  const isPolygon = Boolean(
    shape?.type === 'POLYGON' && shape.vertices && shape.vertices.length >= 3
  );
  const vertices = isPolygon && shape?.vertices ? shape.vertices : null;
  const holes =
    Array.isArray(shape?.holes) && shape.holes.some((r) => Array.isArray(r) && r.length >= 3)
      ? shape.holes.filter((r) => Array.isArray(r) && r.length >= 3)
      : null;
  let path2d: Path2DLike | null = null;
  if (ctor) {
    path2d = new ctor();
    if (vertices) {
      path2d.moveTo(vertices[0].x, vertices[0].y);
      for (let i = 1; i < vertices.length; i++) {
        path2d.lineTo(vertices[i].x, vertices[i].y);
      }
      path2d.closePath();
    } else {
      path2d.rect(0, 0, width, height);
    }
    if (holes) {
      for (const ring of holes) {
        path2d.moveTo(ring[0].x, ring[0].y);
        for (let i = 1; i < ring.length; i++) {
          path2d.lineTo(ring[i].x, ring[i].y);
        }
        path2d.closePath();
      }
    }
  }
  return {
    key,
    path2d,
    isPolygon,
    width,
    height,
    vertices,
    holes
  };
}

/** 预构建高密度裁片渲染列表与 Path2D 模板缓存（同几何规格复用同一模板，并做有界 LRU 淘汰）。 */
export function buildBatchPieceScene(
  placedPieces: readonly BoardPlacedPiece[],
  templateCache?: Map<string, BatchPieceTemplate>,
  pathCtor?: Path2DCtor | null,
  maxCacheEntries = MAX_BATCH_TEMPLATE_CACHE
): BatchPieceScene {
  const templates = templateCache ?? new Map<string, BatchPieceTemplate>();
  const items: BatchPieceItem[] = new Array(placedPieces.length);

  for (let i = 0; i < placedPieces.length; i++) {
    const pc = placedPieces[i];
    const key = buildPieceTemplateKey(pc.shape, pc.width, pc.height);
    let tpl = templates.get(key);
    if (tpl) {
      templates.delete(key);
      templates.set(key, tpl);
    } else {
      tpl = createPieceTemplate(pc.shape, pc.width, pc.height, key, pathCtor);
      while (maxCacheEntries > 0 && templates.size >= maxCacheEntries) {
        const oldestKey = templates.keys().next().value;
        if (oldestKey === undefined) break;
        templates.delete(oldestKey);
      }
      templates.set(key, tpl);
    }
    items[i] = {
      piece: pc,
      index: pc.index,
      demandKey: pc.demandKey,
      x: pc.x,
      y: pc.y,
      width: pc.width,
      height: pc.height,
      maxX: pc.x + pc.width,
      maxY: pc.y + pc.height,
      gapFill: Boolean(pc.gapFill),
      style: styleForDemand(pc.demandId, pc.index, pc.gapFill),
      template: tpl
    };
  }

  return { items, templates };
}

/** 将屏幕视口矩形直接逆映射为母卷局部坐标裁剪边界，避免逐件分配 AABB 对象。 */
export function computeRollLocalViewportBounds(
  cam: Pick<CameraState, 'x' | 'y' | 'scale'>,
  viewportWidth: number,
  viewportHeight: number,
  rollOffset: BoardPoint,
  vertical: boolean,
  marginPx = 64
): WorldRect {
  const vp = computeViewportWorldRect(cam, viewportWidth, viewportHeight, marginPx);
  if (vertical) {
    return {
      minX: vp.minX - rollOffset.x,
      minY: vp.minY - rollOffset.y,
      maxX: vp.maxX - rollOffset.x,
      maxY: vp.maxY - rollOffset.y
    };
  }
  return {
    minX: rollOffset.y - vp.maxY,
    minY: vp.minX - rollOffset.x,
    maxX: rollOffset.y - vp.minY,
    maxY: vp.maxX - rollOffset.x
  };
}

function traceTemplatePath(ctx: CanvasRenderingContext2D, tpl: BatchPieceTemplate): void {
  ctx.beginPath();
  if (tpl.vertices && tpl.vertices.length >= 3) {
    ctx.moveTo(tpl.vertices[0].x, tpl.vertices[0].y);
    for (let i = 1; i < tpl.vertices.length; i++) {
      ctx.lineTo(tpl.vertices[i].x, tpl.vertices[i].y);
    }
    ctx.closePath();
  } else {
    ctx.rect(0, 0, tpl.width, tpl.height);
  }
  if (tpl.holes) {
    for (const ring of tpl.holes) {
      if (ring.length < 3) continue;
      ctx.moveTo(ring[0].x, ring[0].y);
      for (let i = 1; i < ring.length; i++) {
        ctx.lineTo(ring[i].x, ring[i].y);
      }
      ctx.closePath();
    }
  }
}

function strokeAndFillTemplate(
  ctx: CanvasRenderingContext2D,
  tpl: BatchPieceTemplate,
  doFill: boolean
): void {
  if (tpl.path2d) {
    const p2d = tpl.path2d as unknown as Path2D;
    if (doFill) {
      if (tpl.holes) (ctx as any).fill(p2d, 'evenodd');
      else ctx.fill(p2d);
    }
    ctx.stroke(p2d);
  } else {
    traceTemplatePath(ctx, tpl);
    if (doFill) {
      if (tpl.holes) (ctx as any).fill('evenodd');
      else ctx.fill();
    }
    ctx.stroke();
  }
}

/** 在 Canvas2D 上下文中执行视口裁剪与批量直绘（支持线框模式、暗色主题、LOD 放大标签与高亮叠加）。 */
export function drawBatchPiecesToContext(
  ctx: CanvasRenderingContext2D,
  scene: BatchPieceScene,
  params: {
    scale: number;
    localViewport?: WorldRect | null;
    selectedPieceIndex?: number | null;
    highlightedDemandKey?: string | null;
    darkTheme?: boolean;
    wireframe?: boolean;
    enableLodLabels?: boolean;
    vertical?: boolean;
  }
): BatchDrawStats {
  const { items } = scene;
  const s = Math.max(0.002, params.scale);
  const vp = params.localViewport ?? null;
  const selectedIdx = params.selectedPieceIndex ?? null;
  const highlightedKey = params.highlightedDemandKey ?? null;
  const darkTheme = Boolean(params.darkTheme);
  const wireframe = Boolean(params.wireframe);
  const enableLod = Boolean(params.enableLodLabels);

  const baseLineWidth = (wireframe ? 1.15 : 1.35) / s;
  const dashPattern = [5 / s, 3 / s];
  const emptyDash: number[] = [];

  let offsetX = 0;
  let offsetY = 0;
  let lastFill = '';
  let lastStroke = '';
  let lastDashed: boolean | null = null;
  let visibleCount = 0;

  const highlightedItems: BatchPieceItem[] = [];
  let selectedItem: BatchPieceItem | null = null;
  const lodLabelItems: Array<{ item: BatchPieceItem; style: PieceVisualStyle }> = [];

  ctx.lineWidth = baseLineWidth;
  ctx.lineJoin = 'round';

  for (let i = 0; i < items.length; i++) {
    const item = items[i];
    if (
      vp &&
      (item.maxX < vp.minX || item.x > vp.maxX || item.maxY < vp.minY || item.y > vp.maxY)
    ) {
      continue;
    }
    visibleCount += 1;

    if (selectedIdx != null && item.index === selectedIdx) {
      selectedItem = item;
    } else if (highlightedKey != null && item.demandKey === highlightedKey) {
      highlightedItems.push(item);
    }

    const st = darkTheme
      ? styleForDemand(item.piece.demandId, item.index, item.gapFill, true)
      : item.style;

    if (enableLod && visibleCount <= 160) {
      const horiz = params.vertical === false;
      const sw = (horiz ? item.height : item.width) * s;
      const sh = (horiz ? item.width : item.height) * s;
      if (sw >= 54 && sh >= 24) {
        lodLabelItems.push({ item, style: st });
      }
    }

    const dx = item.x - offsetX;
    const dy = item.y - offsetY;
    if (dx !== 0 || dy !== 0) {
      ctx.translate(dx, dy);
      offsetX = item.x;
      offsetY = item.y;
    }

    if (!wireframe && st.fill !== lastFill) {
      ctx.fillStyle = st.fill;
      lastFill = st.fill;
    }
    if (st.stroke !== lastStroke) {
      ctx.strokeStyle = st.stroke;
      lastStroke = st.stroke;
    }
    if (item.gapFill !== lastDashed) {
      ctx.setLineDash(item.gapFill ? dashPattern : emptyDash);
      lastDashed = item.gapFill;
    }

    strokeAndFillTemplate(ctx, item.template, !wireframe);
  }

  if (highlightedItems.length > 0) {
    ctx.setLineDash(emptyDash);
    ctx.strokeStyle = darkTheme ? '#38bdf8' : '#5b61f6';
    ctx.lineWidth = 2.4 / s;
    for (let i = 0; i < highlightedItems.length; i++) {
      const item = highlightedItems[i];
      const dx = item.x - offsetX;
      const dy = item.y - offsetY;
      if (dx !== 0 || dy !== 0) {
        ctx.translate(dx, dy);
        offsetX = item.x;
        offsetY = item.y;
      }
      strokeAndFillTemplate(ctx, item.template, false);
    }
  }

  if (selectedItem) {
    ctx.setLineDash(emptyDash);
    ctx.strokeStyle = darkTheme ? '#f8fafc' : '#18181b';
    ctx.lineWidth = 2.6 / s;
    const dx = selectedItem.x - offsetX;
    const dy = selectedItem.y - offsetY;
    if (dx !== 0 || dy !== 0) {
      ctx.translate(dx, dy);
      offsetX = selectedItem.x;
      offsetY = selectedItem.y;
    }
    strokeAndFillTemplate(ctx, selectedItem.template, false);
  }

  if (offsetX !== 0 || offsetY !== 0) {
    ctx.translate(-offsetX, -offsetY);
  }
  ctx.setLineDash(emptyDash);

  if (enableLod && lodLabelItems.length > 0 && visibleCount <= 160 && typeof ctx.fillText === 'function') {
    const horiz = params.vertical === false;
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    for (const { item, style: st } of lodLabelItems) {
      const sw = (horiz ? item.height : item.width) * s;
      const sh = (horiz ? item.width : item.height) * s;
      const fpx = Math.min(11, Math.max(8.5, Math.min(sw / 5.8, sh * 0.34)));
      const fontMm = fpx / s;
      ctx.save();
      ctx.translate(item.x + item.width / 2, item.y + item.height / 2);
      if (horiz) ctx.rotate(Math.PI / 2);
      ctx.fillStyle = st.text;
      ctx.font = `600 ${fontMm}px ui-monospace, SFMono-Regular, Menlo, Consolas, monospace`;
      const lbl = item.gapFill ? `补·${item.piece.name}` : item.piece.name;
      if (sw >= 66 && sh >= 36) {
        ctx.fillText(lbl, 0, -fontMm * 0.58);
        ctx.globalAlpha = 0.78;
        ctx.font = `500 ${fontMm * 0.85}px ui-monospace, SFMono-Regular, Menlo, Consolas, monospace`;
        ctx.fillText(`${Math.round(item.width)}×${Math.round(item.height)}`, 0, fontMm * 0.58);
      } else {
        ctx.fillText(lbl, 0, 0);
      }
      ctx.restore();
    }
  }

  return {
    totalCount: items.length,
    visibleCount,
    templateCount: scene.templates.size,
    highlightedCount: highlightedItems.length + (selectedItem ? 1 : 0)
  };
}

/** 创建挂载到 Konva Layer 的单个高密度批绘制 Shape（零逐件节点、零文本标签）。 */
export function createBatchPiecesShape(
  Konva: any,
  scene: BatchPieceScene,
  refs: {
    hostRef: MutableRefObject<HTMLDivElement | null>;
    camRef: MutableRefObject<CameraState>;
    rollOffsetRef: MutableRefObject<BoardPoint>;
  },
  propsRef: MutableRefObject<{
    vertical: boolean;
    darkTheme: boolean;
    renderStyle: 'filled' | 'wireframe';
    selectedPieceIndex: number | null;
    highlightedDemandKey: string | null;
  }>
) {
  return new Konva.Shape({
    listening: false,
    perfectDrawEnabled: false,
    sceneFunc: (konvaCtx: any) => {
      const rawCtx: CanvasRenderingContext2D | undefined = konvaCtx?._context;
      if (!rawCtx) return;
      const host = refs.hostRef.current;
      const p = propsRef.current;
      const vw = host?.clientWidth ?? 0;
      const vh = host?.clientHeight ?? 0;
      const localViewport =
        vw > 0 && vh > 0
          ? computeRollLocalViewportBounds(
              refs.camRef.current,
              vw,
              vh,
              refs.rollOffsetRef.current,
              p.vertical,
              64
            )
          : null;

      rawCtx.save();
      drawBatchPiecesToContext(rawCtx, scene, {
        scale: refs.camRef.current.scale,
        localViewport,
        selectedPieceIndex: p.selectedPieceIndex,
        highlightedDemandKey: p.highlightedDemandKey,
        darkTheme: p.darkTheme,
        wireframe: p.renderStyle === 'wireframe',
        enableLodLabels: true,
        vertical: p.vertical
      });
      rawCtx.restore();
    }
  });
}

function pointInPolygon(px: number, py: number, vertices: readonly BoardPoint[]): boolean {
  let inside = false;
  const n = vertices.length;
  for (let i = 0, j = n - 1; i < n; j = i++) {
    const xi = vertices[i].x;
    const yi = vertices[i].y;
    const xj = vertices[j].x;
    const yj = vertices[j].y;
    const intersect =
      yi > py !== yj > py && px < ((xj - xi) * (py - yi)) / (yj - yi || 1e-12) + xi;
    if (intersect) inside = !inside;
  }
  return inside;
}

/** 按母卷局部坐标反查命中的最上层裁片（先 AABB 快速过滤，多边形再用射线法精确判定）。 */
export function hitTestBatchPieces(
  placedPieces: readonly BoardPlacedPiece[],
  localX: number,
  localY: number
): BoardPlacedPiece | null {
  if (!Number.isFinite(localX) || !Number.isFinite(localY)) return null;
  for (let i = placedPieces.length - 1; i >= 0; i--) {
    const pc = placedPieces[i];
    if (
      localX < pc.x ||
      localX > pc.x + pc.width ||
      localY < pc.y ||
      localY > pc.y + pc.height
    ) {
      continue;
    }
    const lx = localX - pc.x;
    const ly = localY - pc.y;
    if (pc.shape?.type === 'POLYGON' && pc.shape.vertices && pc.shape.vertices.length >= 3) {
      if (!pointInPolygon(lx, ly, pc.shape.vertices)) {
        continue;
      }
    }
    if (Array.isArray(pc.shape?.holes) && pc.shape.holes.length > 0) {
      let insideHole = false;
      for (const hole of pc.shape.holes) {
        if (hole.length >= 3 && pointInPolygon(lx, ly, hole)) {
          insideHole = true;
          break;
        }
      }
      if (insideHole) continue;
    }
    return pc;
  }
  return null;
}

/** 宿主层统一处理批模式点击/轻触/右键回调分发（不依赖逐件 Konva 节点）。 */
export function dispatchBatchPiecePointerAction(
  action: 'select' | 'contextmenu',
  local: BoardPoint | null,
  props: {
    placedPieces: readonly BoardPlacedPiece[];
    onSelectLeftover?: (leftoverId: string | null) => void;
    onSelectPiece?: (pieceIndex: number | null) => void;
    onContextMenu?: (ev: BoardContextMenuEvent) => void;
    onContextInspect?: (hit: { entityId?: string | number; x: number; y: number } | null) => void;
  },
  pointerMeta?: { clientX: number; clientY: number }
): BoardPlacedPiece | null {
  if (!local || !shouldUseFastBatch(props.placedPieces)) return null;
  const hit = hitTestBatchPieces(props.placedPieces, local.x, local.y);
  if (!hit) return null;

  props.onSelectLeftover?.(null);
  props.onSelectPiece?.(hit.index);
  if (action === 'contextmenu' && pointerMeta) {
    props.onContextMenu?.({
      kind: 'piece',
      pieceIndex: hit.index,
      entityId: hit.id,
      clientX: pointerMeta.clientX,
      clientY: pointerMeta.clientY,
      localX: round1(hit.x),
      localY: round1(hit.y)
    });
    props.onContextInspect?.({
      entityId: hit.id,
      x: round1(hit.x),
      y: round1(hit.y)
    });
  }
  return hit;
}
