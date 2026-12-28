import { msg, option, put, resolve, t, type Label } from './i18n';
import type { Client } from '@rintawa/bridge';
import { minecraftRequest } from './minecraft-client';
import { origins, type Offer } from './releases';

const modes = {prism:msg('prism'),folder:msg('folderMode'),modrinth:msg('modrinth'),curse:msg('curse')};
const launchers:Record<string,{name:Label;create:keyof typeof modes;folder:string}>={
  prism:{name:'Prism Launcher / MultiMC',create:'prism',folder:'instances'},
  minecraft:{name:'Minecraft Launcher',create:'folder',folder:'.minecraft'},
  modrinth:{name:'Modrinth',create:'modrinth',folder:'profiles'},
  curse:{name:'CurseForge',create:'curse',folder:'minecraft/Instances'},
  at:{name:'ATLauncher',create:'curse',folder:'instances'},
  ftb:{name:'FTB App',create:'folder',folder:'instances'},
  gd:{name:'GDLauncher',create:'folder',folder:'instances'},
  legacy:{name:'Legacy Launcher',create:'folder',folder:'.minecraft'},
  custom:{name:msg('manualFolder'),create:'folder',folder:''},
};
type Target = {title:string; mode:'existing'|keyof typeof modes; create:boolean;archive:boolean;
  launcher:string; compatible:boolean; path:string};
type Root = {id:string;name:string};
type Row = Target & {root:Root; index:number};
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
  const launcher=el('launcher') as HTMLSelectElement, scan=button('rescan');
  const assigned=new Map<string,string>();
  let rows:Row[]=[], choices:Row[]=[];
  let reviewed=0, busy=false, locked=false, started=false, enabled=false;
  const current=()=>choices[target.selectedIndex];
  function reset() {
    reviewed=0;
    changes.hidden=meter.hidden=true;
    note.dataset.state='';
    put(note,'');
    const item=current();
    el('new-label').hidden=!item?.create;
    action.hidden=!item || !item.compatible;
    put(action,item?.create?msg('checkSetup'):msg('checkInstance'));
    action.disabled=busy || !enabled;
  }
  function controls() {
    close.disabled=folder.disabled=launcher.disabled=name.disabled=busy;
    pick.disabled=scan.disabled=busy||locked;
    target.disabled=busy||!choices.length;
    action.disabled=busy||!enabled;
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
  async function run(fn:()=>Promise<void>,prompt=true) {
    if(busy) return;
    setBusy(true);
    try {await fn();}
    catch(err) {
      const code=err instanceof Error?err.message:'';
      reset();
      if(!prompt&&code==='folder-denied')return;
      note.dataset.state='error';
      put(note,errors[code]||msg('checkFolder'));
      if(prompt&&(code==='permission-required'||code==='folder-denied')) {
        const files=code==='folder-denied';
        await client.request('ui.request-permissions',{componentId:'backend',runtime:[files?'file-access':'http-request'],
          secretRead:[],httpOrigins:files?[]:origins}).catch(()=>{});
      }
    } finally {setBusy(false);}
  }
  // The position in a filtered list is never an installation target. Keep the
  // root and original row returned by the backend together through every filter.
  function matches(row:Row,key:string) {
    if(row.create)return false;
    if(row.launcher==='nested') {
      const known=assigned.get(row.root.id);
      return (known==='ftb'||known==='gd'?known:'custom')===key;
    }
    return (row.launcher||assigned.get(row.root.id)||'custom')===key;
  }
  function choose(prefer?:string,previous?:Row) {
    const key=launcher.value, spec=launchers[key];
    const existing=rows.filter(r=>matches(r,key));
    const roots=new Set(existing.map(r=>r.root.id));
    const destinations=rows.filter(r=>r.mode===spec.create &&
      (roots.has(r.root.id)||r.launcher===key||assigned.get(r.root.id)===key));
    folder.replaceChildren();
    for(const row of destinations)folder.add(new Option(row.root.name,row.root.id));
    const desired=prefer||previous?.root.id;
    if(desired && destinations.some(r=>r.root.id===desired))folder.value=desired;
    const create=destinations.find(r=>r.root.id===folder.value);
    choices=create?[...existing,create]:existing;
    target.replaceChildren();
    for (const [i,item] of choices.entries()) {
      const duplicate=existing.some(other=>other!==item&&other.title===item.title);
      const title=duplicate?item.title+' · '+item.root.name+'/'+item.path:item.title;
      const label=item.mode!=='existing'?modes[item.mode]:item.compatible?title:msg('unsupportedInstance',{name:title});
      const entry=option(label,String(i));
      entry.disabled=!item.compatible;
      target.add(entry);
    }
    const same=choices.findIndex(r=>r.compatible&&r.root.id===previous?.root.id
      &&r.path===previous.path&&r.mode===previous.mode&&r.title===previous.title);
    const picked=choices.findIndex(r=>r.compatible&&r.root.id===prefer);
    const first=choices.findIndex(r=>r.compatible);
    if(!choices.length)target.add(option(msg('selectFolderFirst'),''));
    target.selectedIndex=same>=0?same:picked>=0?picked:Math.max(0,first);
    const hint=el('folder-hint');
    hint.hidden=first>=0;
    put(hint,choices.length?msg('incompatible'):spec.folder?msg('launcherHint',{folder:spec.folder}):msg('folderHint'));
    put(pick,choices.length?msg('otherFolder'):msg('pickFolder'));
    pick.classList.toggle('secondary',!!choices.length);
    el('folder-label').hidden=!current()?.create||destinations.length<2;
    controls();
    reset();
  }
  function populate(prefer?:string,previous?:Row,keep=false) {
    const wanted=launcher.value;
    launcher.replaceChildren();
    const keys=Object.keys(launchers);
    const available=keys.filter(key=>rows.some(row=>matches(row,key)));
    for(const key of [...available,...keys.filter(k=>!available.includes(k))]) {
      const count=rows.filter(row=>matches(row,key)).length;
      const title=launchers[key].name;
      launcher.add(option(count?()=>resolve(title)+'  ·  '+count:title,key));
    }
    const detected=available.find(key=>rows.some(row=>row.root.id===prefer&&matches(row,key)));
    if(prefer)launcher.value=rows.some(row=>row.root.id===prefer&&matches(row,wanted))?wanted:detected||wanted;
    else if(keep&&wanted)launcher.value=wanted;
    else if(!available.length)launcher.value=rows.find(r=>r.launcher in launchers)?.launcher||'prism';
    choose(prefer,previous);
  }
  async function reload(id?:string,keep=true) {
    const previous=id?undefined:current();
    rows=[];
    let failure='';
    let roots:Root[];
    try { roots=(await ask('roots')).roots||[]; }
    catch(e) { populate(undefined,undefined,true); throw e; }
    if(id)assigned.set(id,launcher.value);
    for(const root of roots) {
      try {
        const found=(await ask('targets',{root:root.id})).targets||[];
        found.forEach((entry,index)=>rows.push({...entry,index,root}));
      } catch(e) {
        // One unavailable grant must not hide the other launchers.
        if(!failure||id===root.id)failure=e instanceof Error?e.message:'file-error';
      }
    }
    populate(id,previous,keep);
    if(failure)put(note,errors[failure]||msg('checkFolder'));
  }
  open.onclick=()=>{
    open.hidden=true; panel.hidden=false;
    open.setAttribute('aria-expanded','true');
    void run(()=>reload(undefined,started));
    started=true;
  };
  close.onclick=()=>{
    reset();
    panel.hidden=true; open.hidden=false;
    open.setAttribute('aria-expanded','false');
  };
  scan.onclick=()=>void run(()=>reload());
  launcher.onchange=()=>choose();
  target.onchange=()=>{
    el('folder-label').hidden=!current()?.create||folder.options.length<2;
    reset();
  };
  folder.onchange=()=>{
    const dest=rows.find(r=>r.root.id===folder.value&&r.mode===current()?.mode);
    if(dest&&current()?.create)choices[target.selectedIndex]=dest;
    reset();
  };
  name.oninput=reset;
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
    const row=current();
    if(!offer||!row?.compatible)return;
    const confirm=reviewed!==0;
    note.dataset.state='';
    put(note,confirm?msg('loadingMods'):msg('checkingInstance'));
    const res=confirm?await ask('confirm',{ticket:reviewed}):
      await ask('preview',{root:row.root.id,target:row.index,id:offer.id,name:name.value.trim()});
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
  populate();
  return {reset,enable(value:boolean,externalBusy:boolean){
    enabled=value;
    locked=externalBusy;
    controls();
  }};
}
