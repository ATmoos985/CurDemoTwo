import { describe, expect, it } from 'vitest';
import {
  DEFAULT_ENABLED_STRATEGIES,
  STRATEGIES_2D
} from '../workbenchTypes';
import { WORKBENCH_STRATEGIES_2D } from '../../../store/studioSettings';
import { buildSafeNestingRequest2D } from '../../../lib/domain/nesting-request-adapter.js';
import { formatEngineDisplayName } from '../../../components/settings/settingsMeta';
import { formatSlittingEngineShortLabel } from '../slittingBatchRegUtils';

describe('工作台默认 2 路策略路由与引擎显示名同步', () => {
  it('STRATEGIES_2D 与 WORKBENCH_STRATEGIES_2D 保持语义和标签对齐，且默认策略收口为 2 路主策略', () => {
    expect(STRATEGIES_2D.map((s) => ({ id: s.id, name: s.name, badge: s.badge, shortTag: s.shortTag }))).toEqual(
      WORKBENCH_STRATEGIES_2D
    );
    expect(DEFAULT_ENABLED_STRATEGIES).toEqual(['PS_FIXED', 'PS_ROT']);

    const defaultDefs = STRATEGIES_2D.filter((s) => DEFAULT_ENABLED_STRATEGIES.includes(s.id));
    expect(defaultDefs).toHaveLength(2);
    expect(defaultDefs.map((s) => s.id)).toEqual(['PS_FIXED', 'PS_ROT']);
    for (const def of defaultDefs) {
      expect(def.enginePref).toBe('auto');
      expect(def.enginePref).not.toBe('deepnest');
    }
    expect(STRATEGIES_2D.find((s) => s.id === 'DN_GA')?.enginePref).toBe('auto');
    expect(STRATEGIES_2D.find((s) => s.id === 'DN_FIXED')?.enginePref).toBe('auto');
    expect(STRATEGIES_2D.find((s) => s.id === 'JAVA_FAST')?.enginePref).toBe('java');
  });

  it('CONTOUR 模式下默认 2 路策略各司其职且 JAVA_FAST 路由至 deepnest 异形兜底基线', () => {
    const demands = [
      {
        id: 1,
        name: '衣片',
        width: 240,
        length: 360,
        quantity: 2,
        allowRotation: false,
        allowHalfTurn: true,
        shape: {
          type: 'POLYGON',
          width: 240,
          height: 360,
          vertices: [
            { x: 0, y: 0 },
            { x: 240, y: 0 },
            { x: 220, y: 360 },
            { x: 0, y: 360 }
          ]
        }
      }
    ];

    const byId = Object.fromEntries(
      STRATEGIES_2D.map((strategy) => [
        strategy.id,
        buildSafeNestingRequest2D({
          strategy,
          scenario: 'SHORTEN_KIT',
          widthMm: 1500,
          lengthMm: 2000,
          demands
        })
      ])
    );

    expect(byId.PS_FIXED.request.problem.engine).toBe('auto');
    expect(byId.PS_FIXED.request.problem.parts[0].allowHalfTurn).toBeUndefined();
    expect(byId.PS_FIXED.request.strategy?.id).toBe('marker-shortening');

    expect(byId.PS_ROT.request.problem.engine).toBe('auto');
    expect(byId.PS_ROT.request.problem.parts[0].allowHalfTurn).toBe(true);
    expect(byId.PS_ROT.request.strategy?.id).toBe('marker-shortening');

    expect(byId.DN_GA.request.problem.engine).toBe('auto');
    expect(byId.DN_GA.request.problem.parts[0].allowHalfTurn).toBe(true);
    expect(byId.DN_GA.request.strategy).toBeUndefined();
    expect(byId.DN_GA.request.requireComplete).toBe(false);

    expect(byId.DN_FIXED.request.problem.engine).toBe('auto');
    expect(byId.DN_FIXED.request.problem.parts[0].allowHalfTurn).toBeUndefined();

    expect(byId.JAVA_FAST.request.problem.engine).toBe('deepnest');
    expect(byId.JAVA_FAST.request.strategy).toBeUndefined();
    expect(byId.JAVA_FAST.request.requireComplete).toBe(false);
  });

  it('ENGINE_DISPLAY_NAMES 完整映射 highs-1d 与全部主备引擎并对外展示 1D1.0 / 1D2.0', () => {
    expect(formatEngineDisplayName('ortools-1d')).toBe('1D1.0 一维分切搭切引擎');
    expect(formatEngineDisplayName('highs-1d')).toBe('1D2.0 一维分切搭切引擎');
    expect(formatEngineDisplayName('ortools-1d')).not.toMatch(/OR-Tools|HiGHS/i);
    expect(formatEngineDisplayName('highs-1d')).not.toMatch(/OR-Tools|HiGHS/i);
    expect(formatSlittingEngineShortLabel('ortools-1d')).toBe('1D1.0');
    expect(formatSlittingEngineShortLabel('highs-1d')).toBe('1D2.0');
    expect(formatEngineDisplayName('deepnest')).not.toBe('内置求解引擎');
    expect(formatEngineDisplayName('javaguillotine')).not.toBe('内置求解引擎');
    expect(formatEngineDisplayName('javairregular')).toBe('内置求解引擎');
    expect(formatEngineDisplayName('cutkernel-guillotine')).toContain('C++');
    expect(formatEngineDisplayName('cutkernel-irregular')).toContain('C++');
  });
});
