// From Rinko-rtw, build the test bundle and run with Node 24.
// npx.cmd --yes esbuild@0.25.12 chat-sync.ts --bundle --platform=node --format=cjs --define:RINTAWA_DEV=true --alias:@rintawa/bridge=../references/rtwKit-81ffdcb/web/bridge/src/index.ts --alias:@rintawa/domain=../references/rtwKit-81ffdcb/web/domain/src/index.ts --inject:./dev-inbox.ts --outfile=build/dev/chat-sync.cjs
// node chat-sync.test.cjs
const { createChatSync } = require('./build/dev/chat-sync.cjs');
const assert = require('node:assert/strict');

async function test() {
  let timer, state = { conversation: 'dialog', player: 'Alex', port: '8765', cursor: 'old' };
  const sent = [], errors = [], events = [], runs = [];
  let gesture;
  const original = global.setTimeout;
  global.setTimeout = cb => { timer = cb; return 0; };
  const client = {
    getState: async () => state,
    setState: async next => { state = next; },
    query: async (_, data) => {
      const arg = JSON.parse(new TextDecoder().decode(data));
      const reply = v => [new TextEncoder().encode(JSON.stringify(v))];
      if (arg.method === 'recent') return reply({ok:true,value:{conversation:{title:'Test',lastEntryId:'at-start'}}});
      if (arg.method === 'page') {
        if (arg.after === 'entry1') return reply({ok:true,value:{items:[]}});
        assert.equal(arg.after, 'at-start');
        const items = ['user','assistant'].map((role,i) => ({
          entryId: 'entry'+i, messageId:'message'+i, message:{role,text:'test '+i}
        }));
        return reply({ok:true,value:{items}});
      }
      if (arg.inbox) return reply({messages:[{ id:'pre-existing',text:'old' }],gesture});
      const ok = value => reply({ok:true,value});
      if (_ === 'rintawa/events/v1') {
        events.push(arg);
        return ok({subscribed:true,status:'accepted'});
      }
      if (arg.method === 'get-execution') return ok({
        profileId:require('./dev-profile.json').stockProfileId, inputSchema:'test',config:{context:[{binding:'events',required:false},{binding:'character-output'}]}
      });
      if (arg.method === 'begin') {
        runs.push(arg.input);
        return ok({status:'pending',operation:arg.operation,deadlineMillis:10000});
      }
      if (arg.method === 'status') return ok({status:'completed',progress:[],next:null,result:null,error:null});
      if (arg.chat) sent.push(arg.chat);
      return reply({delivered:true});
    },
  };
  try {
    const sync = await createChatSync(client, s => { if (s) errors.push(s); });
    await sync.start({conversation:'dialog',player:'Alex',botId:'Rin',port:8765,remember:true});
    timer();
    await new Promise(resolve=>setImmediate(resolve));
    await sync.stop();
    assert.deepEqual(errors,[]);
    assert.deepEqual(sent.map(s=>s.role),['start','user','assistant','stop']);
    assert.equal(sent[0].botId,'Rin');
    assert.equal(sent[0].remember,true);
    assert.equal(sent[2].botId,'Rin');
    assert.equal(state.cursor,'entry1');
    const link = {conversation:'dialog',player:'Alex',botId:'Rin',port:8765,actorId:'rin-actor'};
    const tick = async () => { timer(); await new Promise(resolve=>setImmediate(resolve)); };
    gesture = {id:'1',source:'minecraft',botId:'Rin',conversationId:'dialog',kind:'petted'};
    await sync.start(link);
    await tick();
    await sync.stop();
    assert.equal(events.length,0);
    await sync.start({...link,reactions:true});
    gesture.botId = 'other';
    await tick();
    assert.equal(events.length,0);
    gesture.botId = 'Rin';
    await tick();
    await tick();
    gesture.id = '2';
    await tick();
    await sync.stop();
    assert.deepEqual(errors,[]);
    assert.deepEqual(events.map(e=>e.op),['subscribe','publish','unsubscribe']);
    assert.equal(events[1].event.recipient,'rin-actor');
    assert.equal(events[1].event.type,'minecraft.petted');
    assert.equal(runs.length,1);
    assert.deepEqual(runs[0].config.context.map(c=>c.binding),['character-output','events']);
    assert.equal(runs[0].config.context[1].required,true);
    assert.equal(runs[0].request.trigger.kind,'continue');
    assert.equal(runs[0].request.minecraftReaction,'rin-actor');
  } finally { global.setTimeout=original; }
}
test().then(()=>console.log('Rintawa sync OK'));
