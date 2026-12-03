// Run against a local isolated CutPlan instance with authentication enabled.
const assert = require('node:assert/strict');
const { after, before, test } = require('node:test');
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright');

const base = new URL(process.env.BASE_URL);
assert.ok(['127.0.0.1', 'localhost'].includes(base.hostname) && base.port && base.port !== '8080');
let browser;
before(async () => {
  browser = await chromium.launch({
    headless: true,
    ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {})
  });
});
after(async () => browser?.close());

async function checkRoom(page, viewport) {
  await page.waitForURL('**/#/overview');
  const room = page.locator('.cp-room-visual');
  await room.waitFor();
  assert.deepEqual(await room.boundingBox(), { x: 0, y: 0, ...viewport });
  assert.equal(await page.locator('#nav, .mp-global-topbar, a[href="#/workbench"]').count(), 0);
}

async function checkSidebar(page, width, expanded) {
  const toggle = page.getByTestId('topbar-nav-toggle');
  const nav = page.locator('#nav');
  await toggle.waitFor();
  await nav.waitFor({ state: expanded ? 'visible' : 'hidden' });
  assert.equal(await toggle.getAttribute('aria-expanded'), String(expanded));
  const main = await page.locator('#main').boundingBox();
  assert.equal(main.x, 0);
  assert.equal(main.width, width);
  if (expanded) {
    assert.equal(await nav.evaluate(el => getComputedStyle(el).position), 'fixed');
    assert.deepEqual(await nav.locator('a').evaluateAll(links => links.map(a => a.hash).sort()),
      ['#/overview', '#/showcase']);
  }
}

for (const viewport of [{ width: 1440, height: 900 }, { width: 390, height: 844 }]) {
  test(`DEMO presentation, sandbox and deep links at ${viewport.width}px`, async () => {
    const context = await browser.newContext({ viewport });
    try {
      const page = await context.newPage();
      await page.goto(new URL('/app/#/login', base).href);
      await page.locator('#login-username').fill(process.env.DEMO_USERNAME || 'demo');
      await page.locator('#login-password').fill(process.env.DEMO_PASSWORD || 'demo123');
      const login = page.waitForResponse(res => res.url().endsWith('/api/v2/auth/login') && res.request().method() === 'POST');
      await page.locator('button[type="submit"]').click();
      assert.equal((await (await login).json()).role, 'DEMO');
      await checkRoom(page, viewport);

      await page.evaluate(() => localStorage.setItem('cutplan.nav.collapsed', '0'));
      await page.getByTestId('brand-hero-showcase-cta').click();
      await checkSidebar(page, viewport.width, false);
      const toggle = page.getByTestId('topbar-nav-toggle');
      await toggle.click();
      await checkSidebar(page, viewport.width, true);
      await toggle.click();
      await checkSidebar(page, viewport.width, false);
      assert.equal(await page.evaluate(() => localStorage.getItem('cutplan.nav.collapsed')), '0');
      await toggle.click();
      await page.locator('.mp-nav-brand').click();
      await checkRoom(page, viewport);

      const deepLink = await context.newPage();
      await deepLink.goto(new URL('/app/#/showcase/curtain', base).href);
      await deepLink.locator('.mp-detail-h1').waitFor();
      await checkSidebar(deepLink, viewport.width, false);
      await deepLink.goto(new URL('/app/#/workbench', base).href);
      await checkRoom(deepLink, viewport);
    } finally {
      await context.close();
    }
  });
}
