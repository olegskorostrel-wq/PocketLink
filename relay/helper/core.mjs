import {createHash,randomBytes,timingSafeEqual} from 'node:crypto';
import {readFileSync,writeFileSync,openSync,closeSync,fsyncSync,renameSync,unlinkSync,existsSync,mkdirSync,lstatSync} from 'node:fs';
import {join,dirname,resolve} from 'node:path';
import dgram from 'node:dgram';

export const VERSION='1.0.0';
export class ApiError extends Error{constructor(status,message){super(message);this.status=status;}}
const fail=(status,message)=>{throw new ApiError(status,message);};
const hash=s=>createHash('sha256').update(s).digest('hex');
const hex=(s,n)=>typeof s==='string'&&new RegExp(`^[a-f0-9]{${n}}$`).test(s);
const uuid=s=>typeof s==='string'&&/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(s);
export const targetId=s=>typeof s==='string'&&!['__proto__','constructor','prototype'].includes(s)&&/^[a-zA-Z0-9_-]{1,48}$/.test(s);
export function exact(body,fields){if(!body||typeof body!=='object'||Array.isArray(body)||Object.keys(body).some(k=>!fields.includes(k)))fail(400,'Недопустимые поля запроса');}
function address(text){if(typeof text!=='string'||!/^\d{1,3}(\.\d{1,3}){3}$/.test(text))throw Error('Use numeric IPv4');const parts=text.split('.').map(Number);if(parts.some(x=>x>255)||parts.map(String).join('.')!==text)throw Error('Invalid IPv4');return parts;}
export function privateAddress(text){try{const p=address(text);return p[0]===10||p[0]===192&&p[1]===168||p[0]===172&&p[1]>=16&&p[1]<=31;}catch{return false;}}
export function validateConfig(value){
 if(!value||value.version!==1||typeof value.name!=='string'||value.name.length<1||value.name.length>80||!value.listen||!Number.isInteger(value.listen.port)||value.listen.port<1024||value.listen.port>65535||!(value.listen.host==='127.0.0.1'||value.listen.host==='0.0.0.0'||privateAddress(value.listen.host)))throw Error('Invalid helper identity/listen configuration');
 if(!Array.isArray(value.targets)||value.targets.length>32)throw Error('At most 32 targets');
 const ids=new Set();for(const t of value.targets){
  if(!t||!targetId(t.id)||ids.has(t.id)||typeof t.name!=='string'||t.name.length<1||t.name.length>80||!/^([a-fA-F0-9]{2}:){5}[a-fA-F0-9]{2}$/.test(t.mac)||!privateAddress(t.ipv4)||!Number.isInteger(t.prefix)||t.prefix>30||t.prefix<(t.ipv4.startsWith('10.')?8:t.ipv4.startsWith('172.')?12:16)||![7,9].includes(t.port)||t.pcFingerprint!==''&&!hex(t.pcFingerprint,64))throw Error('Invalid fixed WoL target');
  const mac=Buffer.from(t.mac.replaceAll(':',''),'hex');if(mac.every(x=>x===0)||(mac[0]&1))throw Error('Target MAC must be unicast');ids.add(t.id);
 }
 if(value.udpSource!==''&&!privateAddress(value.udpSource))throw Error('Invalid fixed UDP source');
 if(value.advertiseHost!=='127.0.0.1'&&!privateAddress(value.advertiseHost))throw Error('Invalid LAN address for pairing');
 const relay=value.relay;if(!relay||typeof relay.enabled!=='boolean'||!hex(relay.room,32)||!hex(relay.token,64))throw Error('Invalid relay credentials');
 if(relay.url!==''){const url=new URL(relay.url);if(url.protocol!=='wss:'||url.username||url.password||url.search||url.hash||relay.url.length>512)throw Error('Relay requires an ordinary trusted WSS URL');}
 if(relay.enabled&&(!relay.url||!['127.0.0.1','0.0.0.0'].includes(value.listen.host)))throw Error('Relay requires URL and a loopback-accessible listener');return structuredClone(value);
}
export function magicPacket(target){const mac=Buffer.from(target.mac.replaceAll(':',''),'hex'),packet=Buffer.alloc(102,255);for(let n=0;n<16;n++)mac.copy(packet,6+n*6);return packet;}
export function broadcast(target){const p=address(target.ipv4),ip=p.reduce((a,b)=>(a*256+b)>>>0,0),mask=(0xffffffff<<(32-target.prefix))>>>0,n=(ip|(~mask>>>0))>>>0;return [24,16,8,0].map(shift=>(n>>>shift)&255).join('.');}
const targetStamp=t=>hash(JSON.stringify([t.id,t.mac.toLowerCase(),broadcast(t),t.port,t.pcFingerprint]));
const allowed=(device,target)=>device.targets.includes(target.id)&&device.pins?.[target.id]===targetStamp(target);
export function sendMagic(target,source='',makeSocket=()=>dgram.createSocket('udp4')){
 return new Promise((resolve,reject)=>{
  const socket=makeSocket();let done=false;const finish=error=>{if(done)return;done=true;clearTimeout(timer);try{socket.close();}catch{};error?reject(error):resolve();};
  const timer=setTimeout(()=>finish(new Error('UDP timeout')),3000);socket.once('error',finish);
  socket.bind(0,source||'0.0.0.0',()=>{try{socket.setBroadcast(true);socket.send(magicPacket(target),target.port,broadcast(target),error=>finish(error));}catch(error){finish(error);}});
 });
}
export function privateFolder(folder){mkdirSync(folder,{recursive:true,mode:0o700});const st=lstatSync(folder);if(!st.isDirectory()||st.isSymbolicLink())throw Error('Private state directory must not be a symlink');if(process.platform!=='win32'&&((st.mode&0o077)!==0||st.uid!==process.getuid()))throw Error('Private state directory must belong to this user and have mode0700');}
export function readPrivate(file,max=1048576){const st=lstatSync(file);if(st.isSymbolicLink()||!st.isFile()||st.size>max)throw Error('Invalid state/config file');if(process.platform!=='win32'&&((st.mode&0o077)!==0||st.uid!==process.getuid()))throw Error('Private files require owner and mode0600');return readFileSync(file);}
export function readJson(file,max=1048576){return JSON.parse(readPrivate(file,max).toString('utf8'));}
export function atomic(file,data){
 const temp=file+'.'+randomBytes(8).toString('hex')+'.tmp';let fd;
 try{fd=openSync(temp,'wx',0o600);writeFileSync(fd,JSON.stringify(data));fsyncSync(fd);closeSync(fd);fd=undefined;renameSync(temp,file);if(process.platform!=='win32'){const dir=openSync(dirname(file),'r');try{fsyncSync(dir);}finally{closeSync(dir);}}}
 finally{if(fd!==undefined)closeSync(fd);if(existsSync(temp))unlinkSync(temp);}
}
function validState(s){
 if(!s||s.version!==1||!Array.isArray(s.devices)||s.devices.length>64||!Array.isArray(s.pairs)||s.pairs.length>8||!s.receipts||typeof s.receipts!=='object'||Array.isArray(s.receipts)||Object.keys(s.receipts).length>4096||!s.last||typeof s.last!=='object'||Array.isArray(s.last)||!Array.isArray(s.log)||s.log.length>200)throw Error('Invalid helper state; original file preserved');
 const pins=entry=>{entry.pins??={};if(typeof entry.pins!=='object'||Array.isArray(entry.pins)||Object.entries(entry.pins).some(([id,pin])=>!entry.targets.includes(id)||!hex(pin,64)))throw Error('Invalid target bindings');};
 const ids=new Set();for(const d of s.devices){if(!uuid(d.id)||ids.has(d.id)||!hex(d.keyHash,64)||typeof d.name!=='string'||d.name.length>80||!Number.isSafeInteger(d.created)||!Array.isArray(d.targets)||d.targets.length>32||d.targets.some(t=>!targetId(t)))throw Error('Invalid device grants');pins(d);ids.add(d.id);}
 for(const p of s.pairs){if(!hex(p.hash,64)||!Number.isSafeInteger(p.until)||!Array.isArray(p.targets)||p.targets.some(t=>!targetId(t)))throw Error('Invalid pairing journal');pins(p);}
 if(Object.entries(s.receipts).some(([k,n])=>!/^([a-f0-9-]{36}):([a-f0-9-]{36})$/.test(k)||!Number.isSafeInteger(n))||Object.entries(s.last).some(([k,n])=>!targetId(k)||!Number.isSafeInteger(n)))throw Error('Invalid execution receipts');return s;
}
export class HelperCore{
 constructor(folder,config,{send=sendMagic,clock=()=>Date.now()}={}){
  this.folder=resolve(folder);privateFolder(this.folder);this.file=join(folder,'state.json');this.config=validateConfig(config);this.send=send;this.clock=clock;
  this.state=existsSync(this.file)?validState(readJson(this.file)):{version:1,devices:[],pairs:[],receipts:{},last:{},log:[]};this.active=new Set();this.rates=new Map();
 }
 save(next){atomic(this.file,next);this.state=next;}
 log(next,event,device='',target=''){next.log.unshift({at:this.clock(),event,device,target});next.log=next.log.slice(0,200);}
 rate(key,limit=60){const now=this.clock();for(const [id,r]of this.rates)if(now-r.at>=60000)this.rates.delete(id);if(!this.rates.has(key)&&this.rates.size>=128)fail(429,'Слишком много подключений');const r=this.rates.get(key)||{at:now,n:0};if(++r.n>limit)fail(429,'Слишком частые запросы. Повторите через минуту');this.rates.set(key,r);}
 issuePair(targets){
  if(!Array.isArray(targets)||targets.length<1||targets.length>32||targets.some(id=>!this.config.targets.some(t=>t.id===id)))fail(400,'Выберите существующие разрешённые ПК');
  const code=randomBytes(32).toString('hex'),next=structuredClone(this.state),until=this.clock()+600000;
  next.pairs=next.pairs.filter(p=>p.until>this.clock()).slice(-7);next.pairs.push({hash:hash(code),until,targets:[...new Set(targets)],pins:Object.fromEntries(targets.map(id=>[id,targetStamp(this.config.targets.find(t=>t.id===id))]))});this.log(next,'pairing.created');this.save(next);return {code,until};
 }
 pair(body,peer){
  exact(body,['code','deviceId','name']);this.rate('pair:'+peer,12);
  if(!hex(body.code,64)||!uuid(body.deviceId)||typeof body.name!=='string'||body.name.trim().length<1||body.name.length>80)fail(400,'Проверьте код и имя телефона');
  const actual=hash(body.code),pair=this.state.pairs.find(p=>p.until>this.clock()&&timingSafeEqual(Buffer.from(p.hash,'hex'),Buffer.from(actual,'hex')));
  if(!pair)fail(403,'Код истёк, уже использован или не подходит. Создайте новый на сервере');
  if(pair.targets.some(id=>!this.config.targets.some(t=>t.id===id&&pair.pins?.[id]===targetStamp(t))))fail(409,'Настройка разрешённых ПК изменилась. Создайте новый код сопряжения');
  if(this.state.devices.some(d=>d.id===body.deviceId))fail(409,'Этот телефон уже сопряжён. Сначала отзовите прежний доступ на сервере');
  if(this.state.devices.length>=64)fail(409,'Достигнут предел64 телефонов');
  const key=randomBytes(32).toString('hex'),next=structuredClone(this.state);next.pairs=next.pairs.filter(p=>p.hash!==pair.hash);
  next.devices.push({id:body.deviceId,name:body.name.trim(),keyHash:hash(key),targets:pair.targets,pins:pair.pins,created:this.clock()});this.log(next,'device.paired',body.deviceId);this.save(next);
  return {ok:true,key,...this.status(body.deviceId)};
 }
 authenticate(id,authorization){
  const token=typeof authorization==='string'?authorization.match(/^Bearer ([a-f0-9]{64})$/)?.[1]:null;
  const device=uuid(id)?this.state.devices.find(d=>d.id===id):null;const actual=hash(token||'');const expected=device?.keyHash||'0'.repeat(64);
  if(!token||!device||!timingSafeEqual(Buffer.from(actual,'hex'),Buffer.from(expected,'hex')))fail(403,'Доступ телефона отозван или ключ не подходит');return device.id;
 }
 status(id){const device=this.state.devices.find(d=>d.id===id);if(!device)fail(403,'Нет доступа');return {version:VERSION,name:this.config.name,targets:this.config.targets.filter(t=>allowed(device,t)).map(t=>({id:t.id,name:t.name,pcFingerprint:t.pcFingerprint})),relayEnabled:this.config.relay.enabled};}
 async wake(id,body){
  exact(body,['requestId','timestamp','target']);if(!uuid(body.requestId)||!Number.isSafeInteger(body.timestamp)||Math.abs(this.clock()-body.timestamp)>30000)fail(400,'Команда устарела. Проверьте автоматическую дату и время телефона/сервера');
  const device=this.state.devices.find(d=>d.id===id),target=this.config.targets.find(t=>t.id===body.target);
  if(!device||!target||!allowed(device,target))fail(403,'Этот ПК не разрешён данному телефону или его сетевые параметры изменились. Перепроверьте доступ на сервере');
  const receipt=id+':'+body.requestId;if(Object.hasOwn(this.state.receipts,receipt))return {ok:true,duplicate:true,sent:false,message:'Этот запрос уже принят; повторный пакет не отправлялся'};
  if(this.active.has(target.id)||this.clock()-(this.state.last[target.id]??0)<10000)fail(429,'Сигнал этому ПК уже отправлялся. Подождите 10 секунд');
  const next=structuredClone(this.state);for(const [key,n]of Object.entries(next.receipts))if(this.clock()-n>300000)delete next.receipts[key];
  if(Object.keys(next.receipts).length>=4096)fail(503,'Журнал команд заполнен');next.receipts[receipt]=this.clock();next.last[target.id]=this.clock();this.log(next,'wake.accepted',id,target.id);this.save(next);this.active.add(target.id);
  try{await this.send(target,this.config.udpSource);return {ok:true,sent:true,message:'Сигнал включения отправлен в локальную сеть. Запуск ПК не подтверждён'};}
  catch{fail(503,'Пакет не подтверждён сетевым стеком. Автоматического повтора не будет; проверьте интерфейс сервера');}
  finally{this.active.delete(target.id);}
 }
 revoke(id){if(!uuid(id))fail(400,'Неверный ID телефона');const next=structuredClone(this.state);next.devices=next.devices.filter(d=>d.id!==id);this.log(next,'device.revoked',id);this.save(next);return {ok:true};}
 devices(){return this.state.devices.map(({id,name,targets,created})=>({id,name,targets,created}));}
}
