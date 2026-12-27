// Run after the dev bundle is built. Requires Playwright with Chromium.
// Keep the panel, domain clients, sync and actions real. Mock only the RTW host.
const {chromium} = require(process.env.PLAYWRIGHT_PATH || 'playwright');
const {readFileSync} = require('node:fs');
const assert = require('node:assert/strict');

function host() {
  const mock = window.mock = {
    online: true, allowed: false, installerRequests: [], listeners: [], requests: 0, approvals: [], sent: [], players: ['Alex'],
    bots: [{id: 'rin', name: 'Рин'}, {id: 'yuki', name: 'Юки'}],
    actors: {a: ['Рин', 'Юки'], b: ['Сия'], c: []}, title: {a: 'Дом у озера', b: 'Экспедиция', c: 'Пустая сцена'},
  };
  window.mockConnect = async () => ({
    initialState: {}, getState: async () => ({}), setState: async state => { mock.saved = state; },
    onPermissionsChanged: callback => { mock.listeners.push(callback); mock.changed=()=>mock.listeners.forEach(f=>f()); },
    request: async (method, args) => {
      if (method === 'asset-store.begin-upload') { mock.bytes=''; return 'asset'; }
      if (method === 'asset-store.append-upload') { mock.bytes+=atob(args.bytes); return; }
      if (method === 'asset-store.finish-upload') {
        const bytes=Uint8Array.from(mock.bytes, s=>s.charCodeAt(0));
        const sha=await crypto.subtle.digest('SHA-256',bytes);
        const digest=Array.from(new Uint8Array(sha),b=>b.toString(16).padStart(2,'0')).join('');
        return {digest:'sha256:'+(mock.badHash?'0'.repeat(64):digest),size:String(bytes.length),mediaType:'application/octet-stream'};
      }
      if (method === 'ui.asset-download') { mock.download=args.name; return; }
      if (method === 'ui.asset-download-status') return {status: mock.cancelDownload ? 'idle':'ready'};
      if (method !== 'ui.request-permissions') throw Error(method);
      if (args.httpOrigins?.[0]==='https://api.github.com') {
        mock.origins=args.httpOrigins;
        mock.canFetch=true;
        setTimeout(()=>mock.changed(),20);
        return;
      }
      if (args.httpOrigins?.[0]==='http://127.0.0.1:18765') {
        mock.canOpen=true;
        setTimeout(()=>mock.changed(),20);
        return;
      }
      mock.requests++;
      mock.allowed = true;
      mock.changed();
    },
    query: async (_, data) => {
      const arg = JSON.parse(new TextDecoder().decode(data));
      const reply = v => [new TextEncoder().encode(JSON.stringify(v))];
      const ok = value => reply({ok: true, value});
      if (arg.github) {
        if (!mock.canFetch) return reply({error:'permission-required'});
        const op = arg.github;
        if (op.op==='list') return reply(mock.disconnected ? {error:'unreachable'} : {ticket:1});
        if (op.op==='jar') {
          mock.remoteId=op.id;
          mock.jarAttempts=(mock.jarAttempts||0)+1;
          if (mock.dropOnce) { mock.dropOnce=false; return reply({error:'unreachable'}); }
          if (mock.limited) return reply({error:'release-limit'});
          return reply({ticket:2});
        }
        if (op.ticket===2) return reply({chunk:mock.corrupt?'504b0304ff':'504b03040'+mock.remoteId});
        const digestFor = async id => {
          const hash = await crypto.subtle.digest('SHA-256',new Uint8Array([80,75,3,4,id]));
          return 'sha256:'+Array.from(new Uint8Array(hash),b=>b.toString(16).padStart(2,'0')).join('');
        };
        if (mock.empty) return reply({entries:[]});
        return reply({entries:[
          {id:2,version:'0.2.83-hug.16',channel:'dev',size:5,digest:await digestFor(2)},
          {id:1,version:'0.3.0',channel:'main',size:5,digest:await digestFor(1)},
          {id:5,version:'0.2.83-hug.15',channel:'dev',size:5,digest:await digestFor(5)},
          {id:4,version:'0.2.83-hug.14',channel:'dev',size:5,digest:await digestFor(4)},
          {id:6,version:'0.2.83-hug.12',channel:'dev',size:5,digest:await digestFor(6)},
          {id:3,version:'invalid/name',channel:'dev',size:5,digest:await digestFor(3)}]});
      }
      if (arg.open_installer) {
        mock.installerRequests.push(arg);
        if (!mock.canOpen) return reply({error:'permission-required'});
        if (mock.installerOffline) return reply({error:'unreachable'});
        return reply(arg.open_installer.check_only ? {opened:true} : {opening:true});
      }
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
      if (arg.chat?.role==='stop' && mock.brokenStop) return reply({error:'unreachable'});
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
      return reply({status: {players: mock.players, bots: mock.bots, savedBot:mock.savedBot, controlEnabled: true}});
    },
  });
}

async function test(page) {
  const read = path => readFileSync(path, 'utf8');
  const js = read('build/dev/main.js');
  assert.match(js, /await connectPanel\(/);
  assert.doesNotMatch(js, /payload-|dataset\.versions/);
  const files={};
  const exe=Buffer.from('MZmock-windows-installer');
  const installer={size:exe.length, digest:'sha256:'+require('node:crypto').createHash('sha256').update(exe).digest('hex'),base64:exe.toString('base64')};
  Object.assign(files,{
    '/': ['text/html', read('package/web/index.html').replace('__RINKO_VERSION__','0.2.22')],
    '/windows-installer.js':['text/javascript','export default '+JSON.stringify(installer)+';'],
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
  });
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
  async function checkWordmark() {
    const title = page.getByRole('heading',{name:'Rinko',exact:true,level:1});
    const wordmark = title.locator('.wordmark');
    const bounds = await wordmark.boundingBox();
    assert.ok(bounds && bounds.width <= 71 && bounds.height <= 21 && bounds.height >= 16);
    assert.equal(await wordmark.locator('#Letters path').count(),5);
    assert.equal(await wordmark.locator('#Cube path').count(),3);
    assert.ok(await wordmark.evaluate(el=>getComputedStyle(el.querySelector('#R')).fill===getComputedStyle(el).color));
    assert.ok(await page.isVisible('header > .block'));
  }
  await checkWordmark();
  assert.equal(await page.evaluate(() => mock.requests), 0);
  assert.equal(await value('conversation'), 'a');
  assert.equal(await page.locator('#conversation option').count(), 3);
  assert.match(await label('toggle'), /Разрешить/);
  assert.equal(await label('hint'), '');
  assert.equal(await page.isVisible('#world-info'),false);
  assert.equal(await label('world-label'),'');
  assert.equal(await page.isVisible('#open-note'),false);
  await page.screenshot({path:'build/dev/permission.png',fullPage:true});
  await page.evaluate(()=>window.setTheme('light'));
  await page.setViewportSize({width:350,height:690});
  await checkWordmark();
  await page.screenshot({path:'build/dev/access10.png',fullPage:true});
  await page.evaluate(()=>window.setTheme('dark'));
  await page.setViewportSize({width:520,height:430});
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
  await page.click('#settings summary');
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
  await page.click('#settings summary');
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
  assert.match(await label('world-label'), /Жду запуска мира/);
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
  // An offline player must never receive a tool grant.
  assert.ok(await page.evaluate(() => mock.queueCleared && !mock.approvals.some(a=>a.player==='Sam')));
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
  await page.click('#settings summary');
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
  await page.evaluate(()=>{ mock.noWorldSave=false;mock.bots=[{id:'yuki',name:'Юки'}];mock.savedBot={id:'rin',name:'Рин',boundConversation:'a'}; });
  await click('refresh');
  assert.equal(await page.isChecked('#remember'),false);
  if(!await page.isVisible('#remember')) await page.click('#settings summary');
  await page.check('#remember');
  assert.match(await label('hint'),/Рин.*Юки/);
  await page.check('#reactions');
  await select('conversation','a');
  assert.equal(await page.isChecked('#remember'),false);
  assert.equal(await page.isChecked('#reactions'),false);
  await click('toggle');
  await page.evaluate(()=>{mock.brokenStop=true;});
  await click('toggle');
  assert.match(await label('errors'),/отключение/);
  assert.match(await label('toggle'),/Повторить/);
  await page.evaluate(()=>{mock.brokenStop=false;});
  await click('toggle');
  assert.equal(await label('status'),'Готово к подключению');
  // Show installation options without a running world. A late world and
  // a later bot spawn must not require a button click, or start an AI run.
  const sent = await page.evaluate(() => { mock.online=false; return mock.sent.length; });
  await click('refresh');
  assert.ok(await page.isVisible('#install'));
  assert.equal(await page.locator('#release option').count(),0);
  assert.match(await label('release-note'),/разрешите доступ/);
  for (const id of ['release','download-jar']) assert.ok(await page.isDisabled('#'+id));
  assert.ok(await page.isHidden('#open-installer'));
  assert.ok(await page.isEnabled('#save-installer'));
  assert.ok(await page.isHidden('#release'));
  assert.match(await label('setup-version'),/hug\.12/);
  await page.evaluate(()=>{ mock.badHash=true; });
  await page.click('#save-installer');
  await page.waitForFunction(()=>!document.querySelector('#save-installer').disabled);
  assert.match(await label('download-notice'),/не прошёл проверку/);
  assert.equal(await page.evaluate(()=>mock.download),undefined);
  await page.evaluate(()=>{ mock.badHash=false; });
  await page.click('#save-installer');
  await page.waitForFunction(()=>!document.querySelector('#save-installer').disabled);
  assert.equal(await page.evaluate(()=>mock.download),'Rinko-Setup.exe');
  assert.equal(await page.evaluate(()=>mock.bytes),exe.toString());
  assert.match(await label('download-notice'),/Запустите Rinko-Setup/);
  assert.equal(await page.evaluate(()=>mock.canFetch),undefined);
  await page.click('#check-releases');
  await page.waitForFunction(()=>document.querySelector('#release').options.length===5);
  assert.equal(await value('release'),'0.2.83-hug.16');
  assert.deepEqual(await page.evaluate(()=>mock.origins),
    ['https://api.github.com','https://github.com','https://release-assets.githubusercontent.com']);
  assert.equal(await page.evaluate(()=>mock.installerRequests.length),0);
  assert.ok(await page.isHidden('#setup-version'));
  assert.ok(await page.isVisible('#release'));
  await page.click('#open-installer');
  await page.waitForFunction(()=>mock.installerRequests.length >= 3 && !document.querySelector('#open-installer').disabled);
  assert.equal(await page.isVisible('#open-note'),false);
  assert.equal(await label('open-note'),'');
  assert.match(await label('open-installer'),/Открыть установщик/);
  assert.equal(await page.locator('#download-kit,#kit-size').count(),0);
  assert.deepEqual(await page.locator('.setup-actions button, #download-jar').evaluateAll(rows=>rows.map(el=>el.id)),['open-installer','save-installer','download-jar']);
  const guide=await page.locator('.guide').textContent();
  assert.doesNotMatch(guide,/ZIP|скачай комплект/i);
  assert.match(guide,/Если вы запустили Ринтаву/);
  assert.match(guide,/Выберите сборку или создайте новую/);
  assert.ok(await page.evaluate(()=>document.querySelector('#download-jar').getBoundingClientRect().top -
    document.querySelector('#open-installer').getBoundingClientRect().bottom <= 9));
  const requests=await page.evaluate(()=>mock.installerRequests);
  assert.equal(requests.length,3);
  assert.equal(requests[1].open_installer.check_only,false);
  assert.equal(requests[2].open_installer.check_only,true);
  assert.equal(requests[1].port,18765);
  assert.equal(requests[1].open_installer.version,'0.2.83-hug.16');
  assert.match(requests[1].open_installer.colors,/^R1\|L/);
  await page.selectOption('#release','0.2.83-hug.12');
  await page.evaluate(()=>{mock.installerOffline=true;mock.cancelDownload=true;});
  await page.click('#open-installer');
  await page.waitForFunction(()=>document.querySelector('#open-note').textContent.includes('Скачайте установщик'));
  assert.ok(await page.isHidden('#open-installer'));
  assert.ok(await page.isVisible('#save-installer span'));
  await page.click('#save-installer');
  await page.waitForFunction(()=>!document.querySelector('#save-installer').disabled);
  assert.equal(await page.evaluate(()=>mock.download),'Rinko-Setup-0.2.83-hug.12.exe');
  assert.match(await label('download-notice'),/отменено/);
  assert.equal(await page.evaluate(()=>mock.installerRequests.at(-1).open_installer.version),'0.2.83-hug.12');
  assert.ok(await page.isEnabled('#download-jar'));
  await page.click('#download-jar');
  await page.waitForFunction(() => !document.querySelector('#download-jar').disabled);
  assert.equal(await page.evaluate(() => mock.download),'rinko-0.2.83-hug.12.jar');
  assert.match(await label('download-notice'),/отменено/);
  await page.selectOption('#release','0.2.83-hug.15');
  await page.evaluate(()=>{mock.installerOffline=false;mock.cancelDownload=false;window.setTheme('dark');});
  await page.click('#save-installer');
  await page.waitForFunction(()=>!document.querySelector('#save-installer').disabled);
  assert.equal(await page.evaluate(()=>mock.download),'Rinko-Setup-0.2.83-hug.15_dark.exe');
  await page.click('#open-installer');
  await page.waitForFunction(()=>!document.querySelector('#open-installer').disabled);
  assert.match(await page.evaluate(()=>mock.installerRequests.at(-1).open_installer.colors),/^R1\|D\|151222\|211b35/);
  await page.click('#download-jar');
  await page.waitForFunction(()=>!document.querySelector('#download-jar').disabled);
  assert.equal(await page.evaluate(()=>mock.download),'rinko-0.2.83-hug.15.jar');
  assert.match(await label('download-notice'),/Замените .*mods/);
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
  await page.click('#check-releases');
  await page.waitForFunction(()=>!document.querySelector('#check-releases').disabled);
  assert.match(await label('release'),/main/);
  assert.equal(await value('release'),'0.2.83-hug.15');
  assert.equal(await page.locator('#release option').count(),5);
  assert.match(await label('release'),/dev/);
  await page.selectOption('#release','0.2.83-hug.14');
  await page.click('#download-jar');
  await page.waitForFunction(()=>!document.querySelector('#download-jar').disabled);
  assert.equal(await page.evaluate(()=>mock.download),'rinko-0.2.83-hug.14.jar');
  assert.equal(await page.evaluate(()=>mock.remoteId),4);
  await page.selectOption('#release','0.3.0');
  assert.equal(await page.locator('#download-kit').count(),0);
  await page.evaluate(()=>{mock.limited=true;mock.jarAttempts=0;});
  await page.click('#download-jar');
  await page.waitForFunction(()=>!document.querySelector('#download-jar').disabled);
  assert.match(await label('download-notice'),/Лимит GitHub\. Повторите/);
  assert.equal(await page.evaluate(()=>mock.jarAttempts),1);
  await page.evaluate(()=>{mock.limited=false;});
  await page.evaluate(()=>{mock.corrupt=true;mock.download='';});
  await page.click('#download-jar');
  await page.waitForFunction(()=>!document.querySelector('#download-jar').disabled);
  assert.equal(await page.evaluate(()=>mock.download),'');
  assert.match(await label('download-notice'),/проверку/);
  await page.evaluate(()=>{mock.corrupt=false;mock.dropOnce=true;mock.jarAttempts=0;});
  await page.click('#download-jar');
  await page.waitForFunction(()=>!document.querySelector('#download-jar').disabled);
  assert.equal(await page.evaluate(()=>mock.download),'rinko-0.3.0.jar');
  assert.equal(await page.evaluate(()=>mock.jarAttempts),2);
  await page.evaluate(()=>{mock.disconnected=true;});
  await page.click('#check-releases');
  await page.waitForFunction(()=>document.querySelector('#release-note').textContent.includes('недоступен'));
  assert.equal(await page.locator('#release option').count(),0);
  assert.equal(await label('jar-size'),'');
  for (const id of ['release','open-installer','download-jar']) assert.ok(await page.isDisabled('#'+id));
  assert.ok(await page.isEnabled('#save-installer'));
  await page.evaluate(()=>{mock.disconnected=false; mock.empty=true;});
  await page.click('#check-releases');
  await page.waitForFunction(()=>document.querySelector('#release-note').textContent.includes('пока нет'));
  assert.ok(await page.isDisabled('#download-jar'));
  await page.evaluate(()=>{mock.empty=false;});
  await page.click('#check-releases');
  await page.waitForFunction(()=>!document.querySelector('#download-jar').disabled);
  assert.equal(await value('release'),'0.2.83-hug.16');
  await page.evaluate(()=>{ mock.bots=[]; mock.online=true; mock.players=['Alex']; });
  await page.waitForFunction(() => document.querySelector('#world-label').textContent.includes('Мир найден'),null,{timeout:6500});
  await idle();
  assert.ok(await page.isHidden('#install'));
  assert.match(await label('hint'),/Создайте бота командой \/bot spawn/);
  await page.evaluate(()=>{ mock.bots=[{id:'new-id',name:'NewBot'}]; });
  await page.waitForFunction(()=>document.querySelector('#bots').value==='new-id',null,{timeout:6500});
  assert.equal(await page.evaluate(() => mock.sent.length),sent);
  await page.click('#show-install');
  assert.ok(await page.isVisible('#install'));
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
