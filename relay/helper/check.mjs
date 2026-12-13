import assert from 'node:assert/strict';
import {mkdtempSync,readFileSync,writeFileSync,mkdirSync,existsSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import https from 'node:https';
import {randomUUID,X509Certificate} from 'node:crypto';
import {HelperCore,validateConfig,magicPacket,broadcast,sendMagic,readJson,atomic} from './core.mjs';
import {initialize} from './identity.mjs';
import {startHelper} from './server.mjs';
import {HelperRelay} from './relay-peer.mjs';
import {EventEmitter} from 'node:events';

const directory=mkdtempSync(join(tmpdir(),'PocketLink-helper-check-'));
const openssl=process.env.POCKETLINK_QA_OPENSSL||'openssl';
initialize(directory,{openssl});const config=readJson(join(directory,'config.json'));
config.targets=[{id:'desktop',name:'QA desktop',mac:'02:10:20:30:40:50',ipv4:'192.168.10.23',prefix:24,port:9,pcFingerprint:'a'.repeat(64)}];
assert.equal(broadcast(config.targets[0]),'192.168.10.255');const packet=magicPacket(config.targets[0]);assert.equal(packet.length,102);assert(packet.subarray(0,6).equals(Buffer.alloc(6,255)));for(let i=0;i<16;i++)assert.equal(packet.subarray(6+i*6,12+i*6).toString('hex'),'021020304050');
let destination,closed=false;
class Socket extends EventEmitter{bind(port,source,callback){assert.equal(port,0);assert.equal(source,'192.168.10.2');callback();}setBroadcast(value){assert.equal(value,true);}send(bytes,port,host,callback){destination={bytes,port,host};callback();}close(){closed=true;}}
await sendMagic(config.targets[0],'192.168.10.2',()=>new Socket());assert.equal(destination.host,'192.168.10.255');assert.equal(destination.port,9);assert(closed);
for(const bad of [{...config,targets:[{...config.targets[0],mac:'ff:ff:ff:ff:ff:ff'}]},{...config,targets:[{...config.targets[0],ipv4:'8.8.8.8'}]},{...config,targets:[{...config.targets[0],id:'__proto__'}]}])assert.throws(()=>validateConfig(bad));
let now=Date.now(),sent=0;const core=new HelperCore(directory,config,{clock:()=>now,send:async()=>{sent++;}}),id=randomUUID();
const pair=core.issuePair(['desktop']);assert.throws(()=>core.pair({code:'0'.repeat(64),deviceId:id,name:'QA'},'peer'),/Код/);
const paired=core.pair({code:pair.code,deviceId:id,name:'Телефон QA'},'peer');assert.equal(core.authenticate(id,'Bearer '+paired.key),id);assert.throws(()=>core.pair({code:pair.code,deviceId:randomUUID(),name:'Other'},'peer'),/Код/);
const request={requestId:randomUUID(),timestamp:now,target:'desktop'};assert.equal((await core.wake(id,request)).sent,true);assert.equal((await core.wake(id,request)).duplicate,true);assert.equal(sent,1);
const restarted=new HelperCore(directory,config,{clock:()=>now,send:async()=>{sent++;}});assert.equal((await restarted.wake(id,request)).duplicate,true);assert.equal(sent,1);
const changedConfig=structuredClone(config);changedConfig.targets[0].mac='02:10:20:30:40:51';const changed=new HelperCore(directory,changedConfig,{clock:()=>now,send:async()=>{sent++;}});assert.equal(changed.status(id).targets.length,0);await assert.rejects(changed.wake(id,{...request,requestId:randomUUID()}),/не разрешён/);assert.equal(sent,1);
await assert.rejects(restarted.wake(id,{...request,requestId:randomUUID()}),/10 секунд/);await assert.rejects(restarted.wake(id,{...request,timestamp:now-60000}),/устарела/);await assert.rejects(restarted.wake(id,{...request,mac:'00:00:00:00:00:00'}),/поля/);
await assert.rejects(restarted.wake(id,{...request,target:'not-granted'}),/не разрешён/);
const stateText=readFileSync(core.file,'utf8');assert(!stateText.includes(paired.key));assert(!stateText.includes(pair.code));restarted.revoke(id);assert.throws(()=>restarted.authenticate(id,'Bearer '+paired.key),/отозван/);
const expired=core.issuePair(['desktop']);now+=600001;assert.throws(()=>core.pair({code:expired.code,deviceId:randomUUID(),name:'Expired'},'peer'),/Код/);
const blocked=new HelperCore(join(directory,'blocked'),config,{clock:()=>now,send:async()=>{throw Error('must not send');}});const challenge=blocked.issuePair(['desktop']);const device=blocked.pair({code:challenge.code,deviceId:randomUUID(),name:'Write failure'},'peer');const deviceId=blocked.devices()[0].id;blocked.file=join(directory,'blocked','directory-instead-of-file');mkdirSync(blocked.file);
await assert.rejects(blocked.wake(deviceId,{requestId:randomUUID(),timestamp:now,target:'desktop'}));assert.equal(Object.keys(blocked.state.receipts).length,0);
let constructed=false;const disabledRelay=new HelperRelay(config.relay,48205,{websocket(){constructed=true;}});disabledRelay.start();disabledRelay.close();assert.equal(constructed,false);
console.log('PASS helper core: fixed private subnet/MAC, exact magic packet, scoped pairing/revocation, expiry, durable receipts/restart, cooldown, denied fields/targets and write-ahead failure; no LAN broadcast');

// Actual HTTPS with a trusted fixture certificate. No rejectUnauthorized:false or global CA changes.
const reserved=await import('node:net');const probe=reserved.createServer();await new Promise(ok=>probe.listen(0,'127.0.0.1',ok));const port=probe.address().port;await new Promise(ok=>probe.close(ok));config.listen.port=port;
const service=await startHelper(directory,{config,admin:false,coreOptions:{send:async()=>{sent++;}}});const ca=readFileSync(join(directory,'helper.crt.pem'));
async function rpc(path,body,headers={},options={}){return new Promise((ok,no)=>{const bytes=Buffer.from(JSON.stringify(body));const req=https.request({hostname:'localhost',port,host:'127.0.0.1',path,method:'POST',ca,servername:'localhost',rejectUnauthorized:true,checkServerIdentity:(_host,cert)=>cert.fingerprint256.replaceAll(':','').toLowerCase()===service.fingerprint?undefined:Error('pin mismatch'),...options,headers:{'Content-Type':'application/json','Content-Length':bytes.length,Connection:'close',...headers}},response=>{let text='';response.on('data',data=>text+=data);response.on('end',()=>ok({status:response.statusCode,body:JSON.parse(text)}));});req.setTimeout(5000,()=>req.destroy(Error('timeout')));req.on('error',no);req.end(bytes);});}
try{
 const challenge=service.pairing(['desktop']);const deviceId=randomUUID();const r=await rpc('/v1/pair',{code:challenge.code,deviceId,name:'TLS QA'});assert.equal(r.status,200);const auth={Authorization:'Bearer '+r.body.key,'X-PocketLink-Device':deviceId};
 assert.equal((await rpc('/v1/status',{},auth)).body.targets.length,1);assert.equal((await rpc('/v1/status',{})).status,403);assert.equal((await rpc('/v1/wake',{requestId:randomUUID(),timestamp:Date.now(),target:'foreign'},auth)).status,403);
 assert.equal((await rpc('/v1/pair',{code:challenge.code,deviceId:randomUUID(),name:'Reuse'})).status,403);
 assert.equal((await rpc('/v1/status',{}, {...auth,Origin:'https://example.com'})).status,403);assert.equal((await rpc('/v1/status?token=forbidden',{},auth)).status,404);
 await assert.rejects(rpc('/v1/status',{},auth,{checkServerIdentity:()=>Error('wrong pinned certificate')}));
 assert.equal((await rpc('/v1/unpair',{},auth)).status,200);assert.equal((await rpc('/v1/status',{},auth)).status,403);
 assert.throws(()=>initialize(directory,{openssl}),/already exists/);
 console.log('PASS helper HTTPS: real TLS, certificate mismatch, one-use pairing, per-phone grants, Origin/query denial, self-revocation and identity preservation');
}finally{await service.close();}
const corrupt=join(directory,'corrupt');mkdirSync(corrupt,{mode:0o700});writeFileSync(join(corrupt,'state.json'),'broken',{mode:0o600});assert.throws(()=>new HelperCore(corrupt,config));assert.equal(readFileSync(join(corrupt,'state.json'),'utf8'),'broken');
console.log('PASS helper corrupt-state fail-closed; private fixtures retained for inspection (not publication)');
