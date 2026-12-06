// @ts-ignore — frontend/tsconfig.json 未包含 @types/node
import { readdirSync, readFileSync } from 'node:fs';
// @ts-ignore — frontend/tsconfig.json 未包含 @types/node
import path from 'node:path';
// @ts-ignore — frontend/tsconfig.json 未包含 @types/node
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const THIS_DIR = path.dirname(fileURLToPath(import.meta.url));
const FRONTEND_SRC_DIR = path.resolve(THIS_DIR, '../..');

/**
 * 存量历史遗留白名单（M1 冻结，严禁新增；M3 清理 studio.css:645 后应归零）：
 * 仅允许 studio.css .wb-pin-bar 最多 1 处既有声明，其余任意 CSS 文件零容忍。
 */
const LEGACY_BACKDROP_FILTER_MAX_BY_FILE: Record<string, number> = {
  'styles/studio.css': 1
};

function walkFiles(dir: string, exts: string[], out: string[] = []): string[] {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      if (entry.name === 'node_modules' || entry.name === 'vendor' || entry.name === '__tests__') continue;
      walkFiles(full, exts, out);
    } else if (entry.isFile()) {
      if (/\.(?:test|spec)\.[a-z0-9]+$/i.test(entry.name)) continue;
      if (exts.some((ext) => entry.name.endsWith(ext))) out.push(full);
    }
  }
  return out.sort();
}

function stripCssComments(css: string): string {
  return css.replace(/\/\*[\s\S]*?\*\//g, (match) => match.replace(/[^\n]/g, ' '));
}

function stripJsComments(source: string): string {
  return source
    .replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '))
    .replace(/(^|[^:\\])\/\/[^\n]*/g, '$1');
}

export interface StyleViolation {
  file: string;
  line: number;
  declaration: string;
}

export function findActiveBackdropFilterInCss(cssSource: string, relFile: string): StyleViolation[] {
  const clean = stripCssComments(cssSource).replace(/\r\n/g, '\n');
  const violations: StyleViolation[] = [];
  const regex = /(?:^|[;\s{])((?:-webkit-)?backdrop-filter\s*:\s*([^;}{]+))/gi;
  let match: RegExpExecArray | null;
  while ((match = regex.exec(clean)) !== null) {
    const rawValue = match[2].trim().toLowerCase();
    const normalized = rawValue.replace(/\s*!important\s*$/, '').trim();
    if (normalized === 'none' || normalized === 'initial' || normalized === 'unset') {
      continue;
    }
    const line = clean.slice(0, match.index).split('\n').length;
    violations.push({ file: relFile, line, declaration: match[1].trim() });
  }
  return violations;
}

export function findInlineBackdropFilterInTsx(tsxSource: string, relFile: string): StyleViolation[] {
  const clean = stripJsComments(tsxSource).replace(/\r\n/g, '\n');
  const violations: StyleViolation[] = [];
  const regex = /\b(?:WebkitBackdropFilter|backdropFilter)\s*:\s*(['"`]?)([^,'"`}\n]+)\1/g;
  let match: RegExpExecArray | null;
  while ((match = regex.exec(clean)) !== null) {
    const val = match[2].trim().toLowerCase();
    if (val === 'none' || val === 'undefined') continue;
    const line = clean.slice(0, match.index).split('\n').length;
    violations.push({ file: relFile, line, declaration: match[0].trim() });
  }
  return violations;
}

describe('工业工作台 UI 与 Design Token 机械门禁 (industrial-workbench-ui)', () => {
  it('全仓 CSS 严禁新增 backdrop-filter 模糊特效（仅限 M1 冻结 1 处 studio.css 存量待 M3 清零）', () => {
    const cssFiles = walkFiles(FRONTEND_SRC_DIR, ['.css']);
    expect(cssFiles.length).toBeGreaterThanOrEqual(10);

    const unexpectedViolations: StyleViolation[] = [];
    const perFileCounts = new Map<string, number>();

    for (const fullPath of cssFiles) {
      const rel = path.relative(FRONTEND_SRC_DIR, fullPath).replace(/\\/g, '/');
      const raw = readFileSync(fullPath, 'utf8');
      const hits = findActiveBackdropFilterInCss(raw, rel);
      if (hits.length === 0) continue;
      perFileCounts.set(rel, hits.length);
      const allowedMax = LEGACY_BACKDROP_FILTER_MAX_BY_FILE[rel] ?? 0;
      if (hits.length > allowedMax) {
        unexpectedViolations.push(...hits);
      }
    }

    expect(unexpectedViolations).toEqual([]);
    for (const [rel, maxAllowed] of Object.entries(LEGACY_BACKDROP_FILTER_MAX_BY_FILE)) {
      expect(perFileCounts.get(rel) ?? 0).toBeLessThanOrEqual(maxAllowed);
    }
  });

  it('全仓生产 TSX 严禁内联 style={{ backdropFilter: ... }}', () => {
    const tsxFiles = walkFiles(FRONTEND_SRC_DIR, ['.tsx']);
    expect(tsxFiles.length).toBeGreaterThanOrEqual(20);

    const violations: StyleViolation[] = [];
    for (const fullPath of tsxFiles) {
      const rel = path.relative(FRONTEND_SRC_DIR, fullPath).replace(/\\/g, '/');
      const raw = readFileSync(fullPath, 'utf8');
      violations.push(...findInlineBackdropFilterInTsx(raw, rel));
    }
    expect(violations).toEqual([]);
  });

  it('tokens.css 与 app-base.css 定义完整明暗色板、等宽数字字体与 tabular-nums 对齐规范', () => {
    const tokensCss = readFileSync(path.join(FRONTEND_SRC_DIR, 'styles', 'tokens.css'), 'utf8');
    const appBaseCss = readFileSync(path.join(FRONTEND_SRC_DIR, 'styles', 'app-base.css'), 'utf8');

    const requiredTokens = [
      '--cp-bg',
      '--cp-sidebar',
      '--cp-surface',
      '--cp-surface-hover',
      '--cp-surface-subtle',
      '--cp-border',
      '--cp-ink',
      '--cp-ink-2',
      '--cp-ink-3',
      '--cp-accent'
    ];
    for (const token of requiredTokens) {
      expect(tokensCss).toContain(`${token}:`);
    }
    expect(tokensCss).toMatch(/:root\[data-theme="dark"\]/);
    expect(tokensCss).toContain('font-variant-numeric: tabular-nums');
    expect(tokensCss).toContain('ui-monospace');

    expect(appBaseCss).toContain('--mono:');
    expect(appBaseCss).toMatch(/\.num\s*\{[^}]*font-family:\s*var\(--mono\)[^}]*font-variant-numeric:\s*tabular-nums/);
  });

  it('正则探针正反向自检：精准拦截 blur/saturate 且不误报 none 与注释', () => {
    const badCss = `
      .panel { backdrop-filter: blur(8px); }
      .safari { -webkit-backdrop-filter: saturate(1.2) blur(4px); }
      /* .ignored { backdrop-filter: blur(12px); } */
      .ok { backdrop-filter: none; -webkit-backdrop-filter: none !important; }
    `;
    const cssHits = findActiveBackdropFilterInCss(badCss, 'probe.css');
    expect(cssHits).toHaveLength(2);
    expect(cssHits[0].line).toBe(2);
    expect(cssHits[1].line).toBe(3);

    const badTsx = `
      const A = () => <div style={{ backdropFilter: 'blur(6px)' }} />;
      const B = () => <div style={{ WebkitBackdropFilter: "blur(4px)" }} />;
      const C = () => <div style={{ backdropFilter: 'none' }} />;
      // <div style={{ backdropFilter: 'blur(9px)' }} />
    `;
    const tsxHits = findInlineBackdropFilterInTsx(badTsx, 'Probe.tsx');
    expect(tsxHits).toHaveLength(2);
    expect(tsxHits[0].line).toBe(2);
    expect(tsxHits[1].line).toBe(3);
  });
});
