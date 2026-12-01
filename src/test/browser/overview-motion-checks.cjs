const assert = require('node:assert/strict');
const path = require('node:path');

const desktop = { width: 1366, height: 768 };
const wideDesktop = { width: 1920, height: 1080 };

async function screenshot(page, name) {
  const dir = process.env.EVIDENCE_DIR;
  return page.screenshot(dir ? { path: path.join(dir, name + '.png') } : {});
}

async function canvasDataUrl(locator) {
  return locator.evaluate(el => el.toDataURL('image/png'));
}

async function isNonBlankCanvas(locator) {
  return locator.evaluate(el => {
    const ctx = el.getContext('2d');
    if (!ctx || el.width === 0 || el.height === 0) return false;
    const data = ctx.getImageData(0, 0, Math.min(el.width, 320), Math.min(el.height, 240)).data;
    const baseR = data[0], baseG = data[1], baseB = data[2];
    let diff = 0;
    for (let i = 0; i < data.length; i += 16) {
      if (Math.abs(data[i] - baseR) + Math.abs(data[i + 1] - baseG) + Math.abs(data[i + 2] - baseB) > 20) {
        diff++;
      }
    }
    return diff > 12;
  });
}

async function assertNoHorizontalOverflow(page) {
  const overflow = await page.evaluate(() => {
    const doc = document.documentElement;
    const pageEl = document.querySelector('.cp-brand-page');
    return {
      docOverflow: doc.scrollWidth > doc.clientWidth,
      pageOverflow: pageEl ? pageEl.scrollWidth > pageEl.clientWidth : false
    };
  });
  assert.equal(overflow.docOverflow, false, 'documentElement must not overflow horizontally');
  assert.equal(overflow.pageOverflow, false, '.cp-brand-page must not overflow horizontally');
}

async function checkOverviewMotion(browser, base, check) {
  async function scenario(name, viewport, reducedMotion, run) {
    await check(name, async () => {
      const context = await browser.newContext({ viewport, reducedMotion });
      const page = await context.newPage();
      const writes = [];
      const errors = [];
      page.setDefaultTimeout(7000);
      page.on('pageerror', e => errors.push(e.message));
      page.on('request', request => {
        if (request.method() !== 'GET') writes.push(request.url());
      });
      try {
        await page.goto(base + '/app/#/overview');
        const heroCanvas = page.getByTestId('brand-hero-canvas');
        await heroCanvas.waitFor({ state: 'visible' });
        assert.equal(await page.getByRole('button', { name: /^(播放动效|暂停动效)$/ }).count(), 0);
        await assertNoHorizontalOverflow(page);
        const result = await run(page, heroCanvas);
        assert.deepEqual(errors, []);
        assert.deepEqual(writes, []);
        return result;
      } finally {
        await context.close();
      }
    });
  }

  await scenario('hero canvas animates in viewport and suspends offscreen (1366x768)', desktop, 'no-preference', async (page, heroCanvas) => {
    await page.waitForTimeout(250);
    const frameA = await canvasDataUrl(heroCanvas);
    await page.waitForTimeout(450);
    const frameB = await canvasDataUrl(heroCanvas);
    assert.notEqual(frameA, frameB, 'Hero canvas should animate over time when motion is enabled');
    assert.equal(await heroCanvas.getAttribute('data-motion-active'), 'true');

    await page.locator('#cp-workflow').scrollIntoViewIfNeeded();
    await page.waitForTimeout(200);
    assert.equal(await heroCanvas.getAttribute('data-motion-active'), 'false');
    await screenshot(page, 'overview-1366-workflow');
    return { animated: frameA !== frameB };
  });

  await scenario('reduced motion renders static non-blank canvas (1366x768)', desktop, 'reduce', async (page, heroCanvas) => {
    await page.waitForTimeout(200);
    assert.equal(await isNonBlankCanvas(heroCanvas), true, 'Reduced motion hero canvas must still render full illustration');
    const first = await canvasDataUrl(heroCanvas);
    await page.waitForTimeout(400);
    const second = await canvasDataUrl(heroCanvas);
    assert.equal(first, second, 'Reduced motion hero canvas must stay static');
    await screenshot(page, 'overview-1366-reduced');
    return { staticNonBlank: true };
  });

  await scenario('wide scenario toggle switches between curtain and garment via pointer and keyboard (1920x1080)', wideDesktop, 'reduce', async (page) => {
    const scenarioCanvas = page.getByTestId('brand-scenario-canvas');
    await scenarioCanvas.scrollIntoViewIfNeeded();
    await page.waitForTimeout(200);
    const curtainHash = await canvasDataUrl(scenarioCanvas);

    const garmentTab = page.getByTestId('scenario-tab-garment');
    await garmentTab.focus();
    await garmentTab.press('Enter');
    await page.waitForTimeout(200);
    assert.equal(await garmentTab.getAttribute('aria-pressed'), 'true');
    const garmentHash = await canvasDataUrl(scenarioCanvas);
    assert.notEqual(curtainHash, garmentHash, 'Switching scenario must redraw scenario canvas');

    const curtainTab = page.getByTestId('scenario-tab-curtain');
    await curtainTab.click();
    await page.waitForTimeout(200);
    assert.equal(await curtainTab.getAttribute('aria-pressed'), 'true');
    await assertNoHorizontalOverflow(page);
    await screenshot(page, 'overview-1920-scenario');
    return { switched: curtainHash !== garmentHash };
  });
}

module.exports = { checkOverviewMotion };
