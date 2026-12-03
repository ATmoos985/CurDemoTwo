import React, { useState } from 'react';
import './overview-workshop.css';

const pieces = [
  { label: '袋布', width: 160, height: 160 },
  { label: '绑带', width: 260, height: 45 }
];
const width = 600, height = 360, spacing = 5;

export function OffcutStudy() {
  const [choice, setChoice] = useState(0);
  const piece = pieces[choice];
  const columns = Math.floor((width + spacing) / (piece.width + spacing));
  const rows = Math.floor((height + spacing) / (piece.height + spacing));
  const count = rows * columns;
  return <section className="cp-workshop cp-offcut" aria-labelledby="cp-offcut-title">
    <header className="cp-workshop-heading"><h2 id="cp-offcut-title">余料试排</h2></header>
    <p>在一块 600 × 360 mm 的矩形余布上试排小件，片间留 5 mm。</p>
    <div className="cp-workshop-switch" role="group" aria-label="选择余料裁片">
      {pieces.map((item, index) => <button type="button" key={item.label} aria-pressed={choice === index}
        onClick={() => setChoice(index)}>{item.label}</button>)}
    </div>
    <div className="cp-offcut-map" role="img" aria-label={piece.label + '排法，' + rows + ' 行 × ' + columns + ' 列'}>
      {Array.from({ length: count }, (_, index) => <i key={index} style={{
        width: piece.width / width * 100 + '%', height: piece.height / height * 100 + '%',
        left: (index % columns) * (piece.width + spacing) / width * 100 + '%',
        top: Math.floor(index / columns) * (piece.height + spacing) / height * 100 + '%'
      }}><span>{index + 1}</span></i>)}
    </div>
    <div className="cp-offcut-result" aria-live="polite"><strong>{count} <small>片{piece.label}</small></strong>
      <span>{piece.width} × {piece.height} mm / 片</span></div>
  </section>;
}
