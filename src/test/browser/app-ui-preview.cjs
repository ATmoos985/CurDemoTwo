// UI shell smoke checks use an isolated service and do not submit business commands.
const assert = require('node:assert/strict');
const { checkOverviewMotion } = require('./overview-motion-checks.cjs');
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright');
const base = process.env.BASE_URL;
assert.ok(base && ['localhost', '127.0.0.1'].includes(new URL(base).hostname));
assert.ok(new URL(base).port && new URL(base).port !== '8080', 'isolated service required');

const MODERN_ROUTES = [
  ['overview', 'CutPlan 智能排样与下料优化平台'],
  ['demands', '需求管理'],
  ['demand-library', '需求库'],
  ['clusters', '需求模板库'],
  ['workbench', '搭切工作台'],
  ['slitting', '搭切工作台'],
  ['results', '结果管理'],
  ['ai-hub', 'AI 协作与 MCP 接入中心'],
  ['reconciliation', '复检补排与对账'],
  ['cost-analytics', '成本与备料'],
  ['inventory', '库存'],
  ['inspection', '跑布验疵'],
  ['documents', '库存单据'],
  ['garment', '唛架幅宽试算'],
  ['showcase', '能力展示'],
  ['settings', '设置'],
  ['profile', '个人中心'],
  ['users', '用户权限管理'],
  ['audit-logs', '全站操作审计']
];

const LEGACY_REDIRECTS = [
  ['tasks', '#/demand-library', '需求库'],
  ['task/new', '#/demands', '需求管理'],
  ['planning', '#/workbench', '搭切工作台'],
  ['execution', '#/results', '结果管理'],
  ['quality', '#/reconciliation', '复检补排与对账'],
  ['analysis', '#/cost-analytics', '成本与备料']
];

(async () => {
  const browser = await chromium.launch({
    headless: true,
    ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {})
  });
  const page = await browser.newPage({ viewport: { width: 1366, height: 768 } });
  const errors = [];
  const writes = [];
  const results = [];
  page.on('pageerror', (e) => errors.push(e.message));
  page.on('request', (r) => {
    if (r.method() !== 'GET') writes.push(r.url());
  });
  async function check(name, fn) {
    try {
      const measurements = await fn();
      results.push({ name, success: true, measurements });
    } catch (e) {
      results.push({ name, success: false, error: e.message });
    }
  }
  try {
    const authRes = await fetch(base + '/api/v2/auth/me');
    assert.equal(authRes.status, 200, 'auth/me 探针必须返回 200');
    const authMe = await authRes.json();
    assert.equal(
      authMe.enabled,
      false,
      'app-ui-preview 仅用于免登模式（auth.enabled=false）；认证模式请运行 auth-rbac-agent-audit'
    );

    await check('sidebar 3-group default collapse & brand logo jumps to overview in both states', async () => {
      await page.goto(base + '/app/#/workbench');
      await page.getByRole('heading', { name: '搭切工作台', exact: true, level: 1 }).waitFor();

      const catLabels = await page
        .locator('#nav .nav-group-label')
        .evaluateAll((els) => els.map((e) => e.textContent.trim()));
      assert.deepEqual(catLabels, ['生产主流程', '库存与车间（可选）', '核算与试验（可选）', '系统治理']);
      assert.equal(await page.locator('#nav-sub-flow').isHidden(), false);
      assert.equal(await page.locator('#nav-sub-inventory').isHidden(), true);
      assert.equal(await page.locator('#nav-sub-analytics').isHidden(), true);
      assert.equal(await page.locator('#nav-sub-governance').isHidden(), false);

      // 点击左上角 CutPlan 徽标（展开态）直达独立产品介绍页（AppPresentationStage，无侧栏 nav）
      await page.locator('.mp-nav-brand').click();
      await page.waitForFunction(() => location.hash === '#/overview');
      await page.getByRole('heading', { name: 'CutPlan 智能排样与下料优化平台', exact: true, level: 1 }).waitFor();
      await page.getByTestId('overview-dashboard-page').waitFor();
      await page.getByRole('link', { name: '返回工作台', exact: true }).waitFor();
      assert.equal(await page.locator('nav').count(), 0);

      // 切回工作台并收起侧栏后，再次点击左上角 CutPlan 徽标仍直达独立产品介绍页，并可通过返回工作台链接回退展开侧栏
      await page.goto(base + '/app/#/workbench');
      await page.getByTestId('topbar-nav-toggle').click();
      await page.locator('.app.nav-collapsed').waitFor();
      await page.locator('.mp-nav-brand').click();
      await page.waitForFunction(() => location.hash === '#/overview');
      await page.getByRole('heading', { name: 'CutPlan 智能排样与下料优化平台', exact: true, level: 1 }).waitFor();
      await page.getByTestId('overview-dashboard-page').waitFor();
      await page.getByRole('link', { name: '返回工作台', exact: true }).click();
      await page.waitForFunction(() => location.hash === '#/workbench');
      await page.getByTestId('topbar-nav-toggle').click();
      assert.deepEqual(errors, []);
    });

    for (const [route, heading] of MODERN_ROUTES) {
      await check('route loads: ' + route, async () => {
        await page.goto(base + '/app/#/' + route);
        await page.getByRole('heading', { name: heading, exact: true, level: 1 }).waitFor();
        assert.deepEqual(errors, []);
        if (route === 'overview') {
          await page.getByTestId('overview-dashboard-page').waitFor();
          await page.getByRole('link', { name: '返回工作台', exact: true }).waitFor();
          assert.equal(await page.locator('nav').count(), 0);
        } else {
          assert.equal(await page.locator('nav [aria-current="page"]').count(), 1);
        }
      });
    }

    for (const [legacyRoute, expectedHash, heading] of LEGACY_REDIRECTS) {
      await check('legacy route redirects: ' + legacyRoute + ' -> ' + expectedHash, async () => {
        await page.goto(base + '/app/#/' + legacyRoute);
        await page.waitForFunction((target) => location.hash === target, expectedHash);
        await page.getByRole('heading', { name: heading, exact: true, level: 1 }).waitFor();
        assert.deepEqual(errors, []);
      });
    }

    await check('demand library search and filter retain accessible controls and empty state', async () => {
      await page.goto(base + '/app/#/demand-library');
      const searchInput = page.getByRole('searchbox', { name: '搜索需求族' });
      await searchInput.waitFor();
      await searchInput.fill('no-match-ui-preview-20261125');
      await page.getByText('暂无匹配的需求记录', { exact: true }).waitFor();
      await searchInput.fill('');
      const statusSelect = page.getByLabel('按状态筛选');
      await statusSelect.selectOption('OPEN');
      assert.equal(await statusSelect.inputValue(), 'OPEN');
      await statusSelect.selectOption('ALL');
      assert.equal(await statusSelect.inputValue(), 'ALL');
    });

    await check('empty results center provides a working workbench link', async () => {
      await page.route('**/api/v2/schemes*', (r) =>
        r.fulfill({ contentType: 'application/json', body: '[]' })
      );
      await page.goto(base + '/app/#/results');
      await page.getByRole('link', { name: '前往搭切工作台 →', exact: true }).click();
      await page.getByRole('heading', { name: '搭切工作台', exact: true, level: 1 }).waitFor();
      await page.unroute('**/api/v2/schemes*');
    });

    await check('login route renders local-mode prompt without nav and jumps to workbench', async () => {
      await page.goto(base + '/app/#/login');
      await page.getByRole('heading', { name: 'CutPlan 工业排产与裁切工作台', exact: true, level: 1 }).waitFor();
      await page.getByRole('heading', { name: '企业认证登录', exact: true, level: 2 }).waitFor();
      assert.equal(await page.locator('nav').count(), 0);
      await page.getByText('当前节点处于免登沙盒模式（cutdemo.auth.enabled=false）', { exact: true }).waitFor();
      await page.getByRole('button', { name: '进入工作台', exact: true }).click();
      await page.waitForFunction(() => location.hash === '#/workbench');
      await page.getByRole('heading', { name: '搭切工作台', exact: true, level: 1 }).waitFor();
      assert.deepEqual(errors, []);
    });

    await checkOverviewMotion(browser, base, check);

    await check('browsing has no business writes or script errors', async () => {
      assert.deepEqual(writes, []);
      assert.deepEqual(errors, []);
    });
  } finally {
    await browser.close();
  }
  const failed = results.filter((r) => !r.success).length;
  console.log(
    JSON.stringify({ executed: results.length, passed: results.length - failed, failed, skipped: 0, results }, null, 2)
  );
  if (failed) process.exitCode = 1;
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
