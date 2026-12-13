import {randomBytes,X509Certificate} from 'node:crypto';
import {join,resolve,dirname,basename} from 'node:path';
import {existsSync,mkdtempSync,copyFileSync,chmodSync,readFileSync,rmSync,constants} from 'node:fs';
import {spawnSync} from 'node:child_process';
import {privateFolder,atomic} from './core.mjs';

export function initialize(folder,{openssl='openssl'}={}){
 folder=resolve(folder);privateFolder(folder);
 for(const name of ['helper.key.pem','helper.crt.pem','config.json','state.json'])if(existsSync(join(folder,name)))throw Error('Helper identity already exists; never overwritten');
 const temp=mkdtempSync(join(folder,'identity-create-'));
 try{
  const key=join(temp,'helper.key.pem'),cert=join(temp,'helper.crt.pem');
  const result=spawnSync(openssl,['req','-x509','-newkey','rsa:2048','-sha256','-nodes','-days','365','-subj','/CN=PocketLink Wake Helper','-addext','subjectAltName=DNS:localhost,IP:127.0.0.1','-keyout',key,'-out',cert],{stdio:['ignore','ignore','pipe'],timeout:20000,windowsHide:true});
  if(result.status!==0)throw Error('OpenSSL could not create helper identity');
  const fingerprint=new X509Certificate(readFileSync(cert)).fingerprint256.replaceAll(':','').toLowerCase();
  copyFileSync(key,join(folder,'helper.key.pem'),constants.COPYFILE_EXCL);chmodSync(join(folder,'helper.key.pem'),0o600);
  copyFileSync(cert,join(folder,'helper.crt.pem'),constants.COPYFILE_EXCL);chmodSync(join(folder,'helper.crt.pem'),0o600);
  atomic(join(folder,'config.json'),{version:1,name:'Домашний сервер PocketLink',listen:{host:'127.0.0.1',port:48205},advertiseHost:'127.0.0.1',udpSource:'',targets:[],relay:{enabled:false,url:'',room:randomBytes(16).toString('hex'),token:randomBytes(32).toString('hex')}});
  return fingerprint;
 }finally{if(dirname(resolve(temp))!==folder||!basename(temp).startsWith('identity-create-'))throw Error('Unsafe identity fixture cleanup');rmSync(temp,{recursive:true});}
}
