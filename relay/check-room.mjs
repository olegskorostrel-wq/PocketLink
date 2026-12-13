import assert from 'node:assert/strict';
import {mkdtempSync,writeFileSync,readFileSync,existsSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join,resolve,dirname,basename} from 'node:path';
import {spawnSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import {fileURLToPath} from 'node:url';
const directory=mkdtempSync(join(tmpdir(),'PocketLink-room-check-'));
try{
 const input=join(directory,'input.json'),output=join(directory,'output.json'),room='a'.repeat(32),token='b'.repeat(64);
 writeFileSync(input,JSON.stringify({room,token}));
 const run=(...args)=>spawnSync(process.execPath,[fileURLToPath(new URL('./make-room.mjs',import.meta.url)),...args],{encoding:'utf8',windowsHide:true});
 let result=run('--from-windows',input,output);assert.equal(result.status,0,result.stderr);assert(!result.stdout.includes(token));
 const stored=JSON.parse(readFileSync(output));assert.equal(stored.room,room);assert.equal(stored.token,token);assert.equal(stored.registry[room],createHash('sha256').update(token).digest('hex'));
 assert.notEqual(run('--from-windows',input,output).status,0);assert.equal(JSON.parse(readFileSync(output)).token,token);
 writeFileSync(input,JSON.stringify({room,token:'bad'}));const invalid=join(directory,'invalid.json');assert.notEqual(run('--from-windows',input,invalid).status,0);assert(!existsSync(invalid));
 const generated=join(directory,'generated.json');assert.equal(run(generated).status,0);assert.match(JSON.parse(readFileSync(generated)).room,/^[a-f0-9]{32}$/);
 const registry=join(directory,'rooms.json'),merged=join(directory,'merged.json');
 const fromPhone=JSON.parse(readFileSync(generated));
 result=run('--registry',registry,output);
 assert.equal(result.status,0,result.stderr);
 assert.deepEqual(JSON.parse(readFileSync(registry)),stored.registry);
 assert.notEqual(run('--registry',merged,registry,output).status,0);assert(!existsSync(merged));
 result=run('--registry',merged,registry,generated);assert.equal(result.status,0,result.stderr);
 assert.deepEqual(JSON.parse(readFileSync(merged)),{...stored.registry,...fromPhone.registry});
 assert.notEqual(run('--registry',merged,output).status,0);
 writeFileSync(input,'{"token":"'+token+'"');
 result=run('--registry',invalid,input);assert.notEqual(result.status,0);assert(!existsSync(invalid));
 assert(!(result.stdout+result.stderr).includes(token));
 console.log('PASS relay room import preserves Windows credentials, hashes registry, rejects malformed input/overwrite and never prints credentials');
}finally{
 const target=resolve(directory);if(dirname(target)!==resolve(tmpdir())||!basename(target).startsWith('PocketLink-room-check-'))throw Error('Unsafe fixture cleanup');rmSync(target,{recursive:true});
}
