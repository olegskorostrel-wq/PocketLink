import { randomBytes,createHash } from 'node:crypto';
import { writeFileSync,readFileSync,statSync } from 'node:fs';
import { loadRooms } from './guard.mjs';

function readPrivate(path) {
  let obj;
  try {
    const info=statSync(path);
    if (!info.isFile() || info.size>8192) throw Error();
    obj=JSON.parse(readFileSync(path,'utf8').replace(/^\uFEFF/,''));
  } catch { throw Error('Cannot read private room input'); }
  const room=typeof obj?.room==='string'?obj.room.trim().toLowerCase():'';
  const token=typeof obj?.token==='string'?obj.token.trim().toLowerCase():'';
  if (!/^[a-f0-9]{32}$/.test(room)||!/^[a-f0-9]{64}$/.test(token)) throw Error('Invalid private room credentials');
  return {room,token};
}
function save(path,obj) {
  writeFileSync(path,JSON.stringify(obj,null,2)+'\n',{flag:'wx',mode:0o600});
}
const hash=token=>createHash('sha256').update(token).digest('hex');
const args=process.argv.slice(2);
if (args.length>=3 && args[0]==='--registry') {
  // Compute hashes locally. Only the resulting registry is needed on the relay.
  const registry=Object.create(null);
  for (const path of args.slice(2)) {
    let entries;
    try {
      const {room,token}=readPrivate(path);
      entries=[[room,hash(token)]];
    } catch {
      entries=Array.from(loadRooms(path),([room,digest])=>[room,digest.toString('hex')]);
    }
    for (const [room,digest] of entries) {
      if (Object.hasOwn(registry,room)) throw Error('Duplicate room in registry inputs');
      registry[room]=digest;
      if (Object.keys(registry).length>128) throw Error('Registry exceeds 128 rooms');
    }
  }
  save(args[1],registry);
  console.log('Saved registry with '+Object.keys(registry).length+' room(s).');
} else {
  let credentials;
  if (args.length===1 && !args[0].startsWith('--')) {
    credentials={room:randomBytes(16).toString('hex'),token:randomBytes(32).toString('hex')};
  } else if (args.length===3 && args[0]==='--from-windows') {
    credentials=readPrivate(args[1]);
  } else throw Error('Usage: node make-room.mjs output.json | --from-windows input.json output.json | --registry output.json input.json [...]');
  save(args.at(-1),{...credentials,registry:{[credentials.room]:hash(credentials.token)}});
  console.log('Private room configuration saved. No credentials printed.');
}
