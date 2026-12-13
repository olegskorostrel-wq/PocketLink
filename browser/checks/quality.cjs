const fs=require('node:fs'),vm=require('node:vm'),path=require('node:path'),assert=require('node:assert/strict');
async function main(){
 let menu='closed',ad=false,liked=false,likeClicks=0,loginRequired=false,likePresent=true;
 const listeners={};
 const video={addEventListener(name,fn){listeners[name]=fn},currentTime:1,duration:20,paused:false,volume:1,playbackRate:1,videoHeight:720};
 const settings={click(){menu=menu==='closed'?'main':'closed'}};
 const row=(label,click)=>({textContent:label,querySelector:()=>({textContent:label}),getAttribute:()=>null,click});
 const quality=row('Качество',()=>menu='quality');
 const options=['Авто','1080p60','720p','1080p Premium'].map(label=>row(label,()=>{video.videoHeight=label.startsWith('1080')?1080:720;menu='closed'}));
 const like={disabled:false,getAttribute:()=>liked?'true':'false',click(){likeClicks++;if(!loginRequired)liked=!liked}};
 const context={crypto:require('node:crypto'),chrome:{runtime:{onMessage:{addListener(){}},sendMessage(){}}},URL,location:{href:'https://www.youtube.com/watch?v=abcdefghijk'},Date,setTimeout,clearTimeout,setInterval(){},AbortSignal,
 document:{title:'Fixture',querySelector(selector){if(selector==='video')return video;if(selector==='.ytp-settings-button')return settings;if(selector.startsWith('.html5-video-player'))return ad?{}:null;if(selector.startsWith('ytd-segmented'))return likePresent?like:null;return null},querySelectorAll(){return menu==='main'?[quality]:menu==='quality'?options:[]}},fetch(){throw Error('No network in DOM fixture')}};
 vm.runInNewContext(fs.readFileSync(path.join(__dirname,'../youtube.js'),'utf8'),context);
 const execute=command=>context.execute(command);
 let state=await execute({action:'quality.get'});assert.deepEqual(Array.from(state.qualities,x=>x.value),['auto','1080p60','720p']);assert.equal(menu,'closed');assert.equal(state.qualityRevision,1);
 state=await execute({action:'quality.set',value:'1080p60',videoId:'abcdefghijk'});assert.equal(video.videoHeight,1080);assert.equal(state.qualityRequested,'1080p60');
 await assert.rejects(execute({action:'quality.set',value:'1080p',videoId:'12345678901'}),/изменилось/);
 await assert.rejects(execute({action:'quality.set',value:'javascript:bad',videoId:'abcdefghijk'}));
 await assert.rejects(execute({action:'quality.set',value:'4320p',videoId:'abcdefghijk'}),/недоступно/);
 await execute({action:'like.set',videoId:'abcdefghijk',enabled:true});await execute({action:'like.set',videoId:'abcdefghijk',enabled:true});assert.equal(likeClicks,1);assert.equal(liked,true);
 await execute({action:'like.set',videoId:'abcdefghijk',enabled:false});assert.equal(likeClicks,2);assert.equal(liked,false);
 await assert.rejects(execute({action:'like.set',videoId:'12345678901',enabled:true}));
 ad=true;await assert.rejects(execute({action:'quality.get'}),/рекламы/);await assert.rejects(execute({action:'like.set',videoId:'abcdefghijk',enabled:true}),/рекламы/);ad=false;
 loginRequired=true;await assert.rejects(execute({action:'like.set',videoId:'abcdefghijk',enabled:true}),/аккаунт/);
 likePresent=false;assert.equal(context.state().likeSupported,false);
 context.location.href='https://www.youtube.com/watch?v=12345678901';assert.equal(context.state().qualities.length,0);
 const initial=context.state();video.ended=true;video.currentTime=20;listeners.ended();const done=context.state();assert.equal(done.finished.playbackId,initial.playbackId);assert.equal(done.finished.videoId,'12345678901');
 const completion=done.finished.id;context.location.href='https://www.youtube.com/watch?v=abcdefghijk';video.ended=false;video.currentTime=1;const next=context.state();assert.notEqual(next.playbackId,initial.playbackId);assert.equal(next.finished.id,completion);
 ad=true;video.ended=true;video.currentTime=20;listeners.ended();assert.equal(context.state().finished.id,completion);ad=false;
 console.log('PASS YouTube natural ended marker, retained completion after SPA auto-next, playback identity change and ad exclusion; DOM fixture only');
 console.log('PASS YouTube DOM fixtures: RU quality menu, bounded options, Premium exclusion, explicit quality, changed-video/ad guards, idempotent likes/unlikes, login failure and navigation reset; no real YouTube account or browser');
}
main().catch(error=>{console.error(error);process.exitCode=1});
