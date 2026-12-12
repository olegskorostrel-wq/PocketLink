import https from 'node:https';
import net from 'node:net';
import dgram from 'node:dgram';
import {readFileSync,writeFileSync,mkdirSync,existsSync} from 'node:fs';
import {join,resolve} from 'node:path';
import {pathToFileURL} from 'node:url';
import {spawn} from 'node:child_process';
import {once} from 'node:events';
import {createHash} from 'node:crypto';
import WebSocket from 'ws';
import {initialize} from './identity.mjs';
import {readJson,atomic,magicPacket} from './core.mjs';
import {startHelper} from './server.mjs';
import {HelperRelay} from './relay-peer.mjs';

/** Dedicated loopback fixture only: never sends a broadcast or wakes real hardware. */
export async function makeFixture(folder,{port=48845,wssPort=48846,openssl=process.env.POCKETLINK_QA_OPENSSL||'openssl'}={}){
 folder=resolve(folder);mkdirSync(folder,{recursive:true,mode:0o700});
 if(!existsSync(join(folder,'config.json')))initialize(folder,{openssl});
 const config=readJson(join(folder,'config.json'));config.listen={host:'127.0.0.1',port};config.advertiseHost='127.0.0.1';
 config.targets=[{id:'desktop',name:'Тестовый ПК · без реального включения',mac:'02:10:20:30:40:50',ipv4:'192.168.10.23',prefix:24,port:9,pcFingerprint:'a'.repeat(64)}];
 config.relay.enabled=true;config.relay.url='wss://localhost:'+wssPort;
 const cert=readFileSync(join(folder,'helper.crt.pem')),key=readFileSync(join(folder,'helper.key.pem'));
 const registry=join(folder,'rooms.json');atomic(registry,{[config.relay.room]:createHash('sha256').update(config.relay.token).digest('hex')});
 const relayProcess=spawn(process.execPath,['server.mjs'],{cwd:new URL('../',import.meta.url),env:{...process.env,PORT:'0',HOST:'127.0.0.1',ROOMS_FILE:registry},stdio:['ignore','pipe','pipe'],windowsHide:true});
 const announcement=await Promise.race([once(relayProcess.stdout,'data').then(([bytes])=>String(bytes)),new Promise((_,no)=>setTimeout(()=>no(Error('Relay fixture start timeout')),5000))]);const backendPort=Number(announcement.match(/port (\d+)/)?.[1]);if(!backendPort)throw Error('Missing relay fixture port');
 const wire=[];const peers=new Set();
 const proxy=https.createServer({key,cert},(_req,res)=>{res.writeHead(404);res.end();});
 proxy.on('upgrade',(request,socket,head)=>{
  const peer=net.connect({host:'127.0.0.1',port:backendPort});peers.add(socket);peers.add(peer);socket.on('error',()=>peer.destroy());peer.on('error',()=>socket.destroy());socket.once('close',()=>{peers.delete(socket);peer.destroy();});peer.once('close',()=>{peers.delete(peer);socket.destroy();});
  peer.on('connect',()=>{let header=`GET ${request.url} HTTP/1.1\r\n`;for(let i=0;i<request.rawHeaders.length;i+=2)header+=request.rawHeaders[i]+': '+request.rawHeaders[i+1]+'\r\n';peer.write(header+'\r\n');if(head.length)peer.write(head);socket.on('data',bytes=>{if(wire.reduce((n,b)=>n+b.length,0)<262144)wire.push(Buffer.from(bytes));});socket.pipe(peer);peer.pipe(socket);});
 });
 const receiver=dgram.createSocket('udp4');const packets=[];receiver.on('message',bytes=>{packets.push(Buffer.from(bytes));atomic(join(folder,'dispatch.json'),{count:packets.length,size:bytes.length,sha256:createHash('sha256').update(bytes).digest('hex')});});await new Promise(ok=>receiver.bind(0,'127.0.0.1',ok));
 let service;
 try{
  await new Promise((ok,no)=>{proxy.once('error',no);proxy.listen(wssPort,'127.0.0.1',()=>{proxy.removeListener('error',no);ok();});});
  service=await startHelper(folder,{config,admin:false,relayFactory:(c,p)=>new HelperRelay(c,p,{websocket:(url,opts)=>new WebSocket(url,{...opts,ca:cert,rejectUnauthorized:true})}),coreOptions:{send:target=>new Promise((ok,no)=>{const sender=dgram.createSocket('udp4');sender.once('error',error=>{sender.close();no(error)});sender.send(magicPacket(target),receiver.address().port,'127.0.0.1',error=>{sender.close();error?no(error):ok();});})}});
  const pairings=Array.from({length:3},()=>service.pairing(['desktop']));const info={pairings,ca:cert.toString('utf8'),fingerprint:service.fingerprint,port,wssPort};atomic(join(folder,'connection.json'),info);
  return {service,info,cert,wire,packets,async close(){await service.close();for(const peer of peers)peer.destroy();await new Promise(ok=>proxy.close(ok));receiver.close();relayProcess.kill();}};
 }catch(error){for(const peer of peers)peer.destroy();proxy.close();receiver.close();relayProcess.kill();throw error;}
}
if(process.argv[1]&&import.meta.url===pathToFileURL(resolve(process.argv[1])).href){
 const folder=process.argv[2];if(!folder)throw Error('Explicit private QA directory required');
 makeFixture(folder).then(fixture=>{
  console.log('READY helper loopback QA fixture; no real WoL targets');let stopping=false;
  const stop=async()=>{if(stopping)return;stopping=true;clearInterval(timer);clearTimeout(deadline);await fixture.close();};
  const timer=setInterval(()=>{if(existsSync(join(folder,'stop')))stop();},250),deadline=setTimeout(stop,30*60*1000);process.once('SIGINT',stop);process.once('SIGTERM',stop);
 }).catch(()=>{console.error('Helper QA fixture failed; private files not printed');process.exitCode=1;});
}
