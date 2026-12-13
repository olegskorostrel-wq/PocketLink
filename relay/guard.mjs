import { readFileSync, statSync } from 'node:fs';
import { isIP } from 'node:net';
import { performance } from 'node:perf_hooks';

export function loadRooms(path) {
  if (!path) throw Error('ROOMS_FILE is required');
  let rooms;
  try {
    const file = statSync(path);
    if (!file.isFile() || file.size > 65536) throw Error();
    rooms = JSON.parse(readFileSync(path, 'utf8').replace(/^\uFEFF/,''));
  } catch {
    // JSON parser diagnostics can include private file contents.
    throw Error('Cannot read room registry');
  }
  if (!rooms || typeof rooms !== 'object' || Array.isArray(rooms)) throw Error('Invalid room registry');
  const entries = Object.entries(rooms);
  if (!entries.length || entries.length > 128 || entries.some(([id, hash]) =>
    !/^[a-f0-9]{32}$/.test(id) || typeof hash !== 'string' || !/^[a-f0-9]{64}$/.test(hash))) {
    throw Error('Expected 1..128 registered room hashes');
  }
  return new Map(entries.map(([id, hash]) => [id, Buffer.from(hash, 'hex')]));
}

export function relayConfig(env) {
  const num = (key, fallback, min, max) => {
    const value = env[key] ?? String(fallback);
    if (!/^\d+$/.test(value) || Number(value) < min || Number(value) > max) throw Error('Invalid ' + key);
    return Number(value);
  };
  const host = env.HOST ?? '127.0.0.1';
  const proxy = env.RELAY_PROXY ?? 'direct';
  if (!['127.0.0.1','::1'].includes(host)) throw Error('Relay requires a loopback listener');
  if (!['direct','cloudflare','caddy'].includes(proxy)) throw Error('Invalid RELAY_PROXY');
  return {
    host, proxy, port: num('PORT',8080,0,65535),
    maxRooms: num('MAX_ROOMS',64,1,128),
    maxSockets: num('MAX_SOCKETS',256,8,1024),
    rate: num('HANDSHAKES_PER_MINUTE',60,6,600),
    failures: num('AUTH_FAILURES',8,2,60),
    blockMs: 1000 * num('BLOCK_SECONDS',60,1,900),
    totalBytesPerSec: 1048576 * num('TOTAL_MIB_PER_SECOND',8,1,512),
    bytesPerSec: 1048576 * num('STREAM_MIB_PER_SECOND',32,1,256)
  };
}

// Header trust is explicit. Only the local, dedicated proxy may supply a client address.
export function clientKey(request, proxy) {
  const remote = request.socket.remoteAddress;
  if (remote !== '127.0.0.1' && remote !== '::1') return null;
  const ip = proxy === 'direct' ? remote : request.headers[proxy === 'cloudflare' ? 'cf-connecting-ip' : 'x-real-ip'];
  if (typeof ip !== 'string' || ip.length > 45 || ip.includes('%')) return null;
  if (isIP(ip) === 4) return ip;
  if (isIP(ip) !== 6) return null;
  const canonical = new URL('http://[' + ip + ']/').hostname.slice(1,-1);
  const mapped = /^::ffff:([a-f0-9]+):([a-f0-9]+)$/.exec(canonical);
  if (mapped) return mapped.slice(1).flatMap(x => [parseInt(x,16) >> 8,parseInt(x,16) & 255]).join('.');
  // Group rotating IPv6 privacy addresses in the same /64.
  const [left,right] = canonical.split('::');
  const a = left ? left.split(':') : [], b = right ? right.split(':') : [];
  return [...a,...Array(8-a.length-b.length).fill('0'),...b].slice(0,4).join(':') + '::/64';
}

export class Bucket {
  constructor(capacity, perSecond, now = performance.now()) {
    this.capacity = this.credit = capacity;
    this.perMs = perSecond / 1000;
    this.last = now;
  }
  // Charge even the frame that exceeded the allowance. Later senders inherit
  // the outstanding debt, including when a peer disconnects and reconnects.
  reserve(bytes, now = performance.now()) {
    if (this.spend(bytes, now)) return now;
    this.credit -= bytes;
    return now - this.credit / this.perMs;
  }
  spend(amount = 1, now = performance.now()) {
    this.credit = Math.min(this.capacity, this.credit + Math.max(0, now-this.last) * this.perMs);
    this.last = now;
    if (this.credit < amount) return false;
    this.credit -= amount;
    return true;
  }
}

// No permanent bans. Live WebSockets are independent of new handshake attempts.
export class Admission {
  constructor(config, clock = () => performance.now(), capacity = 4096) {
    this.config = config;
    this.clock = clock;
    this.capacity = capacity;
    this.global = new Bucket(120,40,clock());
    this.sources = new Map();
    this.nextCleanup = 0;
  }
  check(key) {
    const now = this.clock();
    if (!this.global.spend(1,now)) return 503;
    if (!key) return 403;
    if (now >= this.nextCleanup) {
      this.nextCleanup = now + 15000;
      for (const [id,entry] of this.sources) {
        if (now >= entry.until && now-entry.last >= 120000) this.sources.delete(id);
      }
    }
    let entry = this.sources.get(key);
    if (!entry) {
      if (this.sources.size >= this.capacity) return 503;
      const rate = this.config.rate;
      entry = { bucket:new Bucket(Math.min(20,rate),rate/60,now), until:0, since:now, count:0 };
      this.sources.set(key,entry);
    }
    entry.last = now;
    if (now < entry.until || !entry.bucket.spend(1,now)) return 429;
    return 0;
  }
  failed(key) {
    const entry = this.sources.get(key);
    const now = this.clock();
    if (!entry || now < entry.until) return false;
    if (now-entry.since >= 60000) { entry.since=now; entry.count=0; }
    if (++entry.count < this.config.failures) return false;
    entry.until = now + this.config.blockMs;
    entry.since = now;
    entry.count = 0;
    return true;
  }
}

// Fixed-size, aggregate diagnostics. Never record URLs, tokens, IPs, room IDs or payloads.
export function alerts(log, clock = () => performance.now()) {
  const counts = Object.create(null);
  let next = 0;
  let timer;
  function flush() {
    clearTimeout(timer);
    timer = undefined;
    const now = clock();
    if (now < next) {
      timer = setTimeout(flush,Math.ceil(next-now));
      timer.unref();
      return;
    }
    next = now + 30000;
    log(JSON.stringify({event:'relay.guard',counts}));
    for (const name of Object.keys(counts)) delete counts[name];
  }
  return reason => {
    counts[reason] = (counts[reason] || 0) + 1;
    if (!timer || clock() >= next) flush();
  };
}
