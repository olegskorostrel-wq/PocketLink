import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { randomBytes } from 'node:crypto';
import WebSocket from 'ws';
import { mkdtempSync,writeFileSync,rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join,resolve,dirname,basename } from 'node:path';
import { createHash } from 'node:crypto';

const room = randomBytes(16).toString('hex');
const token = randomBytes(32).toString('hex');
const folder=mkdtempSync(join(tmpdir(),'PocketLink-relay-check-')),registry=join(folder,'rooms.json');
writeFileSync(registry,JSON.stringify({[room]:createHash('sha256').update(token).digest('hex')}));

const processHandle = spawn(process.execPath, ['server.mjs'], { cwd: import.meta.dirname, env: { ...process.env, PORT: '0', HOST: '127.0.0.1',ROOMS_FILE:registry,RELAY_PROXY:'direct',MAX_ROOMS:'1' }, stdio: ['ignore', 'pipe', 'inherit'] });
const clients = [];
const timeout = setTimeout(() => { processHandle.kill(); throw new Error('Relay checks timed out'); }, 15000);
try {
  const [announcement] = await once(processHandle.stdout, 'data');
  const port = String(announcement).match(/port (\d+)/)?.[1];
  assert.ok(port);
  const endpoint = 'ws://127.0.0.1:' + port + '/room/' + room;
  const make = (role, secret = token) => {
    const client = new WebSocket(endpoint, { headers: { 'X-PocketLink-Role': role, 'X-PocketLink-Token': secret } });
    clients.push(client);
    return client;
  };
  const pc = make('pc');
  await once(pc, 'open');
  {const unknown=new WebSocket('ws://127.0.0.1:'+port+'/room/'+randomBytes(16).toString('hex'),{headers:{'X-PocketLink-Role':'pc','X-PocketLink-Token':token}});clients.push(unknown);assert.match((await once(unknown,'error'))[0].message,/403/);}
  const query=new WebSocket(endpoint+'?unexpected=1',{headers:{'X-PocketLink-Role':'phone','X-PocketLink-Token':token}});clients.push(query);assert.match((await once(query,'error'))[0].message,/400/);
  const denied = make('phone', randomBytes(32).toString('hex'));
  const [error] = await once(denied, 'error');
  assert.match(error.message, /403/);
  const occupied = make('pc');
  const [occupiedError] = await once(occupied, 'error');
  assert.match(occupiedError.message, /409/);
  const pcReady = once(pc, 'message');
  const phone = make('phone');
  const phoneReady = once(phone, 'message');
  assert.equal(String((await pcReady)[0]), 'ready');
  assert.equal(String((await phoneReady)[0]), 'ready');
  const payload = randomBytes(65536);
  const received = once(phone, 'message');
  pc.send(payload);
  assert.deepEqual((await received)[0], payload);
  const reverse = once(pc, 'message');
  phone.send(payload.subarray(0, 91));
  assert.deepEqual((await reverse)[0], payload.subarray(0, 91));
  // A transiently slow receiver must not trigger the emergency queue ceiling.
  const chunks=Array.from({length:128},()=>randomBytes(65536));
  const complete=new Promise((resolve,reject)=>{
    let index=0;
    const onMessage=(data,binary)=>{
      if (!binary || !data.equals(chunks[index])) return reject(Error('Slow peer data mismatch'));
      if (++index===chunks.length) { pc.off('message',onMessage);resolve(); }
    };
    pc.on('message',onMessage);
    pc.once('close',()=>reject(Error('Stream lost while receiver was paused')));
  });
  pc.pause();
  for(const chunk of chunks) phone.send(chunk);
  setTimeout(()=>pc.resume(),250);
  await complete;
  console.log('PASS slow reader receives all 128 x 64 KiB in order after temporary pause');
  const closed = once(pc, 'close');
  phone.close();
  await closed;
  console.log('PASS relay registered rooms: rejects wrong keys/unknown rooms/occupied endpoints/query URLs, forwards binary both ways and closes peers');
} finally {
  clearTimeout(timeout);
  for (const client of clients) client.terminate();
  processHandle.kill();
  await once(processHandle,'exit').catch(()=>{});
  const resolvedFixture=resolve(folder);
  if(dirname(resolvedFixture)!==resolve(tmpdir())||!basename(resolvedFixture).startsWith('PocketLink-relay-check-'))throw Error('Unsafe fixture cleanup path');
  rmSync(resolvedFixture,{recursive:true}); // Only this verified mkdtemp-created fixture directory.
}
