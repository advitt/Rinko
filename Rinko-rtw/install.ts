import { msg, put, t, type Label } from './i18n';
import type { Client } from '@rintawa/bridge';
import { minecraftRequest } from './minecraft-client';
import { origins, type Offer } from './releases';

type Result = {
  error?:string; targets?:{mode:string;compatible:boolean;path:string}[];
  pending?:boolean; cancelled?:boolean; root?:string; ticket?:number;
  phase?:string; file?:string; progress?:number; path?:string;
  keep?:string[]; backup?:string[]; install?:string[]; backupPath?:string;
};

const errors: Record<string,Label> = {
  'choose-instance':msg('folderHint'),
  'folder-denied':msg('folderDenied'),
  'folder-missing':msg('folderMissing'),
  'file-error':msg('fileError'),
  'too-many':msg('tooMany'),
  'too-large':msg('tooLarge'),
  'incompatible':msg('incompatible'),
  'bad-jar':msg('badJar'),
  'fabric-conflict':msg('fabricConflict'),
  'invalid-name':msg('invalidName'),
  'exists':msg('exists'),
  'changed':msg('changed'),
  'restore':msg('restore'),
  'permission-required':msg('allowDownloads'),
  'release-limit':msg('downloadLimit'),
  'unreachable':msg('modDownloadFailed'),
  'invalid-response':msg('interrupted'),
  'release-forbidden':msg('downloadDenied'),
  'release-redirect':msg('linkExpired'),
  'installing':msg('installing'),
  'refresh-releases':msg('refreshReleases'),
  'stale':msg('recheckInstance'),
};

export function setupInstaller(client:Client, selected:()=>Offer|undefined, lock:(value:boolean)=>void, onPick:()=>void) {
  const button=(id:string)=>document.getElementById(id) as HTMLButtonElement;
  const el=(id:string)=>document.getElementById(id)!;
  const open=button('open-installer'), close=button('setup-close'), panel=el('setup-panel');
  const pick=button('pick-folder'), note=el('setup-note'), action=button('install-action'), changes=el('changes');
  const meter=el('install-progress') as HTMLProgressElement;
  let reviewed=0, busy=false, enabled=false;
  function reset() {
    reviewed=0;
    changes.hidden=meter.hidden=action.hidden=true;
    panel.hidden=true;
    open.hidden=false;
    note.dataset.state='';
    put(note,'');
    el('change-list').replaceChildren();
    el('change-path').textContent='';
  }
  function controls() {
    close.disabled=busy;
    open.disabled=pick.disabled=action.disabled=busy||!enabled;
  }
  function setBusy(value:boolean) {
    busy=value;
    lock(value);
    controls();
  }
  async function ask(op:string,args:Record<string,unknown>={}) {
    // Writing a pack can occupy a runtime task longer than a transport query.
    // Only re-read the same ticket, never replay a file operation.
    for(let attempt=0;;attempt++) {
      let res:Result;
      try {res=await minecraftRequest<Result>(client,{port:0,install:{op,...args}});}
      catch(err) {
        if(op!=='status'||attempt>=4)throw err;
        await new Promise(resolve=>setTimeout(resolve,350*(attempt+1)));
        continue;
      }
      if(res.error) throw Error(res.error);
      return res;
    }
  }
  async function run(fn:()=>Promise<void>) {
    if(busy) return;
    setBusy(true);
    try {await fn();}
    catch(err) {
      const code=err instanceof Error?err.message:'';
      reset();
      panel.hidden=false; open.hidden=true;
      note.dataset.state='error';
      put(note,errors[code]||msg('checkFolder'));
      if(code==='permission-required'||code==='folder-denied') {
        const files=code==='folder-denied';
        await client.request('ui.request-permissions',{componentId:'backend',runtime:[files?'file-access':'http-request'],
          secretRead:[],httpOrigins:files?[]:origins}).catch(()=>{});
      }
    } finally {setBusy(false);}
  }
  const wait=()=>new Promise(resolve=>setTimeout(resolve,220));
  close.onclick=()=>{reset();open.focus();};
  open.onclick=pick.onclick=()=>void run(async()=>{
    const offer=selected();
    if(!offer)return;
    onPick();
    reset();
    open.hidden=true;panel.hidden=false;
    put(note,msg('pickInRintawa'));
    let res=await ask('pick');
    while(res.pending){await wait();res=await ask('selection');}
    if(res.cancelled){reset();return;}
    if(!res.root)throw Error('folder-missing');
    // Inspect only this new grant. Never select the first installation from
    // a launcher directory, even if there is just one compatible instance.
    put(note,msg('checkingInstance'));
    const root=res.root;
    const {targets}=await ask('targets',{root,direct:true});
    if(targets?.length!==1 || targets[0].mode!=='existing')throw Error('choose-instance');
    if(!targets[0].compatible)throw Error('incompatible');
    await track(await ask('preview',{root,target:0,id:offer.id,name:''}));
  });
  function preview(result: Result, ticket:number) {
    const list=el('change-list');
    list.replaceChildren();
    for (const [label,files] of [[msg('install'),result.install],[msg('backUp'),result.backup],[msg('keep'),result.keep]] as const) {
      for(const file of files||[]) {
        const row=document.createElement('li'), tag=document.createElement('b');
        put(tag,label);
        row.append(tag,' · '+file);list.append(row);
      }
    }
    el('change-path').textContent=result.path||'';
    changes.hidden=false;
    if(!result.install?.length&&!result.backup?.length){
      put(note,msg('upToDate'));
      action.hidden=true;
      return;
    }
    reviewed=ticket;
    action.hidden=false;
    put(note,msg('closeGame'));
    put(action,result.backup?.length?msg('updateBackup'):msg('install'));
  }
  action.onclick=()=>void run(async()=>{
    if(!reviewed)return;
    const ticket=reviewed;
    reviewed=0;
    action.hidden=true;
    put(note,msg('loadingMods'));
    await track(await ask('confirm',{ticket}));
  });
  async function track(res:Result) {
    const ticket=res.ticket;
    if(!ticket)throw Error('stale');
    for(;;) {
      await wait();
      const state=await ask('status',{ticket});
      if(state.phase==='ready'){preview(state,ticket);return;}
      if(state.phase==='loading') {
        meter.hidden=false; meter.value=state.progress||0;
        if(state.file)put(note,msg('verifyFile',{name:state.file}));
      } else if(state.phase==='done'){
        reset();
        panel.hidden=false;open.hidden=true;
        note.dataset.state='done';
        const path=state.path ?? '';
        put(note,() => t('modsInstalled',{path})+(state.backupPath?' '+t('backupPath',{path:state.backupPath}):''));
        return;
      } else if(state.phase!=='scan') throw Error('stale');
    }
  }
  return {reset,get visible(){return !panel.hidden;},enable(value:boolean){
    enabled=value;
    controls();
  }};
}
