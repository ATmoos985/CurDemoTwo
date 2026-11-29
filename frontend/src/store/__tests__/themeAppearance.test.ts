import { describe, expect, it } from 'vitest';
import {
  DEFAULT_APPEARANCE,
  THEME_PRESETS,
  applyAppearanceToDocument,
  calcContrastRatio,
  evaluateContrast,
  exportAppearanceJson,
  parseAppearanceJson
} from '../themeAppearance';

describe('themeAppearance 主题底座与 Theme Studio 调试纯函数', () => {
  it('默认外观保持现有经典简约冷白与 #5b61f6 强调色且 6 套预设完整', () => {
    expect(DEFAULT_APPEARANCE).toEqual({
      mode: 'light',
      preset: 'classic',
      customAccentHex: null,
      surfaceContrast: 'normal',
      radiusPreset: 'balanced',
      density: 'standard',
      motionScale: 1
    });
    expect(THEME_PRESETS).toHaveLength(6);
    expect(THEME_PRESETS[0].id).toBe('classic');
    expect(THEME_PRESETS[0].defaultAccentHex).toBe('#5b61f6');
  });

  it('准确计算 WCAG 对比度与评级', () => {
    const blackOnWhite = calcContrastRatio('#000000', '#ffffff');
    expect(blackOnWhite).toBeGreaterThan(20);
    expect(evaluateContrast('#000000', '#ffffff').grade).toBe('AAA');

    const lowContrast = evaluateContrast('#cbd5e1', '#ffffff');
    expect(lowContrast.passesAA).toBe(false);
    expect(lowContrast.grade).toBe('偏低');
  });

  it('支持外观 JSON 导出、合法导入与非法十六进制颜色拦截', () => {
    const raw = exportAppearanceJson({
      ...DEFAULT_APPEARANCE,
      preset: 'cobalt',
      customAccentHex: '#0ea5e9',
      surfaceContrast: 'high',
      radiusPreset: 'sharp',
      density: 'compact',
      motionScale: 0.6
    });
    const parsed = parseAppearanceJson(raw);
    expect(parsed.ok).toBe(true);
    if (parsed.ok) {
      expect(parsed.config.preset).toBe('cobalt');
      expect(parsed.config.customAccentHex).toBe('#0ea5e9');
      expect(parsed.config.motionScale).toBe(0.6);
    }

    const badHex = parseAppearanceJson('{"customAccentHex":"#xyz"}');
    expect(badHex.ok).toBe(false);

    const emptyRes = parseAppearanceJson('   ');
    expect(emptyRes.ok).toBe(false);
  });

  it('在仅模拟 dataset 的测试 DOM 环境下安全应用主题属性而不崩溃', () => {
    const prevDoc = globalThis.document;
    const dataset: Record<string, string> = {};
    const styleProps: Record<string, string> = {};
    (globalThis as unknown as { document: unknown }).document = {
      documentElement: {
        dataset,
        style: {
          setProperty: (k: string, v: string) => {
            styleProps[k] = v;
          },
          removeProperty: (k: string) => {
            delete styleProps[k];
          }
        }
      }
    };
    try {
      const effective = applyAppearanceToDocument(
        {
          ...DEFAULT_APPEARANCE,
          mode: 'dark',
          preset: 'midnight',
          customAccentHex: '#0284c7',
          motionScale: 0
        },
        'blue'
      );
      expect(effective).toBe('dark');
      expect(dataset.theme).toBe('dark');
      expect(dataset.themePreset).toBe('midnight');
      expect(dataset.motion).toBe('off');
      expect(dataset.customAccent).toBe('1');
      expect(styleProps['--cp-accent']).toBe('#0284c7');
      expect(styleProps['--cp-motion-scale']).toBe('0');
    } finally {
      (globalThis as unknown as { document: unknown }).document = prevDoc;
    }
  });
});
