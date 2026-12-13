import https from 'node:https';
import http from 'node:http';
import net from 'node:net';
import {readFileSync,chmodSync,existsSync,lstatSync,unlinkSync} from 'node:fs';
import {join,resolve} from 'node:path';
import {X509Certificate} from 'node:crypto';
import {HelperCore,ApiError,exact,VERSION,readJson,readPrivate} from './core.mjs';

function send(response,status,body){if(response.destroyed)return;const data=Buffer.from(JSON.stringify(body));response.writeHead(status,{'Content-Type':'application/json; charset=utf-8','Content-Length':data.length,'Cache-Control':'no-store','Connection':'close','X-Content-Type-Options':'nosniff'});response.end(data);}
async function body(request){
 if(request.headers['content-type']?.split(';')[0]!=='application/json'||request.headers['content-encoding'])throw new ApiError(400,'Требуется обычный JSON');
 let size=0;const chunks=[];for await(const chunk of request){size+=chunk.length;if(size>8192)throw new ApiError(413,'Запрос слишком большой');chunks.push(chunk);}try{return JSON.parse(Buffer.concat(chunks).toString('utf8'));}catch{throw new ApiError(400,'Неверный JSON');}
}
function limits(server){server.maxConnections=16;server.maxHeadersCount=32;server.headersTimeout=5000;server.requestTimeout=8000;server.keepAliveTimeout=1;server.maxRequestsPerSocket=1;server.setTimeout(6000,s=>s.destroy());}
function handler(action){return async(request,response)=>{try{if(request.method!=='POST'||request.headers.origin)throw new ApiError(403,'Этот интерфейс доступен только приложению');await action(request,response);}catch(error){send(response,error instanceof ApiError?error.status:500,{ok:false,message:error instanceof ApiError?error.message:'Операция не выполнена: журнал или служба недоступны'});}};}
export async function startHelper(folder,{config=readJson(join(folder,'config.json')),coreOptions={},admin=process.platform!=='win32',relayFactory=null}={}){
 folder=resolve(folder);const core=new HelperCore(folder,config,coreOptions),cert=readPrivate(join(folder,'helper.crt.pem'),65536),key=readPrivate(join(folder,'helper.key.pem'),65536);
 const fingerprint=new X509Certificate(cert).fingerprint256.replaceAll(':','').toLowerCase();let control=null,relay=null;
 const server=https.createServer({key,cert,minVersion:'TLSv1.2',handshakeTimeout:5000,maxHeaderSize:8192,ALPNProtocols:['http/1.1']},handler(async(request,response)=>{
  core.rate('http:'+(request.socket.remoteAddress||'unknown'));
  if(!['/v1/pair','/v1/status','/v1/wake','/v1/unpair'].includes(request.url))throw new ApiError(404,'Неизвестная функция');
  if(request.url==='/v1/pair'){send(response,200,core.pair(await body(request),request.socket.remoteAddress||''));return;}
  // Finish the bounded (8 KiB) request before closing TLS on denial. A device may also
  // have been revoked while its body was in flight, so check the grant immediately before use.
  const data=await body(request);
  const id=core.authenticate(request.headers['x-pocketlink-device'],request.headers.authorization);
  if(request.url==='/v1/status'){exact(data,[]);send(response,200,{ok:true,...core.status(id)});return;}
  if(request.url==='/v1/unpair'){exact(data,[]);send(response,200,core.revoke(id));return;}
  send(response,200,await core.wake(id,data));
 }));limits(server);
 const sockets=new Set();server.on('connection',socket=>{sockets.add(socket);socket.once('close',()=>sockets.delete(socket));});
 try{
  await new Promise((ok,no)=>{server.once('error',no);server.listen(core.config.listen.port,core.config.listen.host,()=>{server.removeListener('error',no);ok();});});
  // The relay always reaches the very same local TLS endpoint, never a Windows control port.
  if(core.config.relay.enabled){relay=relayFactory?relayFactory(core.config.relay,server.address().port):new (await import('./relay-peer.mjs')).HelperRelay(core.config.relay,server.address().port);relay.start();}
  const pairing=targets=>{
   const {code,until}=core.issuePair(targets);return {type:'pocketlink-helper-v1',name:core.config.name,host:core.config.advertiseHost||'127.0.0.1',port:server.address().port,fingerprint,code,until,relay:core.config.relay};
  };
  if(admin){
   const path=join(folder,'control.sock');if(Buffer.byteLength(path)>100)throw Error('Data directory too long for Unix control socket');
   if(existsSync(path)){
    const st=lstatSync(path);if(!st.isSocket()||st.uid!==process.getuid())throw Error('Unexpected control path; not removed');
    const alive=await new Promise(ok=>{const probe=net.connect(path);probe.once('connect',()=>{probe.destroy();ok(true);});probe.once('error',()=>ok(false));probe.setTimeout(1000,()=>{probe.destroy();ok(true);});});
    if(alive)throw Error('Helper control socket is already active');unlinkSync(path);
   }
   control=http.createServer({maxHeaderSize:4096},handler(async(request,response)=>{
    const data=await body(request);
    switch(request.url){
     case '/pair':exact(data,['targets']);send(response,200,{ok:true,pairing:pairing(data.targets)});break;
     case '/devices':exact(data,[]);send(response,200,{ok:true,devices:core.devices()});break;
     case '/revoke':exact(data,['deviceId']);send(response,200,core.revoke(data.deviceId));break;
     case '/log':exact(data,[]);send(response,200,{ok:true,log:core.state.log,relay:relay?.status??'Выключен'});break;
     default:throw new ApiError(404,'Неизвестная команда владельца');
    }
   }));limits(control);await new Promise((ok,no)=>{control.once('error',no);control.listen(path,()=>{chmodSync(path,0o600);control.removeListener('error',no);ok();});});
  }
  return {core,server,relay,fingerprint,pairing,async close(){relay?.close();for(const socket of sockets)sockets.delete(socket),socket.destroy();await Promise.all([new Promise(ok=>server.close(ok)),control?new Promise(ok=>control.close(ok)):Promise.resolve()]);}};
 }catch(error){relay?.close();for(const socket of sockets)socket.destroy();server.close();control?.close();throw error;}
}
