import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { mkdtempSync,writeFileSync,rmSync,rmdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import WebSocket from 'ws';
import { Admission, Bucket, alerts, clientKey, loadRooms, relayConfig } from './guard.mjs';

const config = relayConfig({});
assert.equal(config.totalBytesPerSec,8*1048576);
for (const value of ['0','513','invalid']) assert.throws(()=>relayConfig({TOTAL_MIB_PER_SECOND:value}));
const shared=new Bucket(250,1000,0);
assert.equal(shared.reserve(250,0),0);
assert.equal(shared.reserve(100,0),100);
assert.equal(shared.reserve(100,50),200);
assert.equal(shared.reserve(100,500),500);
assert.throws(() => loadRooms(''));
assert.throws(() => relayConfig({HOST:'0.0.0.0'}));
assert.throws(() => relayConfig({RELAY_PROXY:'all'}));
assert.throws(() => relayConfig({MAX_SOCKETS:'0'}));
const req = {socket:{remoteAddress:'127.0.0.1'},headers:{'x-forwarded-for':'192.0.2.1','x-real-ip':'192.0.2.2'}};
assert.equal(clientKey(req,'direct'),'127.0.0.1');
assert.equal(clientKey(req,'caddy'),'192.0.2.2');
assert.equal(clientKey(req,'cloudflare'),null);
const address = ip => clientKey({...req,headers:{'cf-connecting-ip':ip}},'cloudflare');
assert.equal(address('192.0.2.1, 192.0.2.2'),null);
assert.equal(address('192.0.2.1'),address('::ffff:c000:201'));
assert.equal(address('2001:0db8:0:1::1'),address('2001:db8:0:1::ffff'));
assert.notEqual(address('2001:db8:0:1::1'),address('2001:db8:0:2::1'));
console.log('PASS loopback binding, required registry, explicit proxy, IPv4 and IPv6 normalization');

let time=0;
const clock=()=>time;
const gate=new Admission({...config,failures:2},clock,2);
assert.equal(gate.check('a'),0);
assert(!gate.failed('a'));
assert(gate.failed('a'));
assert.equal(gate.check('a'),429);
assert.equal(gate.check('b'),0);
assert.equal(gate.check('c'),503);
time=60001;
assert.equal(gate.check('a'),0);
time=190000;
assert.equal(gate.check('c'),0);
assert.equal(gate.sources.size,1);
const cap = new Bucket(2,1,time);
assert(cap.spend(2,time));
assert(!cap.spend(1,time+999));
assert(cap.spend(1,time+1000));
const many=new Admission(config,clock);
for(let i=0;i<120;i++)assert.equal(many.check(String(i)),0);
assert.equal(many.check('overflow'),503);
time+=1000;
assert.equal(many.check('next'),0);
const logs=[];
const alert=alerts(s=>logs.push(JSON.parse(s)),clock);
for(let i=0;i<20;i++)alert('test');
assert.equal(logs.length,1);
time+=30000;
alert('next');
assert.equal(logs[1].counts.test,19);
console.log('PASS deterministic limits, temporary block expiry, bounded source table and diagnostic aggregation');

const dir=mkdtempSync(join(tmpdir(),'PocketLink-local-guard-'));
const path=join(dir,'rooms.json');
const room=randomBytes(16).toString('hex'),token=randomBytes(32).toString('hex');
const hash=createHash('sha256').update(token).digest('hex');
const clients=[];
let child,stderr='',timer;
try {
  for(const invalid of ['null','[]','{}','{"unclosed":',JSON.stringify({[room]:'invalid'})]) {
    writeFileSync(path,invalid);
    assert.throws(()=>loadRooms(path));
  }
  writeFileSync(path,JSON.stringify({[room]:hash}));
  // Deliver the signal to the Node handler via a private test IPC channel on Windows too.
  child=spawn(process.execPath,['--input-type=module','-e',
    "process.on('message',()=>process.emit('SIGHUP'));await import('./server.mjs')"],{cwd:import.meta.dirname,windowsHide:true,
    env:{...process.env,PORT:'0',HOST:'127.0.0.1',ROOMS_FILE:path,RELAY_PROXY:'cloudflare',
      MAX_ROOMS:'2',TOTAL_MIB_PER_SECOND:'1',AUTH_FAILURES:'2',BLOCK_SECONDS:'1',STREAM_MIB_PER_SECOND:'1'},
    stdio:['ignore','pipe','pipe','ipc']});
  child.stderr.on('data',data=>{stderr+=data});
  timer=setTimeout(()=>{child.kill();throw Error('Local guard timeout')},15000);
  const [line]=await once(child.stdout,'data');
  const port=Number(String(line).match(/port (\d+)/)?.[1]);
  assert(port>0);
  const open=(role,ip,secret=token,id=room)=>{
    const headers={'X-PocketLink-Token':secret,'X-PocketLink-Role':role};
    if(ip)headers['CF-Connecting-IP']=ip;
    const client=new WebSocket('ws://127.0.0.1:'+port+'/room/'+id,{headers});
    clients.push(client);
    return client;
  };
  const denial=async (ip,secret,code)=>{
    const client=open('phone',ip,secret);
    const [error]=await once(client,'error');
    assert(error.message.endsWith(String(code)), 'Unexpected rejection status');
  };
  const pc=open('pc','192.0.2.1');
  await once(pc,'open');
  const ready=once(pc,'message');
  const phone=open('phone','192.0.2.2');
  const both=await Promise.all([ready,once(phone,'message')]);
  assert(both.every(([v])=>String(v)==='ready'));
  const other='192.0.2.3',bad=randomBytes(32).toString('hex');
  await denial(other,bad,403);
  await denial(other,bad,403);
  await denial(other,token,429);
  await denial(null,token,403);
  await denial('192.0.2.4',token,409);
  const payload=randomBytes(32768);
  const ack=once(pc,'message');
  phone.send(payload);
  assert.deepEqual((await ack)[0],payload);
  assert(stderr.includes('temporaryBlock'));
  for (const secret of [token,bad,room,other,hash]) assert(!stderr.includes(secret));
  console.log('PASS local proxy simulation: isolated 403/429, occupied 409, active pair preserved, no secrets in alerts');

  async function reload(content,stream,expected) {
    writeFileSync(path,content);
    const emitted=once(stream,'data');
    child.send('reload');
    assert.match(String((await emitted)[0]),expected);
  }
  await reload('{',child.stderr,/registry rejected/);
  const secondRoom=randomBytes(16).toString('hex');
  const expanded=JSON.stringify({[room]:hash,[secondRoom]:hash});
  await reload(expanded,child.stdout,/count=2 disconnected=0/);
  const block=randomBytes(65536);
  const pc2=open('pc','192.0.2.6',token,secondRoom);
  await once(pc2,'open');
  const secondReady=once(pc2,'message');
  const phone2=open('phone','192.0.2.7',token,secondRoom);
  await Promise.all([secondReady,once(phone2,'message')]);
  const concurrent=performance.now();
  for(let i=0;i<10;i++){
    const pair=Promise.all([once(phone,'message'),once(pc2,'message')]);
    pc.send(block);
    phone2.send(block);
    for(const [bytes] of await pair) assert.deepEqual(bytes,block);
  }
  const combined=performance.now()-concurrent;
  assert(combined>700,'Combined room budget did not slow both senders');
  console.log('PASS 2 rooms, opposite directions, shared 1 MiB/s, 20 x 64 KiB preserved, '+Math.round(combined)+' ms');
  const secondClosed=Promise.all([once(pc2,'close'),once(phone2,'close')]);
  pc2.close();
  await secondClosed;
  const started=performance.now();
  for(let i=0;i<25;i++){
    const received=once(phone,'message');
    pc.send(block);
    assert.deepEqual((await received)[0],block);
  }
  const elapsed=performance.now()-started;
  assert(elapsed>370,'Flow control did not slow sender');
  console.log('PASS 25 x 64 KiB binary messages preserved at configured 1 MiB/s after initial burst, '+Math.round(elapsed)+' ms');
  await new Promise(resolve=>setTimeout(resolve,1050));
  await denial(other,token,409);
  const closed=once(pc,'close');
  const phoneClosed=once(phone,'close');
  await reload(JSON.stringify({[room]:createHash('sha256').update(bad).digest('hex')}),child.stdout,/count=1 disconnected=1/);
  await Promise.all([closed,phoneClosed]);
  await denial('192.0.2.5',token,403);
  console.log('PASS cooldown, malformed registry refused, live pair kept on addition, both peers revoked on key rotation');
} finally {
  clearTimeout(timer);
  for (const client of clients) client.terminate();
  if(child && child.exitCode===null && child.signalCode===null){
    const exit=once(child,'exit');child.kill();await exit;
  }
  rmSync(path,{force:true});
  rmdirSync(dir);
}
