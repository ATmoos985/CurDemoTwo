import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import {
  CONSTRAINT_PACKS,
  INDUSTRIES,
  SHEET_METAL,
  buildConstraintPackPayload,
  getConstraintPackDescriptors,
  resetConstraintPackCatalog,
  summarizeConstraintPackPrimitives,
  syncConstraintPackCatalog
} from '../industry-profiles.js';
import {
  buildSafeNestingRequest2D,
  extractPartRule,
  formatPartRuleTags
} from '../nesting-request-adapter.js';
import { SettingsEnginesTab } from '../../../components/settings/SettingsEnginesTab';
import { DEFAULT_STUDIO_SETTINGS } from '../../../store/studioSettings';

describe('行业契约包深度原语与适配器透传', () => {
  it('CONSTRAINT_PACKS 4 套契约包与后端 ConstraintPack 14 字段 100% 同构', () => {
    expect(CONSTRAINT_PACKS.curtain).toEqual({
      packId: 'curtain',
      name: '窗帘 · 家纺',
      trimLeftMm: 20,
      trimRightMm: 20,
      trimTopMm: 0,
      trimBottomMm: 0,
      commonEdgeBonus: 0,
      stagnationMs: 1500,
      kitBindingEnabled: false,
      leadInMm: 0,
      thermalSpreadRadiusMm: 0,
      enforceWoodGrain: false,
      edgeBandingAllowanceMm: 0,
      microJointMinEdgeMm: 0
    });
    expect(CONSTRAINT_PACKS.board).toEqual({
      packId: 'board',
      name: '板材开料',
      trimLeftMm: 10,
      trimRightMm: 10,
      trimTopMm: 10,
      trimBottomMm: 10,
      commonEdgeBonus: 1.0,
      stagnationMs: 1200,
      kitBindingEnabled: true,
      leadInMm: 0,
      thermalSpreadRadiusMm: 0,
      enforceWoodGrain: true,
      edgeBandingAllowanceMm: 1.0,
      microJointMinEdgeMm: 0
    });
    expect(CONSTRAINT_PACKS.garment).toEqual({
      packId: 'garment',
      name: '服装唛架',
      trimLeftMm: 15,
      trimRightMm: 15,
      trimTopMm: 0,
      trimBottomMm: 0,
      commonEdgeBonus: 0,
      stagnationMs: 2000,
      kitBindingEnabled: true,
      leadInMm: 0,
      thermalSpreadRadiusMm: 0,
      enforceWoodGrain: false,
      edgeBandingAllowanceMm: 0,
      microJointMinEdgeMm: 0
    });
    expect(CONSTRAINT_PACKS['sheet-metal']).toEqual({
      packId: 'sheet-metal',
      name: '钣金激光',
      trimLeftMm: 5,
      trimRightMm: 5,
      trimTopMm: 5,
      trimBottomMm: 5,
      commonEdgeBonus: 2.5,
      stagnationMs: 1500,
      kitBindingEnabled: false,
      leadInMm: 3.0,
      thermalSpreadRadiusMm: 40.0,
      enforceWoodGrain: false,
      edgeBandingAllowanceMm: 0,
      microJointMinEdgeMm: 0
    });
  });

  it('syncConstraintPackCatalog 支持动态同步与离线兜底重置', () => {
    try {
      expect(getConstraintPackDescriptors()).toHaveLength(4);
      syncConstraintPackCatalog([
        {
          packId: 'sheet-metal',
          name: '钣金激光-云端',
          description: '动态同步描述',
          supportedModes: ['CONTOUR'],
          pack: { ...CONSTRAINT_PACKS['sheet-metal'], microJointMinEdgeMm: 80 }
        }
      ]);
      expect(getConstraintPackDescriptors()).toHaveLength(1);
      expect(CONSTRAINT_PACKS['sheet-metal'].microJointMinEdgeMm).toBe(0);
      expect(buildConstraintPackPayload('sheet-metal')?.microJointMinEdgeMm).toBe(80);
    } finally {
      resetConstraintPackCatalog();
    }
    expect(getConstraintPackDescriptors()).toHaveLength(4);
    expect(buildConstraintPackPayload('sheet-metal')?.microJointMinEdgeMm).toBe(0);
  });

  it('buildConstraintPackPayload 正确规范化标准包、自定义早停与全量 12 原语覆写', () => {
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
      edgeBandingAllowanceMm: 0,
      microJointMinEdgeMm: 0
    });

    expect(
      buildConstraintPackPayload('none', { trimLeftMm: 12.5, microJointMinEdgeMm: 45, kitBindingEnabled: true })
    ).toMatchObject({
      packId: 'custom',
      trimLeftMm: 12.5,
      microJointMinEdgeMm: 45,
      kitBindingEnabled: true
    });

    const sheet = buildConstraintPackPayload('sheet-metal', {
      stagnationMs: 1600,
      microJointMinEdgeMm: 60.5
    });
    expect(sheet).toMatchObject({
      packId: 'sheet-metal',
      stagnationMs: 1600,
      leadInMm: 3,
      thermalSpreadRadiusMm: 40,
      microJointMinEdgeMm: 60.5,
      enforceWoodGrain: false,
      edgeBandingAllowanceMm: 0
    });

    const board = buildConstraintPackPayload('board', { enforceWoodGrain: false });
    expect(board).toMatchObject({
      packId: 'board',
      stagnationMs: 1200,
      commonEdgeBonus: 1,
      kitBindingEnabled: true,
      enforceWoodGrain: false,
      edgeBandingAllowanceMm: 1,
      microJointMinEdgeMm: 0
    });
  });

  it('INDUSTRIES 更新窗帘/服装/板材就绪状态，SHEET_METAL 体现激光原语', () => {
    const sheetRuleNames = SHEET_METAL.rules.map((r) => r.name);
    expect(sheetRuleNames).toContain('激光引入线补偿');
    expect(sheetRuleNames).toContain('热影响区分散');
    expect(SHEET_METAL.rules.find((r) => r.name === '激光引入线补偿')?.status).toBe('ready');
    expect(SHEET_METAL.rules.find((r) => r.name === '热影响区分散')?.status).toBe('ready');

    const curtainIndustry = INDUSTRIES.find((i) => i.id === 'curtain')!;
    expect(curtainIndustry.rules.find((r) => r.name.includes('对花'))?.status).toBe('ready');
    expect(curtainIndustry.rules.find((r) => r.name.includes('布边'))?.status).toBe('ready');

    const garmentIndustry = INDUSTRIES.find((i) => i.id === 'garment')!;
    expect(garmentIndustry.rules.find((r) => r.name === '轮廓排料')?.status).toBe('ready');
    expect(garmentIndustry.rules.find((r) => r.name === '布纹方向')?.status).toBe('ready');
    expect(garmentIndustry.rules.find((r) => r.name === '多材料 / 多床联合优化')?.status).toBe('ready');

    const boardIndustry = INDUSTRIES.find((i) => i.id === 'board')!;
    expect(boardIndustry.rules.find((r) => r.name.includes('顺纹锁角'))?.status).toBe('ready');
    expect(boardIndustry.rules.find((r) => r.name === '封边留量')?.status).toBe('ready');
    expect(boardIndustry.rules.find((r) => r.name.includes('多板联合排料'))?.status).toBe('ready');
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
      edgeBandingAllowanceMm: 1,
      microJointMinEdgeMm: 0
    });
  });

  it('buildSafeNestingRequest2D 透传 fabricCraftRule、defectGrading 与全量 constraintPackOverrides', () => {
    const built = buildSafeNestingRequest2D({
      strategy: { id: 'PS_ROT', enginePref: 'auto', timeLimit: 5, shorten: false },
      scenario: 'FIXED_BED',
      widthMm: 2800,
      lengthMm: 4000,
      defects: [
        { id: 1, x: 300, y: 500, w: 40, h: 40, margin: 10 },
        { id: 2, x: 800, y: 900, w: 30, h: 30, margin: 10, severity: 1, avoidanceStrategy: 'ALLOW_AUXILIARY' }
      ],
      settings: {
        ...DEFAULT_STUDIO_SETTINGS,
        constraintPackId: 'curtain',
        constraintPackOverrides: { microJointMinEdgeMm: 45, trimLeftMm: 25 },
        fabricCraftRule: {
          enabled: true,
          leftSelvedgeMm: 20,
          rightSelvedgeMm: 20,
          allowAuxiliaryInSelvedge: true,
          repeatYMm: 640,
          phaseYMm: 120,
          repeatXMm: 0,
          phaseXMm: 0
        },
        defectGrading: {
          enabled: true,
          defaultSeverity: 2,
          defaultAvoidancePolicy: 'PENETRABLE'
        }
      },
      demands: [
        {
          id: 1,
          name: '主帘',
          width: 1200,
          length: 2200,
          quantity: 1,
          allowRotation: false,
          role: 'MAIN',
          patternMatch: true
        }
      ]
    });

    expect(built.error).toBeNull();
    const prob = built.request!.problem;
    expect(prob.constraintPack).toMatchObject({
      packId: 'curtain',
      trimLeftMm: 25,
      trimRightMm: 20,
      microJointMinEdgeMm: 45
    });
    expect(prob.material.fabricRule).toEqual({
      leftSelvedgeMm: 20,
      rightSelvedgeMm: 20,
      allowAuxiliaryInSelvedge: true,
      repeatYMm: 640,
      phaseYMm: 120
    });
    expect(prob.material.exclusions[0]).toMatchObject({
      severity: 2,
      avoidancePolicy: 'PENETRABLE'
    });
    expect(prob.material.exclusions[1]).toMatchObject({
      severity: 1,
      avoidancePolicy: 'ALLOW_AUXILIARY'
    });
    expect(prob.parts[0].rule).toEqual({ role: 'MAIN', patternMatch: true });
    expect(extractPartRule({ role: 'AUXILIARY', kitGroupId: 'K1', kitRatio: 2 })).toEqual({
      role: 'AUXILIARY',
      kitGroupId: 'K1',
      kitRatio: 2
    });
    expect(formatPartRuleTags({ role: 'AUXILIARY', patternMatch: true, grainLocked: true, edgeBandingMm: 1.5 })).toEqual([
      '辅片',
      '对花',
      '顺纹0°',
      '封边1.5mm'
    ]);
  });

  it('buildSafeNestingRequest2D 在 rectProcessMode=ORTHOGONAL 时输出非通切正交契约并原生透传 pieceGap', () => {
    const built = buildSafeNestingRequest2D({
      strategy: { id: 'PS_ROT', enginePref: 'auto', timeLimit: 5 },
      widthMm: 1000,
      lengthMm: 1000,
      pieceGapMm: 4,
      settings: { rectProcessMode: 'ORTHOGONAL', timeLimitSeconds: 5 },
      demands: [
        { id: 1, name: 'Wing', width: 600, length: 400, quantity: 4, allowRotation: true },
        { id: 2, name: 'Core', width: 200, length: 200, quantity: 1, allowRotation: false }
      ]
    });
    expect(built.error).toBeNull();
    expect(built.rectGapPadding).toBe(0);
    expect(built.request!.problem.process.mode).toBe('ORTHOGONAL');
    expect(built.request!.problem.process.firstStageOrientation).toBe('none');
    expect(built.request!.problem.process.pieceGap).toBe(4);
    expect(built.request!.problem.engine).toBe('auto');
  });

  it('summarizeConstraintPackPrimitives 与 SettingsEnginesTab 正确展示当前契约包深度原语摘要', () => {
    expect(summarizeConstraintPackPrimitives('curtain')).toEqual(['左右布边 20mm']);
    expect(summarizeConstraintPackPrimitives('board')).toEqual([
      '顺纹锁角',
      '封边 1mm',
      '四边留边 10mm',
      '成套齐套绑定',
      '共边激励 1'
    ]);
    expect(summarizeConstraintPackPrimitives('sheet-metal')).toEqual([
      '激光引入线 3mm',
      '热分散半径 40mm',
      '四边留边 5mm',
      '共边激励 2.5'
    ]);
    expect(
      summarizeConstraintPackPrimitives({
        ...CONSTRAINT_PACKS['sheet-metal'],
        microJointMinEdgeMm: 50
      })
    ).toContain('微连接最小边 50mm');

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
