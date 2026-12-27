import { getLocale, subscribeLocale, type Locale } from '@rintawa/bridge';
import en from './locales/en.json';
import ru from './locales/ru.json';
import de from './locales/de.json';
import fr from './locales/fr.json';
import es from './locales/es.json';
import ptBR from './locales/pt-BR.json';
import zhHans from './locales/zh-Hans.json';
import ja from './locales/ja.json';

const catalog: Record<Locale, typeof en> = {en,ru,de,fr,es,'pt-BR':ptBR,'zh-Hans':zhHans,ja};
type Key = keyof typeof en;
type Values = Record<string,string|number>;
export type Label = string | (() => string);
export const resolve = (value:Label) => typeof value === 'function' ? value() : value;

export function t(key:Key, params:Values = {}):string {
  const locale = getLocale();
  const pattern = catalog[locale]?.[key] ?? en[key];
  return pattern.replace(/\{(\w+)\}/g,(token,name) =>
    Object.hasOwn(params,name) ? String(params[name]) : token);
}
export function msg(key:Key, params?:Values) {
  return () => t(key,params);
}

// Bind only labels owned by the extension. Names, paths, IDs and form values
// are ordinary text, never dictionary keys or HTML.
const labels = new WeakMap<Element,Label>();
export function put(node:Element,value:Label) {
  if (typeof value === 'function') {
    labels.set(node,value);
    node.setAttribute('data-localized','');
  } else {
    labels.delete(node);
    node.removeAttribute('data-localized');
  }
  node.textContent=resolve(value);
}
export function option(label:Label,value:string) {
  const entry=new Option('',value);
  put(entry,label);
  return entry;
}
export function localizePanel() {
  const version=document.documentElement.dataset.version ?? '';
  for (const node of document.querySelectorAll<HTMLElement>('[data-i18n]')) {
    put(node,msg(node.dataset.i18n as Key,{version}));
  }
  function update() {
    document.documentElement.lang=getLocale();
    for (const node of document.querySelectorAll('[data-localized]')) {
      const label=labels.get(node);
      if (label) node.textContent=resolve(label);
    }
    for (const attr of ['aria-label','title']) {
      for (const node of document.querySelectorAll('[data-'+attr+']')) {
        node.setAttribute(attr,t(node.getAttribute('data-'+attr) as Key));
      }
    }
  }
  update();
  window.addEventListener('pagehide',subscribeLocale(update),{once:true});
}
