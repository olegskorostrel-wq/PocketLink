const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const root = path.resolve(__dirname, '..');
const event = () => ({ listeners: [], addListener(fn) { this.listeners.push(fn); } });
const settle = () => new Promise(resolve => setImmediate(resolve));

async function contentCheck() {
  const onMessage = event();
  const video = { paused: true, currentTime: 12, duration: 100, volume: 1, playbackRate: 1,
    async play() { this.paused = false; }, pause() { this.paused = true; } };
  const context = {
    crypto:require('node:crypto'),
    chrome: { runtime: { onMessage, sendMessage: async () => {} } },
    document: { title: 'YouTube', querySelector: selector => selector === 'video' ? video : null },
    location: { href: 'https://www.youtube.com/watch?v=abcdefghijk', assign(value) { this.assigned = value; } },
    URL, AbortSignal, setTimeout, clearTimeout, setInterval() {}, console,
    fetch: async (url,options) => { assert.match(url,/^https:\/\/www\.youtube\.com\/results\?/,'Firefox needs an absolute search URL');assert.ok(options.signal,'Search is bounded');return { ok: true, text: async () => '<script>var ytInitialData = ' +
      JSON.stringify({ contents: [{ videoRenderer: { videoId: 'abcdefghijk', title: { runs: [{ text: 'Test video' }] },
        ownerText: { runs: [{ text: 'Channel' }] } } }] }) + ';</script>' } }
  };
  vm.runInNewContext(fs.readFileSync(path.join(root, 'youtube.js'), 'utf8'), context);
  const invoke = message => new Promise(resolve => {
    const pending = onMessage.listeners[0]({ pocketlink: true, ...message }, {}, resolve);
    assert.equal(pending, true, 'Chromium callback must keep the message channel open');
  });
  await invoke({ action: 'toggle' });
  assert.equal(video.paused, false);
  await invoke({ action: 'seek', value: 999 });
  assert.equal(video.currentTime, 100);
  await invoke({ action: 'volume', value: -10 });
  assert.equal(video.volume, 0);
  await invoke({ action: 'rate', value: 1.5 });
  assert.equal(video.playbackRate, 1.5);
  assert.equal((await invoke({action:'status'})).live,false);
  video.ended=true;assert.equal((await invoke({action:'status'})).ended,true);video.ended=false;assert.equal((await invoke({action:'status'})).adPlaying,false);
  await invoke({action:'mute'});assert.equal(video.muted,true);
  await invoke({action:'mute'});assert.equal(video.muted,false);
  video.duration=Infinity;assert.equal((await invoke({action:'status'})).live,true);video.duration=100;
  assert.match((await invoke({action:'previous'})).error,/недоступна/);
  const result = await invoke({ action: 'search', query: 'example' });
  assert.equal(result.results[0].title, 'Test video');
  assert.equal(result.results[0].channel, 'Channel');
  assert.equal(result.results[0].thumbnail, 'https://i.ytimg.com/vi/abcdefghijk/mqdefault.jpg');
  const complex = { contents: [{ videoRenderer: { videoId: 'abcdefghijk', title: { runs: [{ text: 'A } brace; and \"quote\"' }] } } }] };
  assert.equal(context.initialData('<script>var ytInitialData = '+JSON.stringify(complex)+'; otherCode();</script>').contents[0].videoRenderer.videoId, 'abcdefghijk');
  assert.equal(context.initialData('no data'), null);
  context.fetch = async () => ({ok: true, text: async () => '<script>window["ytInitialData"]='+JSON.stringify({contents:[{lockupViewModel:{contentId:'123456789ab',metadata:{lockupMetadataViewModel:{title:{content:'New card'}}}}}]})+';more();</script>'});
  const modern = await invoke({ action: 'search', query: 'new' });
  assert.equal(modern.results[0].id, '123456789ab', 'new cards must keep Android protocol id');
  assert.equal(modern.results[0].title, 'New card');
  await invoke({ action: 'play', id: 'abcdefghijk' });
  assert.equal(context.location.assigned, '/watch?v=abcdefghijk');
  assert.equal(onMessage.listeners[0]({ arbitrary: true }, {}, () => {}), false);
  video.paused=true;video.play=async()=>{const error=new Error('Denied');error.name='NotAllowedError';throw error};
  assert.match((await invoke({action:'toggle'})).error,/Play.*YouTube/,'Autoplay denial gives an actionable instruction');
}

async function backgroundCheck() {
  let tabs = [{ id: 10, active: true }];
  let polls = 0;
  let httpStatus = 200;
  let settings = { port: 48210, token: "a".repeat(64) };
  let intervals = 0;
  let stopped = 0;
  const chrome = {
    runtime: { onMessage: event(), onInstalled: event(), onStartup: event() },
    storage: { local: { get: async () => settings }, onChanged: event() },
    tabs: { query: async () => tabs, sendMessage: async () => ({ title: 'Example' }), onActivated: event(), onRemoved: event() },
    alarms: { create() {}, onAlarm: event() }
  };
  const context = { chrome, console, AbortSignal, Date, setTimeout, clearTimeout,
    setInterval() { intervals++; return 1; }, clearInterval() { stopped++; },
    fetch: async url => {
      if (url.endsWith('/poll')) { polls++; return { ok: httpStatus === 200, status: httpStatus, json: async () => [] }; }
      return { ok: true };
    }
  };
  vm.runInNewContext(fs.readFileSync(path.join(root, 'background.js'), 'utf8'), context);
  await settle();
  assert.equal(polls, 1);
  assert.equal(intervals, 1);
  chrome.alarms.onAlarm.listeners[0]({ name: 'pocketlink-reconnect' });
  await settle();
  assert.equal(polls, 2);
  tabs = [];
  chrome.tabs.onRemoved.listeners[0](10);
  await settle();
  assert.equal(stopped, 1);
  tabs = [{ id: 20, active: true }];
  chrome.runtime.onMessage.listeners[0]({ type: 'pocketlink.youtubeAlive' });
  await settle();
  assert.equal(polls, 3);
  assert.equal(intervals, 2);
  const status = () => new Promise(resolve => {
    assert.equal(chrome.runtime.onMessage.listeners[0]({type:'pocketlink.check'}, {}, resolve), true);
  });
  let health = await status();
  assert.equal(health.connected, true);
  httpStatus = 403;
  health = await status();
  assert.equal(health.connected, false);
  assert.match(health.error, /Ключ/);
  settings = {port: 48210, token: 'wrong'};
  health = await status();
  assert.equal(health.connected, false);
  assert.match(health.error, /ключ/);
  httpStatus = 200; settings = {port: 48210, token: 'a'.repeat(64)};
  tabs = [{id:20, active:true}, {id:30, title:'Selected tab'}];
  settings.selectedTab = '30';
  health = await status();
  assert.equal(health.activeTab, 30);
  assert.equal(health.tabs.length, 2);
  chrome.tabs.sendMessage=()=>new Promise(()=>{});
  health=await status();assert.equal(health.connected,false,'Hung tab times out');
  chrome.tabs.sendMessage=async()=>({title:'Recovered'});
  health=await status();assert.equal(health.connected,true,'Polling recovers after a hung tab');
}

async function main() {
  const firefox = JSON.parse(fs.readFileSync(path.join(root, 'manifest.json'), 'utf8'));
  assert.equal(firefox.manifest_version,2);
  assert.deepEqual(firefox.background.scripts,['background.js']);
  assert.ok(firefox.browser_specific_settings.gecko.id);
  assert.equal(firefox.version,'1.5.3');
  for (const filename of ['manifest.json', 'manifest.chromium.json']) {
    const manifest = JSON.parse(fs.readFileSync(path.join(root, filename), 'utf8'));
    assert.equal(manifest.version, firefox.version, 'both browser packages must ship the same runtime version');
    assert.deepEqual(manifest.content_scripts, firefox.content_scripts);
    assert.deepEqual(manifest.content_scripts[0].matches,['https://www.youtube.com/*']);
    assert.equal(manifest.content_scripts[0].run_at,'document_start');
    for (const script of manifest.content_scripts[0].js) assert.ok(fs.existsSync(path.join(root, script)));
    assert.ok(fs.existsSync(path.join(root, manifest.options_ui.page)));
  }
  const chromium = JSON.parse(fs.readFileSync(path.join(root, 'manifest.chromium.json'), 'utf8'));
  assert.equal(chromium.manifest_version, 3);
  assert.equal(chromium.background.service_worker, 'background.js');
  assert.equal(chromium.browser_specific_settings, undefined);
  await contentCheck();
  await backgroundCheck();
  console.log('PASS Firefox/Chromium manifests, callback responses, playback, search cards and service-worker wake/suspend');
}
main().catch(error => { console.error(error); process.exitCode = 1; });
