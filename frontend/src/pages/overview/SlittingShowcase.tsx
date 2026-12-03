import React, { useState } from 'react';
import { LINEAR_SCENARIOS } from '../../lib/domain/linear-scenarios.js';
import { DEFAULT_SLITTING, spareWidth } from '../../lib/model/slitting.js';
import { SlittingStripBar } from '../workbench/SlittingStripBar';
import './overview-slitting.css';

const { motherWidth, leftTrim, rightTrim, orderItems } = LINEAR_SCENARIOS.curtain.input;
const trimSettings = { ...DEFAULT_SLITTING, leftTrim, rightTrim };
// Two feasible single-car arrangements from the curtain sandbox order widths.
const knifeGroups = [
  { label: '两条搭切', stations: [{ widthMm: 1500, countPerRepetition: 1 }, { widthMm: 1200, countPerRepetition: 1 }] },
  { label: '四条搭切', stations: [{ widthMm: 900, countPerRepetition: 1 }, { widthMm: 780, countPerRepetition: 1 }, { widthMm: 540, countPerRepetition: 2 }] }
];

export function SlittingShowcase() {
  const [groupIndex, setGroupIndex] = useState(0);
  const { stations } = knifeGroups[groupIndex];
  const usedWidth = stations.reduce((sum, station) => sum + station.widthMm * station.countPerRepetition, 0);
  const remaining = spareWidth({ patternWidthMm: usedWidth }, motherWidth, trimSettings);
  let offset = leftTrim;
  const cutPositions = stations.flatMap(station => Array.from({ length: station.countPerRepetition }, () => {
    offset += station.widthMm;
    return offset;
  }));

  return (
    <section className="cp-workshop cp-slitting" id="cp-slitting" tabIndex={-1} aria-labelledby="cp-slitting-title">
      <header className="cp-workshop-heading"><h2 id="cp-slitting-title">一维搭切</h2></header>
      <div className="cp-workshop-bench">
        <div className="cp-workshop-caption">
          <p>同卷长、同表面处理的帘布可以搭切。换一组刀，看母卷还剩多少幅宽。</p>
        </div>

        <figure className="cp-workshop-frame cp-slit-frame">
          <figcaption className="cp-workshop-bar">
            <strong>单车刀组示意</strong>
            <div className="cp-workshop-switch" role="group" aria-label="切换搭切刀组">
              {knifeGroups.map((group, index) => (
                <button key={group.label} type="button" aria-pressed={groupIndex === index} onClick={() => setGroupIndex(index)}>{group.label}</button>
              ))}
            </div>
          </figcaption>
          <div className="cp-slit-drawing">
            <div className="cp-slit-dimension"><span>母卷幅宽 <b>{motherWidth}</b> mm</span></div>
            <div className="cp-slit-roll" aria-hidden="true" />
            <div key={groupIndex} className="cp-slit-strips" role="img"
              aria-label={`条宽（毫米）：${stations.map(s => `${s.widthMm} × ${s.countPerRepetition}`).join('，')}`}>
              <SlittingStripBar motherWidthMm={motherWidth} leftTrimMm={leftTrim} rightTrimMm={rightTrim}
                stations={stations} minWidthMm={540} maxWidthMm={1500} />
            </div>
            <div className="cp-slit-material">{orderItems[0].surfaceTreatment}帘布 · 子卷长 {orderItems[0].length} m</div>
          </div>
          <dl className="cp-slit-readout" aria-live="polite" aria-atomic="true">
            <div><dt>条宽合计</dt><dd>{usedWidth} <small>mm</small></dd></div>
            <div><dt>左 / 右切边</dt><dd>{leftTrim} / {rightTrim} <small>mm</small></dd></div>
            <div><dt>净余宽</dt><dd>{remaining} <small>mm</small></dd></div>
          </dl>
        </figure>
        <p className="cp-knife-positions"><span>刀位距左边缘（mm）</span>
          <strong>{[leftTrim, ...cutPositions].join(' · ')}</strong></p>
        <a className="cp-slit-case-link" href="#/showcase/curtain">打开一维算例 <span aria-hidden="true">↗</span></a>
      </div>
    </section>
  );
}
