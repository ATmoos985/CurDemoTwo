import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const repoRoot = fileURLToPath(new URL('../../../', import.meta.url));
const frontendSrc = path.join(repoRoot, 'frontend', 'src');
const libRoot = path.join(frontendSrc, 'lib');

const REQUIRED_27_ESM_PATHS = [
  'canvas/cad-view.js',
  'canvas/nesting-scene.js',
  'canvas/outline-geometry.js',
  'core/api-request.js',
  'domain/cam-format.js',
  'domain/demand-import-model.js',
  'domain/demand-progress-model.js',
  'domain/industry-profiles.js',
  'domain/inspection-model.js',
  'domain/job-client.js',
  'domain/linear-model.js',
  'domain/linear-scenarios.js',
  'domain/nesting-request-adapter.js',
  'domain/quality-projection.js',
  'domain/report-model.js',
  'model/garment.js',
  'model/quality.js',
  'model/roll-scene.js',
  'model/showcase.js',
  'model/slitting.js',
  'nesting/dxf-garment-samples.js',
  'nesting/dxf-patterns.js',
  'nesting/dxf-reference.js',
  'nesting/four-piece-seed.js',
  'nesting/marker-demo.js',
  'nesting/scenario-examples.js',
  'nesting/scenarios.js'
];

async function walkFiles(dir, predicate, skipDirs = []) {
  const entries = await readdir(dir, { withFileTypes: true });
  const out = [];
  for (const e of entries) {
    const full = path.join(dir, e.name);
    if (e.isDirectory()) {
      if (skipDirs.includes(e.name)) continue;
      out.push(...(await walkFiles(full, predicate, skipDirs)));
    } else if (predicate(e.name, full)) {
      out.push(full);
    }
  }
  return out;
}

function stripComments(code) {
  return code
    .replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '))
    .replace(/(^|[^:\\])\/\/[^\n]*/g, '$1');
}

test('27 份核心 frontend/src/lib/**/*.js 纯 Node ESM 路径完整可加载且具有效导出', async () => {
  assert.equal(REQUIRED_27_ESM_PATHS.length, 27);
  for (const rel of REQUIRED_27_ESM_PATHS) {
    const full = path.join(libRoot, rel);
    const mod = await import(pathToFileURL(full).href);
    assert.ok(Object.keys(mod).length > 0, `${rel} 应至少导出 1 个 ESM 符号`);
  }
});

test('frontend/src、src/test/js 与 benchmark 中全部对 lib/*.js 的命名/默认导入均与运行时导出一致', async () => {
  const allLibJs = await walkFiles(libRoot, (n) => n.endsWith('.js'));
  assert.ok(allLibJs.length >= 27);
  for (const lf of allLibJs) {
    await import(pathToFileURL(lf).href);
  }

  const consumers = [
    ...(await walkFiles(frontendSrc, (n) => /\.(ts|tsx|js)$/.test(n), ['node_modules', 'vendor'])),
    ...(await walkFiles(path.join(repoRoot, 'src', 'test', 'js'), (n) => n.endsWith('.mjs'))),
    ...(await walkFiles(path.join(repoRoot, 'benchmark'), (n) => n.endsWith('.mjs')))
  ];

  const namedRe = /(?:^|[;\n])\s*(?:import|export)\s+(?!type\b)\{([^}]+)\}\s+from\s+['"]([^'"]+\.js)['"]/g;
  const defaultRe = /(?:^|[;\n])\s*import\s+([A-Za-z_$][\w$]*)\s*(?:,\s*\{[^}]*\})?\s+from\s+['"]([^'"]+\.js)['"]/g;

  const broken = [];
  for (const file of consumers) {
    const clean = stripComments(await readFile(file, 'utf8'));

    for (const m of clean.matchAll(namedRe)) {
      const spec = m[2];
      if (!spec.startsWith('.')) continue;
      const target = path.resolve(path.dirname(file), spec);
      if (!target.startsWith(libRoot + path.sep)) continue;
      const mod = await import(pathToFileURL(target).href);
      const specifiers = m[1]
        .split(',')
        .map((s) => s.trim())
        .filter((s) => s && !s.startsWith('type '))
        .map((s) => s.split(/\s+as\s+/)[0].trim());
      for (const name of specifiers) {
        if (!(name in mod)) {
          broken.push(`${path.relative(repoRoot, file)} -> ${path.relative(repoRoot, target)} missing named export "${name}"`);
        }
      }
    }

    for (const m of clean.matchAll(defaultRe)) {
      const spec = m[2];
      if (!spec.startsWith('.')) continue;
      const target = path.resolve(path.dirname(file), spec);
      if (!target.startsWith(libRoot + path.sep)) continue;
      const mod = await import(pathToFileURL(target).href);
      if (!('default' in mod)) {
        broken.push(`${path.relative(repoRoot, file)} -> ${path.relative(repoRoot, target)} missing default export`);
      }
    }
  }

  assert.deepEqual(broken, []);
});
