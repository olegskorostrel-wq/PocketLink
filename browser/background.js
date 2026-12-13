'use strict';
const api = typeof browser !== 'undefined' ? browser : chrome;
let pendingTick = null;
let preferredTab = null;
let results = [];
let timer = null;
let watch = null;
let revision = 0;
let lastCommandError = '';
let health = { connected: false, error: 'Укажи ключ из PocketLink на ПК', tabs: [] };

function tabMessage(tabId, message) {
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => reject(new Error('timeout')), 6500);
    Promise.resolve(api.tabs.sendMessage(tabId, message)).then(
      value => { clearTimeout(timeout); resolve(value); },
      error => { clearTimeout(timeout); reject(error); });
  });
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
function stopPolling() {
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
    lastCommandError = '';
    results = [];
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
    if (!tab) tab = tabs.find(item => item.id === preferredTab) || tabs.find(item => item.active) || tabs.find(item => item.audible) || tabs[0];
    preferredTab = tab.id;
    startPolling();
    const base = 'http://localhost:' + port + '/browser/';
    const request = path => ({
      method: path === 'state' ? 'POST' : 'GET',
      headers: { 'X-PocketLink-Token': settings.token },
      signal: AbortSignal.timeout(3000), cache: 'no-store', credentials: 'omit', redirect: 'error'
    });
    // Poll removes commands from the PC queue. Don't drain it before the
    // selected content script is ready, including after a page navigation.
    phase = 'tab';
    const snapshot = await tabMessage(tab.id, { pocketlink: true, action: 'status' });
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
    let commandError = lastCommandError;
    phase = 'tab';
    for (const command of commands) {
      if (!command || !Number.isFinite(command.expires) || command.expires < Date.now()) continue;
      if (command.action === 'search') results = [];
      const result = await deliver(tab.id, command, epoch);
      if (epoch !== revision) return;
      if (command.action === 'search' && Array.isArray(result?.results)) results = result.results;
      commandError = result?.error || '';
    }
    lastCommandError = commandError;
    const state = commands.length ? await tabMessage(tab.id, { pocketlink: true, action: 'status' }) : snapshot;
    if (epoch !== revision) return;
    if (!state) return fail('Обнови вкладку YouTube и повтори проверку');
    phase = 'pc';
    const error = commandError || state.error || '';
    const posted = await fetch(base + 'state', { ...request('state'), body: JSON.stringify({ ...state, results, error }) });
    if (epoch !== revision) return;
    if (!posted.ok) return fail('PocketLink не принял состояние (' + posted.status + ')');
    health = { tabs: health.tabs, connected: true, error, activeTab: tab.id, title: state.title || tab.title || 'YouTube', lastSeen: Date.now() };
  } catch (_) {
    if (epoch !== revision) return;
    if (phase === 'tab') return fail('Вкладка YouTube не ответила. Обнови её после установки расширения и повтори проверку');
    if (phase === 'settings') return fail('Не удалось прочитать настройки. Открой расширение заново');
    fail('Нет связи с ПК. Проверь порт и включи модуль YouTube в PocketLink на компьютере');
  }
}
api.runtime.onMessage.addListener((message, sender, sendResponse) => {
  if (message?.type === 'pocketlink.youtubeAlive') { tick(); return false; }
  if (message?.type === 'pocketlink.check') {
    tick().then(() => sendResponse(health), () => sendResponse(health));
    return true;
  }
  return false;
});
api.storage.onChanged.addListener(() => {
  revision++;
  preferredTab = null;
  lastCommandError = '';
  results = [];
  tick();
});
api.tabs.onActivated.addListener(info => { preferredTab = info.tabId; tick(); });
api.tabs.onRemoved.addListener(() => tick());
api.alarms.onAlarm.addListener(alarm => { if (alarm.name === 'pocketlink-reconnect') tick(); });
api.runtime.onInstalled.addListener(() => tick());
api.runtime.onStartup.addListener(() => tick());
tick();
