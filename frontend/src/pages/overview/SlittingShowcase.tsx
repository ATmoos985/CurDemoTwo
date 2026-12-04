import React, { useEffect, useState } from 'react';
import { LINEAR_SCENARIOS } from '../../lib/domain/linear-scenarios.js';
import { DEFAULT_SLITTING, spareWidth } from '../../lib/model/slitting.js';
import type { OverviewSceneId } from '../../store/overviewSceneSettings';
import { SlittingStripBar } from '../workbench/SlittingStripBar';
import './overview-slitting.css';

interface KnifeGroupDef {
  label: string;
  stations: { widthMm: number; countPerRepetition: number }[];
}

interface SlittingSceneConfig {
  heading: string;
  summary: string;
  barTitle: string;
  switchAria: string;
  widthUnitTitle: string;
  motherWidth: number;
  leftTrim: number;
  rightTrim: number;
  minWidthMm: number;
  maxWidthMm: number;
  materialNote: string;
  knifeGroups: KnifeGroupDef[];
  caseHref: string;
  caseLabel: string;
}

const curtainInput = LINEAR_SCENARIOS.curtain.input;
const filmInput = LINEAR_SCENARIOS.film.input;

const SLITTING_CONFIGS: Record<OverviewSceneId, SlittingSceneConfig> = {
  textile: {
    heading: '一维搭切',
    summary: '同卷长、同表面处理的帘布可以搭切。换一组刀，看母卷还剩多少幅宽。',
    barTitle: '单车刀组示意',
    switchAria: '切换搭切刀组',
    widthUnitTitle: '母卷幅宽',
    motherWidth: curtainInput.motherWidth,
    leftTrim: curtainInput.leftTrim,
    rightTrim: curtainInput.rightTrim,
    minWidthMm: 540,
    maxWidthMm: 1500,
    materialNote: `${curtainInput.orderItems[0].surfaceTreatment}帘布 · 子卷长 ${curtainInput.orderItems[0].length} m`,
    knifeGroups: [
      { label: '两条搭切', stations: [{ widthMm: 1500, countPerRepetition: 1 }, { widthMm: 1200, countPerRepetition: 1 }] },
      { label: '四条搭切', stations: [{ widthMm: 900, countPerRepetition: 1 }, { widthMm: 780, countPerRepetition: 1 }, { widthMm: 540, countPerRepetition: 2 }] }
    ],
    caseHref: '#/showcase/curtain',
    caseLabel: '打开一维算例'
  },
  'sheet-metal': {
    heading: '共边直切与留边',
    summary: '冷轧/不锈钢整板左右各留 5 mm 夹持边，机箱面板共边直切减少穿孔与板边余料。',
    barTitle: '板宽共边组合',
    switchAria: '切换钢板共边组合',
    widthUnitTitle: '钢板幅宽',
    motherWidth: 1500,
    leftTrim: 5,
    rightTrim: 5,
    minWidthMm: 140,
    maxWidthMm: 680,
    materialNote: '1500 × 3000 mm 不锈钢整板 · 共边切割激励 2.5',
    knifeGroups: [
      { label: '门板组合', stations: [{ widthMm: 680, countPerRepetition: 1 }, { widthMm: 540, countPerRepetition: 1 }, { widthMm: 220, countPerRepetition: 1 }] },
      { label: '侧板密排', stations: [{ widthMm: 460, countPerRepetition: 2 }, { widthMm: 360, countPerRepetition: 1 }, { widthMm: 140, countPerRepetition: 1 }] }
    ],
    caseHref: '#/showcase/SHEET_METAL_COEDGE',
    caseLabel: '打开共边算例'
  },
  'roll-slitting': {
    heading: '光学膜母卷搭切',
    summary: '4600 mm 光学膜母卷扣除左右 100 mm 固定切边，把不同客户条宽组合压满可用幅宽。',
    barTitle: '单车刀组示意',
    switchAria: '切换光学膜搭切刀组',
    widthUnitTitle: '母卷幅宽',
    motherWidth: filmInput.motherWidth,
    leftTrim: filmInput.leftTrim,
    rightTrim: filmInput.rightTrim,
    minWidthMm: 780,
    maxWidthMm: 1630,
    materialNote: `${filmInput.orderItems[0].surfaceTreatment}光学膜 · 子卷长 ${filmInput.orderItems[0].length} m`,
    knifeGroups: [
      { label: '三刀满幅', stations: [{ widthMm: 1630, countPerRepetition: 1 }, { widthMm: 1520, countPerRepetition: 1 }, { widthMm: 1250, countPerRepetition: 1 }] },
      { label: '四刀混搭', stations: [{ widthMm: 1380, countPerRepetition: 1 }, { widthMm: 1120, countPerRepetition: 1 }, { widthMm: 1050, countPerRepetition: 1 }, { widthMm: 840, countPerRepetition: 1 }] }
    ],
    caseHref: '#/showcase/film',
    caseLabel: '打开光学膜算例'
  }
};

export function SlittingShowcase({ sceneId = 'textile' }: { sceneId?: OverviewSceneId }) {
  const [groupIndex, setGroupIndex] = useState(0);
  useEffect(() => { setGroupIndex(0); }, [sceneId]);

  const cfg = SLITTING_CONFIGS[sceneId];
  const safeIdx = Math.min(groupIndex, cfg.knifeGroups.length - 1);
  const { stations } = cfg.knifeGroups[safeIdx];
  const trimSettings = { ...DEFAULT_SLITTING, leftTrim: cfg.leftTrim, rightTrim: cfg.rightTrim };
  const usedWidth = stations.reduce((sum, station) => sum + station.widthMm * station.countPerRepetition, 0);
  const remaining = spareWidth({ patternWidthMm: usedWidth }, cfg.motherWidth, trimSettings);
  let offset = cfg.leftTrim;
  const cutPositions = stations.flatMap(station => Array.from({ length: station.countPerRepetition }, () => {
    offset += station.widthMm;
    return offset;
  }));

  return (
    <section className="cp-workshop cp-slitting" id="cp-slitting" tabIndex={-1} aria-labelledby="cp-slitting-title">
      <header className="cp-workshop-heading"><h2 id="cp-slitting-title">{cfg.heading}</h2></header>
      <div className="cp-workshop-bench">
        <div className="cp-workshop-caption">
          <p>{cfg.summary}</p>
        </div>

        <figure className="cp-workshop-frame cp-slit-frame">
          <figcaption className="cp-workshop-bar">
            <strong>{cfg.barTitle}</strong>
            <div className="cp-workshop-switch" role="group" aria-label={cfg.switchAria}>
              {cfg.knifeGroups.map((group, index) => (
                <button key={group.label} type="button" aria-pressed={safeIdx === index} onClick={() => setGroupIndex(index)}>{group.label}</button>
              ))}
            </div>
          </figcaption>
          <div className="cp-slit-drawing">
            <div className="cp-slit-dimension"><span>{cfg.widthUnitTitle} <b>{cfg.motherWidth}</b> mm</span></div>
            <div className="cp-slit-roll" aria-hidden="true" />
            <div key={`${sceneId}-${safeIdx}`} className="cp-slit-strips" role="img"
              aria-label={`条宽（毫米）：${stations.map(s => `${s.widthMm} × ${s.countPerRepetition}`).join('，')}`}>
              <SlittingStripBar motherWidthMm={cfg.motherWidth} leftTrimMm={cfg.leftTrim} rightTrimMm={cfg.rightTrim}
                stations={stations} minWidthMm={cfg.minWidthMm} maxWidthMm={cfg.maxWidthMm} />
            </div>
            <div className="cp-slit-material">{cfg.materialNote}</div>
          </div>
          <dl className="cp-slit-readout" aria-live="polite" aria-atomic="true">
            <div><dt>条宽合计</dt><dd>{usedWidth} <small>mm</small></dd></div>
            <div><dt>左 / 右切边</dt><dd>{cfg.leftTrim} / {cfg.rightTrim} <small>mm</small></dd></div>
            <div><dt>净余宽</dt><dd>{remaining} <small>mm</small></dd></div>
          </dl>
        </figure>
        <p className="cp-knife-positions"><span>刀位距左边缘（mm）</span>
          <strong>{[cfg.leftTrim, ...cutPositions].join(' · ')}</strong></p>
        <a className="cp-slit-case-link" href={cfg.caseHref}>{cfg.caseLabel} <span aria-hidden="true">↗</span></a>
      </div>
    </section>
  );
}
