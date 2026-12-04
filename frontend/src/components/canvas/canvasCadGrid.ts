import type { BoardPoint } from './canvasTypes';
import type { CameraState } from './canvasGeometry';
import { pickRulerStep, RULER_THICKNESS } from './canvasRuler';

export interface DrawWorldCadGridParams {
  width: number;
  height: number;
  cam: Pick<CameraState, 'x' | 'y' | 'scale'>;
  rollOffset: BoardPoint;
  vertical: boolean;
  dark: boolean;
  showRulers: boolean;
}

/**
 * 绘制与物理毫米坐标系（及屏幕标尺）严丝合缝的自适应 CAD 主/次矢量网格与原点坐标轴。
 * 网格步长直接复用 `pickRulerStep`，随缩放平滑切换 1mm..10000mm，仅在相机移动/缩放或主题切换时重绘。
 */
export function drawWorldCadGrid(
  ctx: CanvasRenderingContext2D,
  params: DrawWorldCadGridParams
): void {
  const { width, height, cam, rollOffset, vertical, dark, showRulers } = params;
  ctx.clearRect(0, 0, width, height);
  if (width <= 8 || height <= 8) return;

  const s = Math.max(0.002, cam.scale);
  const { majorStep, minorStep } = pickRulerStep(s, 72);
  const offsetPad = showRulers ? RULER_THICKNESS : 0;

  const xOriginPx = cam.x + rollOffset.x * s;
  const xMinMm = (offsetPad - xOriginPx) / s;
  const xMaxMm = (width - xOriginPx) / s;

  // 纵向走布: worldY = rollOffset.y + localY；横向台板(-90°): worldY = rollOffset.y - localX
  const yOriginPx = cam.y + rollOffset.y * s;
  const yAxisToPx = (axisMm: number) =>
    vertical ? yOriginPx + axisMm * s : yOriginPx - axisMm * s;
  const yMinMm = vertical
    ? (offsetPad - yOriginPx) / s
    : -(height - yOriginPx) / s;
  const yMaxMm = vertical
    ? (height - yOriginPx) / s
    : -(offsetPad - yOriginPx) / s;

  const minorStroke = dark ? 'rgba(148, 163, 184, 0.055)' : 'rgba(15, 23, 42, 0.045)';
  const majorStroke = dark ? 'rgba(148, 163, 184, 0.13)' : 'rgba(15, 23, 42, 0.095)';
  const drawMinor = minorStep > 0 && minorStep * s >= 9;

  ctx.save();
  if (offsetPad > 0) {
    ctx.beginPath();
    ctx.rect(offsetPad, offsetPad, width - offsetPad, height - offsetPad);
    ctx.clip();
  }

  const maxLines = 800;
  // ---- 次网格（Minor）----
  if (drawMinor) {
    ctx.strokeStyle = minorStroke;
    ctx.lineWidth = 1;
    ctx.beginPath();
    const firstX = Math.floor(xMinMm / minorStep) * minorStep;
    let cnt = 0;
    for (let mm = firstX; mm <= xMaxMm && cnt < maxLines; mm += minorStep) {
      cnt++;
      const isMajor = Math.abs(mm % majorStep) < 1e-6 || Math.abs(Math.abs(mm % majorStep) - majorStep) < 1e-6;
      if (isMajor) continue;
      const px = Math.round(xOriginPx + mm * s) + 0.5;
      if (px >= offsetPad && px <= width) {
        ctx.moveTo(px, offsetPad);
        ctx.lineTo(px, height);
      }
    }
    const firstY = Math.floor(yMinMm / minorStep) * minorStep;
    cnt = 0;
    for (let mm = firstY; mm <= yMaxMm && cnt < maxLines; mm += minorStep) {
      cnt++;
      const isMajor = Math.abs(mm % majorStep) < 1e-6 || Math.abs(Math.abs(mm % majorStep) - majorStep) < 1e-6;
      if (isMajor) continue;
      const py = Math.round(yAxisToPx(mm)) + 0.5;
      if (py >= offsetPad && py <= height) {
        ctx.moveTo(offsetPad, py);
        ctx.lineTo(width, py);
      }
    }
    ctx.stroke();
  }

  // ---- 主网格（Major）----
  ctx.strokeStyle = majorStroke;
  ctx.lineWidth = 1;
  ctx.beginPath();
  const firstMajX = Math.floor(xMinMm / majorStep) * majorStep;
  let majCnt = 0;
  for (let mm = firstMajX; mm <= xMaxMm && majCnt < maxLines; mm += majorStep) {
    majCnt++;
    const px = Math.round(xOriginPx + mm * s) + 0.5;
    if (px >= offsetPad && px <= width) {
      ctx.moveTo(px, offsetPad);
      ctx.lineTo(px, height);
    }
  }
  const firstMajY = Math.floor(yMinMm / majorStep) * majorStep;
  majCnt = 0;
  for (let mm = firstMajY; mm <= yMaxMm && majCnt < maxLines; mm += majorStep) {
    majCnt++;
    const py = Math.round(yAxisToPx(mm)) + 0.5;
    if (py >= offsetPad && py <= height) {
      ctx.moveTo(offsetPad, py);
      ctx.lineTo(width, py);
    }
  }
  ctx.stroke();

  // ---- 材料坐标系原点 (0,0) 轴标 ----
  const ox = Math.round(xOriginPx) + 0.5;
  const oy = Math.round(yOriginPx) + 0.5;
  if (ox >= offsetPad - 40 && ox <= width + 40 && oy >= offsetPad - 40 && oy <= height + 40) {
    const axisLen = 22;
    const xColor = dark ? 'rgba(248, 113, 113, 0.72)' : 'rgba(220, 38, 38, 0.65)';
    const yColor = dark ? 'rgba(52, 211, 153, 0.72)' : 'rgba(5, 150, 105, 0.65)';

    // +X (纵向为幅宽 V, 横向为卷长 U)
    ctx.strokeStyle = xColor;
    ctx.lineWidth = 1.4;
    ctx.beginPath();
    ctx.moveTo(ox, oy);
    ctx.lineTo(ox + axisLen, oy);
    ctx.moveTo(ox + axisLen - 4, oy - 2.5);
    ctx.lineTo(ox + axisLen, oy);
    ctx.lineTo(ox + axisLen - 4, oy + 2.5);
    ctx.stroke();

    // +Y (纵向向下 +Y, 横向向上 +X)
    const dirY = vertical ? 1 : -1;
    ctx.strokeStyle = yColor;
    ctx.beginPath();
    ctx.moveTo(ox, oy);
    ctx.lineTo(ox, oy + dirY * axisLen);
    ctx.moveTo(ox - 2.5, oy + dirY * (axisLen - 4));
    ctx.lineTo(ox, oy + dirY * axisLen);
    ctx.lineTo(ox + 2.5, oy + dirY * (axisLen - 4));
    ctx.stroke();

    // 原点小方框
    ctx.strokeStyle = dark ? '#94a3b8' : '#475569';
    ctx.lineWidth = 1.2;
    ctx.strokeRect(ox - 3, oy - 3, 6, 6);
  }

  ctx.restore();
}
