/* Browser acceptance for the current Compose screenshot gallery. */
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { chromium } = require(process.env.NOVUM_PLAYWRIGHT || 'playwright');

const root = path.resolve(__dirname, '../..');
const reportPath = path.join(root, 'build/verification-current-gallery.json');
const screenshotPath = path.join(root, 'build/current-preview-verified.png');
const report = { passed: false, groups: 0, states: 0, images: [], interactions: [], viewports: [], pageErrors: [] };

async function main() {
  const browser = await chromium.launch({
    headless: true,
    executablePath: process.env.NOVUM_BROWSER || 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  });
  try {
    const page = await browser.newPage({ viewport: { width: 1100, height: 1100 }, colorScheme: 'dark' });
    page.on('pageerror', error => report.pageErrors.push(error.message));
    await page.goto(pathToFileURL(path.join(root, 'docs/ui-preview-current/index.html')).href);
    const frame = page;
    const preview = frame.locator('#novum-current-preview');
    await preview.waitFor({ state: 'visible' });
    assert.equal(await preview.getAttribute('data-initialized'), 'true');
    const data = JSON.parse(await frame.locator('#novum-current-data').textContent());
    assert.equal(data.groups.length, 13, 'All 13 page groups are available');
    const states = data.groups.flatMap(group => group.states.map(state => ({ ...state, groupId: group.id })));
    assert.equal(states.length, 56, 'All 56 current page states are available');
    for (const [groupId, id] of [['home', 'home-indicator'], ['settings', 'settings-home-order']]) {
      assert.ok(states.some(state => state.id === id && state.groupId === groupId), 'Missing preview ' + id);
    }
    report.groups = data.groups.length;
    report.states = states.length;
    const groupPicker = frame.locator('[data-role="group"]');
    const statePicker = frame.locator('[data-role="state"]');
    const image = frame.locator('[data-role="image"]');
    const spots = frame.locator('[data-role="hotspots"]');
    const currentState = () => statePicker.inputValue();
    async function select(id) {
      const state = states.find(value => value.id === id);
      assert.ok(state, 'Known state: ' + id);
      if (await groupPicker.inputValue() !== state.groupId) await groupPicker.selectOption(state.groupId);
      if (await currentState() !== id) await statePicker.selectOption(id);
      assert.equal(await currentState(), id);
      const dimensions = await image.evaluate(async element => {
        await element.decode();
        return { width: element.naturalWidth, height: element.naturalHeight, complete: element.complete };
      });
      assert.ok(dimensions.complete && dimensions.width > 0 && dimensions.height > 0, 'Decoded image for ' + id);
      assert.equal(await frame.locator('[data-role="error"]').isVisible(), false, 'No screenshot load error for ' + id);
      return dimensions;
    }
    for (const state of states) {
      const dimensions = await select(state.id);
      report.images.push({ id: state.id, ...dimensions, hotspots: state.hotspots.length });
    }

    await select('home');
    await spots.getByRole('button', { name: '媒体库', exact: true }).click();
    assert.equal(await currentState(), 'libraries');
    await frame.locator('[data-role="back"]').click();
    assert.equal(await currentState(), 'home');
    report.interactions.push('Home media-library hotspot and Back');

    await select('search-results');
    await spots.getByRole('button', { name: /搜索范围/ }).click();
    assert.equal(await currentState(), 'search-category');
    await spots.getByRole('button', { name: '电影', exact: true }).click();
    assert.equal(await currentState(), 'search-results');
    report.interactions.push('Search results scope opens category; movie returns to results');

    await select('player-exit');
    await spots.getByRole('button', { name: '取消', exact: true }).click();
    assert.equal(await currentState(), 'player');
    await select('player-exit');
    await spots.getByRole('button', { name: '退出', exact: true }).click();
    assert.equal(await currentState(), 'detail');
    report.interactions.push('Player exit Cancel and Exit');

    async function clickSpot(name, expected) {
      await spots.getByRole('button', { name, exact: true }).click();
      assert.equal(await currentState(), expected);
    }
    await select('player');
    const tools = [
      ['字幕', 'player-subtitles'], ['音轨', 'player-audio'], ['弹幕', 'player-danmaku'],
      ['版本', 'player-versions'], ['更多', 'player-playback'],
    ];
    assert.equal(await spots.getByRole('button').count(), tools.length, 'Only OSD tools link to captured panels');
    for (const [label, target] of tools) {
      await clickSpot(label, target);
      await frame.locator('[data-role="back"]').click();
      assert.equal(await currentState(), 'player');
    }
    report.interactions.push('All five OSD tools open their captured panel and return to the OSD');

    await select('home');
    assert.equal(await spots.getByRole('button', { name: /^推荐第 / }).count(), 0);
    await clickSpot('详情', 'detail');
    await clickSpot('沈岚 · 饰 林晴', 'detail-cast');
    assert.equal(await spots.getByRole('button', { name: /^(收藏|标为已看)$/ }).count(), 0);
    await clickSpot('夏桐 · 导演', 'person');
    report.interactions.push('Home details and cast navigation without false media actions');

    await select('login');
    await clickSpot('Jellyfin', 'login-server');
    await clickSpot('保存并继续', 'login-password');
    await select('login');
    await clickSpot('Emby', 'login-server');
    await clickSpot('保存并继续', 'login-password');
    await select('login');
    await clickSpot('UHDNow', 'login-methods');
    await clickSpot('登录码', 'login-server');
    await clickSpot('保存并继续', 'login-code');
    await clickSpot(/更换服务器/, 'login-server');
    await clickSpot('保存并继续', 'login-code');
    await select('login-methods');
    await clickSpot('账号密码', 'login-password');
    await clickSpot(/更换服务器/, 'login-server');
    await clickSpot('保存并继续', 'login-password');
    report.interactions.push('Server setup and server changes preserve the selected login method');

    const alternate = frame.locator('[data-role="alternate"]');
    await select('settings-network');
    await alternate.click();
    assert.equal(await currentState(), 'settings-network-readings');
    await alternate.click();
    assert.equal(await currentState(), 'settings-network');
    await clickSpot('团队管理', 'team');
    await alternate.click();
    assert.equal(await currentState(), 'team-actions');
    await clickSpot(/^集合封面/, 'team-covers');
    await clickSpot(/^返回/, 'team');
    await clickSpot(/^成员列表/, 'team-members-filters');
    await alternate.click();
    assert.equal(await currentState(), 'team-members');
    await clickSpot(/^preview-member/, 'team-member');
    await clickSpot(/^编辑成员/, 'team-edit');
    await clickSpot(/^返回/, 'team-member');
    report.interactions.push('Network readings, team actions, covers, members and editing navigation');

    await select('settings');
    await frame.locator('[data-role="zoom"]').click();
    const zoom = frame.locator('[data-role="zoom-dialog"]');
    assert.equal(await zoom.isVisible(), true);
    await frame.locator('[data-role="zoom-image"]').evaluate(element => element.decode());
    const range = frame.locator('[data-role="zoom-range"]');
    await range.focus();
    await range.press('Home');
    await range.press('ArrowRight');
    await range.press('ArrowRight');
    assert.equal(await range.inputValue(), '150');
    assert.equal(await frame.locator('[data-role="zoom-value"]').textContent(), '150%');
    assert.equal(await frame.locator('[data-role="zoom-image"]').evaluate(element => element.style.width), '150%');
    await frame.locator('[data-role="zoom-close"]').click();
    assert.equal(await zoom.isVisible(), false);
    assert.equal(await frame.locator('[data-role="zoom"]').evaluate(element => document.activeElement === element), true);
    report.interactions.push('Zoom dialog, keyboard range at 150%, focus restored on close');

    const note = frame.locator('[data-role="note"]');
    const noteText = '浏览验证临时意见，验证后清空';
    await note.fill(noteText);
    await select('home');
    await select('settings');
    assert.equal(await note.inputValue(), noteText, 'Notes survive navigation');
    await frame.locator('[data-role="copy"]').click();
    await frame.locator('[data-role="status"]').filter({ hasText: /已复制意见汇总|已选中汇总/ }).waitFor();
    const copiedStatus = await frame.locator('[data-role="status"]').textContent();
    const fallback = frame.locator('[data-role="copy-fallback"]');
    if (await fallback.isVisible()) {
      assert.ok((await frame.locator('[data-role="copy-text"]').inputValue()).includes(noteText));
      report.interactions.push('Copy opinions uses selectable fallback in sandbox');
    } else {
      assert.equal(copiedStatus, '已复制意见汇总');
      report.interactions.push('Copy opinions succeeds through clipboard');
    }
    await note.fill('');
    await frame.locator('[data-role="copy"]').click();
    await frame.locator('[data-role="status"]').filter({ hasText: /已复制意见汇总|已选中汇总/ }).waitFor();
    if (await fallback.isVisible()) {
      assert.equal(await frame.locator('[data-role="copy-text"]').inputValue(), 'Novum 当前界面：尚未填写意见。');
    }
    await select('home');
    await select('settings');
    assert.equal(await note.inputValue(), '', 'Temporary opinions are cleared');
    report.interactions.push('Opinion navigation persistence, summary, and clearing');

    await select('home');
    await frame.locator('[data-role="show-hotspots"]').check();
    assert.equal(await frame.locator('[data-role="stage"]').getAttribute('data-hotspots'), 'true');
    await frame.locator('[data-role="show-hotspots"]').uncheck();
    report.interactions.push('Hotspot visibility switch');

    for (const width of [1100, 736, 320]) {
      await page.setViewportSize({ width, height: 1100 });
      const overflow = await preview.evaluate(element => ({
        viewport: document.documentElement.clientWidth,
        scroll: document.documentElement.scrollWidth,
        root: element.getBoundingClientRect().width,
        outer: document.body.scrollWidth,
      }));
      assert.ok(overflow.scroll <= overflow.viewport + 1, 'No horizontal overflow at ' + width + ': ' + JSON.stringify(overflow));
      report.viewports.push({ width, ...overflow });
    }
    await page.setViewportSize({ width: 1100, height: 1100 });
    await select('home');
    await page.screenshot({ path: screenshotPath, fullPage: true });
    assert.deepEqual(report.pageErrors, [], 'Browser has no uncaught JavaScript errors');
    report.passed = true;
  } finally {
    await browser.close();
  }
}

main().catch(error => {
  report.failure = error.stack || String(error);
  process.exitCode = 1;
}).finally(async () => {
  await fs.mkdir(path.dirname(reportPath), { recursive: true });
  await fs.writeFile(reportPath, JSON.stringify(report, null, 2) + '\n');
  console.log(JSON.stringify({ passed: report.passed, groups: report.groups, states: report.states, interactions: report.interactions.length, report: reportPath, failure: report.failure || null }));
});
