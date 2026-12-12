import http from 'node:http';
import {join,resolve} from 'node:path';
import {writeFileSync} from 'node:fs';
import {spawnSync} from 'node:child_process';
import {pathToFileURL} from 'node:url';
import {createHash,X509Certificate} from 'node:crypto';
import {initialize} from './identity.mjs';
import {privateFolder,atomic,readJson,readPrivate,validateConfig} from './core.mjs';
import {startHelper} from './server.mjs';

function request(folder,path,data){return new Promise((ok,no)=>{
 const bytes=Buffer.from(JSON.stringify(data));const req=http.request({socketPath:join(folder,'control.sock'),path,method:'POST',headers:{Host:'localhost','Content-Type':'application/json','Content-Length':bytes.length,Connection:'close'},timeout:5000},response=>{
  let length=0;const chunks=[];response.on('data',chunk=>{length+=chunk.length;if(length>1048576){req.destroy();no(Error('Large control response'));}else chunks.push(chunk);});response.on('end',()=>{try{const result=JSON.parse(Buffer.concat(chunks).toString('utf8'));if(response.statusCode!==200)throw Error('Control operation rejected');ok(result);}catch(error){no(error);}});
 });req.on('error',no);req.on('timeout',()=>req.destroy(new Error('Control timeout')));req.end(bytes);
});}
export async function main(args){
 process.umask(0o077);
 const command=args[0],options={};for(let i=1;i<args.length;i++){if(args[i]==='--qr'){options.qr=true;continue;}if(!['--data','--targets','--device','--openssl'].includes(args[i])||!args[i+1])throw Error('Unknown command option');options[args[i].slice(2)]=args[++i];}
 if(!options.data||!['init','serve','pair','devices','revoke','log','relay-registry','fingerprint'].includes(command))throw Error('Usage: manage.mjs init|serve|pair|devices|revoke|log|relay-registry|fingerprint --data /private/directory');
 const folder=resolve(options.data);
 if(command==='init'){initialize(folder,{openssl:options.openssl});console.log('Идентичность создана. Настройте config.json; ни один ПК пока не разрешён.');return;}
 privateFolder(folder);
 if(command==='fingerprint'){console.log(new X509Certificate(readPrivate(join(folder,'helper.crt.pem'))).fingerprint256.replaceAll(':','').toLowerCase());return;}
 if(command==='relay-registry'){const config=validateConfig(readJson(join(folder,'config.json')));console.log(JSON.stringify({[config.relay.room]:createHash('sha256').update(config.relay.token).digest('hex')},null,2));return;}
 if(command==='serve'){
  if(process.platform==='win32')throw Error('Production service targets Linux; Windows is used only by isolated tests');
  const service=await startHelper(folder);console.log('PocketLink Wake Helper запущен; секреты не выводятся');
  let stopping=false;const stop=async()=>{if(stopping)return;stopping=true;await service.close();};process.once('SIGTERM',stop);process.once('SIGINT',stop);return service;
 }
 if(process.platform==='win32')throw Error('Owner management uses a protected Linux Unix socket');
 if(command==='pair'){
  const targets=(options.targets||'').split(',').filter(Boolean),result=await request(folder,'/pair',{targets});const file=join(folder,'pairing.json');atomic(file,result.pairing);
  console.log('Одноразовый код сохранён в приватный pairing.json, срок10 минут. Не отправляйте его в публичный чат.');
  if(options.qr){const qr=spawnSync('qrencode',['-t','PNG','-o',join(folder,'pairing.png')],{input:JSON.stringify(result.pairing),stdio:['pipe','ignore','pipe'],timeout:5000,windowsHide:true});if(qr.status!==0)throw Error('Install qrencode to generate PNG; private pairing.json remains available');console.log('QR сохранён в приватный pairing.png');}return;
 }
 const result=await request(folder,'/'+command,command==='revoke'?{deviceId:options.device}:{});
 console.log(JSON.stringify(result,null,2));
}
if(process.argv[1]&&import.meta.url===pathToFileURL(resolve(process.argv[1])).href)main(process.argv.slice(2)).catch(()=>{console.error('Команда не выполнена. Проверьте аргументы, права700/600, конфигурацию и доступность службы. Существующие ключи не сбрасываются.');process.exitCode=1;});
