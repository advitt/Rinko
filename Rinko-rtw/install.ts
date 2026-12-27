import { msg, option, put, t, type Label } from './i18n';
import type { Client } from '@rintawa/bridge';
import { minecraftRequest } from './minecraft-client';
import { origins, type Offer } from './releases';

const modes = {prism:msg('prism'),folder:msg('folderMode'),modrinth:msg('modrinth'),curse:msg('curse')};
type Target = {title:string; mode:'existing'|keyof typeof modes; create:boolean;archive:boolean};
type Result = {
  error?:string; roots?:{id:string;name:string}[]; targets?:Target[];
  pending?:boolean; cancelled?:boolean; root?:string; ticket?:number;
  phase?:string; file?:string; progress?:number; path?:string; archive?:boolean; folder?:boolean;
  keep?:string[]; backup?:string[]; install?:string[]; backupPath?:string;
};

const errors: Record<string,Label> = {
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

export function setupInstaller(client:Client, selected:()=>Offer|undefined, lock:(value:boolean)=>void) {
  const button=(id:string)=>document.getElementById(id) as HTMLButtonElement;
  const el=(id:string)=>document.getElementById(id)!;
  const open=button('open-installer'), close=button('setup-close'), panel=el('setup-panel');
  const folder=el('folder') as HTMLSelectElement, pick=button('pick-folder');
  const target=el('instance') as HTMLSelectElement, name=el('new-instance') as HTMLInputElement;
  const note=el('setup-note'), action=button('install-action'), changes=el('changes');
  const meter=el('install-progress') as HTMLProgressElement;
  let targets:Target[]=[], reviewed=0, busy=false;
  function reset() {
    reviewed=0;
    changes.hidden=meter.hidden=true;
    note.dataset.state='';
    put(note,'');
    const current=targets[target.selectedIndex];
    el('new-label').hidden=!current?.create;
    action.hidden=!current;
    put(action,current?.create?msg('checkSetup'):msg('checkInstance'));
    action.disabled=busy || !selected();
  }
  function setBusy(value:boolean) {
    busy=value;
    lock(value);
    close.disabled=pick.disabled=folder.disabled=target.disabled=name.disabled=value;
    action.disabled=value||!selected();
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
      note.dataset.state='error';
      put(note,errors[code]||msg('checkFolder'));
      if(code==='permission-required'||code==='folder-denied') {
        const files=code==='folder-denied';
        await client.request('ui.request-permissions',{componentId:'backend',runtime:[files?'file-access':'http-request'],
          secretRead:[],httpOrigins:files?[]:origins}).catch(()=>{});
      }
    } finally {setBusy(false);}
  }
  async function choose() {
    targets=[];
    target.replaceChildren();
    el('instance-label').hidden=true;
    reset();
    if(!folder.value)return;
    targets=(await ask('targets',{root:folder.value})).targets||[];
    for (const [i,item] of targets.entries()) {
      const label = item.mode==='existing' ? item.title : modes[item.mode] ?? item.title;
      target.add(option(label,String(i)));
    }
    el('instance-label').hidden=!targets.length;
    reset();
  }
  async function reload(id?:string) {
    const roots=(await ask('roots')).roots||[];
    folder.replaceChildren();
    for(const root of roots)folder.add(new Option(root.name,root.id));
    if(id)folder.value=id;
    el('folder-label').hidden=!roots.length;
    el('folder-hint').hidden=!!roots.length;
    put(pick,roots.length?msg('otherFolder'):msg('pickFolder'));
    await choose();
  }
  open.onclick=()=>{
    open.hidden=true; panel.hidden=false;
    open.setAttribute('aria-expanded','true');
    void run(()=>reload(folder.value||undefined));
  };
  close.onclick=()=>{
    reset();
    panel.hidden=true; open.hidden=false;
    open.setAttribute('aria-expanded','false');
  };
  folder.onchange=()=>void run(choose);
  target.onchange=name.oninput=reset;
  const wait=()=>new Promise(resolve=>setTimeout(resolve,220));
  pick.onclick=()=>void run(async()=>{
    reset();
    put(note,msg('pickInRintawa'));
    let res=await ask('pick');
    while(res.pending){await wait(); res=await ask('selection');}
    if(res.cancelled){reset();return;}
    await reload(res.root);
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
    put(note,result.archive?msg('importHint'):msg('closeGame'));
    put(action,result.archive?msg('savePack'):result.backup?.length?msg('updateBackup'):msg('install'));
  }
  action.onclick=()=>void run(async()=>{
    const offer=selected();
    if(!offer)return;
    const confirm=reviewed!==0;
    note.dataset.state='';
    put(note,confirm?msg('loadingMods'):msg('checkingInstance'));
    const res=confirm?await ask('confirm',{ticket:reviewed}):
      await ask('preview',{root:folder.value,target:target.selectedIndex,id:offer.id,name:name.value.trim()});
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
        reset();action.hidden=true;
        note.dataset.state='done';
        const path=state.path ?? '';
        put(note,state.archive ? msg('importDone',{path}) : state.folder ? msg('setupFolder') :
          () => t('modsInstalled',{path})+(state.backupPath?' '+t('backupPath',{path:state.backupPath}):''));
        return;
      } else if(state.phase!=='scan') throw Error('stale');
    }
  });
  return {reset, enable(value:boolean){action.disabled=busy||!value;}};
}
