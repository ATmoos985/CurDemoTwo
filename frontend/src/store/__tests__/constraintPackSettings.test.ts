import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import {
  DEFAULT_DEFECT_GRADING_SETTINGS,
  DEFAULT_FABRIC_CRAFT_RULE,
  buildRecommendedCraftPatchForPack,
  buildResetPackOverridesPatch,
  createCustomConstraintPack,
  fetchAndSyncConstraintPacks,
  hasPackOverrides,
  loadConstraintPackSettings,
  normalizeConstraintPackId,
  persistConstraintPackSettings,
  resolveEffectiveConstraintPack,
  validateConstraintPackSettings
} from '../constraintPackSettings';
import { DEFAULT_STUDIO_SETTINGS } from '../studioSettings';
import { useStudioStore, type DemandFamilySummary } from '../useStudioStore';
import { countChangedFields } from '../../components/settings/settingsMeta';
import { SettingsConstraintPackSection } from '../../components/settings/SettingsConstraintPackSection';
import { WorkbenchConstraintPackBar } from '../../pages/workbench/WorkbenchConstraintPackBar';
import {
  CONSTRAINT_PACKS,
  getConstraintPackDescriptors,
  resetConstraintPackCatalog
} from '../../lib/domain/industry-profiles.js';

describe('constraintPackSettings 持久化、目录同步与 UI 联动', () => {
  it('resolveEffectiveConstraintPack、hasPackOverrides 与 buildResetPackOverridesPatch 行为一致', () => {
    expect(resolveEffectiveConstraintPack(DEFAULT_STUDIO_SETTINGS)).toBeNull();
    expect(hasPackOverrides(DEFAULT_STUDIO_SETTINGS)).toBe(false);

    const boardDefault = {
      ...DEFAULT_STUDIO_SETTINGS,
      constraintPackId: 'board' as const,
      stagnationMs: 1200
    };
    expect(hasPackOverrides(boardDefault)).toBe(false);
    expect(resolveEffectiveConstraintPack(boardDefault)).toMatchObject({
      packId: 'board',
      stagnationMs: 1200,
      enforceWoodGrain: true,
      edgeBandingAllowanceMm: 1
    });

    const boardOverridden = {
      ...boardDefault,
      constraintPackOverrides: {
        enforceWoodGrain: false,
        microJointMinEdgeMm: 35
      }
    };
    expect(hasPackOverrides(boardOverridden)).toBe(true);
    expect(resolveEffectiveConstraintPack(boardOverridden)).toMatchObject({
      packId: 'board',
      enforceWoodGrain: false,
      microJointMinEdgeMm: 35
    });

    const resetPatch = buildResetPackOverridesPatch('board');
    expect(resetPatch).toEqual({
      constraintPackId: 'board',
      constraintPackOverrides: {},
      stagnationMs: 1200
    });

    const recommendedCurtain = buildRecommendedCraftPatchForPack('curtain');
    expect(recommendedCurtain).toMatchObject({
      constraintPackId: 'curtain',
      stagnationMs: 1500,
      defectMarginMm: 20,
      defaultAllowRotation: false,
      defaultDirectionMode: 'FIXED'
    });
  });

  it('localStorage 读写、校验与 countChangedFields 深对比正确工作', () => {
    const storageMap = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => storageMap.get(k) ?? null,
      setItem: (k: string, v: string) => {
        storageMap.set(k, v);
      },
      removeItem: (k: string) => {
        storageMap.delete(k);
      },
      clear: () => storageMap.clear()
    });

    try {
      const saved = persistConstraintPackSettings({
        constraintPackId: 'curtain',
        stagnationMs: 1500,
        constraintPackOverrides: { trimLeftMm: 25.5, microJointMinEdgeMm: 10 },
        fabricCraftRule: {
          ...DEFAULT_FABRIC_CRAFT_RULE,
          enabled: true,
          leftSelvedgeMm: 20,
          rightSelvedgeMm: 20,
          allowAuxiliaryInSelvedge: true,
          repeatYMm: 640,
          phaseYMm: 120
        },
        defectGrading: {
          ...DEFAULT_DEFECT_GRADING_SETTINGS,
          enabled: true,
          defaultSeverity: 2,
          defaultAvoidancePolicy: 'ALLOW_AUXILIARY'
        }
      });

      expect(saved.constraintPackOverrides).toEqual({ trimLeftMm: 25.5, microJointMinEdgeMm: 10 });
      const loaded = loadConstraintPackSettings();
      expect(loaded).toEqual(saved);

      expect(
        validateConstraintPackSettings({
          ...loaded,
          constraintPackOverrides: { trimLeftMm: -1 }
        })
      ).toContain('左修边');
      expect(validateConstraintPackSettings(loaded)).toBeNull();

      const a = { ...DEFAULT_STUDIO_SETTINGS, constraintPackOverrides: {} };
      const b = { ...DEFAULT_STUDIO_SETTINGS, constraintPackOverrides: { trimLeftMm: undefined } };
      expect(countChangedFields(a, b)).toBe(0);

      const c = { ...DEFAULT_STUDIO_SETTINGS, fabricCraftRule: saved.fabricCraftRule };
      expect(countChangedFields(DEFAULT_STUDIO_SETTINGS, c)).toBe(1);
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('fetchAndSyncConstraintPacks 支持在线同步与离线回退', async () => {
    try {
      vi.stubGlobal(
        'fetch',
        vi.fn(async () => ({
          ok: true,
          status: 200,
          headers: new Headers({ 'content-type': 'application/json' }),
          json: async () => [
            {
              packId: 'curtain',
              name: '窗帘 · 云端版',
              description: '云端契约描述',
              supportedModes: ['GUILLOTINE'],
              pack: { ...CONSTRAINT_PACKS.curtain, trimLeftMm: 22 }
            }
          ]
        }))
      );
      const online = await fetchAndSyncConstraintPacks();
      expect(online.ok).toBe(true);
      expect(online.source).toBe('server');
      expect(getConstraintPackDescriptors()[0].pack.trimLeftMm).toBe(22);

      resetConstraintPackCatalog();
      vi.stubGlobal(
        'fetch',
        vi.fn(async () => {
          throw new Error('offline');
        })
      );
      const offline = await fetchAndSyncConstraintPacks();
      expect(offline.ok).toBe(false);
      expect(offline.source).toBe('fallback');
      expect(offline.descriptors).toHaveLength(4);
    } finally {
      resetConstraintPackCatalog();
      vi.unstubAllGlobals();
    }
  });

  it('SettingsConstraintPackSection、WorkbenchConstraintPackBar 与需求族加载单件 rule 完整链路', () => {
    const draft = {
      ...DEFAULT_STUDIO_SETTINGS,
      constraintPackId: 'curtain' as const,
      stagnationMs: 1500,
      constraintPackOverrides: { microJointMinEdgeMm: 30 },
      fabricCraftRule: { ...DEFAULT_FABRIC_CRAFT_RULE, enabled: true, repeatYMm: 640 },
      defectGrading: { ...DEFAULT_DEFECT_GRADING_SETTINGS, enabled: true, defaultSeverity: 1 as const }
    };
    const craftHtml = renderToStaticMarkup(
      React.createElement(SettingsConstraintPackSection, {
        draft,
        patchDraft: () => {},
        packCatalogSource: 'server'
      })
    );
    expect(craftHtml).toContain('行业场景契约包');
    expect(craftHtml).toContain('12 项契约包原语精调');
    expect(craftHtml).toContain('微连接最小边长');
    expect(craftHtml).toContain('窗帘对花、布边与疵点分级策略');
    expect(craftHtml).toContain('已自定义原语');

    const barHtml = renderToStaticMarkup(
      React.createElement(WorkbenchConstraintPackBar, {
        settings: draft,
        updateStudioSettings: () => {}
      })
    );
    expect(barHtml).toContain('精调原语');
    expect(barHtml).toContain('早停 1500ms');

    const famWithRules: DemandFamilySummary = {
      id: 'FAM-RULE-1',
      name: '窗帘高阶单',
      materialModel: 'CURTAIN-MAT',
      dimension: 'RECT_2D',
      revision: 1,
      orderedTotal: 4,
      plannedTotal: 0,
      completedTotal: 0,
      openTotal: 4,
      schemeCount: 0,
      status: 'OPEN',
      lines: [
        {
          id: 1,
          name: '对花主帘',
          width: 1200,
          length: 2600,
          orderedQty: 2,
          plannedQty: 0,
          completedQty: 0,
          openQty: 2,
          allowRotation: false,
          rule: {
            role: 'MAIN',
            patternMatch: true,
            kitGroupId: 'KIT-W1',
            kitRatio: 2,
            grainGroupId: 'G-UP',
            grainLocked: true,
            edgeBandingMm: 1.5
          }
        },
        {
          id: 2,
          name: '绑带辅片',
          width: 120,
          length: 600,
          orderedQty: 2,
          plannedQty: 0,
          completedQty: 0,
          openQty: 2,
          allowRotation: true,
          role: 'AUXILIARY'
        }
      ]
    };
    useStudioStore.getState().loadDemandFamilyIntoWorkbench(famWithRules);
    const items = useStudioStore.getState().activeDemands2D;
    expect(items).toHaveLength(2);
    expect(items[0]).toMatchObject({
      role: 'MAIN',
      patternMatch: true,
      kitGroupId: 'KIT-W1',
      kitRatio: 2,
      grainGroupId: 'G-UP',
      grainLocked: true,
      edgeBandingMm: 1.5
    });
    expect(items[1]).toMatchObject({ role: 'AUXILIARY' });
  });

  it('normalizeConstraintPackId 接受合法企业自定义标识并支持自定义包同步与渲染', async () => {
    expect(normalizeConstraintPackId('laser-custom-3mm')).toBe('laser-custom-3mm');
    expect(normalizeConstraintPackId('custom')).toBe('none');
    expect(normalizeConstraintPackId('BAD ID!')).toBe('none');

    const mockFetch = vi.fn().mockResolvedValue({
      ok: true,
      status: 201,
      json: async () => ({
        packId: 'laser-custom-3mm',
        name: '3mm激光专版',
        builtIn: false
      })
    });
    const created = await createCustomConstraintPack(
      {
        packId: 'laser-custom-3mm',
        name: '3mm激光专版',
        description: '测试自定义包',
        supportedModes: ['CONTOUR'],
        pack: { ...CONSTRAINT_PACKS['sheet-metal'], packId: 'laser-custom-3mm', name: '3mm激光专版' }
      },
      mockFetch as unknown as typeof fetch
    );
    expect(created.packId).toBe('laser-custom-3mm');
    expect(mockFetch).toHaveBeenCalledTimes(1);
    resetConstraintPackCatalog();
  });
});
