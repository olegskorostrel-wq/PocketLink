import http from 'node:http';
import { createHash, timingSafeEqual } from 'node:crypto';
import { WebSocket, WebSocketServer } from 'ws';
import { Admission, Bucket, alerts, clientKey, loadRooms, relayConfig } from './guard.mjs';

const config = relayConfig(process.env);
let approved = loadRooms(process.env.ROOMS_FILE);
const rooms = new Map();
const admission = new Admission(config);
// Shared by all registered rooms and both directions, with a 250 ms burst.
const totalBandwidth = new Bucket(config.totalBytesPerSec / 4,config.totalBytesPerSec);
const warn = alerts(message => console.warn(message));
const server = http.createServer({
  headersTimeout: 8000, requestTimeout: 10000, connectionsCheckingInterval: 1000,
  maxHeaderSize: 8192, keepAliveTimeout: 1000
}, (_req, response) => {
  response.writeHead(404, { Connection:'close', 'Content-Length':0 });
  response.end();
});
server.maxConnections = config.maxSockets;
server.maxRequestsPerSocket = 1;
server.on('drop', () => warn('socketLimit'));
server.on('clientError', (_error, socket) => { socket.destroy(); warn('invalidHttp'); });
const sockets = new WebSocketServer({
  noServer:true, maxPayload:65536, maxFragments:256, maxBufferedChunks:1024,
  perMessageDeflate:false, autoPong:false, closeTimeout:3000
});
const reasons = {400:'Bad Request',403:'Forbidden',409:'Conflict',429:'Too Many Requests',503:'Service Unavailable'};
function reject(socket, code) {
  socket.setTimeout(1000, () => socket.destroy());
  socket.end('HTTP/1.1 ' + code + ' ' + reasons[code] + '\r\nConnection: close\r\nContent-Length: 0\r\n\r\n');
}

server.on('upgrade', (request, socket, head) => {
  socket.on('error', () => socket.destroy());
  const key = clientKey(request,config.proxy);
  const denied = admission.check(key);
  if (denied) { warn('limited' + denied); return reject(socket,denied); }
  const route = /^\/room\/([a-f0-9]{32})$/.exec(request.url);
  if (request.method !== 'GET' || !route || request.headers.origin ||
      request.headers['sec-websocket-protocol'] || request.headers['transfer-encoding']) {
    return reject(socket,400);
  }
  const room = route[1];
  const role = request.headers['x-pocketlink-role'];
  const token = request.headers['x-pocketlink-token'];
  const expected = approved.get(room);
  if (!['pc','phone'].includes(role) || !/^[a-f0-9]{64}$/.test(token || '') ||
      !expected || !timingSafeEqual(createHash('sha256').update(token).digest(),expected)) {
    if (admission.failed(key)) warn('temporaryBlock');
    return reject(socket,403);
  }
  const current = rooms.get(room);
  if (current?.[role] || current?.closing) return reject(socket,409);
  if (!current && rooms.size >= config.maxRooms) return reject(socket,503);

  // No asynchronous verification hooks. Allocate a slot only after ws accepts the handshake.
  sockets.handleUpgrade(request, socket, head, ws => {
    const record = current ?? { pc:null, phone:null, closing:false };
    rooms.set(room,record);
    record[role] = ws;
    const other = role === 'pc' ? 'phone' : 'pc';
    const control = new Bucket(12,2);
    const messages = new Bucket(8192,4096);
    const bandwidth = new Bucket(config.bytesPerSec,config.bytesPerSec);
    let resume;
    let waiting;
    let resumeAt = 0;
    function resumeWhenReady() {
      if (ws.readyState !== WebSocket.OPEN || record.closing) return;
      const peer = record[other];
      if (peer?.readyState !== WebSocket.OPEN) return;
      const delay = Math.ceil(resumeAt - performance.now());
      if (delay > 0 || peer.bufferedAmount > 131072) {
        resume = setTimeout(resumeWhenReady,Math.max(5,delay));
      } else {
        ws.resume();
      }
    }
    ws.alive = true;
    ws.on('error', () => { warn('streamError'); ws.terminate(); });
    ws.on('pong', () => {
      if (!control.spend()) return ws.terminate();
      ws.alive = true;
    });
    ws.on('ping', bytes => {
      if (!control.spend()) return ws.terminate();
      if (ws.readyState === WebSocket.OPEN) ws.pong(bytes);
    });

    ws.on('message', (data, binary) => {
      const peer = record[other];
      if (record.closing || ws.readyState !== WebSocket.OPEN) return;
      if (!binary || !data.length || peer?.readyState !== WebSocket.OPEN) {
        ws.close(1008,'invalid stream');
        return;
      }
      if (!messages.spend()) {
        warn('messageLimit');
        ws.terminate();
        return;
      }
      if (peer.bufferedAmount > 2097152) {
        warn('queueLimit');
        ws.terminate();
        return;
      }
      const now = performance.now();
      resumeAt = Math.max(bandwidth.reserve(data.length,now),totalBandwidth.reserve(data.length,now));
      peer.send(data, { binary:true });
      // Stop reading before the hard ceiling. Allow the peer to drain while keeping memory bounded.
      if (peer.bufferedAmount >= 524288 || resumeAt > performance.now()) {
        ws.pause();
        clearTimeout(resume);
        resumeWhenReady();
      }
    });
    ws.once('close', () => {
      clearTimeout(waiting);
      clearTimeout(resume);
      if (record[role] !== ws) return;
      record[role] = null;
      record.closing = true;
      const peer = record[other];
      if (peer) peer.close(1000,'peer disconnected');
      else rooms.delete(room);
    });
    const peer = record[other];
    if (peer?.readyState === WebSocket.OPEN) {
      peer.send('ready');
      ws.send('ready');
    } else if (role === 'phone') {
      // Android waits 12 s. A registered PC may wait indefinitely for its phone.
      waiting = setTimeout(() => {
        if (!record.pc) ws.close(1008,'pair timeout');
      },15000);
      waiting.unref();
    }
  });
});

// Local administrative reload only. A malformed replacement leaves the last good registry active.
process.on('SIGHUP', () => {
  let replacement;
  try {
    replacement = loadRooms(process.env.ROOMS_FILE);
  } catch {
    console.error('relay.registry rejected');
    return;
  }
  const previous = approved;
  approved = replacement;
  let revoked = 0;
  for (const [id, record] of rooms) {
    if (replacement.get(id)?.equals(previous.get(id))) continue;
    record.closing = true;
    record.pc?.terminate();
    record.phone?.terminate();
    revoked++;
  }
  console.log('relay.registry loaded count=' + approved.size + ' disconnected=' + revoked);
});

const heartbeat = setInterval(() => {
  for (const ws of sockets.clients) {
    if (ws.readyState !== WebSocket.OPEN) continue;
    if (!ws.alive) { ws.terminate(); continue; }
    ws.alive = false;
    ws.ping();
  }
}, 25000);
heartbeat.unref();
server.listen(config.port, config.host, () => console.log('PocketLink relay listening on port ' + server.address().port));
