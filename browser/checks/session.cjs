'use strict';
const fs = require('node:fs');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const path = require('node:path');
const event = () => ({ addListener(fn) {this.fire = fn;} });
const flush = () => new Promise(resolve => setImmediate(resolve));
async function main() {
  let prefs = {port:48210,token:'a'.repeat(64),selectedTab:'7'};
  let session = {tabId:'7'};
  let tabs = [{id:8, active:true, title:'Other'}];
  let commands = [], replies = [], requests = [], sent = [], hold;
  const browser = {
    storage:{local:{get:async()=>({...prefs})},session:{get:async()=>({...session})},onChanged:event()},
    runtime:{onMessage:event(),onInstalled:event(),onStartup:event()},
    alarms:{create(){},clear(){},onAlarm:event()},
    tabs:{query:async()=>tabs,onActivated:event(),onRemoved:event(),sendMessage:async(id,msg)=>{
      sent.push([id,msg.action]);
      if(msg.action==='search')return {results:[{id:'abcdefghijk'}]};
      return {title:'Video',videoId:'abcdefghijk'};
    }}
  };
  const ctx = {browser, AbortController, AbortSignal, setTimeout, clearTimeout,
    setInterval(){return 1},clearInterval(){},
    fetch: async(url,init)=>{
      requests.push([url,init]);
      if(url.endsWith('/poll')){
        if(hold)await hold;
        return {ok:true,json:async()=>commands.splice(0)};
      }
      replies.push(JSON.parse(init.body));
      return {ok:true};
    }
  };
  vm.runInNewContext(fs.readFileSync(path.join(__dirname,'..','background.js'),'utf8'),ctx);
  const check=()=>new Promise(resolve=>browser.runtime.onMessage.fire({type:'pocketlink.check'},{},resolve));
  await flush();
  assert.equal(requests.length,0,'Closed pinned tab must not consume commands for another tab');
  assert.match((await check()).error,/вкладк/i);
  tabs.push({id:7,title:'Selection'});
  const send=browser.tabs.sendMessage;
  browser.tabs.sendMessage=async()=>{throw Error('Document loading')};
  assert.equal((await check()).connected,false);
  assert.equal(requests.length,0,'A tab that has not loaded cannot consume pending commands');
  browser.tabs.sendMessage=send;
  assert.equal((await check()).activeTab,7);
  assert.ok(requests.every(([url,i])=>url.startsWith('http://localhost:48210/browser/')&&i.redirect==='error'&&i.credentials==='omit'));
  session={}; browser.storage.onChanged.fire({tabId:{}},'session'); await flush();
  assert.equal((await check()).connected,false,'No numeric ID reuse after browser restart');
  prefs.selectedTab='';browser.storage.onChanged.fire({selectedTab:{}},'local');await flush();
  tabs=[{id:7,incognito:true},{id:8,active:true}];
  let searches=0, toggles=0;
  browser.tabs.sendMessage=async(id,message)=>{
    if(message.action==='search'&&++searches===1)throw Error('Document reloaded');
    if(message.action==='toggle'){toggles++;throw Error('Document reloaded');}
    return send(id,message);
  };
  commands=[{action:'search',query:'test',expires:Date.now()+5000}];
  const result=await check();
  assert.equal(result.activeTab,8);assert.equal(result.tabs.length,1);
  assert.equal(replies.at(-1).results.length,1);
  assert.equal(searches,2,'Retry only a search lost during document reload');
  commands=[{action:'toggle',expires:Date.now()+5000}];
  await check();
  assert.equal(toggles,1,'Never repeat a command with side effects');
  let release;
  hold=new Promise(resolve=>release=resolve);
  commands=[{action:'mute',expires:Date.now()+5000}];
  const previous=replies.length;
  const inFlight=check();await flush();
  prefs.token='';browser.storage.onChanged.fire({token:{}},'local');release();
  await inFlight;await flush();
  assert.equal(sent.filter(([,a])=>a==='mute').length,0,'Revocation cancels stale command');
  assert.equal(replies.length,previous,'No stale state after disconnect');
  prefs.token='b'.repeat(64);
  browser.storage.onChanged.fire({token:{}},'local');await flush();
  assert.equal(replies.at(-1).results.length,0,'New connection does not inherit old searches');
  console.log('PASS pinned tab closure, session restart, private windows, localhost isolation, key change during poll, old results cleared');
}
main().catch(e=>{console.error(e);process.exitCode=1;});
