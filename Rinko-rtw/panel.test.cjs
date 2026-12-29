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
      if (method === 'ui.asset-download') { mock.download=args.name; mock.downloadDigest=args.reference.digest; return; }
      if (method === 'ui.asset-download-status') return {status: mock.cancelDownload ? 'idle':'ready'};
      if (method !== 'ui.request-permissions') throw Error(method);
      if (args.httpOrigins?.[0]==='https://api.github.com') {
        mock.origins=args.httpOrigins;
        mock.canFetch=true;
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
        if (op.op==='list') {
          mock.releaseChecks=(mock.releaseChecks||0)+1;
          mock.manual=op.manual;
          if (mock.cache) return reply(mock.cache);
          return reply(mock.disconnected ? {error:'unreachable'} : {ticket:1});
        }
        if(op.op==='update') {
          mock.chosenUpdate=mock.updates.find(x=>x.id===op.id);
          return reply(mock.rejectUpdate?{error:'bad-payload'}:{ticket:10+op.id});
        }
        if(op.op==='import') {
          if (mock.chosenUpdate.kind!=='panel'||op.ticket!==10+mock.chosenUpdate.id) throw Error('wrong update');
          mock.imports=(mock.imports||0)+1;
          return reply(mock.noImport?{error:'import-permission'}:{imported:mock.chosenUpdate.digest});
        }
        if(op.ticket>=10) return reply({chunk:mock.chosenUpdate.bytes});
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
        return reply({updates:mock.updates,entries:[
          {id:2,version:'0.2.83-hug.16',channel:'dev',size:5,digest:await digestFor(2)},
          {id:1,version:'0.3.0',channel:'main',size:5,digest:await digestFor(1)},
          {id:5,version:'0.2.83-hug.16',channel:'dev',size:5,digest:await digestFor(5)},
          {id:4,version:'0.2.83-hug.14',channel:'dev',size:5,digest:await digestFor(4)},
          {id:6,version:'0.2.83-hug.12',channel:'dev',size:5,digest:await digestFor(6)},
          {id:3,version:'invalid/name',channel:'dev',size:5,digest:await digestFor(3)}]});
      }
      if (arg.open_installer) {
        mock.launch = arg;
        return reply({opened:true});
      }
      if (arg.install) {
        const op=arg.install;
        mock.installerRequests.push(op);
        if(op.op==='pick')return reply({pending:true});
        if(op.op==='selection')return reply(mock.cancelPick?{cancelled:true}:{root:mock.folder||'prism'});
        if(op.op==='targets'){
          if(!op.direct)throw Error('Expected a single folder');
          if(op.root==='instances')return reply({error:'choose-instance'});
          return reply({targets:[{mode:'existing',path:op.root==='mods'?'':'.minecraft/mods',compatible:op.root!=='wrong'}]});
        }
        if(op.op==='preview'){mock.done=false;return reply({ticket:4});}
        if(op.op==='confirm'){mock.done=true;return reply({ticket:4});}
        if(op.op==='status' && mock.done && !mock.lostStatus){mock.lostStatus=true;return [];}
        if(op.op==='status')return reply(mock.done?{phase:'done',path:'instances/Дом у озера/.minecraft/mods'}:
          {phase:'ready',path:mock.folder==='mods'?'mods':'Дом у озера/.minecraft/mods',install:['rinko-0.2.83-hug.12.jar','byakushiki-0.2.5.jar'],
           backup:['rinko-0.2.83-hug.11.jar'],keep:['fabric-api-0.116.9+1.21.1.jar']});
        throw Error(op.op);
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
        case 'recent': return ok({conversation: {title: mock.title[arg.conversationId], revision:'1',lastEntryId: 'x'}, items: []});
        case 'allocate': return ok(mock.ids=[crypto.randomUUID(),crypto.randomUUID()]);
        case 'begin-attributed-append':
          mock.reports.push(arg);
          return ok({status:'pending',operation:'t'.repeat(43),itemIds:mock.ids});
        case 'status': return ok({status:'committed',itemIds:mock.ids});
        case 'release': return ok({});
        case 'page': {
          const last=mock.reports?.at(-1);
          return ok({items:last && arg.after!==last.entryId ? [{...last,message:{role:'assistant',text:last.text}}]:[]});
        }
      }
      if (arg.active_chat) return reply({chat: {conversation:'a', title: mock.title.a}});
      if (arg.chat?.role==='stop' && mock.brokenStop) return reply({error:'unreachable'});
      if (arg.chat && mock.offlinePlayer) return reply({error:'player-offline'});
      if (arg.chat?.role === 'start' && arg.chat.remember && mock.noWorldSave)
        return reply({error:'binding-unavailable'});
      if (arg.chat) { mock.sent.push(arg.chat); return reply({delivered: true}); }
      if (arg.inbox) return reply({messages: []});
      if (arg.tools?.closeSession) {
        mock.closed=arg.tools.sessionId;
        return reply({operations:[{tool:'follow_player',operationId:'unreported',state:'cancelled'},
          {tool:'perform_steps',operationId:'bridge',state:'failed',reason:'not-enough-items',
           progress:{done:1,total:2,placed:0,bridgeStock:{required:49,available:39}}}]});
      }
      if (arg.tools?.name==='task_status') {
        const operationId=arg.tools.arguments.operationId;
        if (operationId==='cobble') return reply({result:{operationId,state:'completed',tool:'collect_item',
          botId:mock.approvals.at(-1).bot,resource:{item:'minecraft:cobblestone',target:24,current:24}}});
        if (operationId==='beds' || operationId==='no-wool') return reply({result:{operationId,
          state:operationId==='beds'?'completed':'failed',tool:'perform_steps',botId:mock.approvals.at(-1).bot,
          progress:{done:operationId==='beds'?5:4,total:5,placed:0,transferred:2}}});
        if (operationId==='logs') return reply({result:{operationId,state:'completed',tool:'bring_item',
          botId:mock.approvals.at(-1).bot,dropped:4}});
        const state=operationId==='old'?'cancelled':operationId==='partial'?'failed':mock.finished?'completed':'running';
        return reply({result:{operationId,state,tool:'perform_steps',botId:mock.approvals.at(-1).bot,
          progress:{done:state==='completed'?2:1,total:2,placed:state==='failed'?17:56},reason:state==='failed'?'path-blocked':undefined}});
      }
      if (arg.tools) return reply({tools: [{name:'get_bot_state', enabled:true, description:'State',
        inputSchema: {required:['botId'], properties:{}}}]});
      if (arg.action_approval) { mock.approvals.push(arg.action_approval); return reply({lastAction:null,watch:mock.watch}); }
      if (arg.clear_inbox || arg.clear_actions) {
        if (arg.clear_inbox) mock.queueCleared = true;
        if (arg.clear_actions) {
          mock.actionsCleared = true;
          mock.revoked = arg.clear_action_id;
        }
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

  Object.assign(files,{
    '/': ['text/html', read('package/web/index.html').replaceAll('__RINKO_VERSION__','0.2.31').replaceAll('__SETUP_VERSION__','0.2.83-hug.12')],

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
  for(const [os,magic] of [['windows','MZ'],['linux','PK']]){
    const bytes=Buffer.from(magic+'installer');
    const digest='sha256:'+require('node:crypto').createHash('sha256').update(bytes).digest('hex');
    files['/'+os+'-installer.js']=['text/javascript','export default '+JSON.stringify({digest,size:bytes.length,base64:bytes.toString('base64')})];
  }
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
  const locales=['en','de','fr','es','pt-BR','zh-Hans','ja','ru'];
  const catalog=locale=>JSON.parse(read('locales/'+locale+'.json'));
  const setLocale=async locale=>{
    await page.evaluate(tag=>{
      localStorage.setItem('rintawa.locale',tag);
      dispatchEvent(new StorageEvent('storage',{key:'rintawa.locale'}));
    },locale);
    const strings=catalog(locale);
    assert.equal(await page.locator('html').getAttribute('lang'),locale);
    assert.equal(await label('install-title'),strings.modHeading);
    assert.equal(await page.locator('#refresh').getAttribute('title'),strings.refresh);
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),locale+' overflow');
    return strings;
  };
  for(const locale of locales) {
    const table=catalog(locale);
    assert.deepEqual(Object.keys(table).sort(),Object.keys(catalog('en')).sort());
    const tokens=s=>(s.match(/\{\w+\}/g)||[]).sort();
    for(const [key,source] of Object.entries(catalog('en'))) {
      assert.ok(table[key].trim(),locale+' '+key);
      assert.deepEqual(tokens(table[key]),tokens(source),locale+' '+key);
    }
  }
  await idle();
  async function checkWordmark() {
    assert.equal(await page.locator('h1').textContent(),catalog('ru').connectionTitle);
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
  assert.equal(await page.isChecked('#reactions'), true);
  assert.equal(await page.isChecked('#remember'), true);
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
  await page.screenshot({path:'build/dev/mobile.png', fullPage:true});
  await page.uncheck('#reactions');
  await click('refresh');
  assert.equal(await page.isChecked('#reactions'), false);
  await page.check('#reactions');
  await click('toggle');
  assert.equal(await label('status'), 'Подключено', await label('errors'));
  assert.match(await label('connection-detail'), /Реакции на действия игрока/);
  const countBefore=await page.evaluate(()=>mock.sent.length);
  for (const locale of locales) {
    const strings=await setLocale(locale);
    assert.equal(await label('status'),strings.connected);
    assert.equal(await label('toggle'),strings.disconnect);
    assert.ok((await label('connection-detail')).includes(strings.reactions));
    assert.ok((await label('connection-detail')).includes('Юки'));
    assert.equal(await value('bots'),'yuki');
    assert.equal(await page.isChecked('#reactions'),true);
  }
  assert.equal(await page.evaluate(()=>mock.sent.length),countBefore);
  assert.equal(await page.evaluate(() => mock.sent[0].remember), true);
  assert.equal(await page.evaluate(() => mock.sent[0].actorId), 'Юки');
  assert.equal(await page.evaluate(() => mock.approvals[0].bot), 'yuki');
  assert.equal(await page.evaluate(() => mock.approvals[0].id === mock.sent[0].sessionId), true);
  await click('toggle');
  assert.equal(await page.evaluate(()=>mock.closed===mock.sent[0].sessionId && mock.revoked===mock.closed),true);
  assert.ok((await label('operations')).includes(require('./locales/ru.json').cancelled));
  assert.match(await label('operations'),/1\/2 · .*49.*39.*10/);
  assert.equal(await page.isChecked('#remember'), true);
  await page.click('#settings summary');
  await page.uncheck('#remember');
  await select('conversation', 'c');
  assert.ok(await page.isDisabled('#toggle'));
  await select('executor', '');
  assert.ok(await page.isDisabled('#reactions'));
  assert.equal(await page.isChecked('#reactions'), false);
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
  assert.equal(await label('world-label'),'');
  assert.ok(await page.isHidden('#world-info'));
  await page.click('#install-title');
  assert.ok(await page.isHidden('#launch-installer'));
  await click('refresh');
  assert.ok(await page.isHidden('#launch-installer'));
  await page.click('#install-title');
  assert.ok(await page.isVisible('#launch-installer'));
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
  await page.evaluate(()=>{
    mock.reports=[];
    mock.watch=['old','job'].map(operationId=>({operationId,name:'perform_steps',bridge:true}));
  });
  await page.waitForFunction(()=>document.querySelector('#operations').textContent.includes('56'));
  assert.equal(await page.evaluate(()=>mock.reports.length),0);
  await page.evaluate(()=>{mock.finished=true});
  await page.waitForFunction(()=>mock.sent.at(-1)?.text?.includes('56'));
  const [report]=await page.evaluate(()=>mock.reports);
  assert.deepEqual(report.attribution,{kind:'actor',actorId:'Юки',name:'Юки',generatedBy:null});
  assert.match(report.text,/Мост готов.*56/);
  assert.equal(await page.evaluate(()=>mock.sent.at(-1).messageId),report.messageId);
  await page.evaluate(()=>{mock.watch.push({operationId:'partial',name:'perform_steps',bridge:true})});
  await page.waitForFunction(()=>mock.sent.at(-1)?.text?.includes('17'));
  assert.match(await page.evaluate(()=>mock.sent.at(-1).text),/Не получилось.*препятствие.*17/);
  assert.equal(await page.evaluate(()=>mock.reports.length),2);
  await page.evaluate(()=>{mock.watch.push({operationId:'logs',name:'bring_item',bridge:false})});
  await page.waitForFunction(()=>mock.sent.at(-1)?.text?.includes('Подбирай'));
  assert.equal(await page.evaluate(()=>mock.reports.at(-1).text),'Кинула тебе 4 шт. Подбирай!');
  assert.equal(await page.evaluate(()=>mock.reports.length),3);
  await page.evaluate(()=>{mock.watch.push({operationId:'cobble',name:'collect_item',bridge:false})});
  await page.waitForFunction(()=>mock.sent.at(-1)?.text?.includes('Булыжника'));
  assert.match(await page.evaluate(()=>mock.reports.at(-1).text),/24 шт/);
  for(const id of ['no-wool','beds']) {
    await page.evaluate(operationId=>{mock.watch.push({operationId,name:'perform_steps',bridge:false,
      supplies:['tool','axe','tool','pickaxe','beds']})},id);
    await page.waitForFunction(n=>mock.reports.length>=n,id==='beds'?6:5);
    const result=await page.evaluate(()=>mock.reports.at(-1).text);
    assert.match(result,/Передала тебе каменные топор и кирку/);
    assert.equal(result.includes('Обе кровати у меня'),id==='beds');
    assert.equal(result.includes('С кроватями не вышло'),id==='no-wool');
  }
  await page.evaluate(()=>{delete mock.watch; delete mock.reports;});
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
  assert.equal(await page.isChecked('#reactions'),true);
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
  for (const id of ['release','open-installer']) assert.ok(await page.isDisabled('#'+id));
  assert.ok(await page.isVisible('#open-installer'));
  assert.ok(await page.isEnabled('#launch-installer'));
  assert.equal(await page.locator('#save-installer').count(),1);
  assert.ok(await page.isHidden('#release'));

  assert.equal(await page.evaluate(()=>mock.canFetch),undefined);
  await page.click('#check-releases');
  await page.waitForFunction(()=>document.querySelector('#release').options.length===5);
  assert.equal(await value('release'),'0.2.83-hug.16');
  assert.deepEqual(await page.evaluate(()=>mock.origins),
    ['https://api.github.com','https://github.com','https://release-assets.githubusercontent.com','https://maven.fabricmc.net']);
  assert.deepEqual(await page.evaluate(()=>mock.installerRequests),[]);
  assert.equal(await page.evaluate(()=>mock.launch), undefined);
  await page.click('#launch-installer');
  await page.waitForFunction(()=>!!mock.launch);
  const desktop=await page.evaluate(()=>mock.launch);
  assert.equal(desktop.port,18765);
  assert.equal(desktop.open_installer.version,'0.2.83-hug.16');
  assert.match(desktop.open_installer.colors,/^R1\|[LD](\|[0-9a-fA-F]{6}){12}$/);
  assert.ok(await page.isHidden('#setup-panel'));
  assert.ok(await page.isHidden('#setup-version'));
  assert.ok(await page.isVisible('#release'));
  assert.equal(await page.locator('#download-jar,#launcher,#instance,#new-instance').count(),0);
  await page.evaluate(()=>{mock.cancelPick=true;});
  await page.click('#open-installer');
  await page.waitForSelector('#open-installer:enabled');
  assert.ok(await page.isHidden('#setup-panel'));
  assert.deepEqual(await page.evaluate(()=>mock.installerRequests.map(r=>r.op)),['pick','selection']);
  await page.evaluate(()=>{mock.cancelPick=false;mock.folder='instances';});
  await page.click('#open-installer');
  await page.waitForSelector('#setup-note[data-state=error]');
  assert.match(await label('setup-note'),/папку сборки/);
  assert.ok(await page.isHidden('#install-action'));
  await page.evaluate(()=>{mock.folder='wrong';});
  await page.click('#pick-folder');
  await page.waitForSelector('#setup-note[data-state=error]');
  assert.match(await label('setup-note'),/Fabric Loader/);
  assert.ok(await page.isHidden('#install-action'));
  await page.evaluate(()=>{mock.folder='prism';});
  await page.click('#pick-folder');
  await page.waitForSelector('#changes');
  assert.match(await label('changes'),/В копию/);
  assert.deepEqual(await page.evaluate(()=>mock.installerRequests.filter(r=>r.op==='preview').map(r=>[r.root,r.target])),[['prism',0]]);
  await page.click('#install-title');
  await click('refresh');
  assert.ok(await page.isHidden('#changes'));
  await page.click('#install-title');
  assert.ok(await page.isVisible('#changes'));
  const beforeSwitch=await page.evaluate(()=>mock.installerRequests.length);
  for(const locale of locales) {
    const strings=await setLocale(locale);
    assert.equal(await label('install-action'),strings.updateBackup);
    assert.ok((await label('changes')).includes(strings.backUp));
    assert.equal(await label('change-path'),'Дом у озера/.minecraft/mods');
  }
  assert.equal(await page.evaluate(()=>mock.installerRequests.length),beforeSwitch);
  assert.equal(await page.evaluate(()=>mock.done),false);
  await page.selectOption('#release','0.2.83-hug.12');
  assert.ok(await page.isHidden('#changes'));
  assert.ok(await page.isHidden('#install-action'));
  await page.evaluate(()=>{mock.folder='mods';});
  await page.click('#open-installer');
  await page.waitForSelector('#changes');
  assert.equal(await label('change-path'),'mods');
  assert.equal(await page.evaluate(()=>mock.installerRequests.filter(r=>r.op==='preview').at(-1).id),6);
  await page.click('#install-action');
  await page.waitForSelector('#setup-note[data-state=done]');
  assert.equal(await page.evaluate(()=>mock.installerRequests.filter(r=>r.op==='confirm').length),1);
  await page.click('#setup-close');
  await page.evaluate(()=>{mock.cancelDownload=true;});

  await page.selectOption('#installer-os','windows');
  await page.click('#save-installer');
  await page.waitForSelector('#save-installer:enabled');
  assert.match(await page.evaluate(()=>mock.download),/^Rinko-Setup-0\.2\.83-hug\.12(_dark)?\.exe$/);
  assert.match(await label('download-notice'),/отменено/);
  await page.evaluate(()=>{mock.cancelDownload=false;window.setTheme('dark');mock.badHash=true;});
  await page.selectOption('#installer-os','linux');
  await page.click('#save-installer');
  await page.waitForSelector('#download-notice[data-state=error]');
  await page.evaluate(()=>{mock.badHash=false;});
  await page.click('#save-installer');
  await page.waitForSelector('#download-notice[data-state=saved]');
  assert.equal(await page.evaluate(()=>mock.download),'Rinko-Setup-Linux-0.2.83-hug.12_dark.jar');
  await page.selectOption('#release','0.3.0');
  await page.evaluate(()=>{mock.disconnected=true;});
  await page.click('#check-releases');
  await page.waitForFunction(()=>document.querySelector('#release-note').textContent.includes('недоступен'));
  assert.equal(await page.locator('#release option').count(),5);
  assert.equal(await value('release'),'0.3.0');
  assert.match(await label('release-note'), /сохранённый список/);
  for (const id of ['release','open-installer','save-installer']) assert.ok(await page.isEnabled('#'+id));
  await page.evaluate(()=>{mock.disconnected=false; mock.empty=true;});
  await page.click('#check-releases');
  await page.waitForFunction(()=>document.querySelector('#release-note').textContent.includes('пока нет'));
  assert.ok(await page.isDisabled('#open-installer'));
  await page.evaluate(()=>{mock.empty=false;});
  await page.click('#check-releases');
  await page.waitForFunction(()=>!document.querySelector('#open-installer').disabled);
  assert.equal(await value('release'),'0.2.83-hug.16');
  // Installer releases and the RTW package are independent of Minecraft JARs.
  await page.evaluate(async()=>{
    mock.updates=[];
    for (const [id,kind,bytes] of [[20,'panel','504b030445'],[21,'windows','4d5a555044'],[22,'linux','504b030455']]) {
      const data=Uint8Array.from(bytes.match(/../g),x=>parseInt(x,16));
      const hash=new Uint8Array(await crypto.subtle.digest('SHA-256',data));
      mock.updates.push({id,kind,version:'0.2.32',size:data.length,bytes,
        digest:'sha256:'+Array.from(hash,b=>b.toString(16).padStart(2,'0')).join('')});
    }
    mock.empty=mock.limited=mock.disconnected=false;
    mock.cache=null;
    mock.noImport=true;
  });
  await page.click('#updates summary');
  await page.click('#check-updates');
  await page.waitForSelector('#import-update:enabled');
  assert.match(await label('update-badge'),/0\.2\.31 → 0\.2\.32/);
  assert.equal(await page.evaluate(()=>mock.imports),undefined);
  await page.evaluate(()=>{mock.rejectUpdate=true;});
  await page.click('#save-update');
  await page.waitForSelector('#save-update:enabled');
  assert.equal(await label('update-result'),catalog('ru').updateFailed);
  await page.evaluate(()=>{mock.rejectUpdate=false;});
  await page.click('#import-update');
  await page.waitForSelector('#import-update:enabled');
  assert.equal(await label('update-result'),catalog('ru').importPermission);
  await page.evaluate(()=>{mock.noImport=false;});
  await page.click('#import-update');
  await page.waitForSelector('#import-update',{state:'hidden'});
  assert.match(await label('update-result'),/0\.2\.32/);
  assert.equal(await page.evaluate(()=>mock.imports),2);
  await page.click('#save-update');
  await page.waitForSelector('#save-update:enabled');
  assert.equal(await page.evaluate(()=>mock.download),'Rinko-0.2.32.rtw');
  for (const platform of ['windows','linux']) {
    await page.selectOption('#installer-os',platform);
    await page.click('#save-installer');
    await page.waitForSelector('#save-installer:enabled');
    assert.equal(await page.evaluate(()=>mock.chosenUpdate.kind),platform);
    assert.equal(await page.evaluate(()=>mock.downloadDigest===mock.chosenUpdate.digest),true);
  }
  await page.evaluate(()=>{mock.rejectUpdate=true;});
  await page.click('#save-installer');
  await page.waitForSelector('#save-installer:enabled');
  assert.equal(await page.evaluate(()=>mock.downloadDigest),
    'sha256:'+require('node:crypto').createHash('sha256').update('PKinstaller').digest('hex'));
  assert.ok((await label('download-notice')).includes(catalog('ru').embeddedFallback));
  await page.click('#save-update');
  await page.waitForSelector('#save-update:enabled');
  // A verified file already in the asset store can be saved while offline.
  assert.equal(await label('update-result'),catalog('ru').savedUpdate);
  await page.evaluate(()=>{mock.updates=[];mock.rejectUpdate=false;});
  await page.click('#updates summary');
  const beforeLimit = await page.evaluate(()=>{
    mock.cache={entries:[{id:0,channel:'dev',version:'0.2.83-hug.12',size:1880544,digest:'sha256:'+'a'.repeat(64)}],
      warning:'release-limit',retryAt:Date.now()+60000};
    return mock.releaseChecks;
  });
  await page.click('#check-releases');
  await page.waitForFunction(()=>document.querySelector('#release-note').textContent.includes('Лимит GitHub'));
  assert.equal(await page.evaluate(()=>mock.manual),true);
  assert.equal(await value('release'),'0.2.83-hug.12');
  assert.ok(await page.isEnabled('#open-installer'));
  assert.match(await label('release-note'),/до .*Запасной файл для скачивания — hug\.12\. Установленная версия не изменилась/);
  await page.click('#check-releases');
  assert.equal(await page.evaluate(()=>mock.releaseChecks),beforeLimit+1);
  await page.evaluate(()=>{ mock.bots=[]; mock.online=true; mock.players=['Alex']; });
  await page.waitForFunction(() => document.querySelector('#world-label').textContent.includes('Мир найден'),null,{timeout:6500});
  await idle();
  assert.ok(await page.isHidden('#launch-installer'));
  assert.match(await label('hint'),/Создайте бота командой \/bot spawn/);
  await page.evaluate(()=>{ mock.bots=[{id:'new-id',name:'NewBot'}]; });
  await page.waitForFunction(()=>document.querySelector('#bots').value==='new-id',null,{timeout:6500});
  assert.equal(await page.evaluate(() => mock.sent.length),sent);
  await page.click('#install-title');
  assert.ok(await page.isVisible('#launch-installer'));
  assert.deepEqual(errors, []);
  console.log('Minecraft panel OK');
}

(async () => {
  const browser = await chromium.launch({headless:true});
  try {
    const page = await browser.newPage({locale:'ru-RU',viewport:{width:520, height:430}});
    page.setDefaultTimeout(4000);
    await test(page);
  } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
