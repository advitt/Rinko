// Run after the dev bundle is built. Requires Playwright with Chromium.
// Keep the panel, domain clients, sync and actions real. Mock only the RTW host.
const {chromium} = require(process.env.PLAYWRIGHT_PATH || 'playwright');
const {readFileSync} = require('node:fs');
const assert = require('node:assert/strict');

function host() {
  const mock = window.mock = {
    online: true, allowed: false, requests: 0, approvals: [], sent: [], players: ['Alex'],
    bots: [{id: 'rin', name: 'Рин'}, {id: 'yuki', name: 'Юки'}],
    actors: {a: ['Рин', 'Юки'], b: ['Сия'], c: []}, title: {a: 'Дом у озера', b: 'Экспедиция', c: 'Пустая сцена'},
  };
  window.mockConnect = async () => ({
    initialState: {}, getState: async () => ({}), setState: async state => { mock.saved = state; },
    onPermissionsChanged: callback => { mock.changed = callback; },
    request: async (method, args) => {
      if (method !== 'ui.request-permissions') throw Error(method);
      mock.requests++;
      mock.allowed = true;
      mock.changed();
    },
    query: async (_, data) => {
      const arg = JSON.parse(new TextDecoder().decode(data));
      const reply = v => [new TextEncoder().encode(JSON.stringify(v))];
      const ok = value => reply({ok: true, value});
      switch (arg.method) {
        case 'list':
          return ok({items: (arg.after ? ['b','c'] : ['a']).map(id =>
            ({id, conversation: {title: mock.title[id]}})), next: arg.after ? null : 'more'});
        case 'get-roles': return ok({playerId: 'player', narratorId: 'narrator'});
        case 'get-context-members':
          if (arg.itemId === 'b' && mock.delay) await new Promise(resolve => { mock.release = resolve; });
          return ok({items: ['player', ...mock.actors[arg.itemId]]});
        case 'get-actors': return ok({items: arg.itemIds.map(actorId => ({actorId, name: actorId}))});
        case 'recent': return ok({conversation: {title: mock.title[arg.conversationId], lastEntryId: 'x'}, items: []});
        case 'page': return ok({items: []});
      }
      if (arg.active_chat) return reply({chat: {conversation:'a', title: mock.title.a}});
      if (arg.chat && mock.offlinePlayer) return reply({error:'player-offline'});
      if (arg.chat?.role === 'start' && arg.chat.remember && mock.noWorldSave)
        return reply({error:'binding-unavailable'});
      if (arg.chat) { mock.sent.push(arg.chat); return reply({delivered: true}); }
      if (arg.inbox) return reply({messages: []});
      if (arg.tools) return reply({tools: [{name:'get_bot_state', enabled:true, description:'State',
        inputSchema: {required:['botId'], properties:{}}}]});
      if (arg.action_approval) { mock.approvals.push(arg.action_approval); return reply({lastAction:null}); }
      if (arg.clear_inbox || arg.clear_actions) {
        if (arg.clear_inbox) mock.queueCleared = true;
        if (arg.clear_actions) mock.actionsCleared = true;
        return reply({cleared:true});
      }
      if (!mock.online) return reply({error:'unreachable'});
      if (!mock.allowed) return reply({error:'permission-required'});
      return reply({status: {players: mock.players, bots: mock.bots, controlEnabled: true}});
    },
  });
}

async function test(page) {
  const read = path => readFileSync(path, 'utf8');
  const js = read('build/dev/main.js');
  assert.match(js, /await connectPanel\(/);
  const files = {
    '/': ['text/html', read('package/web/index.html')],
    '/panel.css': ['text/css', read('package/web/panel.css')],
    '/main.js': ['text/javascript', js.replace('await connectPanel(', 'await testConnect(') + `
      function testConnect(onTheme) {
        window.setTheme = mode => {
          const theme = resolveTheme({mode});
          onTheme(theme, applyTheme(theme));
        };
        window.setTheme('dark');
        return window.mockConnect();
      }
    `],
  };
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  await page.route('**/*', route => {
    const file = files[new URL(route.request().url()).pathname];
    return file ? route.fulfill({contentType:file[0]+'; charset=utf-8', body:file[1]}) : route.abort();
  });
  await page.addInitScript(host);
  await page.goto('https://rinko.test/');
  const idle = async () => page.waitForFunction(() => {
    const field = id => document.getElementById(id);
    return !field('toggle').disabled || (!field('refresh').disabled &&
      !field('setup').hidden && (!field('conversation').value || !field('executor').disabled));
  });
  const click = async id => { await page.click('#'+id); await idle(); };
  const select = async (id, value) => { await page.selectOption('#'+id, value); await idle(); };
  const value = id => page.inputValue('#'+id);
  const label = id => page.textContent('#'+id);
  await idle();
  assert.equal(await page.evaluate(() => mock.requests), 0);
  assert.equal(await value('conversation'), 'a');
  assert.equal(await page.locator('#conversation option').count(), 3);
  assert.match(await label('toggle'), /Разрешить/);
  assert.equal(await label('hint'), '');
  await page.screenshot({path:'build/dev/permission.png'});
  await click('toggle');
  assert.equal(await page.evaluate(() => mock.requests), 1);
  assert.equal(await page.evaluate(() => mock.sent.length), 0);
  assert.ok(await page.isDisabled('#toggle'));
  await select('bots', 'rin');
  assert.match(await label('executor option:checked'), /Рин/);
  assert.doesNotMatch(await label('executor'), /player/);
  await select('bots', 'yuki');
  assert.match(await label('executor option:checked'), /Юки/);
  await page.evaluate(() => { mock.delay = true; });
  await page.selectOption('#conversation', 'b');
  await page.waitForFunction(() => !!mock.release);
  await select('conversation', 'a');
  await page.evaluate(() => { mock.delay = false; mock.release(); });
  assert.doesNotMatch(await label('executor'), /Сия/);
  await select('conversation', 'b');
  assert.doesNotMatch(await label('executor'), /Рин|Юки/);
  assert.match(await label('executor'), /Сия/);
  await select('conversation', 'a');
  await page.screenshot({path:'build/dev/panel.png'});
  await page.evaluate(() => window.setTheme('light'));
  await page.setViewportSize({width:320,height:680});
  await page.click('summary');
  assert.match(await label('reactions-setting'), /Реакции на действия игрока/);
  assert.equal(await page.isChecked('#reactions'), false);
  assert.equal(await page.isChecked('#remember'), true);
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
  await page.screenshot({path:'build/dev/mobile.png', fullPage:true});
  await page.check('#reactions');
  await click('toggle');
  assert.equal(await label('status'), 'Подключено', await label('errors'));
  assert.match(await label('connection-detail'), /Реакции на действия игрока/);
  assert.equal(await page.evaluate(() => mock.sent[0].remember), true);
  assert.equal(await page.evaluate(() => mock.sent[0].actorId), 'Юки');
  assert.equal(await page.evaluate(() => mock.approvals[0].bot), 'yuki');
  await click('toggle');
  assert.equal(await page.isChecked('#remember'), true);
  await page.click('summary');
  await page.uncheck('#remember');
  await select('conversation', 'c');
  assert.ok(await page.isDisabled('#toggle'));
  await select('executor', '');
  assert.ok(await page.isHidden('#errors'));
  await click('toggle');
  assert.equal(await label('status'), 'Подключено');
  assert.equal(await page.evaluate(() => mock.sent.at(-1).actorId), undefined);
  assert.equal(await page.evaluate(() => mock.sent.at(-1).remember), false);
  assert.doesNotMatch(await label('connection-detail'), /Реакции/);
  assert.equal(await page.evaluate(() => mock.approvals.length), 1);
  await click('toggle');
  await page.evaluate(() => { mock.bots.pop(); });
  await click('toggle');
  assert.match(await label('errors'), /Список изменился/);
  assert.equal(await page.evaluate(() => mock.sent.length), 4);
  await page.evaluate(() => { mock.online = false; });
  await click('refresh');
  assert.match(await label('errors'), /Открой мир/);
  assert.equal(await value('conversation'), 'c');
  await page.evaluate(() => { mock.online = true; mock.bots = []; });
  await click('refresh');
  assert.match(await label('hint'), /bot spawn/);
  await page.evaluate(() => {
    mock.bots = [{id:'rin', name:'Рин', boundConversation:'a'}];
    mock.allowed = false;
  });
  await click('refresh');
  await click('toggle');
  assert.equal(await value('conversation'), 'c');
  assert.equal(await value('bots'), 'rin');
  assert.equal(await page.isChecked('#remember'), false);
  assert.match(await label('remember-title'), /Заменить привязку/);
  assert.equal(await page.evaluate(() => mock.sent.length), 4);
  await page.evaluate(() => { mock.players = ['Alex', 'Sam']; });
  await click('refresh');
  assert.equal(await value('player'), '');
  assert.ok(await page.isDisabled('#toggle'));
  await select('player', 'Sam');
  await select('conversation', 'a');
  assert.ok(await page.isHidden('#remember-setting'));
  await select('executor', 'Юки');
  await click('refresh');
  assert.equal(await value('executor'), 'Юки');
  await page.evaluate(() => { mock.queueCleared = mock.actionsCleared = false; mock.offlinePlayer = true; });
  await click('toggle');
  assert.match(await label('errors'), /Игрок вышел/);
  assert.equal(await page.evaluate(() => mock.saved.conversation), 'c');
  assert.ok(await page.evaluate(() => mock.queueCleared && mock.actionsCleared));
  await page.evaluate(() => { mock.offlinePlayer = false; });
  await click('toggle');
  assert.equal(await page.evaluate(() => mock.sent.at(-1).player), 'Sam');
  assert.equal(await page.evaluate(() => mock.sent.at(-1).actorId), 'Юки');
  assert.equal(await page.evaluate(() => mock.sent.at(-1).remember), false);
  assert.match(await label('connection-detail'), /Сохранена в мире/);
  await click('toggle');
  // Selecting a different bot must not replace the world's only saved pair silently.
  await page.evaluate(() => { mock.bots.push({id:'yuki', name:'Юки'}); });
  await click('refresh');
  await select('bots', 'yuki');
  await page.click('summary');
  assert.equal(await page.isChecked('#remember'), false);
  await page.check('#remember');
  assert.match(await label('hint'), /будет заменена/);
  await click('refresh');
  assert.equal(await page.isChecked('#remember'), true);
  await select('conversation', 'b');
  assert.equal(await page.isChecked('#remember'), false);
  await page.check('#remember');
  await click('toggle');
  assert.equal(await page.evaluate(() => mock.sent.at(-1).remember), true);
  await click('toggle');
  await page.evaluate(() => { delete mock.bots[0].boundConversation; mock.noWorldSave = true; });
  await click('refresh');
  await click('toggle');
  assert.equal(await label('status'), 'Подключено');
  assert.match(await label('connection-detail'), /Только на этот сеанс/);
  assert.equal(await page.evaluate(() => mock.sent.at(-1).remember), false);
  await click('toggle');
  assert.deepEqual(errors, []);
  console.log('Minecraft panel OK');
}

(async () => {
  const browser = await chromium.launch({headless:true});
  try {
    const page = await browser.newPage({viewport:{width:520, height:430}});
    page.setDefaultTimeout(4000);
    await test(page);
  } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
