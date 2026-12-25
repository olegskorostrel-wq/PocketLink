'use strict';
const fs = require('node:fs');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const path = require('node:path');
const crypto = require('node:crypto');
const source = name => fs.readFileSync(path.join(__dirname, '..', name), 'utf8');
const event = () => ({addListener(fn) {this.fire = fn;}});
const settle = () => new Promise(resolve => setImmediate(resolve));

async function player() {
  const events = {};
  let liveClass = false, badgeVisible = false, ad = false, ended = false;
  const video = {currentTime: 40, duration: 1343.661, volume: 0.6, paused: true, readyState: 4,
    get ended(){return ended;}, addEventListener(key,fn){events[key]=fn;}, pause(){this.paused=true;}, async play(){this.paused=false;}};
  let theater = false;
  const badge = {getClientRects: () => badgeVisible ? [{}] : []};
  const previous = {getAttribute: attr => attr === 'aria-disabled' ? 'true' : null,
    click(){throw Error('disabled click');}};
  const document = {title:'Example',querySelector(selector){
    if (selector==='#movie_player video.html5-main-video') return video;
    if (selector.includes('ytp-live-badge')) return badge;
    if (selector.includes('#movie_player.ytp-live')) return liveClass ? {} : null;
    if (selector.includes('.ytp-prev-button')) return previous;
    if (selector.includes('.ytp-size-button')) return {click(){setTimeout(()=>{theater=!theater;},40);}};
    if (selector==='ytd-watch-flexy[theater]') return theater ? {} : null;
    if (selector.includes('ad-showing')) return ad ? {} : null;
    if (selector.includes('ytd-reel-video-renderer[is-active]')) return video;
    return null;
  }};
  const location={href:'https://www.youtube.com/watch?v=M7lc1UVf-VE'};
  const context = {document, location, crypto, URL, setTimeout, clearTimeout, AbortSignal,
    browser: {runtime: {onMessage:event(),sendMessage:async()=>{}}}};
  vm.runInNewContext(source('youtube.js'),context);
  const initial=context.state();
  assert.equal(initial.live,false,'hidden live badge is present even on VOD');
  assert.equal(initial.canPrevious,false);
  assert.equal((await context.execute({action:'theater'})).theaterOn,true,'wait for the size change before the first status');
  await assert.rejects(context.execute({action:'previous'}),/недоступна/);
  await context.execute({action:'toggle',target:true});
  assert.equal(video.paused,true,'delayed pause must not start a paused video');
  await context.execute({action:'toggle',target:false});
  await context.execute({action:'toggle',target:false});
  assert.equal(video.paused,false,'repeat play stays playing');
  await context.execute({action:'mute',target:true});
  await context.execute({action:'mute',target:true});
  assert.equal(video.muted,true,'repeat mute remains muted');
  const seek={action:'seek',value:70,videoId:initial.videoId,playbackId:initial.playbackId};
  assert.equal((await context.execute(seek)).position,70);
  const limit={...seek,action:'limitAudio',value:27,muted:false};
  await context.execute(limit);
  assert.equal(video.volume,0.27);
  assert.equal(video.muted,true,'the new player must never be unmuted automatically');
  video.volume=0.11;
  video.muted=false;
  await context.execute({...limit,muted:true});
  assert.equal(video.volume,0.11,'a lower PC volume wins');
  assert.equal(video.muted,true);
  await assert.rejects(context.execute({...limit,playbackId:crypto.randomUUID(),value:0}),/изменилось/);
  assert.equal(video.volume,0.11,'another player is left alone');
  const listeners = new Map();
  document.addEventListener=(type,fn)=>listeners.set(type,fn);
  document.removeEventListener=(type,fn)=>{if(listeners.get(type)===fn)listeners.delete(type);};
  context.prepareOpeningAudio({id:initial.videoId, volume:27, muted:false, expires:Date.now()+4000});
  for(let n=0;n<6;n++) {
    video.volume=1;
    listeners.get('volumechange')?.({type:'volumechange',target:video});
    assert.equal(video.volume,0.27,'deferred site volume restoration');
  }
  // A real click is required to start playback in a fresh Firefox profile.
  // It is not consent for YouTube to reset the level a few frames later.
  listeners.get('pointerdown')?.({type:'pointerdown',target:{closest:()=>null}});
  listeners.get('keydown')?.({type:'keydown',code:'Space',target:video});
  video.volume=1;
  listeners.get('volumechange')?.({type:'volumechange',target:video});
  assert.equal(video.volume,0.27,'play click must not release the startup volume limit');
  listeners.get('pointerdown')?.({type:'pointerdown',target:{closest:s=>s.includes('.ytp-volume-panel')}});
  assert.equal(listeners.size,0,'manual changes take over');
  for(const code of ['ArrowUp','KeyM']) {
    context.prepareOpeningAudio({id:initial.videoId, volume:27, muted:false, expires:Date.now()+4000});
    listeners.get('keydown')?.({type:'keydown',code,target:video});
    assert.equal(listeners.size,0,'volume shortcut takes priority');
  }
  const play=video.play;
  video.paused=true;
  video.play=async()=>{throw Object.assign(Error('denied'),{name:'NotAllowedError'});};
  await assert.rejects(context.execute({...seek,action:'toggle',target:false}),/denied/);
  assert.match(context.state().error,/Play/);
  video.play=play;
  await context.execute({...seek,action:'toggle',target:false});
  assert.equal(context.state().error,'','the guidance clears after a successful play');
  for(const mode of ['badge','live','ad']){
    badgeVisible=mode==='badge';liveClass=mode==='live';ad=mode==='ad';
    assert.equal(context.state().live,!ad);
    await assert.rejects(context.execute(seek),/недоступна/);
    ended=true;video.currentTime=video.duration;events.ended();
    assert.equal(context.state().finished,null);
  }
  ad=false;ended=false;
  await assert.rejects(context.execute({...seek,playbackId:crypto.randomUUID()}),/изменилось/);
  location.href='https://www.youtube.com/shorts/abcdefghijk';
  assert.equal(context.state().videoId,'abcdefghijk');
  await assert.rejects(context.execute(seek),/изменилось/);
  location.href='https://www.youtube.com/';
  assert.equal(context.state().playerReady,false,'no controls for homepage hover previews');
  await assert.rejects(context.execute({action:'toggle'}),/Откройте/);
  // The v parameter on a search/home page does not identify a watch player.
  for(const href of ['https://www.youtube.com/?v=abcdefghijk','https://www.youtube.com/results?search_query=x&v=abcdefghijk','https://www.youtube.com/playlist?list=x&v=abcdefghijk']){
    location.href=href;
    assert.equal(context.videoId(),'','a query parameter alone must not grant player identity');
    const state=context.state();
    assert.equal(state.playerReady,false);
    assert.equal(state.canTheater,false);
    await assert.rejects(context.execute({action:'toggle'}),/Откройте/);
    await assert.rejects(context.execute({action:'theater'}),/Откройте/);
  }
  location.href='https://www.youtube.com/shorts/abcdefghijk?v=12345678901';
  assert.equal(context.videoId(),'abcdefghijk','Shorts use the path, not an unrelated query parameter');
  location.href='https://www.youtube.com/live/abcdefghijk?v=12345678901';
  assert.equal(context.videoId(),'abcdefghijk','live video identity comes from its path');
  console.log('PASS VOD, live, ad, disabled controls, stale player, Shorts, homepage, audio limits, playback denial and idempotent controls');
}

async function background() {
  const token = 'a'.repeat(64), queue=[], posted=[], clicks=[];
  let tabs=[{id:1,url:'https://www.youtube.com/',active:true},{id:2,url:'https://www.youtube.com/watch?v=abcdefghijk',audible:true}];
  let searchDone;
  const browser={runtime:{onMessage:event(),onInstalled:event(),onStartup:event()},
    storage:{local:{get:async()=>({token,port:48210})},onChanged:event()},
    tabs:{onActivated:event(),onRemoved:event(),query:async()=>tabs,sendMessage:async(id,message)=>{
      if(message.action==='search')return new Promise(resolve=>{searchDone=resolve;});
      if(message.action!=='status')clicks.push([id,message.action]);
      if(message.action==='fullscreen')return {error:'Test player error'};
      return {videoId:'abcdefghijk',title:'Test'};
    }},
    alarms:{create(){},clear(){},onAlarm:event()}};
  const ctx={browser,AbortSignal,setInterval:()=>1,clearInterval(){},
    setTimeout:(fn,delay)=>delay===20 ? -1 : setTimeout(fn,delay),clearTimeout,
    fetch:async(url,request)=>{
      if(url.endsWith('/poll')){
        assert.equal(request.headers['X-PocketLink-Wait'],'1');
        return {ok:true,headers:{get:()=> '1'},json:async()=>queue.splice(0)};
      }
      posted.push(JSON.parse(request.body));return {ok:true};
    }};
  vm.runInNewContext(source('background.js'),ctx);
  const check=()=>new Promise(resolve=>browser.runtime.onMessage.fire({type:'pocketlink.check'},{},resolve));
  await settle();
  assert.equal((await check()).activeTab,2,'a homepage cannot steal playback');
  const sibling={id:3,active:true,url:'https://www.youtube.com/watch?list=PLdemo&v=12345678901'};
  const playing={...tabs[1],active:true};
  tabs=[sibling,playing];
  assert.equal((await check()).activeTab,2,'a paused watch tab in a second window must not steal the active playing video');
  tabs=[{...sibling,url:'https://www.youtube.com/watch?list=PLdemo'},{...playing,active:false}];
  assert.equal((await check()).activeTab,2,'watch without a video ID must not take over a playing tab');
  tabs=[{...sibling,url:'https://www.youtube.com/shorts/12345678901?feature=share'},{...playing,active:false}];
  assert.equal((await check()).activeTab,3,'deliberately selected Shorts can take focus in one window');
  tabs=[{...playing,url:'https://www.youtube.com/live/abcdefghijk?feature=share'},sibling];
  assert.equal((await check()).activeTab,2,'an active broadcast with sound remains controllable');
  tabs=[{...sibling,url:'https://www.youtube.com/'},{...playing,active:false}];
  assert.equal((await check()).activeTab,2);
  console.log('PASS multiple active windows, playlist-only URL, Shorts and live player selection');
  const first=crypto.randomUUID(),last=crypto.randomUUID();
  const search=requestId=>({action:'search',query:'test',requestId,expires:Date.now()+15000});
  queue.push(search(first));await check();
  const old=searchDone;
  queue.push(search(last),{action:'mute',expires:Date.now()+15000}); await check();
  assert.deepEqual(clicks,[[2,'mute']],'slow search cannot block mute');
  old({results:[{id:'00000000000'}]});await settle();
  assert.notEqual(searchDone,old);
  assert.equal(posted.at(-1).results.length,0);
  searchDone({results:[{id:'12345678901'}]});await settle();
  await check();
  assert.equal(posted.at(-1).searchToken,last);assert.equal(posted.at(-1).results[0].id,'12345678901');
  const failed=crypto.randomUUID();
  queue.push(search(first),{action:'fullscreen',requestId:failed,expires:Date.now()+15000}); await check();
  searchDone({error:'Test search error'});await settle();await check();
  assert.equal(posted.at(-1).error,'Test player error','a search must not replace the player error');
  assert.equal(posted.at(-1).failedRequestId,failed);
  assert.equal(posted.at(-1).searchError,'Test search error');
  assert.equal(posted.at(-1).searchToken,first);
  queue.push(search(first));await check();
  tabs=[{id:9,url:'https://www.youtube.com/watch?v=12345678901',active:true}];await check();
  searchDone({results:[{id:'00000000000'}]});await settle();await check();
  assert.equal(posted.at(-1).results.length,0,'no old results on a new tab');
  console.log('PASS active player priority, slow search does not block mute, latest query wins and stale results are dropped');
}
(async()=>{ await player();await background(); })().catch(error=>{console.error(error);process.exitCode=1;});
