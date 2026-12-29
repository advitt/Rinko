// From Rinko-rtw, build the test bundle and run with Node 24.
// npx.cmd --yes esbuild@0.25.12 chat-sync.ts --bundle --platform=node --format=cjs --define:RINTAWA_DEV=true --alias:@rintawa/bridge=../references/rtwKit-fc5566e/web/bridge/src/index.ts --alias:@rintawa/domain=../references/rtwKit-fc5566e/web/domain/src/index.ts --inject:./dev-inbox.ts --outfile=build/dev/chat-sync.cjs
// node chat-sync.test.cjs
const { createChatSync } = require('./build/dev/chat-sync.cjs');
const assert = require('node:assert/strict');

async function test() {
  let timer, state = { conversation: 'dialog', player: 'Alex', port: '8765', cursor: 'old' };
  const sent = [], errors = [], events = [], runs = [];
  let gesture, expression;
  const original = global.setTimeout;
  global.setTimeout = cb => { timer = cb; return 0; };
  const provider = {instanceId:'test-executor',componentId:'backend',activation:'7'};
  const client = {
    request: async (name,target) => {
      assert.equal(name,'runtime-context.selected-providers');
      assert.deepEqual(target,{id:'rintawa.execution',version:3});
      return [provider];
    },
    queryPeer: async (name,data,owner) => {
      assert.equal(name,'rintawa/execution/v3');
      assert.deepEqual(owner,provider);
      return client.query(name,data);
    },
    getState: async () => state,
    setState: async next => { state = next; },
    query: async (_, data) => {
      const arg = JSON.parse(new TextDecoder().decode(data));
      const reply = v => [new TextEncoder().encode(JSON.stringify(v))];
      if (arg.method === 'recent') return reply({ok:true,value:{conversation:{title:'Test',lastEntryId:'at-start'}}});
      if (arg.method === 'get-message') {
        assert.equal(arg.expectedRevision,'1');
        return reply({ok:true,value:{expression}});
      }
      if (arg.method === 'page') {
        if (arg.after === 'entry1') return reply({ok:true,value:{items:[]}});
        assert.equal(arg.after, 'at-start');
        const items = ['user','assistant'].map((role,i) => ({
          entryId: 'entry'+i, messageId:'message'+i, attribution:{name:'Rin',actorId:'rin-actor'},
          message:{role,text:'*улыбается* test '+i,revision:'1'}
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
    // Chat-only links still have a session, but no assigned speaker.
    assert.equal(sent[2].botId,undefined);
    assert.equal(sent[2].sessionId,sent[0].sessionId);
    assert.equal(sent[0].sessionId.length,36);
    assert.equal(state.cursor,'entry1');
    const link = {conversation:'dialog',player:'Alex',botId:'Rin',port:8765,actorId:'rin-actor'};
    const tick = async () => { timer(); await new Promise(resolve=>setImmediate(resolve)); };
    gesture = {id:'1',source:'minecraft',botId:'Rin',conversationId:'dialog',kind:'petted'};
    await sync.start({...link,motion:'shy'});
    await tick();
    await sync.stop();
    assert.equal(sent[4].motion.shyness,.95);
    assert.equal(sent[5].cue,undefined);
    assert.deepEqual(sent[6].cue,{emotion:'happy',intensity:.7,durationMs:3000,focus:'player'});
    assert.equal(sent[6].sessionId,sent[4].sessionId);
    assert.equal(sent[4].sessionId.length,36);
    assert.equal(events.length,0);
    expression={emotion:'fear',intensity:.5,face:{gaze:'away'}};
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
    assert.equal(runs[0].config.characterExpressions,true);
    // A reconnect resumes the saved cursor, without replaying the last reply.
    assert.equal(sent.at(-2).role,'start');
    assert.equal(state.cursor,'entry1');
    assert.deepEqual(runs[0].config.context.map(c=>c.binding),['character-output','events']);
    assert.equal(runs[0].config.context[1].required,true);
    assert.equal(runs[0].request.trigger.kind,'continue');
    assert.equal(runs[0].request.minecraftReaction,'rin-actor');
    assert.equal(sent.at(-2).contacts,true);
    assert.equal(sent[0].contacts,false);
    await sync.start({...link,actorId:'someone-else'});
    await tick();
    await sync.stop();
    assert.equal(sent.at(-4).motion,undefined);
    assert.equal(sent.at(-2).cue,undefined);
    assert.notEqual(sent.at(-2).sessionId,sent[4].sessionId);
    assert.equal(sync.reactionsEnabled,true);
    for(const result of ['completed','declined','cancelled']) {
      gesture={id:crypto.randomUUID(),source:'minecraft',botId:'Rin',conversationId:'dialog',
        kind:'contact',zone:'pair',type:'hug',result};
      await sync.start({...link,reactions:true});
      const before=runs.length;
      await tick();
      await tick();
      await sync.stop();
      assert.equal(runs.length,before+1);
      const event=events.at(-2).event;
      assert.equal(event.type,'minecraft.contact');
      assert.equal(event.recipient,'rin-actor');
      assert.equal(event.payload.zone,'pair');
      assert.equal(event.payload.type,'hug');
      assert.equal(event.payload.result,result);
      assert.ok(event.payload.description);
    }
    gesture=undefined;
    sync.reactionsEnabled=false;
    await sync.start(link);
    await sync.stop();
    const reopened=await createChatSync(client,()=>{});
    assert.equal(reopened.reactionsEnabled,false);
    reopened.reactionsEnabled=true;
    await reopened.start(link);
    await reopened.stop();
    assert.equal((await createChatSync(client,()=>{})).reactionsEnabled,true);

    await checkDelivery(client,()=>timer());
    await checkHistory(client,()=>timer());
    await checkJobDelivery(client,()=>timer());

    // A saved execution with no recoverable handle must be skippable before
    // reconnecting. Never re-run it or acknowledge a different queue entry.
    const stalled={conversation:'old-chat',event:'old-command',messageId:'m',entryId:'e',phase:'execution'};
    const oldState={conversation:stalled.conversation,player:'Alex',port:'8765',cursor:'before',inboxHead:'last',
      executor:'Rin/old-actor//server-a/off',receipt:JSON.stringify(stalled)};
    const queue=[{id:'old-command',text:'first'},{id:'next-command',text:'second'}];
    const log=[];
    let offlineState=oldState;
    let rejectAck=false;
    const recoveryClient={
      getState:async()=>offlineState, setState:async next=>{offlineState=next;},
      query:async (_, data)=>{
        const arg=JSON.parse(new TextDecoder().decode(data));
        const reply=v=>[new TextEncoder().encode(JSON.stringify(v))];
        if (arg.chat) {
          assert.equal(arg.chat.conversationId,'old-chat');
          assert.equal(arg.chat.actorId,'old-actor');
          assert.equal(arg.chat.serverId,'server-a');
          assert.equal(arg.chat.remember,false);
          log.push(arg.chat.role);
          return reply({delivered:true});
        }
        if (arg.clear_inbox) return reply({cleared:true});
        assert.equal(arg.inbox,'Alex');
        const ack=arg.inbox_binding.head;
        if (ack) {
          assert.equal(ack,stalled.event);
          if (rejectAck) return reply({error:'stale-session'});
          assert.equal(queue[0].id,ack);
          queue.shift();
          log.push('ack');
        }
        return reply({messages:queue});
      }
    };
    const recovery=await createChatSync(recoveryClient,()=>{});
    assert.equal(recovery.pendingChat(8765,'server-a'),'old-chat');
    assert.equal(recovery.pendingChat(8766,'server-a'),undefined);
    assert.equal(recovery.pendingChat(8765,'server-b'),undefined);
    await assert.rejects(recovery.skip(8765,'server-b'));
    assert.deepEqual(log,[]);
    rejectAck=true;
    await assert.rejects(recovery.skip(8765,'server-a'));
    assert.deepEqual(log,['start','stop']);
    assert.equal(offlineState.receipt,oldState.receipt);
    rejectAck=false;
    queue.reverse();
    await assert.rejects(recovery.skip(8765,'server-a'));
    assert.equal(queue.length,2);
    queue.reverse();
    log.length=0;
    await recovery.skip(8765,'server-a');
    assert.deepEqual(log,['start','ack','stop']);
    assert.equal(offlineState.inboxHead,'old-command');
    assert.equal(offlineState.receipt,undefined);
    assert.equal(offlineState.executor,oldState.executor);
    assert.equal(offlineState.cursor,oldState.cursor);
    assert.deepEqual(queue.map(p=>p.id),['next-command']);
    assert.equal((await createChatSync(recoveryClient,()=>{})).pendingChat(8765,'server-a'),undefined);
    await assert.rejects(recovery.skip(8765,'server-a'));
    assert.deepEqual(log,['start','ack','stop']);
    offlineState={...oldState,run:JSON.stringify({operation:'existing'})};
    assert.equal((await createChatSync(recoveryClient,()=>{})).pendingChat(8765,'server-a'),undefined);
  } finally { global.setTimeout=original; }
}
async function checkDelivery(base,tick) {
  const id=()=>crypto.randomUUID();
  const link={conversation:id(),player:'Alex',botId:id(),actorId:id(),port:8765,serverId:id()};
  const operation='a'.repeat(43);
  const reply=value=>[new TextEncoder().encode(JSON.stringify(value))];
  const ok=value=>reply({ok:true,value});
  let state={},allocated,entries=[],executions=0,failAck=false,failPart=false,stale=false,pages=0;
  const queue=[],sent=[],acks=[],errors=[];
  let saving,resume;
  let hold,releaseFirst,refuse,exhausted;
  let configUnavailable=false,offline=false,refuseOnce=false,appends=0;
  const client={...base,
    getState:async()=>state,
    setState:async next=>{
      state=next;
      if (saving && next.inboxHead===queue[0]?.id && next.inboxHead) {
        saving();
        await new Promise(resolve=>{resume=resolve});
      }
    },
    queryPeer:(name,data)=>client.query(name,data),
    async query(_,data) {
      const a=JSON.parse(new TextDecoder().decode(data));
      if (a.chat) {
        if(a.chat.role==='assistant') sent.push(a.chat);
        if(failPart && a.chat.speech?.index===1) {
          failPart=false;
          return reply({error:'unreachable'});
        }
        return reply({delivered:true});
      }
      if(a.clear_inbox) return reply({cleared:true});
      if(a.inbox) {
        if(offline) throw Error('unavailable');
        if(stale) return reply({error:'stale-session'});
        const head=a.inbox_binding.head;
        if(head) {
          assert.equal(state.inboxHead,head);
          // ACKs for the previous event may repeat while the next message
          // has a saved receipt. Never ACK the pending event itself.
          if(state.receipt) assert.notEqual(JSON.parse(state.receipt).event,head);
          acks.push(head);
          if(queue[0]?.id===head) queue.shift();
          if(failAck) {failAck=false; throw Error('lost ACK response')}
        }
        return reply({messages:queue});
      }
      switch(a.method) {
        case 'recent': return ok({conversation:{title:'Test',lastEntryId:'tail',revision:'1'}});
        case 'get-roles': return ok({playerId:'alex'});
        case 'get-actors': return ok({items:[{actorId:'alex',name:'Alex'}]});
        case 'allocate': return ok(allocated=[id(),id()]);
        case 'begin-attributed-append': appends++; return ok({status:'pending',operation,itemIds:allocated});
        case 'get-execution':
          if(configUnavailable) {configUnavailable=false; throw Error('unavailable');}
          return ok({profileId:id(),inputSchema:'test',config:{}});
        case 'begin':
          if(refuseOnce) {
            refuseOnce=false;
            return reply({ok:false,error:{code:'unavailable',outcome:'not-started'}});
          }
          if (refuse) {
            refuse=false;
            return reply({ok:false,error:{code:'provider-cooldown',outcome:'not-started'}});
          }
          executions++;
          return ok({status:'pending',operation:a.operation,deadlineMillis:1000});
        case 'status':
          if (a.operation!==operation && exhausted) {
            exhausted=false;
            return ok({status:'failed',progress:[],next:null,result:null,
              error:{code:'output-token-limit',outcome:'unknown'}});
          }
          if (a.operation!==operation && hold) {
            hold=false;
            await new Promise(resolve=>{releaseFirst=resolve});
          }
          return ok(a.operation===operation
          ? {status:'committed',itemIds:allocated} : {status:'completed',progress:[],next:null,result:null,error:null});
        case 'release': return ok({});
        case 'get-message': return ok({expression:{emotion:'fear',intensity:.5}});
        case 'page': if(offline) throw Error('unavailable'); pages++; return ok({items:entries});
        default: throw Error(a.method);
      }
    }
  };
  let disconnected=0;
  const sync=await createChatSync(client,s=>{if(s) errors.push(s)},()=>disconnected++);
  await sync.start(link);
  const first=id(),second=id();
  queue.push({id:first,text:'one'},{id:second,text:'two'});
  failAck=true;
  await tick();
  await sync.stop();
  assert.deepEqual(acks,[first,first]);
  assert.deepEqual(queue.map(p=>p.id),[second]);
  assert.equal(executions,1);
  await sync.start(link);
  const saved=new Promise(resolve=>{saving=resolve});
  const polling=tick();
  await Promise.race([saved,polling.then(()=>{throw Error(errors.join(' '))})]);
  const stopping=sync.stop();
  assert.equal(queue.length,1);
  resume();
  await Promise.all([polling,stopping]);
  assert.equal(queue.length,0);
  assert.equal(executions,2);
  assert.equal(acks.at(-1),second);
  saving=undefined;
  await sync.start(link);
  // Even with the first AI reply suspended, both appends reach Chat and are ACKed.
  const third=id(),fourth=id();
  queue.push({id:third,text:'построй мост'});
  hold=true;
  const slow=tick();
  await new Promise(resolve=>setImmediate(resolve));
  assert.ok(releaseFirst);
  assert.equal(queue.length,0);
  queue.push({id:fourth,text:'через обрыв'});
  await tick();
  assert.equal(queue.length,0);
  assert.equal(executions,4);
  assert.equal(state.inboxHead,fourth);
  releaseFirst();
  await slow;
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(state.inboxHead,fourth);
  assert.equal(state.receipt,undefined);
  refuse=true;
  queue.push({id:id(),text:'до отказа'},{id:id(),text:'после отказа'});
  await tick();
  assert.equal(sync.blocked,false);
  assert.equal(queue.length,1);
  await tick();
  assert.equal(queue.length,0);
  assert.equal(executions,5);
  exhausted=true;
  queue.push({id:id(),text:'лимит ответа'});
  await tick();
  await new Promise(resolve=>setImmediate(resolve));
  await tick();
  assert.equal(sync.blocked,false);
  assert.equal(queue.length,0);
  assert.equal(executions,6);
  assert.ok(['en','ru'].some(lang=>errors.includes(require('./locales/'+lang+'.json').outputTokenLimit)),
    JSON.stringify(errors));
  const text='я'.repeat(19999)+'🙂 конец';
  entries=[{entryId:id(),messageId:id(),attribution:{actorId:link.actorId,name:'Rin'},
    message:{role:'assistant',revision:'1',text}}];
  failPart=true;
  await tick();
  assert.equal(state.cursor,'tail');
  await tick();
  assert.equal(state.cursor,entries[0].entryId,JSON.stringify([errors,sent.length]));
  assert.equal(sent[0].messageId,sent[2].messageId);
  assert.equal(sent[1].messageId,sent[3].messageId);
  const parts=sent.slice(2);
  assert.equal(parts.map(p=>p.text).join(''),text);
  assert.ok(parts.every(p=>p.text.isWellFormed()));
  for (const [index,p] of parts.entries()) {
    assert.deepEqual(p.speech,{id:entries[0].messageId,index,count:parts.length,length:text.length});
    assert.equal(p.cue?.emotion,index===0?'fear':undefined);
  }
  entries=[];
  const savedAppends=appends;
  configUnavailable=true;
  refuseOnce=true;
  queue.push({id:id(),text:'сделай кровати'});
  for(let i=0;i<2;i++) {
    await tick();
    assert.equal(JSON.parse(state.receipt).phase,'committed');
    assert.equal(sync.blocked,false,JSON.stringify([i,errors.at(-1)]));
    assert.equal(executions,6);
  }
  await tick();
  assert.equal(executions,7);
  assert.equal(queue.length,0);
  assert.equal(appends,savedAppends+1);
  assert.equal(state.receipt,undefined);
  offline=true;
  const past=errors.length;
  await tick();
  assert.equal(errors.length,past);
  await tick();
  assert.ok(['en','ru'].some(lang=>errors.at(-1)===require('./locales/'+lang+'.json').serviceUnavailable));
  offline=false;
  const before=pages;
  stale=true;
  await tick();
  assert.equal(pages,before);
  assert.equal(disconnected,1);
  await sync.stop();
}
async function checkJobDelivery(base,tick) {
  const id=()=>crypto.randomUUID();
  const link={conversation:id(),player:'Alex',port:8765,serverId:id(),actorId:id(),actorName:'Rin',botId:id()};
  const reply=value=>[new TextEncoder().encode(JSON.stringify(value))];
  const ok=value=>reply({ok:true,value});
  const sent=[],entries=[],appends=[];
  let allocated, attempts=0;
  const client={...base,getState:async()=>({}),setState:async()=>{},
    async query(_,data) {
      const a=JSON.parse(new TextDecoder().decode(data));
      if (a.chat) {
        if (a.chat.role==='assistant') sent.push(a.chat);
        return reply({delivered:true});
      }
      if (a.inbox) return reply({messages:[]});
      if (a.clear_inbox) return reply({cleared:true});
      switch(a.method) {
        case 'recent': return ok({conversation:{title:'Test',revision:'2',lastEntryId:null}});
        case 'allocate': return ok(allocated=[id(),id()]);
        case 'begin-attributed-append':
          appends.push(a);
          assert.equal(a.attribution.actorId,link.actorId);
          assert.equal(a.attribution.kind,'actor');
          return ok({status:'pending',operation:'b'.repeat(43),itemIds:allocated});
        case 'status':
          if (++attempts===1) return ok({status:'failed',reason:'stale-context'});
          entries.push({...appends.at(-1),message:{role:'assistant',text:appends.at(-1).text}});
          return ok({status:'unknown',itemIds:allocated});
        case 'get-message':
          return entries.length ? ok({...entries[0].message,attribution:entries[0].attribution})
            :reply({ok:false,error:{code:'not-found'}});
        case 'page': return ok({items:a.after?[]:entries});
        case 'release': return ok({});
        default: throw Error('Unexpected call '+a.method);
      }
    }};
  const errors=[];
  const sync=await createChatSync(client,s=>{if(s)errors.push(s)});
  const {sessionId}=await sync.start(link);
  const task=id();
  sync.finishTask(id(),task,'stale session');
  sync.finishTask(sessionId,task,'Мост готов!');
  sync.finishTask(sessionId,task,'duplicate');
  for(let i=0;i<5;i++) await tick();
  assert.deepEqual(errors,[]);
  assert.equal(appends.length,2);
  assert.deepEqual(appends.map(a=>a.messageId),[allocated[0],allocated[0]]);
  assert.deepEqual(sent.map(x=>x.text),['Мост готов!']);
  assert.equal(sent[0].botId,link.botId);
  assert.equal(sent[0].character,'Rin');
  await sync.stop();
}

async function checkHistory(base,tick) {
  const id=()=>crypto.randomUUID();
  const link={conversation:id(),player:'Alex',port:8765,serverId:id(),actorId:id(),botId:id()};
  const reply=value=>[new TextEncoder().encode(JSON.stringify(value))];
  const ok=value=>reply({ok:true,value});
  const entry=(role,text,name)=>({entryId:id(),messageId:id(),message:{role,text},attribution:name?{name}:null});
  const user=entry('user','построй мост');
  const answer=entry('assistant','я'.repeat(25400)+'🙂','Rin');
  const older=entry('assistant','раньше','Rin');
  const live=entry('assistant','новый ответ','Rin');
  const latest={conversation:{title:'Test'},head:answer.entryId,older:user.entryId,
    items:[user,entry('system','internal'),entry('assistant','  '),answer]};
  let state={},historyBefore,next=[];
  const packets=[],errors=[],cursors=[],calls=[];
  const client={...base,getState:async()=>state,setState:async value=>{state=value},
    async query(_,data) {
      const a=JSON.parse(new TextDecoder().decode(data));
      if(a.chat) {
        assert.ok(data.length<48*1024);
        packets.push(a.chat);
        if(a.chat.archive?.last) historyBefore=undefined;
        return reply({delivered:true});
      }
      if(a.inbox) return reply({messages:[],supportsHistory:true,historyBefore});
      if(a.clear_inbox) return reply({cleared:true});
      calls.push(a.method);
      if(a.method==='recent') {
        if(!a.before) return ok(latest);
        assert.equal(a.before,user.entryId);
        return ok({conversation:latest.conversation,items:[older],head:older.entryId,older:null});
      }
      if(a.method==='page') {
        cursors.push(a.after);
        return ok({items:next.splice(0)});
      }
      throw Error(a.method);
    }
  };
  const sync=await createChatSync(client,s=>{if(s) errors.push(s)});
  await sync.start(link);
  assert.equal(state.cursor,answer.entryId);
  assert.deepEqual(packets.map(m=>m.role),['start','history','history']);
  const parts=packets.slice(1);
  assert.ok(parts.every(p=>!p.cue && !p.speech && p.archive.older===user.entryId));
  assert.deepEqual(parts.map(p=>[p.archive.index,p.archive.last]),[[0,false],[1,true]]);
  const rows=parts.flatMap(p=>p.archive.rows);
  assert.deepEqual(rows[0],{id:user.messageId,mine:true,name:'Alex',text:user.message.text});
  assert.equal(rows.slice(1).map(r=>r.text).join(''),answer.message.text);
  assert.ok(rows.slice(1).every(r=>r.name==='Rin' && !r.mine));
  historyBefore=user.entryId;
  next.push(live);
  await tick();
  assert.equal(packets[3].archive.before,user.entryId);
  assert.equal(packets[3].archive.rows[0].text,older.message.text);
  assert.equal(packets[4].messageId,live.messageId);
  await tick();
  assert.deepEqual(cursors,[answer.entryId,live.entryId]);
  assert.deepEqual(calls,['recent','recent','page','page']);
  assert.deepEqual(errors,[]);
  await sync.stop();
  latest.items.push(live);
  latest.head=live.entryId;
  await sync.start(link);
  await tick();
  assert.equal(cursors.at(-1),live.entryId);
  assert.equal(packets.filter(p=>p.role==='assistant').length,1);
  await sync.stop();
}
test().then(()=>console.log('Rintawa sync OK'));
