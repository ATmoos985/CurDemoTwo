const assert = require('node:assert/strict');
const path = require('node:path');

const desktop = { width: 1366, height: 768 };
const preview = name => ({ name, exact: true });

async function checkOverviewMotion(browser, base, check) {
  async function scenario(name, viewport, reducedMotion, run, theme = 'light') {
    await check(name, async () => {
      const context = await browser.newContext({ viewport, reducedMotion, colorScheme: theme });
      await context.addInitScript(value => localStorage.setItem('cutplan.studio.theme', value), theme);
      const page = await context.newPage();
      const errors = [], writes = [];
      page.setDefaultTimeout(7500);
      page.on('pageerror', error => errors.push(error.message));
      page.on('request', request => {
        if (request.method() !== 'GET') writes.push(request.url());
      });
      const snap = async label => {
        if (process.env.EVIDENCE_DIR) await page.screenshot({ path: path.join(process.env.EVIDENCE_DIR, label + '.png') });
      };
      try {
        await page.goto(base + '/app/#/overview');
        await page.locator('.cp-room-photo-plane img').evaluate(img => img.decode());
        const button = name => page.getByRole('button', preview(name));
        const nav = name => page.getByRole('navigation', { name: '裁床体验导航' }).getByRole('button', preview(name));
        const frame = locator => locator.evaluate(el => el.toDataURL());
        await run({ page, button, nav, frame, snap });
        const overflow = await page.evaluate(() =>
          [document.documentElement, document.querySelector('.cp-brand-page')].some(el => el.scrollWidth > el.clientWidth + 1));
        assert.equal(overflow, false);
        assert.deepEqual(errors, []);
        assert.deepEqual(writes, []);
      } finally {
        await context.close();
      }
    });
  }

  await scenario('裁床全景、动态轮廓与键盘焦点返回', desktop, 'no-preference', async ({ page, button, frame, snap }) => {
    await snap('desktop-room');
    await button('纸样轮廓').click();
    const trace = page.getByTestId('brand-hero-canvas');
    await page.waitForFunction(() => document.querySelector('.cp-room-trace')?.dataset.motionActive === 'true');
    const before = await frame(trace);
    await page.waitForTimeout(350);
    assert.notEqual(await frame(trace), before);
    await button('纸样排料').click();
    assert.equal(await trace.count(), 0);
    assert.equal(await button('服装裁床').getAttribute('aria-pressed'), 'true');
    await page.keyboard.press('Escape');
    await page.waitForFunction(() => document.activeElement?.id === 'cp-room-pin-nesting');
    assert.equal(await button('纸样轮廓').getAttribute('aria-pressed'), 'true');
  });

  await scenario('减动偏好下轮廓可见且静止', desktop, 'reduce', async ({ page, button, frame, snap }) => {
    await button('纸样轮廓').click();
    const trace = page.getByTestId('brand-hero-canvas');
    await page.waitForFunction(() => {
      const el = document.querySelector('.cp-room-trace');
      return el && el.getContext('2d').getImageData(0, 0, el.width, el.height).data.some((v,i) => i % 4 === 3 && v > 0);
    });
    const before = await frame(trace);
    await page.waitForTimeout(350);
    assert.equal(await frame(trace), before);
    await snap('static-contours');
  });

  await scenario('宽屏从导航切换门幅、服装与双图', { width: 1920, height: 1080 }, 'reduce',
    async ({ page, nav, button, frame, snap }) => {
      await nav('二维排料').click();
      const canvas = page.getByTestId('brand-scenario-canvas');
      await button('2200 mm').click();
      assert.match(await canvas.getAttribute('aria-label'), /2200/);
      const curtain = await frame(canvas);
      await button('服装裁床').press('Enter');
      assert.match(await canvas.getAttribute('aria-label'), /服装/);
      assert.notEqual(await frame(canvas), curtain);
      await button('双图对照').click();
      assert.match(await canvas.getAttribute('aria-label'), /对照/);
      await snap('wide-comparison');
    });

  await scenario('手机从母卷切换刀组并进入窗帘算例', { width: 390, height: 844 }, 'reduce',
    async ({ page, button, nav, snap }) => {
      await snap('mobile-room');
      assert.equal(await button('四条搭切').isVisible(), true);
      await button('母卷分切').click();
      const panel = page.getByRole('complementary', preview('一维搭切'));
      const readout = panel.locator('.cp-slit-readout dd');
      assert.deepEqual((await readout.allTextContents()).map(v => v.trim()), ['2700 mm', '20 / 20 mm', '60 mm']);
      await button('四条搭切').click();
      assert.deepEqual((await readout.allTextContents()).map(v => v.trim()), ['2760 mm', '20 / 20 mm', '0 mm']);
      await snap('mobile-slitting');
      const link = panel.getByRole('link', { name: /打开一维算例/ });
      await link.click();
      await page.waitForURL('**/#/showcase/curtain');
      await page.locator('.mp-detail-h1').waitFor();
      await page.goto(base + '/app/#/overview');
      await nav('裁床全景').click();
      await button('纸样排料').waitFor();
    });

  await scenario('深色主题下疵点、碰撞和生产流程可操作', desktop, 'reduce',
    async ({ page, button, nav, snap }) => {
      await button('疵点检查').click();
      await button('20 mm 避疵缓冲').click();
      assert.equal(await button('20 mm 避疵缓冲').getAttribute('aria-pressed'), 'false');
      await button('碰撞检查').click();
      const probe = page.getByRole('slider', { name: '手调裁片横向位置' });
      await probe.press('End');
      assert.equal(await probe.inputValue(), '100');
      await snap('dark-quality');
      await nav('生产流程').click();
      assert.equal(await page.locator('#cp-workflow li:visible').count(), 4);
      await nav('一维搭切').click();
      await snap('desktop-slitting');
      await nav('裁床全景').click();
      await snap('dark-room');
    }, 'dark');
}

module.exports = { checkOverviewMotion };
