'use strict';
const api = typeof browser !== 'undefined' ? browser : chrome;
let pendingTick = null;
let preferredTab = null;
let results = [];
let timer = null;
let health = { connected: false, error: 'Открой YouTube и подключи PocketLink', tabs: [] };
let lastCommandError = '';
function tabMessage(tabId,message) {
  return new Promise((resolve,reject)=>{
    const timeout=setTimeout(()=>reject(new Error('Вкладка YouTube не ответила вовремя. Обнови её и повтори действие')),6500);
    Promise.resolve(api.tabs.sendMessage(tabId,message)).then(value=>{clearTimeout(timeout);resolve(value)},error=>{clearTimeout(timeout);reject(error)});
  });
}

function stopPolling() { if (timer !== null) clearInterval(timer); timer = null; }
function startPolling() { if (timer === null) timer = setInterval(tick, 1000); }
function tick() {
  if (pendingTick) return pendingTick;
  pendingTick = runTick().finally(() => { pendingTick = null; });
  return pendingTick;
}
async function runTick() {
  try {
    const settings = await api.storage.local.get(['port', 'token', 'selectedTab']);
    const tabs = await api.tabs.query({ url: 'https://www.youtube.com/*' });
    health.tabs = tabs.map(tab => ({ id: tab.id, title: tab.title || 'YouTube' }));
    if (!/^[0-9a-f]{64}$/.test(settings.token || '')) { health.connected = false; health.error = 'Укажи полный ключ из PocketLink на ПК'; stopPolling(); return; }
    const port = Number(settings.port || 48210);
    if (!Number.isInteger(port) || port < 48210 || port > 48219) { health.connected = false; health.error = 'Проверь порт (48210–48219)'; stopPolling(); return; }
    if (!tabs.length) { health.connected = false; health.error = 'Открой YouTube в этом браузере'; stopPolling(); return; }
    startPolling();
    const base = 'http://localhost:' + port + '/browser/';
    const headers = { 'X-PocketLink-Token': settings.token };
    const response = await fetch(base + 'poll', { headers, signal: AbortSignal.timeout(3000), cache: 'no-store' });
    if (!response.ok) { health.connected = false; health.error = response.status === 403 || response.status === 401 ? 'Ключ не подходит. Скопируй актуальный ключ из PocketLink на ПК' : 'PocketLink ответил ошибкой ' + response.status; return; }
    const commands = await response.json();
    let tab = tabs.find(item => item.id === Number(settings.selectedTab));
    if (!tab) tab = tabs.find(item => item.id === preferredTab);
    if (!tab) tab = tabs.find(item => item.active) || tabs.find(item => item.audible) || tabs[0];
    preferredTab = tab.id;
    let commandError = lastCommandError;
    for (const command of commands) {
      if (command.expires < Date.now()) continue;
      try {
        const result = await tabMessage(tab.id, { ...command, pocketlink: true });
        if (command.action === 'search' && Array.isArray(result?.results)) results = result.results;
        commandError = result?.error || '';
      } catch (_) { commandError = 'Вкладка обновляется. Повтори действие после загрузки видео'; }
    }
    lastCommandError = commandError;
    const state = await tabMessage(tab.id, { pocketlink: true, action: 'status' });
    const posted = await fetch(base + 'state', { method: 'POST', headers, body: JSON.stringify({ ...state, results, error: commandError || state?.error || '' }), signal: AbortSignal.timeout(3000), cache: 'no-store' });
    if (!posted.ok) throw new Error('PocketLink не принял состояние (' + posted.status + ')');
    health = { ...health, connected: true, error: commandError, activeTab: tab.id, title: state?.title || tab.title || 'YouTube', lastSeen: Date.now() };
  } catch (_) {
    health.connected = false;
    health.error = 'Нет связи. Запусти PocketLink на ПК и обнови вкладку YouTube после установки расширения';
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
api.storage.onChanged.addListener(() => { preferredTab = null; results = []; tick(); });
api.tabs.onActivated.addListener(info => { preferredTab = info.tabId; tick(); });
api.tabs.onRemoved.addListener(() => tick());
api.alarms.onAlarm.addListener(alarm => { if (alarm.name === 'pocketlink-reconnect') tick(); });
function wake() { api.alarms.create('pocketlink-reconnect', { periodInMinutes: 0.5 }); tick(); }
api.runtime.onInstalled.addListener(wake);
api.runtime.onStartup.addListener(wake);
wake();
