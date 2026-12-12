import { randomBytes,createHash } from 'node:crypto';
import { writeFileSync,readFileSync,statSync } from 'node:fs';
const args=process.argv.slice(2);let room,token,output;
if(args.length===1){room=randomBytes(16).toString('hex');token=randomBytes(32).toString('hex');output=args[0];}
else if(args.length===3&&args[0]==='--from-windows'){
 if(statSync(args[1]).size>8192)throw Error('Private input is too large');
 const input=JSON.parse(readFileSync(args[1],'utf8'));room=typeof input.room==='string'?input.room.trim().toLowerCase():'';token=typeof input.token==='string'?input.token.trim().toLowerCase():'';output=args[2];
 if(!/^[a-f0-9]{32}$/.test(room)||!/^[a-f0-9]{64}$/.test(token))throw Error('Input must contain the Windows room (32 hex) and token (64 hex)');
}else throw Error('Usage: node make-room.mjs private-output.json OR node make-room.mjs --from-windows private-input.json private-output.json');
// Exclusive creation, owner-only on Unix. This file is a credential; never put it in a repository or logs.
writeFileSync(output,JSON.stringify({room,token,registry:{[room]:createHash('sha256').update(token).digest('hex')}},null,2),{flag:'wx',mode:0o600});
console.log('Private room configuration saved. No credentials printed.');
