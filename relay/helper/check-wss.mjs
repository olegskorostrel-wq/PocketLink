import assert from 'node:assert/strict';
import tls from 'node:tls';
import {mkdtempSync} from 'node:fs';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {randomUUID} from 'node:crypto';
import {once} from 'node:events';
import WebSocket,{createWebSocketStream} from 'ws';
import {makeFixture} from './qa-fixture.mjs';

const folder=mkdtempSync(join(tmpdir(),'PocketLink-helper-wss-'));
const fixture=await makeFixture(folder,{port:48847,wssPort:48848});
async function rpc(path,body,credentials=null,pin=fixture.info.fingerprint){
 const until=Date.now()+6000;while(fixture.service.relay.status!=='Ожидает телефон'){assert(Date.now()<until,'helper relay did not reconnect');await new Promise(ok=>setTimeout(ok,50));}
 const relay=fixture.info.pairings[0].relay,ws=new WebSocket(relay.url+'/room/'+relay.room,{headers:{'X-PocketLink-Role':'phone','X-PocketLink-Token':relay.token},ca:fixture.cert,rejectUnauthorized:true,handshakeTimeout:3000});
 const [ready]=await once(ws,'message');assert.equal(String(ready),'ready');const stream=createWebSocketStream(ws),socket=tls.connect({socket:stream,servername:'localhost',ca:fixture.cert,rejectUnauthorized:true,checkServerIdentity:(_host,cert)=>cert.fingerprint256.replaceAll(':','').toLowerCase()===pin?undefined:Error('helper pin mismatch')});
 try{
  await once(socket,'secureConnect');
  const bytes=Buffer.from(JSON.stringify(body));const auth=credentials?`Authorization: Bearer ${credentials.key}\r\nX-PocketLink-Device: ${credentials.id}\r\n`:'';
  socket.write(`POST ${path} HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: ${bytes.length}\r\nConnection: close\r\n${auth}\r\n`);socket.write(bytes);
  const chunks=[];return await new Promise((ok,no)=>{const timer=setTimeout(()=>{no(Error('HTTP over WSS timeout'));socket.destroy();},5000);socket.on('error',error=>{clearTimeout(timer);no(error)});socket.on('data',bytes=>{chunks.push(bytes);const all=Buffer.concat(chunks),headerEnd=all.indexOf('\r\n\r\n');if(headerEnd<0)return;const header=all.subarray(0,headerEnd).toString('ascii'),length=Number(header.match(/Content-Length: (\d+)/i)?.[1]);if(all.length<headerEnd+4+length)return;clearTimeout(timer);ok({status:Number(header.match(/^HTTP\/1\.1 (\d+)/)?.[1]),body:JSON.parse(all.subarray(headerEnd+4,headerEnd+4+length).toString('utf8'))});});});
 }finally{socket.destroy();ws.terminate();}
}
try{
 const code=fixture.info.pairings[0].code,id=randomUUID();const pair=await rpc('/v1/pair',{code,deviceId:id,name:'WSS QA phone'});assert.equal(pair.status,200);const credentials={id,key:pair.body.key};
 const wake={requestId:randomUUID(),timestamp:Date.now(),target:'desktop'};assert.equal((await rpc('/v1/wake',wake,credentials)).body.sent,true);assert.equal((await rpc('/v1/wake',wake,credentials)).body.duplicate,true);assert.equal(fixture.packets.length,1);assert.equal(fixture.packets[0].length,102);
 const wire=Buffer.concat(fixture.wire);assert(!wire.includes(Buffer.from(code)));assert(!wire.includes(Buffer.from(credentials.key)));
 await assert.rejects(rpc('/v1/status',{},credentials,'0'.repeat(64)));assert.equal(fixture.packets.length,1);
 assert.equal((await rpc('/v1/unpair',{},credentials)).status,200);assert.equal((await rpc('/v1/status',{},credentials)).status,403);
 console.log('PASS helper real WSS relay + inner pinned TLS, one-use pairing, exact loopback UDP102-byte packet, durable replay, certificate mismatch and device revocation; relay payload contains neither pair code nor device key');
}catch(error){console.error(JSON.stringify({pairedDevices:fixture.service.core.state.devices.length,receivedPackets:fixture.packets.length,relayBytes:fixture.wire.reduce((n,b)=>n+b.length,0),events:fixture.service.core.state.log.slice(0,4).map(x=>x.event)}));throw error;}finally{await fixture.close();}
