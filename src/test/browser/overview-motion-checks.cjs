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
        const close = () => button('关闭详情并返回裁床全景').click();
        const layout = await page.locator('.cp-room-visual').evaluate(el => {
          const box = el.getBoundingClientRect();
          const pins = Array.from(el.querySelectorAll('.cp-room-pin'), pin => {
            const r = pin.getBoundingClientRect();
            const hit = document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2);
            return r.x >= 0 && r.y >= 0 && r.right <= innerWidth + 1 && r.bottom <= innerHeight + 1 && pin.contains(hit);
          });
          return { x: box.x, y: box.y, w: box.width, h: box.height, pins };
        });
        assert.deepEqual([layout.x, layout.y, layout.w, layout.h], [0,0,viewport.width,viewport.height]);
        assert.deepEqual(layout.pins, Array(6).fill(true), 'all material hotspots must be in frame and clickable');
        assert.equal(await page.getByRole('navigation', {name: '裁床体验导航'}).count(), 0);
        const frame = locator => locator.evaluate(el => el.toDataURL());
        await run({ page, button, close, frame, snap });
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

  await scenario('宽屏从纸样试排门幅、服装与双图', { width: 1920, height: 1080 }, 'reduce',
    async ({ page, button, frame, snap }) => {
      await button('纸样排料').click();
      await button('窗帘家纺').click();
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
    async ({ page, button, close, snap }) => {
      await snap('mobile-room');
      assert.equal(await button('四条搭切').isVisible(), false);
      await button('母卷分切').click();
      const panel = page.getByRole('complementary', preview('一维搭切'));
      const readout = panel.locator('.cp-slit-readout dd');
      assert.deepEqual((await readout.allTextContents()).map(v => v.trim()), ['2700 mm', '20 / 20 mm', '60 mm']);
      await button('四条搭切').click();
      assert.deepEqual((await readout.allTextContents()).map(v => v.trim()), ['2760 mm', '20 / 20 mm', '0 mm']);
      assert.match(await panel.locator('.cp-knife-positions').innerText(), /20 · 920 · 1700 · 2240 · 2780/);
      await snap('mobile-slitting');
      const link = panel.getByRole('link', { name: /打开一维算例/ });
      await link.click();
      await page.waitForURL('**/#/showcase/curtain');
      await page.locator('.mp-detail-h1').waitFor();
      await page.goto(base + '/app/#/overview');
      await button('纸样排料').waitFor();
    });

  await scenario('深色主题下疵点、碰撞和生产流程可操作', desktop, 'reduce',
    async ({ page, button, close, snap }) => {
      await button('疵点检查').click();
      await button('20 mm 避疵缓冲').click();
      assert.equal(await button('20 mm 避疵缓冲').getAttribute('aria-pressed'), 'false');
      await button('碰撞检查').click();
      const probe = page.getByRole('slider', { name: '手调裁片横向位置' });
      await probe.press('End');
      assert.equal(await probe.inputValue(), '100');
      await snap('dark-quality');
      await close();
      await button('随工单').click();
      assert.equal(await page.locator('#cp-workflow .cp-workshop-flow li:visible').count(), 4);
      await close();
      await button('母卷分切').click();
      await snap('desktop-slitting');
      await close();
      await snap('dark-room');
    }, 'dark');
  await scenario('原窗口铺满、随工单走刀、逐片回放与余料试排', {width:1250,height:1200}, 'reduce',
    async ({page, button, close, snap}) => {
      await snap('square-room');
      await button('随工单').click();
      await button('在裁床播放刀序 ↗').click();
      const slider = page.getByRole('slider', {name: '刀路进度'});
      assert.equal(await slider.inputValue(), '0');
      await button('下一步').click();
      assert.equal(await slider.inputValue(), '1');
      await slider.press('End');
      assert.equal(await slider.inputValue(), '4');
      await snap('toolpath');
      await button('重新回放').click();
      await page.waitForFunction(() => Number(document.querySelector('#cp-cut-controls input')?.value) > 0);
      await button('暂停回放').click();
      const stopped = await slider.inputValue();
      await page.waitForTimeout(180);
      assert.equal(await slider.inputValue(), stopped);
      await page.keyboard.press('Escape');
      await button('余料试排').click();
      assert.match(await page.locator('.cp-offcut-result').innerText(), /6.*片袋布/);
      await button('绑带').click();
      assert.match(await page.locator('.cp-offcut-result').innerText(), /14.*片绑带/);
      await snap('offcut');
      await close();
      await page.waitForFunction(() => document.activeElement?.id === 'cp-room-pin-offcut');
    });

  for (const viewport of [{width:320,height:700}, {width:820,height:1180}, {width:850,height:1000}, {width:844,height:390}, {width:2560,height:800}]) {
    await scenario('裁床构图和热点可达 ' + viewport.width + '×' + viewport.height, viewport, 'reduce',
      async ({page,button,close}) => {
        for (const title of ['母卷分切','纸样排料','疵点检查','余料试排','随工单']) {
          await button(title).click();
          assert.equal(await page.locator('.cp-room-inspector').isVisible(),true);
          await close();
        }
        await button('刀路回放').click();
        await button('下一步').click();
        await button('关闭刀路并返回裁床全景').click();
      });
  }

  await scenario('桌面三机台左右切换与热点抽屉联动', desktop, 'reduce', async ({ page, button, snap }) => {
    const checkAllPinsVisible = async () => {
      await page.locator('.cp-room-photo-plane img').evaluate(img => img.decode());
      const pins = await page.locator('.cp-room-visual').evaluate(el =>
        Array.from(el.querySelectorAll('.cp-room-pin'), pin => {
          const r = pin.getBoundingClientRect();
          const hit = document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2);
          return r.x >= 0 && r.y >= 0 && r.right <= innerWidth + 1 && r.bottom <= innerHeight + 1 && pin.contains(hit);
        })
      );
      assert.deepEqual(pins, Array(6).fill(true), 'switched scene pins must all be in-frame and clickable');
    };

    await page.getByTestId('overview-scene-next').click();
    assert.equal(await page.locator('[data-testid="overview-dashboard-page"]').getAttribute('data-scene'), 'sheet-metal');
    await checkAllPinsVisible();
    await snap('desktop-steel-room');
    await button('异形套料').click();
    assert.equal(await page.locator('.cp-room-inspector').isVisible(), true);
    await button('关闭详情并返回激光床全景').click();
    await button('激光刀路').click();
    await button('下一步').click();
    await button('关闭刀路并返回激光床全景').click();

    await page.getByTestId('overview-scene-tab-roll-slitting').click();
    assert.equal(await page.locator('[data-testid="overview-dashboard-page"]').getAttribute('data-scene'), 'roll-slitting');
    await checkAllPinsVisible();
    await snap('desktop-roll-room');
    await button('母卷搭切').click();
    assert.equal(await page.locator('.cp-room-inspector').isVisible(), true);
    await button('关闭详情并返回分条机全景').click();
  });

  await scenario('手机端三机台切换与热点零遮挡', { width: 390, height: 844 }, 'reduce', async ({ page, snap }) => {
    for (const target of ['sheet-metal', 'roll-slitting']) {
      await page.getByTestId('overview-scene-tab-' + target).click();
      await page.locator('.cp-room-photo-plane img').evaluate(img => img.decode());
      const pins = await page.locator('.cp-room-visual').evaluate(el =>
        Array.from(el.querySelectorAll('.cp-room-pin'), pin => {
          const r = pin.getBoundingClientRect();
          const hit = document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2);
          return r.x >= 0 && r.y >= 0 && r.right <= innerWidth + 1 && r.bottom <= innerHeight + 1 && pin.contains(hit);
        })
      );
      assert.deepEqual(pins, Array(6).fill(true), 'mobile ' + target + ' pins must be clickable');
      await snap('mobile-' + target + '-room');
    }
  });

  await check('设置页可勾选介绍页展示场景并在总览生效', async () => {
    const context = await browser.newContext({ viewport: desktop, reducedMotion: 'reduce', colorScheme: 'light' });
    const page = await context.newPage();
    page.setDefaultTimeout(7500);
    try {
      await page.goto(base + '/app/#/settings/general');
      const card = page.locator('#cfg-row-overview-scenes');
      await card.waitFor();
      await card.locator('[data-overview-scene-id="textile"]').getByRole('radio', { name: '隐藏' }).click();
      await page.getByRole('button', { name: '保存并应用' }).click();
      await page.goto(base + '/app/#/overview');
      await page.locator('.cp-room-photo-plane img').evaluate(img => img.decode());
      assert.equal(await page.locator('[data-testid="overview-dashboard-page"]').getAttribute('data-scene'), 'sheet-metal');
      assert.equal(await page.getByTestId('overview-scene-tab-textile').count(), 0);
      assert.equal(await page.getByTestId('overview-scene-tab-sheet-metal').count(), 1);
      assert.equal(await page.getByTestId('overview-scene-tab-roll-slitting').count(), 1);
    } finally {
      await context.close();
    }
  });

}

module.exports = { checkOverviewMotion };
