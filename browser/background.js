'use strict';
const api = typeof browser !== 'undefined' ? browser : chrome;
let pendingTick = null;
let preferredTab = null;
let results = [];
let timer = null;
let watch = null;
let revision = 0;
let lastCommandError = '';
let errorDeadline = 0;
let fastTick = null;
let searchToken = '';
let searchError = '';
let failedRequestId = '';
let navigationAudio = null;
let searchGeneration = 0;
let searchRunning = false;
let queuedSearch = null;

function clearSession() {
  navigationAudio = null;
  results = [];
  searchGeneration++;
  searchToken = '';
  searchError = '';
  failedRequestId = '';
  queuedSearch = null;
  lastCommandError = '';
}
function commandStatus(message, command) {
  lastCommandError = message || '';
  failedRequestId = lastCommandError ? command?.requestId || '' : '';
  errorDeadline = Date.now() + 8000;
}
function hasVideo(tab) {
  // A playlist link can open /watch without a video. Do not send playback
  // commands to a preview while the intended player is still in another tab.
  const url = tab.url || '';
  const watch = /^https:\/\/www\.youtube\.com\/watch\?([^#]*)/.exec(url);
  if (watch) return /(?:^|&)v=[A-Za-z0-9_-]{11}(?:&|$)/.test(watch[1]);
  return /^https:\/\/www\.youtube\.com\/(?:shorts|live)\/[A-Za-z0-9_-]{11}(?:[/?#]|$)/.test(url);
}
function chooseTab(tabs) {
  // Each browser window has its own active tab. When there are several,
  // keep the one with sound ahead of a paused video in another window.
  // A manually pinned tab is resolved separately before automatic selection.
  const players = tabs.filter(hasVideo);
  const preferred = players.find(tab => tab.id === preferredTab);
  const active = players.filter(tab => tab.active);
  if (active.length) {
    if (preferred?.active && preferred.audible) return preferred;
    return active.find(tab => tab.audible) || (preferred?.active ? preferred : active[0]);
  }
  if (preferred?.audible) return preferred;
  return players.find(tab => tab.audible) || preferred || players[0] ||
    tabs.find(tab => tab.active) || tabs[0];
}
let health = { connected: false, error: 'Укажи ключ из PocketLink на ПК', tabs: [] };

function tabMessage(tabId, message) {
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => reject(new Error('timeout')), message.action === 'status' ? 2200 : 6500);
    Promise.resolve(api.tabs.sendMessage(tabId, message)).then(
      value => { clearTimeout(timeout); resolve(value); },
      error => { clearTimeout(timeout); reject(error); });
  });
}

async function keepAudioLevel(tabId, snapshot) {
  const prior = navigationAudio;
  if (!prior || !snapshot) return snapshot;
  if (Date.now() > prior.expires || prior.tabId !== tabId) {
    navigationAudio = null;
    return snapshot;
  }
  if (!snapshot.playerReady || snapshot.playbackId === prior.playbackId || !snapshot.videoId) return snapshot;
  navigationAudio = null;
  if (snapshot.videoId !== prior.id || !snapshot.playbackId) return snapshot;
  // A fresh player sometimes starts at 100%. Never raise a volume chosen on
  // the PC, unmute the next player, or carry this across tabs or other visits.
  if (snapshot.volume <= prior.volume && (!prior.muted || snapshot.muted)) return snapshot;
  return await tabMessage(tabId, {
    pocketlink:true, action:'limitAudio', videoId:snapshot.videoId,
    playbackId:snapshot.playbackId, value:prior.volume, muted:prior.muted, expires:prior.expires
  }) || snapshot;
}

async function deliver(tabId, command, epoch) {
  const message = { ...command, pocketlink: true };
  try {
    return await tabMessage(tabId, message);
  } catch (error) {
    // YouTube sometimes reloads the document on first visit. Only a read-only
    // search can be repeated after the old script loses its message channel.
    if (command.action !== 'search' || error?.message === 'timeout') throw error;
    for (let attempt = 0; attempt < 8; attempt++) {
      await new Promise(resolve => setTimeout(resolve, 350));
      if (revision !== epoch || Date.now() >= command.expires) throw error;
      try {
        if (!await tabMessage(tabId, { pocketlink: true, action: 'status' })) continue;
      } catch (_) { continue; }
      if (revision !== epoch || Date.now() >= command.expires) throw error;
      return tabMessage(tabId, message);
    }
    throw error;
  }
}
function queueSearch(tabId, command, epoch) {
  queuedSearch = { tabId, command, epoch, generation: ++searchGeneration };
  if (!searchRunning) void sendSearch();
}
async function sendSearch() {
  searchRunning = true;
  try {
    while (queuedSearch) {
      const job = queuedSearch;
      queuedSearch = null;
      let response;
      try {
        if (job.command.expires <= Date.now()) throw Error('expired');
        response = await deliver(job.tabId, job.command, job.epoch);
      } catch (_) {
        response = { error: 'Поиск прервался. Откройте YouTube на ПК и повторите запрос.' };
      }
      if (job.epoch !== revision || job.generation !== searchGeneration) continue;
      results = Array.isArray(response?.results) ? response.results : [];
      searchToken = job.command.requestId || '';
      searchError = response?.error || '';
      tick();
    }
  } finally { searchRunning = false; }
}
function stopPolling() {
  if (fastTick !== null) clearTimeout(fastTick);
  fastTick = null;
  if (timer !== null) clearInterval(timer);
  timer = null;
  if (watch) api.alarms.clear?.('pocketlink-reconnect');
  watch = null;
}
function startPolling() {
  if (timer === null) timer = setInterval(tick, 1000);
  if (!watch) {
    // Restore polling if Chromium suspends its service worker.
    api.alarms.create('pocketlink-reconnect', { periodInMinutes: 1 });
    watch = true;
  }
}
function tick() {
  if (!pendingTick) {
    pendingTick = (async () => {
      let seen;
      do {
        seen = revision;
        await runTick(seen);
      } while (seen !== revision);
    })().finally(() => { pendingTick = null; });
  }
  return pendingTick;
}
function fail(error, stop = false) {
  if (stop) {
    stopPolling();
    clearSession();
  }
  health = { tabs: health.tabs, connected: false, error };
}
async function runTick(epoch) {
  let phase = 'settings';
  try {
    const settings = await api.storage.local.get(['port', 'token', 'selectedTab']);
    const pinned = String(settings.selectedTab || '');
    // Tab IDs are only unique within one browser session.
    const session = pinned && api.storage.session ? await api.storage.session.get('tabId') : null;
    const tabs = (await api.tabs.query({ url: 'https://www.youtube.com/*' }))
      .filter(tab => !tab.incognito && !tab.discarded);
    if (epoch !== revision) return;
    health.tabs = tabs.map(tab => ({ id: tab.id, title: tab.title || 'YouTube' }));
    if (!/^[0-9a-f]{64}$/.test(settings.token || '')) return fail('Укажи полный ключ из PocketLink на ПК', true);
    const port = Number(settings.port || 48210);
    if (!Number.isInteger(port) || port < 48210 || port > 48219) return fail('Проверь порт (48210–48219)', true);
    if (!tabs.length) return fail('Открой YouTube в обычной вкладке этого браузера', true);
    let tab = tabs.find(item => String(item.id) === pinned);
    if (pinned && (!tab || (session && session.tabId !== pinned))) {
      fail('Выбранная вкладка закрыта или браузер перезапущен. Выбери вкладку заново.', true);
      health.needsTab = true;
      return;
    }
    if (!tab) tab = chooseTab(tabs);
    if (preferredTab !== null && preferredTab !== tab.id) clearSession();
    preferredTab = tab.id;
    startPolling();
    const base = 'http://localhost:' + port + '/browser/';
    const request = path => ({
      method: path === 'state' ? 'POST' : 'GET',
      headers: { 'X-PocketLink-Token': settings.token, ...(path === 'poll' ? {'X-PocketLink-Wait': '1'} : {}) },
      signal: AbortSignal.timeout(3000), cache: 'no-store', credentials: 'omit', redirect: 'error'
    });
    // Poll removes commands from the PC queue. Don't drain it before the
    // selected content script is ready, including after a page navigation.
    phase = 'tab';
    let snapshot = await tabMessage(tab.id, { pocketlink: true, action: 'status' });
    if (epoch !== revision) return;
    if (navigationAudio) snapshot = await keepAudioLevel(tab.id, snapshot);
    if (epoch !== revision) return;
    if (!snapshot) return fail('Дождись загрузки YouTube или обнови вкладку');
    phase = 'pc';
    const response = await fetch(base + 'poll', request('poll'));
    if (epoch !== revision) return;
    if (!response.ok) {
      if (response.status === 403 || response.status === 401) return fail('Ключ не подходит. Скопируй актуальный ключ из PocketLink на ПК', true);
      return fail('PocketLink ответил ошибкой ' + response.status);
    }
    const commands = await response.json();
    if (epoch !== revision) return;
    if (!Array.isArray(commands)) return fail('Проверь, что на этом порту запущен PocketLink');
    const fast = response.headers?.get?.('X-PocketLink-Wait') === '1';
    phase = 'tab';
    for (const command of commands) {
      if (!command || !Number.isFinite(command.expires) || command.expires < Date.now()) continue;
      if (command.action === 'volume' || command.action === 'mute') navigationAudio = null;
      if (command.action === 'play') {
        const previous = await tabMessage(tab.id, {pocketlink:true, action:'status'});
        if (epoch !== revision) return;
        navigationAudio = previous?.playerReady && Number.isFinite(previous.volume) && previous.playbackId ?
          {tabId:tab.id, id:command.id, playbackId:previous.playbackId, volume:previous.volume,
           muted:previous.muted===true, expires:Math.min(command.expires, Date.now()+15000)} : null;
      }
      if (command.action === 'search' && fast) {
        queueSearch(tab.id, command, epoch);
        continue;
      }
      // A slow search must not delay pause, mute or seek. Old PCs without the
      // wait capability keep the original synchronous search/response order.
      if (command.action === 'search') {
        searchGeneration++;
        queuedSearch = null;
        results = [];
        searchToken = command.requestId || '';
        searchError = '';
      }
      try {
        const result = await deliver(tab.id, command, epoch);
        if (epoch !== revision) return;
        if (command.action === 'search' && Array.isArray(result?.results)) results = result.results;
        if (command.action === 'search') searchError = result?.error || '';
        commandStatus(result?.error, command);
      } catch (_) {
        if (epoch !== revision) return;
        // Never repeat a possibly executed toggle. A navigation can close the
        // old message channel even though the new video is already loading.
        if (command.action === 'search') searchError = 'Вкладка не подтвердила поиск. Проверьте YouTube на ПК.';
        commandStatus(command.action === 'play' ? '' : command.action === 'search' ? searchError :
          'Вкладка не подтвердила действие. Проверьте плеер на ПК.', command);
      }
    }
    let state = commands.length || fast ? await tabMessage(tab.id, { pocketlink: true, action: 'status' }) : snapshot;
    if (epoch !== revision) return;
    if (navigationAudio) state = await keepAudioLevel(tab.id, state);
    if (epoch !== revision) return;
    if (!state) return fail('Обнови вкладку YouTube и повтори проверку');
    phase = 'pc';
    if (errorDeadline <= Date.now()) {
      lastCommandError = '';
      failedRequestId = '';
    }
    const error = lastCommandError || state.error || '';
    const posted = await fetch(base + 'state', { ...request('state'), body: JSON.stringify({ ...state, results, searchToken, searchError, error, failedRequestId }) });
    if (epoch !== revision) return;
    if (!posted.ok) return fail('PocketLink не принял состояние (' + posted.status + ')');
    if (fast && timer !== null) {
      // Only a PC that honored the bounded wait may start another early tick.
      if (fastTick !== null) clearTimeout(fastTick);
      fastTick = setTimeout(() => { fastTick = null; tick(); }, 20);
    }
    health = { tabs: health.tabs, connected: true, error, activeTab: tab.id, title: state.title || tab.title || 'YouTube', lastSeen: Date.now() };
  } catch (_) {
    if (epoch !== revision) return;
    if (phase === 'tab') return fail('Вкладка YouTube не ответила. Обнови её после установки расширения и повтори проверку');
    if (phase === 'settings') return fail('Не удалось прочитать настройки. Открой расширение заново');
    fail('Нет связи с ПК. Проверь порт и включи модуль YouTube в PocketLink на компьютере');
  }
}
api.runtime.onMessage.addListener((message, sender, sendResponse) => {
  if (message?.type === 'pocketlink.youtubeAlive') {
    // At document_start the new tab script can prepare its audio before
    // loadedmetadata. No tab URL, site data or key goes into web storage.
    if (message.start && navigationAudio && sender.tab?.id === navigationAudio.tabId &&
        !sender.tab.incognito && sender.url?.startsWith('https://www.youtube.com/') &&
        message.videoId === navigationAudio.id && Date.now() <= navigationAudio.expires) {
      const {id, volume, muted, expires} = navigationAudio;
      sendResponse({id, volume, muted, expires});
    }
    tick();
    return false;
  }
  if (message?.type === 'pocketlink.check') {
    tick().then(() => sendResponse(health), () => sendResponse(health));
    return true;
  }
  return false;
});
api.storage.onChanged.addListener(() => {
  revision++;
  preferredTab = null;
  clearSession();
  tick();
});
api.tabs.onActivated.addListener(() => tick());
api.tabs.onRemoved.addListener(() => tick());
api.alarms.onAlarm.addListener(alarm => { if (alarm.name === 'pocketlink-reconnect') tick(); });
api.runtime.onInstalled.addListener(() => tick());
api.runtime.onStartup.addListener(() => tick());
tick();
