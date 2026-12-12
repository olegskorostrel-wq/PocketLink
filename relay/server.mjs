import http from 'node:http';
import { createHash, timingSafeEqual } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { WebSocket, WebSocketServer } from 'ws';

const rooms = new Map();
const server = http.createServer((request, response) => {
  response.writeHead(200, { 'Content-Type': 'text/plain' });
  response.end('PocketLink relay');
});
const sockets = new WebSocketServer({ noServer: true, maxPayload: 65536, perMessageDeflate: false });
const maximumRooms = Number(process.env.MAX_ROOMS || 64);
if(!Number.isInteger(maximumRooms)||maximumRooms<1||maximumRooms>128)throw Error('MAX_ROOMS must be 1..128');
const approved=process.env.ROOMS_FILE?JSON.parse(readFileSync(process.env.ROOMS_FILE,'utf8')):null;
if(approved&&Object.entries(approved).some(([room,hash])=>!(/^[a-f0-9]{32}$/.test(room)&&/^[a-f0-9]{64}$/.test(hash))))throw Error('Invalid room registry');

server.on('upgrade', (request, socket, head) => {
  let url;try{url=new URL(request.url,'http://relay');if(url.origin!=='http://relay'||url.search||url.hash)throw Error();}
  catch{socket.end('HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n');return;}
  const room = url.pathname.match(/^\/room\/([a-f0-9]{32})$/)?.[1];
  const role = request.headers['x-pocketlink-role'];
  const token = request.headers['x-pocketlink-token'];
  if (!room || !['pc', 'phone'].includes(role) || !/^[a-f0-9]{64}$/.test(token || '')) {
    socket.end('HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n');
    return;
  }
  const hash = createHash('sha256').update(token).digest();
  if(approved&&(!Object.hasOwn(approved,room)||!timingSafeEqual(hash,Buffer.from(approved[room],'hex')))){
    socket.end('HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n');return;
  }
  let record = rooms.get(room);
  if (record && !timingSafeEqual(hash, record.hash)) {
    socket.end('HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n');
    return;
  }
  if (!record) {
    if (rooms.size >= maximumRooms) {
      socket.end('HTTP/1.1 503 Busy\r\nConnection: close\r\n\r\n');
      return;
    }
    record = { hash, pc: null, phone: null };
    rooms.set(room, record);
  }
  if (record[role]) {
    socket.end('HTTP/1.1 409 Busy\r\nConnection: close\r\n\r\n');
    return;
  }
  // Reserve this endpoint synchronously before completing the upgrade.
  record[role] = socket;
  const release = () => {
    if (record[role] === socket) record[role] = null;
    if (!record.pc && !record.phone) rooms.delete(room);
  };
  socket.once('close', release);
  sockets.handleUpgrade(request, socket, head, ws => {
    socket.removeListener('close', release);
    record[role] = ws;
    const partnerRole = role === 'pc' ? 'phone' : 'pc';
    const partner = record[partnerRole];
    if (partner?.readyState === WebSocket.OPEN) {
      partner.send('ready');
      ws.send('ready');
    }
    ws.on('error', () => ws.terminate());
    ws.on('pong', () => { ws.alive = true; });
    ws.alive = true;
    ws.on('message', (data, binary) => {
      const peer = record[partnerRole];
      if (!binary || !peer || peer.readyState !== WebSocket.OPEN || peer.bufferedAmount > 2 * 1024 * 1024) {
        ws.close(1008, 'peer unavailable or queue full');
        return;
      }
      peer.send(data, { binary: true });
    });
    ws.once('close', () => {
      if (record[role] === ws) record[role] = null;
      const peer = record[partnerRole];
      if (peer?.close) peer.close(1000, 'peer disconnected');
      if (!record.pc && !record.phone) rooms.delete(room);
    });
  });
});

const heartbeat = setInterval(() => {
  for (const socket of sockets.clients) {
    if (!socket.alive) { socket.terminate(); continue; }
    socket.alive = false;
    socket.ping();
  }
}, 25000);
heartbeat.unref();
const port = Number(process.env.PORT || 8080);
if(!Number.isInteger(port)||port<0||port>65535)throw Error('Invalid PORT');
server.headersTimeout=10000;
server.requestTimeout=15000;
server.listen(port, process.env.HOST || '127.0.0.1', () => console.log('PocketLink relay listening on port ' + server.address().port));
