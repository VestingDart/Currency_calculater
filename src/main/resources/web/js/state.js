/**
 * Application state: one plain object, a tiny event bus, persistence (localStorage)
 * and the URL hash (#XAU-EUR/1M) so that links are shareable and back/forward works.
 *
 * Components never change `state` directly - they call the setters below, which persist the
 * change and emit an event. Components subscribe with on('pair', fn) etc.
 *
 * Events:  meta, quotes (Set of changed codes), pair, range, home, watchlist, lang, theme,
 *          status, conn (connection state)
 */

export const RANGES = ['1D', '1W', '1M', '3M', '1Y', '5Y', 'MAX'];

export const state = {
  meta: null,
  /** code -> quote object as delivered by /api/quotes */
  quotes: {},
  /** codes that currently have no price */
  missing: new Set(),
  /** client time (ms) of the last price data we received */
  lastUpdate: 0,
  status: null,
  pair: { base: 'XAU', quote: 'EUR' },
  range: '1M',
  home: 'EUR',
  theme: 'dark',
  lang: 'en',
  /** ["EUR/USD", ...] */
  watchlist: [],
  /** connecting | live | reconnecting | polling | paused | offline */
  conn: 'connecting',
};

// ------------------------------------------------------------------ event bus
const listeners = new Map();

/** Subscribes to an event; returns an unsubscribe function. */
export function on(type, fn) {
  if (!listeners.has(type)) listeners.set(type, new Set());
  listeners.get(type).add(fn);
  return () => listeners.get(type).delete(fn);
}

export function emit(type, detail) {
  const set = listeners.get(type);
  if (!set) return;
  for (const fn of [...set]) {
    try {
      fn(detail);
    } catch (err) {
      // One broken component must not stop the others from updating.
      console.error(`[${type}] listener failed`, err);
    }
  }
}

// ------------------------------------------------------------------ persistence
const PREFIX = 'cc.';

export function load(key, fallback) {
  try {
    const raw = localStorage.getItem(PREFIX + key);
    return raw == null ? fallback : JSON.parse(raw);
  } catch {
    return fallback;
  }
}

export function save(key, value) {
  try {
    localStorage.setItem(PREFIX + key, JSON.stringify(value));
  } catch {
    /* private mode / storage full - the app still works, just without persistence */
  }
}

// ------------------------------------------------------------------ URL hash
/** "#XAU-EUR/1M" -> { base: "XAU", quote: "EUR", range: "1M" } (raw, unresolved strings). */
export function parseHash(hash = location.hash) {
  const text = decodeURIComponent(String(hash || '').replace(/^#\/?/, '')).trim();
  if (!text) return null;
  const [pairPart, rangePart] = text.split('/');
  const m = /^([^-\s]+)-([^-\s]+)$/.exec(pairPart || '');
  if (!m) return null;
  const range = (rangePart || '').toUpperCase();
  return { base: m[1], quote: m[2], range: RANGES.includes(range) ? range : null };
}

function hashFor(pair = state.pair, range = state.range) {
  return `#${pair.base}-${pair.quote}/${range}`;
}

/** Writes the current pair/range into the URL. push=true creates a history entry. */
export function writeHash(push) {
  const next = hashFor();
  if (location.hash === next) return;
  if (push) history.pushState(null, '', next);
  else history.replaceState(null, '', next);
}

// ------------------------------------------------------------------ setters
/**
 * Selects the pair shown in hero, chart and converter.
 * opts.push   - add a browser history entry (default true)
 * opts.silent - do not touch the URL (used when applying a URL change)
 */
export function setPair(base, quote, { push = true, silent = false } = {}) {
  if (!base || !quote) return;
  if (base === quote) return;
  const changed = base !== state.pair.base || quote !== state.pair.quote;
  state.pair = { base, quote };
  save('pair', state.pair);
  if (!silent) writeHash(push);
  if (changed) emit('pair', state.pair);
}

export function swapPair() {
  setPair(state.pair.quote, state.pair.base);
}

export function setRange(range, { silent = false } = {}) {
  if (!RANGES.includes(range) || range === state.range) return;
  state.range = range;
  save('range', range);
  if (!silent) writeHash(false);
  emit('range', range);
}

export function setHome(code) {
  if (!code || code === state.home) return;
  state.home = code;
  save('home', code);
  emit('home', code);
}

export const pairKey = (base, quote) => `${base}/${quote}`;

export function isWatched(base, quote) {
  return state.watchlist.includes(pairKey(base, quote));
}

/** Adds or removes a pair; returns true if the pair is now on the watchlist. */
export function toggleWatch(base, quote) {
  const key = pairKey(base, quote);
  const list = state.watchlist.filter((k) => k !== key);
  const added = list.length === state.watchlist.length;
  if (added) list.push(key);
  setWatchlist(list);
  return added;
}

export function setWatchlist(list) {
  state.watchlist = [...new Set(list)];
  save('watchlist', state.watchlist);
  emit('watchlist', state.watchlist);
}

export function setConn(conn) {
  if (state.conn === conn) return;
  state.conn = conn;
  emit('conn', conn);
}

/**
 * True when the server runs on live data but none of its data sources answers right now: every
 * one has failed recently or is paused after rate limiting (from the last status event).
 */
export function sourcesUnreachable() {
  const s = state.status;
  if (!s || s.mode !== 'live' || !Array.isArray(s.providers) || !s.providers.length) return false;
  return s.providers.every((p) => p.state === 'down' || p.state === 'cooldown');
}
