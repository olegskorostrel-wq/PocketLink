'use strict';
const api = typeof browser !== 'undefined' ? browser : chrome;
let qualityChoices=[],qualityVideo='',qualityRequested='',qualityRevision=0,qualityToken='';
const videoId=()=>new URL(location.href).searchParams.get('v')||'';
const playerVideo=()=>document.querySelector('#movie_player video.html5-main-video')||document.querySelector('video');
const isAd=()=>Boolean(document.querySelector('.html5-video-player.ad-showing, .html5-video-player.ad-interrupting'));
function likeButton(){return document.querySelector('ytd-segmented-like-dislike-button-renderer like-button-view-model button, ytd-segmented-like-dislike-button-renderer #segmented-like-button button, #top-level-buttons-computed > ytd-toggle-button-renderer:first-child button');}
function qualityValue(label){const text=String(label||'').trim();if(/premium|премиум|улучшенн/i.test(text))return null;if(/^(auto|авто|автоматически)(\b|\s|$)/i.test(text))return 'auto';return /^(\d{3,4}p(?:\d{2,3})?)(?:\b|\s|$)/.exec(text)?.[1]||null;}
const menuRows=()=>Array.from(document.querySelectorAll?.('.ytp-settings-menu .ytp-menuitem')||[]).filter(row=>row.getAttribute('aria-disabled')!=='true'&&(!row.getClientRects||row.getClientRects().length>0));
const menuLabel=row=>row.querySelector('.ytp-menuitem-label')?.textContent?.trim()||row.textContent?.trim()||'';
async function waitMenu(test){const until=Date.now()+2200;while(!test()){if(Date.now()>until)throw Error('Меню YouTube не ответило. Обновите вкладку и повторите действие');await new Promise(ok=>setTimeout(ok,50));}}
async function openQuality(){
  const requestedVideo=videoId();
  const originalPlayer=playerVideo();
  if(isAd())throw Error('Дождитесь окончания рекламы');
  const settings=document.querySelector('.ytp-settings-button');if(!settings)throw Error('Настройки качества недоступны для текущего проигрывателя');
  const opened=!menuRows().length;
  if(opened)settings.click();
  try {
  await waitMenu(()=>menuRows().length>0);
  let rows=menuRows();
  if(!rows.some(row=>qualityValue(menuLabel(row)))){
    const item=rows.find(row=>/^(quality|качество)(\b|\s|$)/i.test(menuLabel(row)));
    if(!item)throw Error('YouTube изменил меню качества или оно недоступно. Выберите качество в браузере');item.click();
    await waitMenu(()=>menuRows().some(row=>qualityValue(menuLabel(row))));rows=menuRows();
  }
  if(requestedVideo!==videoId()||originalPlayer!==playerVideo()||isAd())throw Error('Видео изменилось. Обновите список качества');
  const options=rows.map(row=>({row,value:qualityValue(menuLabel(row)),label:menuLabel(row).slice(0,64)})).filter(item=>item.value).slice(0,20);
  if(!options.length)throw Error('YouTube не предложил доступных вариантов качества');
  qualityChoices=options.map(({value,label})=>({value,label}));qualityVideo=videoId();qualityRevision++;return {settings,options};
  } catch(error) {
    if(opened && menuRows().length && settings.isConnected!==false)settings.click();
    throw error;
  }
}
async function setLike(command){
  if(typeof command.enabled!=='boolean'||command.videoId!==videoId())throw Error('Видео изменилось. Обновите состояние пульта');
  if(isAd())throw Error('Дождитесь окончания рекламы');
  const button=likeButton();if(!button||!['true','false'].includes(button.getAttribute('aria-pressed'))||button.disabled)throw Error('Кнопка «Нравится» недоступна. Проверьте вход в YouTube на ПК');
  if((button.getAttribute('aria-pressed')==='true')!==command.enabled){button.click();await new Promise(ok=>setTimeout(ok,300));}
  if(command.videoId!==videoId()||isAd())throw Error('Видео изменилось. Проверьте оценку на ПК');
  const confirmed=likeButton()?.getAttribute('aria-pressed');
  if(!['true','false'].includes(confirmed)||(confirmed==='true')!==command.enabled)throw Error('YouTube не подтвердил оценку. Проверьте вход в аккаунт или ограничение видео');
}

function click(selector) {
  const button = document.querySelector(selector);
  if (!button) throw new Error('Эта кнопка недоступна для текущего видео. Откройте ролик на ПК.');
  button.click();
}

let playbackVideo=null,playbackVideoId='',playbackId='',finished=null;
const completionListeners=new WeakSet();
function observeCompletion(video){
  const id=videoId();
  if(video!==playbackVideo||id!==playbackVideoId){playbackVideo=video;playbackVideoId=id;playbackId=crypto.randomUUID();}
  if(video&&!completionListeners.has(video)&&typeof video.addEventListener==='function'){
    completionListeners.add(video);video.addEventListener('ended',()=>{
      if(!/^[A-Za-z0-9_-]{11}$/.test(playbackVideoId)||video!==playerVideo()||video!==playbackVideo||videoId()!==playbackVideoId||isAd()||!video.ended||!Number.isFinite(video.duration)||video.duration<=0||Math.abs(video.duration-video.currentTime)>2)return;
      finished={id:crypto.randomUUID(),playbackId,videoId:playbackVideoId,duration:video.duration,position:video.currentTime};
      announce(); // Wake extension; keep completion after SPA auto-next.
    });
  }
}
function state() {
  const video = playerVideo();
  observeCompletion(video);
  if(qualityVideo!==videoId()){qualityChoices=[];qualityRequested='';qualityToken='';qualityVideo=videoId();}
  const like=likeButton(),likeSupported=Boolean(like&&!like.disabled&&['true','false'].includes(like.getAttribute('aria-pressed'))&&!isAd());
  return {
    playbackId,finished,
    title: document.querySelector('ytd-watch-metadata h1')?.textContent?.trim() || document.title,
    channel: document.querySelector('ytd-channel-name a')?.textContent?.trim() || '',
    videoId: new URL(location.href).searchParams.get('v') || '',
    position: video?.currentTime || 0,
    duration: Number.isFinite(video?.duration) ? video.duration : 0,
    paused: video?.paused ?? true,
    volume: Math.round((video?.volume ?? 1) * 100),
    rate: video?.playbackRate || 1,
    qualitySupported:Boolean(video&&document.querySelector('.ytp-settings-button')&&!isAd()),
    qualities:qualityChoices,qualityRequested,qualityRevision,qualityToken,renderedHeight:Number(video?.videoHeight)||0,
    likeSupported,liked:likeSupported?like.getAttribute('aria-pressed')==='true':null,
    live: Boolean(video && !Number.isFinite(video.duration) && video.duration > 0) || Boolean(document.querySelector('.ytp-live-badge:not([disabled])')),
    muted: video?.muted ?? false,
    ended: video?.ended ?? false,
    adPlaying: Boolean(document.querySelector('.html5-video-player.ad-showing, .html5-video-player.ad-interrupting'))
  };
}

function initialData(html) {
  const assignment = /(?:var\s+ytInitialData|window\["ytInitialData"\]|ytInitialData)\s*=\s*/g;
  const match = assignment.exec(html);
  if (!match) return null;
  const start = html.indexOf('{', match.index + match[0].length);
  if (start < 0) return null;
  let depth = 0, quoted = false, escaped = false;
  for (let i = start; i < html.length; i++) {
    const char = html[i];
    if (quoted) {
      if (escaped) escaped = false;
      else if (char === '\\') escaped = true;
      else if (char === '"') quoted = false;
    } else if (char === '"') quoted = true;
    else if (char === '{') depth++;
    else if (char === '}' && --depth === 0) {
      try { return JSON.parse(html.slice(start, i + 1)); } catch (_) { return null; }
    }
  }
  return null;
}

async function search(query) {
  const response = await fetch('https://www.youtube.com/results?search_query=' + encodeURIComponent(String(query).slice(0, 200)), { credentials: 'same-origin', signal: AbortSignal.timeout(5000) });
  if (!response.ok) throw new Error('YouTube не выполнил поиск. Код ответа ' + response.status);
  const html = await response.text();
  const data = initialData(html);
  if (!data) return { results: [], error: 'YouTube не вернул результаты. Проверь окно согласия, вход и доступность YouTube на ПК' };
  const results = [];
  const seen = new Set();
  const pending = [data];
  while (pending.length && results.length < 24) {
    const node = pending.pop();
    if (!node || typeof node !== 'object') continue;
    const renderer = node.videoRenderer;
    if (renderer && /^[A-Za-z0-9_-]{11}$/.test(renderer.videoId || '') && !seen.has(renderer.videoId)) {
      seen.add(renderer.videoId);
      results.push({
        id: renderer.videoId,
        title: renderer.title?.runs?.map(run => run.text).join('') || '',
        channel: renderer.ownerText?.runs?.map(run => run.text).join('') || '',
        thumbnail: 'https://i.ytimg.com/vi/' + renderer.videoId + '/mqdefault.jpg'
      });
    }
    const lockup = node.lockupViewModel;
    if (lockup && /^[A-Za-z0-9_-]{11}$/.test(lockup.contentId || '') && !seen.has(lockup.contentId)) {
      seen.add(lockup.contentId);
      const metadata = lockup.metadata?.lockupMetadataViewModel;
      results.push({ id: lockup.contentId, title: metadata?.title?.content || '',
        channel: metadata?.metadata?.contentMetadataViewModel?.metadataRows?.[0]?.metadataParts?.[0]?.text?.content || '',
        thumbnail: 'https://i.ytimg.com/vi/' + lockup.contentId + '/mqdefault.jpg' });
    }
    const children = Array.isArray(node) ? node : Object.values(node);
    for (let index = children.length - 1; index >= 0; index--) pending.push(children[index]);
  }
  return { results };
}

async function execute(command) {
  const video = playerVideo();
  if (!video && ['toggle', 'seek', 'volume', 'rate', 'mute'].includes(command.action)) throw new Error('Откройте видео на ПК');
  switch (command.action) {
    case 'quality.get': {const menu=await openQuality();menu.settings.click();qualityToken=/^[a-f0-9-]{36}$/.test(command.queryToken||'')?command.queryToken:'';break;}
    case 'quality.set': {
      if(command.videoId!==videoId()||!/^auto$|^\d{3,4}p(?:\d{2,3})?$/.test(command.value||''))throw Error('Видео или качество изменилось. Заново откройте список качества');
      const {options,settings}=await openQuality();const item=options.find(option=>option.value===command.value);
      if(command.videoId!==videoId()||isAd()){settings.click();throw Error('Видео изменилось. Проверьте выбор качества');}
      if(!item){settings.click();throw Error('Это качество недоступно для текущего видео');}
      item.row.click();qualityRequested=item.value;break;
    }
    case 'like.set':await setLike(command);break;
    case 'search': return await search(command.query);
    case 'play':
      if (!/^[A-Za-z0-9_-]{11}$/.test(command.id || '')) throw Error('Некорректный идентификатор ролика');
      location.assign('/watch?v=' + command.id);
      break;
    case 'toggle':
      if (video) { if (video.paused) await video.play(); else video.pause(); }
      break;
    case 'seek':
      if (!Number.isFinite(video.duration)) throw Error('Перемотка сейчас недоступна');
      video.currentTime = Math.max(0, Math.min(video.duration, Number(command.value) || 0));
      break;
    case 'volume':
      if (video) { if (Number(command.value) > 0) video.muted = false; video.volume = Math.max(0, Math.min(1, (Number(command.value) || 0) / 100)); }
      break;
    case 'rate':
      if (video) video.playbackRate = Math.max(0.25, Math.min(2, Number(command.value) || 1));
      break;
    case 'mute': if (video) video.muted = !video.muted; else throw new Error('Откройте видео на ПК'); break;
    case 'next': click('.ytp-next-button'); break;
    case 'previous': click('.ytp-prev-button'); break;
    case 'captions': click('.ytp-subtitles-button'); break;
    case 'theater': click('.ytp-size-button'); break;
    case 'fullscreen': click('.ytp-fullscreen-button'); break;
  }
  return state();
}

// The callback form works in Firefox and Chromium service-worker extensions.
function explainError(error) {
  if(error?.name==='NotAllowedError')return 'Браузер запретил запуск видео. Один раз нажми Play во вкладке YouTube или разреши автопроигрывание для YouTube.';
  if(error?.name==='TimeoutError' || error?.name==='AbortError')return 'YouTube не ответил вовремя. Проверь соединение браузера и повтори поиск.';
  if(error?.name==='TypeError')return 'Не удалось получить данные YouTube. Проверь подключение на ПК.';
  return String(error?.message || error);
}
api.runtime.onMessage.addListener((command, sender, sendResponse) => {
  if (!command.pocketlink) return false;
  execute(command).then(sendResponse, error => sendResponse({ ...state(), error: explainError(error) }));
  return true;
});

function announce() {
  Promise.resolve(api.runtime.sendMessage({ type: 'pocketlink.youtubeAlive' })).catch(() => {});
}
// The background page polls only while there is an active connection.
if (typeof window !== 'undefined') window.addEventListener('pageshow', announce);
announce();
