import type { Client } from '@rintawa/bridge';
import { minecraftRequest } from './minecraft-client';
import { msg, put } from './i18n';

// Both packages use the same window-only loopback protocol. No OS command
// or install destination is accepted by the desktop application.
const port=18765;
const origin='http://127.0.0.1:'+port;
type Embedded={size:number;digest:string;base64:string};

export async function embeddedInstaller(linux:boolean) {
  const path=linux?'./linux-installer.js':'./windows-installer.js';
  const file=(await import(path)).default as Embedded;
  return {size:file.size,digest:file.digest,read:async(progress:(n:number)=>void)=>{
    const data=Uint8Array.from(atob(file.base64),ch=>ch.charCodeAt(0));
    if(linux ? data[0]!==80||data[1]!==75 : data[0]!==77||data[1]!==90)throw Error('bad-payload');
    progress(65);
    return data;
  }};
}
function colors() {
  const root=document.documentElement, style=getComputedStyle(root);
  const canvas=document.createElement('canvas').getContext('2d');
  if(!canvas)return '';
  const dark=root.style.colorScheme==='dark';
  const defaults=dark?'17151E 211E2B F3EEFF B9B2CA 393545 CBB9FF 33107D 292637 8DDBB3 FFADB2 39344C 443961':
    'F8F6FD FFFFFF 201D28 686374 E4E0EC 5225C4 FFFFFF FFFFFF 25724C B32638 EFEAF8 E8DFFF';
  const rgb=defaults.split(' ');
  ['background','surface','text','muted','border','accent','on-accent','raised','positive','error','hover','selected'].forEach((key,i)=>{
    canvas.fillStyle='#'+rgb[i];
    canvas.fillStyle=style.getPropertyValue('--rtw-'+key).trim()||style.getPropertyValue('--'+key).trim();
    if(/^#[0-9a-f]{6}$/i.test(canvas.fillStyle))rgb[i]=canvas.fillStyle.slice(1);
  });
  return 'R1|'+(dark?'D':'L')+'|'+rgb.join('|');
}

export function desktopButton(client:Client, panel:HTMLElement, button:HTMLButtonElement,
  version:()=>string, notice:HTMLElement, lock:(busy:boolean)=>void) {
  let pending:{version:string;until:number}|undefined;
  async function launch(retry:boolean){
    if(button.disabled||panel.hidden)return;
    const selected=version();
    lock(true);pending=undefined;notice.dataset.state='';
    put(notice,'');
    try{
      const reply=await minecraftRequest<{opened?:boolean;error?:string}>(client,{
        port,open_installer:{version:selected,colors:colors()},
      });
      if(reply.opened)return;
      if(reply.error==='permission-required'){
        put(notice,msg('allowWindow'));
        if(!retry){
          pending={version:selected,until:Date.now()+60000};
          await client.request('ui.request-permissions',{componentId:'backend',runtime:['http-request'],
            httpOrigins:[origin],secretRead:[]});
        }
      }else put(notice,msg(reply.error==='installer-version'?'differentVersion':'firstOpen'));
    }catch{
      pending=undefined;
      put(notice,msg('firstOpen'));
    }finally{lock(false);}
  }
  button.onclick=()=>void launch(false);
  client.onPermissionsChanged(()=>{
    const intent=pending;
    pending=undefined;
    if(intent)setTimeout(()=>{
      if(!document.hidden&&!panel.hidden&&intent.until>Date.now()&&intent.version===version())void launch(true);
    },0);
  });
  return ()=>{pending=undefined;};
}
