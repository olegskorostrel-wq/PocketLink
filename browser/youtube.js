'use strict';
const api = typeof browser !== 'undefined' ? browser : chrome;
let qualityChoices=[],qualityVideo='',qualityRequested='',qualityRevision=0,qualityToken='';
function videoId() {
  const url = new URL(location.href);
  if (url.origin !== 'https://www.youtube.com') return '';
  const candidate = url.pathname === '/watch' ? url.searchParams.get('v') || '' :
    /^\/(?:shorts|live)\/([a-zA-Z0-9_-]{11})(?:\/|$)/.exec(url.pathname)?.[1] || '';
  return /^[a-zA-Z0-9_-]{11}$/.test(candidate) ? candidate : '';
}
function playerVideo() {
  if (!videoId()) return null; // Never send controls to a hover preview on the home/search page.
  if (new URL(location.href).pathname.startsWith('/shorts/')) {
    return document.querySelector('ytd-reel-video-renderer[is-active] video.html5-main-video') ||
      document.querySelector('#shorts-player video.html5-main-video');
  }
  return document.querySelector('#movie_player video.html5-main-video') ||
    document.querySelector('#movie_player video') || document.querySelector('video');
}
function visible(element) {
  return Boolean(element && !element.hidden && element.getAttribute?.('aria-hidden') !== 'true' &&
    (!element.getClientRects || element.getClientRects().length > 0) &&
    (typeof getComputedStyle !== 'function' || getComputedStyle(element).visibility !== 'hidden'));
}
function isLive(video) {
  if (!video) return false;
  // YouTube creates the Live badge for ordinary videos and hides it with display:none.
  return video.duration === Infinity || Boolean(document.querySelector('#movie_player.ytp-live, ytd-watch-flexy[is-live]')) ||
    visible(document.querySelector('.ytp-live-badge:not([disabled])'));
}
function available(button) {
  return Boolean(button && !button.disabled && button.getAttribute?.('aria-disabled') !== 'true');
}
const control = selector => document.querySelector('#movie_player ' + selector) || document.querySelector(selector);
const isAd=()=>Boolean(document.querySelector('.html5-video-player.ad-showing, .html5-video-player.ad-interrupting'));
function likeButton(){return document.querySelector('ytd-segmented-like-dislike-button-renderer like-button-view-model button, ytd-segmented-like-dislike-button-renderer #segmented-like-button button, #top-level-buttons-computed > ytd-toggle-button-renderer:first-child button');}
const premiumQuality = /premium|премиум|улучшенн/i;
function qualityValue(label) {
  const text = String(label || '').trim();
  if (premiumQuality.test(text)) return null;
  if (/^(?:auto|авто|автонастройка|автоматически)(?:\s|\(|$)/i.test(text)) return 'auto';
  return /^(\d{3,4}p(?:\d{2,3})?)(?:\b|\s|$)/.exec(text)?.[1] || null;
}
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
  // The actual Russian menu says «Автонастройка». Keep its stable value
  // separate from the translated label and the current site's selected row.
  const options=rows.filter(row => !premiumQuality.test(row.textContent || '')).map(row => {
    const value=qualityValue(menuLabel(row));
    const label=value==='auto' ? 'Авто' : menuLabel(row).slice(0,48);
    return {row,value,label:label + (row.getAttribute('aria-checked')==='true' ? ' · выбрано' : '')};
  }).filter(item=>item.value).slice(0,20);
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
  const button = control(selector);
  if (!available(button)) throw new Error('Эта кнопка недоступна для текущего видео. Откройте ролик на ПК.');
  button.click();
}

let playbackVideo=null,playbackVideoId='',playbackId='',finished=null;
let playDenied = '';
const completionListeners=new WeakSet();
function observeCompletion(video){
  const id=videoId();
  if(video!==playbackVideo||id!==playbackVideoId){playbackVideo=video;playbackVideoId=id;playbackId=crypto.randomUUID();}
  if(video&&!completionListeners.has(video)&&typeof video.addEventListener==='function'){
    completionListeners.add(video);video.addEventListener('ended',()=>{
      if(!/^[A-Za-z0-9_-]{11}$/.test(playbackVideoId)||video!==playerVideo()||video!==playbackVideo||videoId()!==playbackVideoId||isAd()||isLive(video)||!video.ended||!Number.isFinite(video.duration)||video.duration<=0||Math.abs(video.duration-video.currentTime)>2)return;
      finished={id:crypto.randomUUID(),playbackId,videoId:playbackVideoId,duration:video.duration,position:video.currentTime};
      announce(); // Wake extension; keep completion after SPA auto-next.
    });
  }
}
function state() {
  const video = playerVideo();
  observeCompletion(video);
  if(qualityVideo!==videoId()){qualityChoices=[];qualityRequested='';qualityToken='';qualityVideo=videoId();}
  const like=likeButton(),likeSupported=Boolean(video&&like&&!like.disabled&&['true','false'].includes(like.getAttribute('aria-pressed'))&&!isAd());
  const captions = control('.ytp-subtitles-button');
  const ready = Boolean(video && !video.error && video.readyState !== 0);
  if (!video?.paused || playDenied !== playbackId) playDenied = '';
  return {
    playbackId,finished,
    playerReady:ready,
    canNext:Boolean(video)&&available(control('.ytp-next-button')),
    canPrevious:Boolean(video)&&available(control('.ytp-prev-button')),
    canCaption:Boolean(video)&&available(captions),
    captionsOn:captions?.getAttribute('aria-pressed') === 'true',
    canTheater:Boolean(video)&&available(control('.ytp-size-button')),
    theaterOn:Boolean(document.querySelector('ytd-watch-flexy[theater]')),
    canFullscreen:Boolean(video)&&available(control('.ytp-fullscreen-button')),
    fullscreenOn:Boolean(document.fullscreenElement),
    error:video?.error ? 'Не удалось воспроизвести ролик. Проверьте сообщение YouTube на ПК.' :
      playDenied ? explainError({name:'NotAllowedError'}) : '',
    title: document.querySelector('ytd-watch-metadata h1')?.textContent?.trim() || document.title,
    channel: document.querySelector('ytd-watch-metadata #owner ytd-channel-name a, ytd-watch-metadata #owner #text a')?.textContent?.trim() ||
      document.querySelector('ytd-channel-name a')?.textContent?.trim() || '',
    videoId: videoId(),
    position: video?.currentTime || 0,
    duration: Number.isFinite(video?.duration) ? video.duration : 0,
    paused: video?.paused ?? true,
    volume: Math.round((video?.volume ?? 1) * 100),
    rate: video?.playbackRate || 1,
    qualitySupported:Boolean(video&&document.querySelector('.ytp-settings-button')&&!isAd()),
    qualities:qualityChoices,qualityRequested,qualityRevision,qualityToken,renderedHeight:Number(video?.videoHeight)||0,
    likeSupported,liked:likeSupported?like.getAttribute('aria-pressed')==='true':null,
    live: isLive(video),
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
        channel: renderer.ownerText?.runs?.map(run => run.text).join('') || renderer.longBylineText?.runs?.[0]?.text || '',
        lengthText: String(renderer.lengthText?.simpleText || '').slice(0,20),
        thumbnail: 'https://i.ytimg.com/vi/' + renderer.videoId + '/mqdefault.jpg'
      });
    }
    const lockup = node.lockupViewModel;
    if (lockup && /^[A-Za-z0-9_-]{11}$/.test(lockup.contentId || '') && !seen.has(lockup.contentId)) {
      seen.add(lockup.contentId);
      const metadata = lockup.metadata?.lockupMetadataViewModel;
      results.push({ id: lockup.contentId, title: metadata?.title?.content || '',
        channel: metadata?.metadata?.contentMetadataViewModel?.metadataRows?.[0]?.metadataParts?.[0]?.text?.content || '',
        lengthText: String(lockup.contentImage?.thumbnailViewModel?.overlays?.[0]?.thumbnailOverlayBadgeViewModel?.thumbnailBadges?.[0]?.thumbnailBadgeViewModel?.text || '').slice(0,20),
        thumbnail: 'https://i.ytimg.com/vi/' + lockup.contentId + '/mqdefault.jpg' });
    }
    const children = Array.isArray(node) ? node : Object.values(node);
    for (let index = children.length - 1; index >= 0; index--) pending.push(children[index]);
  }
  return { results };
}

async function execute(command) {
  const video = playerVideo();
  if (!['status','play','search'].includes(command.action)) {
    observeCompletion(video);
    if ((command.videoId && command.videoId !== videoId()) || (command.playbackId && command.playbackId !== playbackId))
      throw new Error('Видео изменилось или выбрана другая вкладка. Проверьте пульт и повторите действие.');
    if (Number.isFinite(command.expires) && command.expires < Date.now()) throw new Error('Время команды истекло. Повторите действие.');
  }
  if ((!video || video.readyState === 0) && ['toggle', 'seek', 'volume', 'rate', 'mute', 'next', 'previous', 'captions',
      'theater', 'fullscreen', 'quality.get', 'quality.set', 'like.set'].includes(command.action))
    throw new Error('Откройте видео на ПК и дождитесь загрузки плеера');
  if (typeof command.target === 'boolean') {
    // Don't undo a change already made on the PC between the poll and the tap.
    const field = {toggle:'paused',mute:'muted',theater:'theaterOn',captions:'captionsOn',
      fullscreen:'fullscreenOn'}[command.action];
    if (field) {
      const current = state();
      if (current[field] === command.target) return current;
    }
  }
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
      if (video.paused) {
        const target = playbackId;
        try { await video.play(); }
        catch (error) {
          if (error?.name === 'NotAllowedError') playDenied = target;
          throw error;
        }
      } else video.pause();
      break;
    case 'limitAudio':
      if (!video || !command.videoId || !command.playbackId || !Number.isFinite(command.value) ||
          command.value < 0 || command.value > 100) break;
      if (command.muted === true) video.muted = true;
      if (video.volume > command.value / 100) video.volume = command.value / 100;
      break;
    case 'seek':
      if (isAd() || isLive(video) || !Number.isFinite(video.duration) || video.duration <= 0) throw Error('Перемотка сейчас недоступна');
      video.currentTime = Math.max(0, Math.min(video.duration, Number(command.value) || 0));
      break;
    case 'volume':
      clearOpeningAudio();
      if (video) { if (Number(command.value) > 0) video.muted = false; video.volume = Math.max(0, Math.min(1, (Number(command.value) || 0) / 100)); }
      break;
    case 'rate':
      if (video) video.playbackRate = Math.max(0.25, Math.min(2, Number(command.value) || 1));
      break;
    case 'mute':
      clearOpeningAudio();
      video.muted = !video.muted;
      break;
    case 'next': click('.ytp-next-button'); break;
    case 'previous': click('.ytp-prev-button'); break;
    case 'captions': click('.ytp-subtitles-button'); break;
    case 'theater': {
      const wasWide = Boolean(document.querySelector('ytd-watch-flexy[theater]'));
      click('.ytp-size-button');
      // YouTube applies the attribute on a later frame. Report the new state
      // before the next browser poll, without ever clicking the button twice.
      for (let frame=0; frame<10 && Boolean(document.querySelector('ytd-watch-flexy[theater]'))===wasWide; frame++)
        await new Promise(resolve => setTimeout(resolve,25));
      break;
    }
    case 'fullscreen': {
      const wasFull = Boolean(document.fullscreenElement);
      click('.ytp-fullscreen-button');
      await new Promise(resolve => setTimeout(resolve, 350));
      if (Boolean(document.fullscreenElement) === wasFull)
        throw Error('Браузер не подтвердил полноэкранный режим. Нажмите F на ПК или выберите «Театр».');
      break;
    }
  }
  return state();
}

// The callback form works in Firefox and Chromium service-worker extensions.
function explainError(error) {
  if(error?.name==='NotAllowedError')return 'Браузер запретил запуск видео. Нажмите Play на ПК. Чтобы запускать другие ролики с телефона, разрешите автовоспроизведение со звуком для YouTube.';
  if(error?.name==='TimeoutError' || error?.name==='AbortError')return 'YouTube не ответил вовремя. Проверь соединение браузера и повтори поиск.';
  if(error?.name==='TypeError')return 'Не удалось получить данные YouTube. Проверь подключение на ПК.';
  return String(error?.message || error);
}
api.runtime.onMessage.addListener((command, sender, sendResponse) => {
  if (!command.pocketlink) return false;
  execute(command).then(sendResponse, error => sendResponse({ ...state(), error: explainError(error) }));
  return true;
});

let clearOpeningAudio = () => {};
function prepareOpeningAudio(prior) {
  if (!prior || prior.id !== videoId() || !Number.isFinite(prior.volume) ||
      prior.volume < 0 || prior.volume > 100 || !Number.isFinite(prior.expires) || prior.expires <= Date.now()) return;
  // YouTube can apply its saved volume *after* loadedmetadata. Watch only
  // this short initialization window. A click on Play can be required by
  // Firefox and must not release the limit while the player is starting.
  const events = ['loadedmetadata','canplay','play','playing','volumechange'];
  const inputs = ['pointerdown','keydown','wheel'];
  function localInput(event) {
    if (event.target?.closest?.('.ytp-volume-area, .ytp-volume-panel, .ytp-volume-slider, .ytp-mute-button') ||
        (event.type === 'keydown' && ['ArrowDown','ArrowUp','KeyM','AudioVolumeUp','AudioVolumeDown','AudioVolumeMute'].includes(event.code))) clear();
  }
  let timeout, readyTimeout, playingTimeout;
  let corrections = 0;
  function clear() {
    clearTimeout(timeout);
    clearTimeout(readyTimeout);
    clearTimeout(playingTimeout);
    for (const type of events) document.removeEventListener(type, apply, true);
    for (const type of inputs) document.removeEventListener(type, localInput, true);
    clearOpeningAudio = () => {};
  }
  function apply(event) {
    if (prior.id !== videoId() || Date.now() > prior.expires) return clear();
    const video = playerVideo();
    if (!video || event && event.target !== video) return;
    if ((prior.muted === true && !video.muted) || video.volume > prior.volume / 100) {
      // Cap bursts of site initialization events without fighting a site
      // that continuously overwrites the user's level.
      if (++corrections > 16) return clear();
      if (prior.muted === true && !video.muted) video.muted = true;
      if (video.volume > prior.volume / 100) video.volume = prior.volume / 100;
    }
    if (video.readyState > 0 && !readyTimeout) readyTimeout = setTimeout(clear, 2800);
    if (event?.type === 'playing' && !playingTimeout) playingTimeout = setTimeout(clear, 1100);
  }
  clearOpeningAudio();
  clearOpeningAudio = clear;
  timeout = setTimeout(clear, Math.min(12000, prior.expires - Date.now()));
  for (const type of events) document.addEventListener(type, apply, true);
  // A local volume adjustment or the next explicit remote command takes priority.
  for (const type of inputs) document.addEventListener(type, localInput, {capture:true, passive:true});
  apply();
}

function announce(start = false) {
  Promise.resolve(api.runtime.sendMessage({type:'pocketlink.youtubeAlive', start:start===true, videoId:videoId()}))
    .then(prior => { if (start===true && prior) prepareOpeningAudio(prior); }).catch(() => {});
}
// The background page polls only while there is an active connection.
if (typeof window !== 'undefined') window.addEventListener('pageshow', () => announce());
announce(true);
