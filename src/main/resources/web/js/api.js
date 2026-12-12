/**
 * Talks to the Java backend: JSON requests (docs/API.md) and the live price stream (SSE).
 *
 * All URLs are relative ("api/...") so the dashboard also works behind a reverse proxy
 * that serves it under a sub-path.
 */

export class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
  }
}

async function request(path, { method = 'GET', body, signal, timeout = 20000 } = {}) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeout);
  if (signal) signal.addEventListener('abort', () => ctrl.abort(), { once: true });
  let res;
  try {
    res = await fetch(`api/${path}`, {
      method,
      signal: ctrl.signal,
      headers: body ? { 'Content-Type': 'application/json' } : { Accept: 'application/json' },
      body: body ? JSON.stringify(body) : undefined,
      cache: 'no-store',
    });
  } catch (err) {
    clearTimeout(timer);
    throw new ApiError(0, err.name === 'AbortError' ? 'timeout' : 'network');
  }
  clearTimeout(timer);
  if (res.status === 204) return null;
  let data = null;
  try {
    data = await res.json();
  } catch {
    /* empty or invalid body */
  }
  if (!res.ok) throw new ApiError(res.status, (data && data.error) || res.statusText || `HTTP ${res.status}`);
  return data;
}

const q = (params) => new URLSearchParams(params).toString();

export const api = {
  meta: () => request('meta'),
  quotes: () => request('quotes'),
  status: () => request('status'),
  history: (base, quote, range) => request(`history?${q({ base, quote, range })}`),
  hot: (assets) => request('hot', { method: 'POST', body: { assets } }),
};

// ------------------------------------------------------------------ history cache
/** Max age of cached history per range (the backend caches too; this just saves round trips). */
const HISTORY_TTL = { '1D': 60e3, '1W': 5 * 60e3, '1M': 10 * 60e3, '3M': 30 * 60e3, '1Y': 60 * 60e3, '5Y': 60 * 60e3, MAX: 60 * 60e3 };
const historyCache = new Map(); // key -> { t, data?, error?, promise? }

/**
 * Loads /api/history with an in-memory cache. Concurrent calls for the same key share one request.
 * Failures (e.g. 503 "no history") are cached for a minute so tiles don't hammer the server.
 */
export function getHistory(base, quote, range, { maxAge } = {}) {
  const key = `${base}/${quote}/${range}`;
  const ttl = maxAge ?? HISTORY_TTL[range] ?? 60e3;
  const hit = historyCache.get(key);
  const now = Date.now();
  if (hit) {
    if (hit.promise) return hit.promise;
    if (hit.data && now - hit.t < ttl) return Promise.resolve(hit.data);
    if (hit.error && now - hit.t < 60e3) return Promise.reject(hit.error);
  }
  const promise = api.history(base, quote, range).then(
    (data) => {
      historyCache.set(key, { t: Date.now(), data });
      return data;
    },
    (error) => {
      if (error.status && error.status !== 0) historyCache.set(key, { t: Date.now(), error });
      else historyCache.delete(key);
      throw error;
    },
  );
  historyCache.set(key, { ...(hit || {}), promise });
  return promise;
}

/** Normalises history points to [{ t: ms, v: number }] sorted by time, without duplicates. */
export function normalizePoints(points) {
  const out = [];
  for (const p of points || []) {
    let t;
    let v;
    if (Array.isArray(p)) [t, v] = p;
    else if (p && typeof p === 'object') {
      t = p.t ?? p.time ?? p.timestamp;
      v = p.v ?? p.value ?? p.price ?? p.close;
    }
    t = typeof t === 'string' ? Date.parse(t) : Number(t);
    v = Number(v);
    if (Number.isFinite(t) && Number.isFinite(v) && v > 0) out.push({ t, v });
  }
  out.sort((a, b) => a.t - b.t);
  // The chart needs strictly increasing times (in whole seconds).
  const dedup = [];
  for (const p of out) {
    const last = dedup[dedup.length - 1];
    if (last && Math.floor(last.t / 1000) === Math.floor(p.t / 1000)) dedup[dedup.length - 1] = p;
    else dedup.push(p);
  }
  return dedup;
}

// ------------------------------------------------------------------ live stream
/**
 * Live price feed over Server-Sent Events with our own reconnect logic:
 *  - exponential backoff with jitter (1 s, 2 s, 4 s ... max 30 s)
 *  - after 3 failed attempts in a row we additionally poll /api/quotes every 30 s
 *    until the stream works again
 *  - pause()/resume() for hidden tabs
 */
export class LiveFeed {
  constructor({ onSnapshot, onQuotes, onStatus, onState }) {
    this.onSnapshot = onSnapshot;
    this.onQuotes = onQuotes;
    this.onStatus = onStatus;
    this.onState = onState;
    this.hot = [];
    this.es = null;
    this.failures = 0;
    this.polling = false;
    this.paused = false;
    this.retryTimer = null;
    this.pollTimer = null;
    this.watchdog = null;
    this.gotData = false;
    this.state = 'connecting';
  }

  start(hot = []) {
    this.hot = hot;
    this.paused = false;
    this.connect();
  }

  setHot(hot) {
    this.hot = hot;
  }

  connect() {
    clearTimeout(this.retryTimer);
    clearTimeout(this.watchdog);
    this.closeStream();
    if (this.paused) return;
    if (!this.polling) this.setState(this.failures ? 'reconnecting' : 'connecting');
    const url = 'api/stream' + (this.hot.length ? `?hot=${encodeURIComponent(this.hot.join(','))}` : '');
    let es;
    try {
      es = new EventSource(url);
    } catch {
      this.fail();
      return;
    }
    this.es = es;
    this.gotData = false;
    // The server sends a snapshot right after connecting. If nothing arrives, treat it as a failure.
    this.watchdog = setTimeout(() => {
      if (!this.gotData) this.fail();
    }, 15000);
    es.addEventListener('snapshot', (e) => this.handle(e, this.onSnapshot));
    es.addEventListener('quotes', (e) => this.handle(e, this.onQuotes));
    es.addEventListener('status', (e) => this.handle(e, this.onStatus, false));
    es.onerror = () => this.fail();
  }

  handle(event, callback, countsAsPrice = true) {
    let data;
    try {
      data = JSON.parse(event.data);
    } catch {
      return;
    }
    this.gotData = true;
    if (countsAsPrice || this.state !== 'live') this.ok();
    callback(data);
  }

  ok() {
    clearTimeout(this.watchdog);
    this.failures = 0;
    this.stopPolling();
    this.setState('live');
  }

  fail() {
    clearTimeout(this.watchdog);
    this.closeStream();
    if (this.paused) return;
    this.failures += 1;
    if (this.failures >= 3) this.startPolling();
    const delay = Math.min(30000, 1000 * 2 ** (this.failures - 1)) * (0.75 + Math.random() * 0.5);
    this.setState(this.polling ? 'polling' : 'reconnecting');
    clearTimeout(this.retryTimer);
    this.retryTimer = setTimeout(() => this.connect(), delay);
  }

  startPolling() {
    if (this.polling) return;
    this.polling = true;
    const poll = async () => {
      if (this.paused) return;
      try {
        const data = await api.quotes();
        if (!this.polling) return; // the stream came back meanwhile
        this.setState('polling');
        this.onSnapshot(data, { polled: true });
      } catch {
        this.setState('offline');
      }
    };
    poll();
    this.pollTimer = setInterval(poll, 30000);
  }

  stopPolling() {
    this.polling = false;
    clearInterval(this.pollTimer);
  }

  closeStream() {
    if (this.es) {
      this.es.onerror = null;
      this.es.close();
      this.es = null;
    }
  }

  /** Stops all network activity (tab hidden for a long time). */
  pause() {
    this.paused = true;
    clearTimeout(this.retryTimer);
    clearTimeout(this.watchdog);
    this.closeStream();
    clearInterval(this.pollTimer);
    this.polling = false;
    this.setState('paused');
  }

  /** Reconnects immediately (the server sends a fresh snapshot). */
  resume() {
    if (!this.paused) return;
    this.paused = false;
    this.failures = 0;
    this.connect();
  }

  setState(next) {
    if (this.state === next) return;
    this.state = next;
    this.onState(next);
  }
}
