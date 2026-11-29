import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import {
  CONSTRAINT_PACKS,
  INDUSTRIES,
  SHEET_METAL,
  buildConstraintPackPayload,
  summarizeConstraintPackPrimitives
} from '../industry-profiles.js';
import { buildSafeNestingRequest2D } from '../nesting-request-adapter.js';
import { SettingsEnginesTab } from '../../../components/settings/SettingsEnginesTab';
import { DEFAULT_STUDIO_SETTINGS } from '../../../store/studioSettings';

describe('行业契约包深度原语与适配器透传', () => {
  it('CONSTRAINT_PACKS 4 套契约包具备与后端 ConstraintPack 同构的深度原语字段', () => {
    expect(CONSTRAINT_PACKS.curtain).toMatchObject({
      packId: 'curtain',
      trimLeftMm: 20,
      trimRightMm: 20,
      leadInMm: 0,
      thermalSpreadRadiusMm: 0,
      enforceWoodGrain: false,
      edgeBandingAllowanceMm: 0
    });
    expect(CONSTRAINT_PACKS.board).toMatchObject({
      packId: 'board',
      trimLeftMm: 10,
      trimRightMm: 10,
      trimTopMm: 10,
      trimBottomMm: 10,
      leadInMm: 0,
      thermalSpreadRadiusMm: 0,
      enforceWoodGrain: true,
      edgeBandingAllowanceMm: 1.0
    });
    expect(CONSTRAINT_PACKS.garment).toMatchObject({
      packId: 'garment',
      kitBindingEnabled: true,
      leadInMm: 0,
      thermalSpreadRadiusMm: 0,
      enforceWoodGrain: false,
      edgeBandingAllowanceMm: 0
    });
    expect(CONSTRAINT_PACKS['sheet-metal']).toMatchObject({
      packId: 'sheet-metal',
      leadInMm: 3.0,
      thermalSpreadRadiusMm: 40.0,
      enforceWoodGrain: false,
      edgeBandingAllowanceMm: 0
    });
  });

  it('buildConstraintPackPayload 正确规范化标准包与自定义早停策略', () => {
    expect(buildConstraintPackPayload('none')).toBeNull();

    expect(buildConstraintPackPayload('none', { stagnationMs: 2500 })).toEqual({
      packId: 'custom',
      name: '自定义早停策略',
      trimLeftMm: 0,
      trimRightMm: 0,
      trimTopMm: 0,
      trimBottomMm: 0,
      commonEdgeBonus: 0,
      stagnationMs: 2500,
      kitBindingEnabled: false,
      leadInMm: 0,
      thermalSpreadRadiusMm: 0,
      enforceWoodGrain: false,
      edgeBandingAllowanceMm: 0
    });

    const sheet = buildConstraintPackPayload('sheet-metal', { stagnationMs: 1600 });
    expect(sheet).toMatchObject({
      packId: 'sheet-metal',
      stagnationMs: 1600,
      leadInMm: 3,
      thermalSpreadRadiusMm: 40,
      enforceWoodGrain: false,
      edgeBandingAllowanceMm: 0
    });

    const board = buildConstraintPackPayload('board');
    expect(board).toMatchObject({
      packId: 'board',
      leadInMm: 0,
      thermalSpreadRadiusMm: 0,
      enforceWoodGrain: true,
      edgeBandingAllowanceMm: 1
    });
  });

  it('SHEET_METAL 与板材规则状态描述体现引入线/热分散与顺纹封边原语', () => {
    const sheetRuleNames = SHEET_METAL.rules.map((r) => r.name);
    expect(sheetRuleNames).toContain('激光引入线补偿');
    expect(sheetRuleNames).toContain('热影响区分散');
    expect(SHEET_METAL.rules.find((r) => r.name === '激光引入线补偿')?.status).toBe('ready');
    expect(SHEET_METAL.rules.find((r) => r.name === '热影响区分散')?.status).toBe('ready');

    const boardIndustry = INDUSTRIES.find((i) => i.id === 'board');
    expect(boardIndustry).toBeDefined();
    const boardGrainRule = boardIndustry!.rules.find((r) => r.name.includes('顺纹锁角'));
    const boardEdgeRule = boardIndustry!.rules.find((r) => r.name === '封边留量');
    expect(boardGrainRule?.status).toBe('ready');
    expect(boardEdgeRule?.status).toBe('ready');
    expect(boardEdgeRule?.value).toContain('1 mm');
  });

  it('buildSafeNestingRequest2D 透传裁片级 grainLocked 与 edgeBandingMm 到 Part.rule 并过滤非法值', () => {
    const built = buildSafeNestingRequest2D({
      strategy: { id: 'PS_ROT', enginePref: 'auto', timeLimit: 5, shorten: false },
      scenario: 'FIXED_BED',
      widthMm: 1220,
      lengthMm: 2440,
      settings: {
        ...DEFAULT_STUDIO_SETTINGS,
        constraintPackId: 'board',
        stagnationMs: 1800
      },
      demands: [
        {
          id: 1,
          name: '柜门主面板',
          width: 400,
          length: 800,
          quantity: 2,
          allowRotation: true,
          grainGroupId: 'G-OAK',
          kitGroupId: 'KIT-A',
          kitRatio: 2,
          grainLocked: true,
          edgeBandingMm: 1.5
        },
        {
          id: 2,
          name: '隔板',
          width: 350,
          length: 600,
          quantity: 3,
          allowRotation: true,
          rule: { grainLocked: false, edgeBandingMm: 0 }
        },
        {
          id: 3,
          name: '非法封边测试件',
          width: 200,
          length: 300,
          quantity: 1,
          allowRotation: false,
          grainLocked: 'yes',
          edgeBandingMm: -2
        }
      ]
    });

    expect(built.error).toBeNull();
    const parts = built.request!.problem.parts;
    expect(parts[0].rule).toEqual({
      grainGroupId: 'G-OAK',
      kitGroupId: 'KIT-A',
      kitRatio: 2,
      grainLocked: true,
      edgeBandingMm: 1.5
    });
    expect(parts[1].rule).toEqual({
      grainLocked: false,
      edgeBandingMm: 0
    });
    expect(parts[2].rule).toBeUndefined();
    expect(built.request!.problem.constraintPack).toMatchObject({
      packId: 'board',
      enforceWoodGrain: true,
      edgeBandingAllowanceMm: 1
    });
  });

  it('summarizeConstraintPackPrimitives 与 SettingsEnginesTab 正确展示当前契约包深度原语摘要', () => {
    expect(summarizeConstraintPackPrimitives('curtain')).toEqual(['左右布边 20mm']);
    expect(summarizeConstraintPackPrimitives('board')).toEqual([
      '顺纹锁角',
      '封边 1mm',
      '四边留边 10mm',
      '共边激励 0.35'
    ]);
    expect(summarizeConstraintPackPrimitives('sheet-metal')).toEqual([
      '激光引入线 3mm',
      '热分散半径 40mm',
      '四边留边 5mm',
      '共边激励 0.85'
    ]);

    const renderPack = (constraintPackId: typeof DEFAULT_STUDIO_SETTINGS.constraintPackId) =>
      renderToStaticMarkup(
        React.createElement(SettingsEnginesTab, {
          panelRef: () => {},
          draft: { ...DEFAULT_STUDIO_SETTINGS, constraintPackId },
          patchDraft: () => {},
          cap: null,
          capLoading: false,
          capError: null,
          allEngines: [],
          onRefreshStatus: () => {},
          onToggleStrategy: () => {}
        })
      );

    const boardHtml = renderPack('board');
    expect(boardHtml).toContain('顺纹锁角');
    expect(boardHtml).toContain('封边 1mm');

    const sheetHtml = renderPack('sheet-metal');
    expect(sheetHtml).toContain('激光引入线 3mm');
    expect(sheetHtml).toContain('热分散半径 40mm');

    const curtainHtml = renderPack('curtain');
    expect(curtainHtml).toContain('左右布边 20mm');

    const noneHtml = renderPack('none');
    expect(noneHtml).toContain('当前未启用');
  });
});
