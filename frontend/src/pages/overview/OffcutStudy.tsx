import React, { useEffect, useState } from 'react';
import type { OverviewSceneId } from '../../store/overviewSceneSettings';
import './overview-workshop.css';

interface OffcutPieceSpec {
  label: string;
  width: number;
  height: number;
}

interface OffcutSceneSpec {
  heading: string;
  summary: string;
  switchAria: string;
  unitLabel: string;
  width: number;
  height: number;
  spacing: number;
  pieces: OffcutPieceSpec[];
  caseLink?: { href: string; label: string };
}

const OFFCUT_SPECS: Record<OverviewSceneId, OffcutSceneSpec> = {
  textile: {
    heading: '余料试排',
    summary: '在一块 600 × 360 mm 的矩形余布上试排小件，片间留 5 mm。',
    switchAria: '选择余料裁片',
    unitLabel: '片',
    width: 600,
    height: 360,
    spacing: 5,
    pieces: [
      { label: '袋布', width: 160, height: 160 },
      { label: '绑带', width: 260, height: 45 }
    ]
  },
  'sheet-metal': {
    heading: '余板试排',
    summary: '在一块 800 × 450 mm 的冷轧钢余板上试排补强小件，激光片距 4 mm。',
    switchAria: '选择余板零件',
    unitLabel: '件',
    width: 800,
    height: 450,
    spacing: 4,
    pieces: [
      { label: '补强垫片', width: 240, height: 120 },
      { label: '锁扣固定片', width: 120, height: 210 }
    ],
    caseLink: { href: '#/showcase/SHEET_METAL_LASER', label: '打开激光套料算例' }
  },
  'roll-slitting': {
    heading: '余宽补条',
    summary: '在主单合卷后剩余的 960 mm 有效余宽上试搭窄幅备卷，减少母卷端头损耗。',
    switchAria: '选择补条规格',
    unitLabel: '条',
    width: 960,
    height: 360,
    spacing: 10,
    pieces: [
      { label: '窄条补料', width: 840, height: 340 },
      { label: '双卷备条', width: 450, height: 340 }
    ],
    caseLink: { href: '#/showcase/film', label: '打开光学膜分切算例' }
  }
};

export function OffcutStudy({ sceneId = 'textile' }: { sceneId?: OverviewSceneId }) {
  const [choice, setChoice] = useState(0);
  useEffect(() => { setChoice(0); }, [sceneId]);

  const spec = OFFCUT_SPECS[sceneId];
  const piece = spec.pieces[Math.min(choice, spec.pieces.length - 1)];
  const columns = Math.floor((spec.width + spec.spacing) / (piece.width + spec.spacing));
  const rows = Math.floor((spec.height + spec.spacing) / (piece.height + spec.spacing));
  const count = rows * columns;

  return (
    <section className="cp-workshop cp-offcut" aria-labelledby="cp-offcut-title">
      <header className="cp-workshop-heading"><h2 id="cp-offcut-title">{spec.heading}</h2></header>
      <p>{spec.summary}</p>
      <div className="cp-workshop-switch" role="group" aria-label={spec.switchAria}>
        {spec.pieces.map((item, index) => (
          <button type="button" key={item.label} aria-pressed={choice === index}
            onClick={() => setChoice(index)}>{item.label}</button>
        ))}
      </div>
      <div
        className="cp-offcut-map"
        role="img"
        aria-label={piece.label + '排法，' + rows + ' 行 × ' + columns + ' 列'}
      >
        {Array.from({ length: count }, (_, index) => (
          <i key={index} style={{
            width: piece.width / spec.width * 100 + '%',
            height: piece.height / spec.height * 100 + '%',
            left: (index % columns) * (piece.width + spec.spacing) / spec.width * 100 + '%',
            top: Math.floor(index / columns) * (piece.height + spec.spacing) / spec.height * 100 + '%'
          }}><span>{index + 1}</span></i>
        ))}
      </div>
      <div className="cp-offcut-result" aria-live="polite">
        <strong>{count} <small>{spec.unitLabel}{piece.label}</small></strong>
        <span>{sceneId === 'roll-slitting' ? `${piece.width} mm 幅宽 / 卷` : `${piece.width} × ${piece.height} mm / ${spec.unitLabel}`}</span>
      </div>
      {spec.caseLink && (
        <a className="cp-slit-case-link" href={spec.caseLink.href} style={{ marginTop: 10 }}>
          {spec.caseLink.label} <span aria-hidden="true">↗</span>
        </a>
      )}
    </section>
  );
}
