import React, { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { patternNames, type PatternSheet } from './scenes/patternTrace';

export interface CutPathReplayProps {
  sheet: PatternSheet;
  motion: boolean;
  onClose: () => void;
  names?: readonly string[];
  title?: string;
  finishedText?: string;
  stepUnit?: string;
  closeLabel?: string;
  strokeColor?: string;
  guideStroke?: string;
  guideFill?: string;
}

export function CutPathReplay({
  sheet,
  motion,
  onClose,
  names = patternNames,
  title = '裁切刀路',
  finishedText = '四片轮廓已走完',
  stepUnit = '片',
  closeLabel = '关闭刀路并返回裁床全景',
  strokeColor = '#fe6c26',
  guideStroke = '#342664',
  guideFill = '#9d95e853'
}: CutPathReplayProps) {
  const [progress, setProgress] = useState(0);
  const [playing, setPlaying] = useState(motion);
  const position = useRef(0);
  const cutLines = useRef<(SVGPathElement | null)[]>([]);
  const cursor = useRef<SVGCircleElement>(null);
  const total = names.length;
  const index = Math.min(total - 1, Math.floor(progress));
  const finished = progress >= total;

  useEffect(() => {
    position.current = 0;
    setProgress(0);
    setPlaying(motion);
  }, [sheet, motion]);

  useLayoutEffect(() => {
    const path = cutLines.current[index];
    if (!path || !cursor.current) return;
    const point = path.getPointAtLength(path.getTotalLength() * (progress - index));
    cursor.current.setAttribute('cx', String(point.x));
    cursor.current.setAttribute('cy', String(point.y));
  }, [progress, index, sheet]);

  function seek(next: number) {
    position.current = next;
    setProgress(next);
    setPlaying(false);
  }

  useEffect(() => { if (!motion) setPlaying(false); }, [motion]);

  useEffect(() => {
    if (!playing) return;
    let frame = 0, previous = 0;
    function tick(now: number) {
      if (previous) position.current = Math.min(total, position.current + Math.min(80, now - previous) / 2350);
      previous = now;
      setProgress(position.current);
      if (position.current < total) frame = requestAnimationFrame(tick);
      else setPlaying(false);
    }
    frame = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(frame);
  }, [playing, total]);

  return <>
    <div
      className="cp-room-photo-plane cp-replay-plane"
      aria-hidden="true"
      style={{
        '--tool-cut-color': strokeColor,
        '--tool-guide-stroke': guideStroke,
        '--tool-guide-fill': guideFill
      } as React.CSSProperties}
    >
      <svg className="cp-room-toolpath" viewBox={'0 0 ' + sheet.width + ' ' + sheet.height}>
        {sheet.paths.map((path, i) => <g key={path}>
          <path d={path} className="cp-tool-guide" />
          <path d={path} ref={el => { cutLines.current[i] = el; }} className="cp-tool-cut"
            pathLength="1" strokeDasharray={progress >= i + 1 ? 'none' : '1 1'}
            strokeDashoffset={1 - Math.max(0, Math.min(1, progress - i))} />
        </g>)}
        {!finished && (
          <g>
            <circle ref={cursor} r="6.5" fill="white" stroke={strokeColor} strokeWidth="3" />
          </g>
        )}
      </svg>
    </div>
    <div className="cp-cut-controls" id="cp-cut-controls" role="region" aria-label={title + '回放'} tabIndex={-1}>
      <div className="cp-cut-heading"><div><strong>{title}</strong><span>{finished ? finishedText : '第 ' + (index + 1) + ' ' + stepUnit + ' · ' + names[index]}</span></div>
        <button type="button" onClick={onClose} aria-label={closeLabel}>×</button></div>
      <input type="range" min="0" max={total} step="0.01" value={progress}
        aria-label="刀路进度" aria-valuetext={finished ? '完成' : names[index]} onChange={event => seek(Number(event.target.value))} />
      <div className="cp-replay-actions">
        <button type="button" onClick={() => { if (finished) seek(0); setPlaying(finished || !playing); }}>
          {playing ? '暂停回放' : finished ? '重新回放' : '播放刀路'}
        </button>
        <button type="button" onClick={() => seek(Math.max(0, Math.ceil(progress) - 1))} disabled={progress === 0}>上一步</button>
        <button type="button" onClick={() => seek(Math.min(total, Math.floor(progress) + 1))} disabled={finished}>下一步</button>
      </div>
    </div>
  </>;
}
