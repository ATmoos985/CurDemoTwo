const assert = require('node:assert/strict');
const { createHash } = require('node:crypto');
const path = require('node:path');

const desktop = { width: 1366, height: 768 };
const sidePanel = { width: 859, height: 840 };

async function screenshot(page, name) {
  const dir = process.env.EVIDENCE_DIR;
  return page.screenshot(dir ? { path: path.join(dir, name + '.png') } : {});
}

async function artworkDifference(page, a, b, area) {
  return page.evaluate(async ([first, second, box]) => {
    async function pixels(data) {
      const img = new Image();
      img.src = 'data:image/png;base64,' + data;
      await img.decode();
      const canvas = document.createElement('canvas');
      canvas.width = box.width;
      canvas.height = box.height;
      const ctx = canvas.getContext('2d');
      ctx.drawImage(img, -box.x, -box.y);
      return ctx.getImageData(0, 0, canvas.width, canvas.height).data;
    }
    const [one, two] = await Promise.all([pixels(first), pixels(second)]);
    let changed = 0;
    for (let i = 0; i < one.length; i += 4) {
      // Count visible changes in cloth or chalk, excluding subpixel rounding.
      if (Math.abs(one[i] - two[i]) + Math.abs(one[i + 1] - two[i + 1]) + Math.abs(one[i + 2] - two[i + 2]) > 45) changed++;
    }
    return changed;
  }, [a.toString('base64'), b.toString('base64'), area]);
}

async function inspectHero(page) {
  const stage = page.locator('.cp-hero-stage');
  await stage.locator('[data-seam-lens]').waitFor({ state: 'attached' });
  await stage.evaluate(async el => {
    await document.fonts.ready;
    const image = new Image();
    image.src = el.querySelector('image').getAttribute('href');
    await image.decode();
  });
  return stage;
}

async function lens(stage) {
  const observation = await stage.evaluate(el => {
    const group = el.querySelector('[data-seam-lens]');
    const matrix = group.transform.animVal.getItem(0).matrix;
    const crop = group.querySelector('g[clip-path] > g').transform.animVal.getItem(1).matrix;
    const seam = el.querySelector('path[pathLength="1"]');
    const position = Number(el.dataset.position);
    const onSeam = seam.getPointAtLength(position * seam.getTotalLength());
    return { x: matrix.e, y: matrix.f, sampleX: -crop.e, sampleY: -crop.f, position,
      seamError: Math.hypot(onSeam.x + crop.e, onSeam.y + crop.f) };
  });
  assert.ok(observation.seamError < .12, 'The magnified textile must match the inspected point on the seam');
  return observation;
}

// Sample only points where the fabric is visible and the pointer is unobstructed.
async function materialPoints(stage) {
  return stage.evaluate(el => {
    const seam = el.querySelector('path[pathLength="1"]');
    const rect = el.getBoundingClientRect();
    const points = [];
    for (let n = 1; n <= 19; n++) {
      const t = n / 20;
      const point = seam.getPointAtLength(t * seam.getTotalLength()).matrixTransform(seam.getScreenCTM());
      if (point.x < rect.left + 12 || point.x > rect.right - 12 || point.y < rect.top + 12 || point.y > rect.bottom - 12) continue;
      const target = document.elementFromPoint(point.x, point.y);
      if (target?.closest('.cp-brand-hero') && !target.closest('a, button, input, label, .cp-hero-inspector')) {
        points.push({ x: point.x, y: point.y, t });
      }
    }
    return points;
  });
}

async function visualArea(stage) {
  return stage.evaluate(el => {
    const rect = el.getBoundingClientRect();
    const x = Math.ceil(rect.left + rect.width * .52), y = Math.ceil(rect.top + 10);
    return { x, y, width: Math.floor(rect.right - x - 10), height: Math.floor(rect.bottom - y - 65) };
  });
}

async function checkOverviewMotion(browser, base, check) {
  async function scenario(name, viewport, reducedMotion, run) {
    await check(name, async () => {
      const context = await browser.newContext({ viewport, reducedMotion });
      const page = await context.newPage();
      const writes = [], errors = [];
      page.setDefaultTimeout(7000);
      page.on('pageerror', e => errors.push(e.message));
      page.on('request', request => { if (request.method() !== 'GET') writes.push(request.url()); });
      try {
        await page.goto(base + '/app/#/overview');
        const stage = await inspectHero(page);
        assert.equal(await page.getByRole('button', { name: /^(播放动效|暂停动效)$/ }).count(), 0);
        const measurements = await run(page, stage);
        assert.deepEqual(errors, []);
        assert.deepEqual(writes, []);
        return measurements;
      } finally {
        await context.close();
      }
    });
  }

  await scenario('fabric inspection starts on entry and suspends outside the viewport', desktop, 'no-preference', async (page, stage) => {
    await page.locator('.cp-hero-stage[data-running="true"]').waitFor();
    const area = await visualArea(stage);
    const first = await screenshot(page, 'fabric-auto-start');
    const from = await lens(stage);
    await page.waitForFunction(value => Math.abs(Number(document.querySelector('.cp-hero-stage').dataset.position) - value) > .04, from.position);
    const to = await lens(stage);
    assert.ok(Math.hypot(to.x - from.x, to.y - from.y) > 20);
    const changed = await artworkDifference(page, first, await screenshot(page, 'fabric-auto-next'), area);
    assert.ok(changed > 200, 'Automatic inspection should visibly move over the fabric');
    await page.locator('nav button[aria-controls="cp-process-atlas"]').click();
    await page.waitForFunction(() => document.querySelector('.cp-hero-stage').getBoundingClientRect().bottom < 0);
    await page.waitForFunction(() => document.querySelector('.cp-hero-stage').dataset.running === 'false');
    const offscreen = await lens(stage);
    await page.waitForTimeout(210);
    assert.deepEqual(await lens(stage), offscreen);
    return { changedPixels: changed };
  });

  await scenario('pointer and arrow keys inspect the actual seam with reduced motion', sidePanel, 'reduce', async (page, stage) => {
    const initial = await lens(stage);
    await page.waitForTimeout(210);
    assert.deepEqual(await lens(stage), initial, 'The camera should be still without input');
    const points = await materialPoints(stage);
    assert.ok(points.length >= 3, 'Fabric must expose an unobstructed stretch of seam');
    const start = points[0], end = points.at(-1);
    assert.ok(end.t - start.t > .15);
    const area = await visualArea(stage);
    async function pointAt(target) {
      await page.mouse.move(target.x, target.y);
      await page.waitForFunction(t => Math.abs(Number(document.querySelector('.cp-hero-stage').dataset.position) - t) < .055, target.t);
      return lens(stage);
    }
    const a = await pointAt(start);
    const first = await screenshot(page, 'fabric-point-start');
    const b = await pointAt(end);
    const changed = await artworkDifference(page, first, await screenshot(page, 'fabric-point-end'), area);
    assert.ok(Math.hypot(a.x - b.x, a.y - b.y) > 80 && changed > 200);
    const slider = page.getByRole('slider', { name: '沿裁边查看位置' });
    await slider.focus();
    await slider.press('Home');
    const home = await lens(stage);
    await slider.press('ArrowRight');
    const right = await lens(stage);
    assert.ok(right.position > home.position && Math.hypot(right.sampleX - home.sampleX, right.sampleY - home.sampleY) > .5);
    await page.waitForTimeout(210);
    assert.deepEqual(await lens(stage), right);
    assert.equal(await page.evaluate(() => matchMedia('(prefers-reduced-motion: reduce)').matches), true);
    return { start: a.position, end: b.position, changedPixels: changed };
  });

  await scenario('narrow curtain chapter follows wheel input forward and backward on one canvas', sidePanel, 'reduce', async page => {
    await page.locator('nav button[aria-controls="cp-material-story"]').click();
    const chapter = page.locator('#cp-material-story');
    const canvas = chapter.locator('canvas');
    const steps = chapter.locator('.cp-material-script li');
    assert.equal(await steps.count(), 4);
    for (const step of await steps.all()) assert.ok(await step.isVisible(), 'Every step must remain in the reading flow');
    const labels = ['验布', '对花', '裁片', '配带'];
    const hashes = [];
    const scroller = page.locator('.cp-brand-page');
    const pane = await scroller.boundingBox();
    await page.mouse.move(pane.x + pane.width - 35, pane.y + pane.height * .75);
    // Use the same element handle throughout so a remounted canvas fails the test.
    const artwork = await canvas.elementHandle();
    async function wheelTo(index, direction) {
      const target = steps.nth(index);
      for (let turn = 0; turn < 26 && (await target.getAttribute('data-active')) !== 'true'; turn++) {
        const before = await scroller.evaluate(el => el.scrollTop);
        await page.mouse.wheel(0, direction * 100);
        await page.waitForFunction(previous => document.querySelector('.cp-brand-page').scrollTop !== previous, before);
        await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
      }
      assert.equal(await target.getAttribute('data-active'), 'true', 'Scroll should reach ' + labels[index]);
      assert.ok((await chapter.locator('.cp-material-nav button[aria-pressed="true"]').innerText()).includes(labels[index]));
      assert.ok(await artwork.evaluate(el => el.isConnected && el.getBoundingClientRect().bottom > 0 && el.getBoundingClientRect().top < innerHeight));
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
      const png = await artwork.evaluate(el => el.toDataURL());
      const hash = createHash('sha256').update(png).digest('hex');
      await screenshot(page, 'curtain-' + (direction > 0 ? 'forward-' : 'reverse-') + index);
      return hash;
    }
    for (let i = 0; i < 4; i++) hashes.push(await wheelTo(i, 1));
    assert.equal(new Set(hashes).size, 4, 'Each step should draw a distinct inspection, alignment, cut or tieback');
    for (let i = 2; i >= 0; i--) assert.equal(await wheelTo(i, -1), hashes[i], 'Reverse scrolling should restore the same cloth');
    const lastStep = chapter.locator('.cp-material-nav button').last();
    await lastStep.focus();
    await lastStep.press('Enter');
    await chapter.locator('#cp-material-step-3[data-active="true"]').waitFor();
    assert.equal(await lastStep.getAttribute('aria-pressed'), 'true');
    return { states: labels, distinctDrawings: new Set(hashes).size };
  });

  await scenario('wide curtain cover exposes its own pattern seam and keyboard inspection', { width: 1920, height: 1080 }, 'reduce', async (page, stage) => {
    const garment = await stage.locator('image').first().getAttribute('href');
    await page.getByRole('button', { name: /窗帘家纺/ }).click();
    await page.locator('.cp-hero-stage[data-material="curtain"]').waitFor();
    const curtain = await stage.locator('image').first().getAttribute('href');
    assert.notEqual(curtain, garment);
    const slider = page.getByRole('slider', { name: '沿接缝查看位置' });
    await slider.focus();
    await slider.press('Home');
    const first = await lens(stage);
    await slider.press('End');
    const last = await lens(stage);
    assert.ok(last.position > first.position && Math.hypot(last.x - first.x, last.y - first.y) > 80);
    await screenshot(page, 'fabric-curtain-keyboard');
    return { first: first.position, last: last.position };
  });
}

module.exports = { checkOverviewMotion };
