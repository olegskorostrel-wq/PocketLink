import net from 'node:net';
import WebSocket from 'ws';

/** Fixed loopback destination only. Relay cannot select a host, port or execute a command. */
export class HelperRelay{
 constructor(config,port,{websocket=(url,options)=>new WebSocket(url,options),connect=options=>net.connect(options)}={}){this.config=config;this.port=port;this.websocket=websocket;this.connect=connect;this.closed=false;this.retry=1000;this.status='Выключен';this.generation=0;}
 start(){if(!this.config.enabled)return;this.open();}
 open(){
  if(this.closed)return;const generation=++this.generation;this.status='Подключение';
  let local=null,heartbeat=null,pending=[],pendingBytes=0,ended=false,alive=true,outgoing=0,localEnded=false;
  const end=()=>{if(ended)return;ended=true;clearInterval(heartbeat);local?.destroy();ws.terminate();if(this.ws===ws)this.ws=null;this.status='Переподключение';if(!this.closed&&generation===this.generation){this.timer=setTimeout(()=>this.open(),this.retry+Math.floor(Math.random()*250));this.retry=Math.min(30000,this.retry*2);}};
  const ws=this.websocket(this.config.url.replace(/\/$/,'')+'/room/'+this.config.room,{headers:{'X-PocketLink-Role':'pc','X-PocketLink-Token':this.config.token},rejectUnauthorized:true,handshakeTimeout:8000,maxPayload:65536,perMessageDeflate:false});this.ws=ws;
  const finishOutput=()=>{if(localEnded&&outgoing===0&&ws.readyState===WebSocket.OPEN)ws.close(1000,'response complete');};
  ws.on('open',()=>{this.status='Ожидает телефон';this.retry=1000;heartbeat=setInterval(()=>{if(!alive)return end();alive=false;ws.ping();},20000);});ws.on('pong',()=>{alive=true;});
  ws.on('message',(data,binary)=>{
   if(!binary){if(String(data)!=='ready'||local)return end();this.status='Защищённый канал';local=this.connect({host:'127.0.0.1',port:this.port});this.local=local;local.setNoDelay(true);local.setTimeout(15000,end);
    local.on('connect',()=>{for(const bytes of pending)local.write(bytes);pending=[];pendingBytes=0;});
    local.on('data',bytes=>{if(ws.readyState!==WebSocket.OPEN)return end();if(ws.bufferedAmount>1048576){local.pause();}outgoing++;ws.send(bytes,{binary:true},error=>{outgoing--;if(error)end();else if(!ended){local.resume();finishOutput();}});});local.on('end',()=>{localEnded=true;finishOutput();});local.on('error',end);local.on('close',()=>{if(localEnded)finishOutput();else end();});return;
   }
   if(!local)return end();if(local.connecting){pendingBytes+=data.length;if(pendingBytes>65536)return end();pending.push(Buffer.from(data));}else if(!local.write(data)&&local.writableLength>131072)end();
  });ws.on('error',end);ws.on('close',end);
 }
 close(){this.closed=true;this.generation++;clearTimeout(this.timer);this.ws?.terminate();this.local?.destroy();this.status='Выключен';}
}
