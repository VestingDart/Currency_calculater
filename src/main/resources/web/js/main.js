/**
 * Bootstrap: loads /api/meta + /api/quotes, restores the saved state (URL hash > localStorage >
 * server defaults), starts all components and the live price stream, and wires the header
 * (connection status, home currency, language, theme) and keyboard shortcuts.
 */
import { h, $, setText, debounce, isTypingTarget } from './dom.js';
import { t, initLang, setLang, getLang, applyStatic } from './i18n.js';
import {
  state, on, emit, load, save, parseHash, writeHash, setPair, setRange, setHome, setConn, RANGES,
  sourcesUnreachable,
} from './state.js';
import { api, LiveFeed } from './api.js';
import { setMeta, getAsset, allAssets, assetName, resolveCode, getProviders, providerName, defaultQuoteFor } from './assets.js';
import { assetIcon, uiIcon } from './icons.js';
import { fmtRelative } from './format.js';
import { initPicker, openPicker } from './pairPicker.js';
import { initHero } from './hero.js';
import { initChart } from './chart.js';
import { initConverter, converterAssets, setConverterAmount } from './converter.js';
import { initWatchlist } from './watchlist.js';
import { initMarketTable } from './marketTable.js';
import { initStatusPanel, openStatusPanel } from './statusPanel.js';

// Only used if /api/meta has no "defaults" (the server normally sends region-specific ones).
const FALLBACK_DEFAULTS = {
  base: 'XAU', quote: 'USD', home: 'USD', range: '1M',
  watchlist: ['EUR/USD', 'XAU/USD', 'BTC/USD', 'XAG/USD', 'BRENT/USD', 'USD/JPY'],
};
const HIDDEN_PAUSE_MS = 5 * 60 * 1000;
const HOT_REFRESH_MS = 5 * 60 * 1000;

let feed = null;

// ------------------------------------------------------------------ start
initLang();
state.lang = getLang();
state.theme = document.documentElement.dataset.theme === 'light' ? 'light' : 'dark';
applyStatic();
wireHeader();
boot();

async function boot(attempt = 0) {
  let meta;
  let quotes = null;
  try {
    const quotesPromise = api.quotes().catch(() => null);
    meta = await api.meta();
    quotes = await quotesPromise;
  } catch (err) {
    showFatal(attempt);
    const delay = Math.min(30000, 2000 * 2 ** attempt);
    setTimeout(() => boot(attempt + 1), delay);
    return;
  }
  hideFatal();
  state.meta = meta;
  setMeta(meta);
  restoreState(meta);
  if (quotes) applySnapshot(quotes, false);

  renderDemoBanner();
  renderHomeSelect();
  renderFooter();

  initPicker();
  initHero(document.getElementById('hero'));
  initChart(document.getElementById('chart-card'));
  initConverter(document.getElementById('converter'));
  initWatchlist(document.getElementById('watchlist'));
  initMarketTable(document.getElementById('markets'));
  initStatusPanel(document.getElementById('status-dialog'));
  document.body.classList.add('is-ready');
  emit('meta', meta);

  startFeed();
  wireHotAssets();
  wireVisibility();
  wireShortcuts();
  window.addEventListener('popstate', applyHash);
  window.addEventListener('hashchange', applyHash);
  setInterval(renderConnAge, 1000);
}

/** URL hash first, then the last viewed pair, then the server defaults. */
function restoreState(meta) {
  const d = { ...FALLBACK_DEFAULTS, ...(meta.defaults || {}) };
  const valid = (code) => !!getAsset(code);
  const savedHome = load('home', null);
  state.home = valid(savedHome) ? savedHome : valid(d.home) ? d.home : 'USD';
  const savedList = load('watchlist', null);
  state.watchlist = Array.isArray(savedList) ? savedList : d.watchlist;
  const savedRange = load('range', null);
  state.range = RANGES.includes(savedRange) ? savedRange : RANGES.includes(d.range) ? d.range : '1M';

  let pair = null;
  const fromHash = parseHash();
  if (fromHash) {
    const base = resolveCode(fromHash.base);
    const quote = resolveCode(fromHash.quote);
    if (base && quote && base !== quote) pair = { base, quote };
    if (fromHash.range) state.range = fromHash.range;
  }
  if (!pair) {
    const saved = load('pair', null);
    if (saved && valid(saved.base) && valid(saved.quote) && saved.base !== saved.quote) pair = saved;
  }
  if (!pair) pair = valid(d.base) && valid(d.quote) ? { base: d.base, quote: d.quote } : { base: 'EUR', quote: 'USD' };
  state.pair = pair;
  writeHash(false);
}

function applyHash() {
  const parsed = parseHash();
  if (!parsed) {
    writeHash(false); // not a pair (e.g. a hand-edited URL): keep the shareable "#BASE-QUOTE/RANGE"
    return;
  }
  const base = resolveCode(parsed.base);
  const quote = resolveCode(parsed.quote);
  if (base && quote && base !== quote) setPair(base, quote, { silent: true });
  if (parsed.range) setRange(parsed.range, { silent: true });
  writeHash(false); // normalise e.g. "#gold-eur" to "#XAU-EUR/1M"
}

// ------------------------------------------------------------------ quotes & live feed
let pendingChanged = new Set();
let pendingAll = false;
let flushScheduled = false;

function applySnapshot(data, notify = true) {
  if (!data || !data.quotes) return;
  state.quotes = { ...data.quotes };
  state.missing = new Set(data.missing || []);
  for (const code of Object.keys(state.quotes)) state.missing.delete(code);
  state.lastUpdate = Date.now();
  pendingAll = true;
  if (notify) scheduleFlush();
  renderConnAge();
}

function applyDelta(data) {
  if (!data || !data.quotes) return;
  for (const [code, q] of Object.entries(data.quotes)) {
    state.quotes[code] = { ...(state.quotes[code] || {}), ...q };
    state.missing.delete(code);
    pendingChanged.add(code);
  }
  state.lastUpdate = Date.now();
  scheduleFlush();
  renderConnAge();
}

/** Batches price updates into one render per animation frame; nothing renders while the tab is hidden. */
function scheduleFlush() {
  if (flushScheduled || document.hidden) return;
  flushScheduled = true;
  requestAnimationFrame(() => {
    flushScheduled = false;
    if (document.hidden) return;
    const changed = pendingAll ? 'all' : pendingChanged;
    pendingAll = false;
    pendingChanged = new Set();
    if (changed === 'all' || changed.size) emit('quotes', changed);
  });
}

function startFeed() {
  feed = new LiveFeed({
    onSnapshot: (data) => applySnapshot(data),
    onQuotes: (data) => applyDelta(data),
    onStatus: (data) => {
      state.status = data;
      emit('status', data);
    },
    onState: (s) => setConn(s),
  });
  feed.start(hotAssets());
  on('conn', renderConn);
  on('status', renderConn);
  renderConn();
}

// ------------------------------------------------------------------ hot assets
function hotAssets() {
  const set = new Set([state.pair.base, state.pair.quote, state.home]);
  for (const key of state.watchlist) for (const code of key.split('/')) if (getAsset(code)) set.add(code);
  for (const code of converterAssets()) if (getAsset(code)) set.add(code);
  set.delete('USD');
  return [...set].sort();
}

let lastHot = '';
let lastHotAt = 0;
function postHot(force = false) {
  if (document.hidden) return;
  const list = hotAssets();
  const key = list.join(',');
  if (!force && key === lastHot && Date.now() - lastHotAt < HOT_REFRESH_MS) return;
  lastHot = key;
  lastHotAt = Date.now();
  if (feed) feed.setHot(list);
  api.hot(list).catch(() => { /* not critical */ });
}

function wireHotAssets() {
  const later = debounce(() => postHot(), 800);
  on('pair', later);
  on('watchlist', later);
  on('home', later);
  on('convAssets', later);
  setInterval(() => postHot(true), HOT_REFRESH_MS);
  postHot(true);
}

// ------------------------------------------------------------------ hidden tab
let pauseTimer = null;
function wireVisibility() {
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) {
      // Stop the stream entirely if the tab stays hidden for a while.
      pauseTimer = setTimeout(() => feed && feed.pause(), HIDDEN_PAUSE_MS);
    } else {
      clearTimeout(pauseTimer);
      if (feed && feed.paused) feed.resume();
      scheduleFlush();
      renderConnAge();
      postHot();
    }
  });
}

// ------------------------------------------------------------------ shortcuts
function openGlobalSearch() {
  const anchor = document.getElementById('search-trigger');
  openPicker({
    anchor,
    mode: 'global',
    current: null,
    onSelect: (sel) => {
      if (typeof sel === 'string') {
        // a single asset: in the home currency (stock indices in their own currency)
        setPair(sel, defaultQuoteFor(sel));
      } else {
        setPair(sel.base, sel.quote);
        if (sel.amount != null) setConverterAmount(sel.amount, sel.unit);
      }
    },
  });
}

function wireShortcuts() {
  document.getElementById('search-trigger').addEventListener('click', openGlobalSearch);
  // the skip link moves focus without touching the URL hash (the hash holds the selected pair)
  document.querySelector('.skip-link').addEventListener('click', (e) => {
    e.preventDefault();
    document.getElementById('main').focus();
  });
  document.addEventListener('keydown', (e) => {
    if ((e.key === 'k' || e.key === 'K') && (e.ctrlKey || e.metaKey) && !e.altKey) {
      e.preventDefault();
      openGlobalSearch();
      return;
    }
    if (e.key === '/' && !e.ctrlKey && !e.metaKey && !e.altKey && !isTypingTarget(e.target)) {
      if (document.querySelector('dialog[open]')) return;
      e.preventDefault();
      openGlobalSearch();
    }
  });
}

// ------------------------------------------------------------------ header
function wireHeader() {
  const themeBtn = document.getElementById('theme-btn');
  themeBtn.addEventListener('click', () => setTheme(state.theme === 'dark' ? 'light' : 'dark'));
  // Until the user picks a theme with the button, follow the system's light/dark setting.
  const systemLight = window.matchMedia ? window.matchMedia('(prefers-color-scheme: light)') : null;
  if (systemLight && systemLight.addEventListener) {
    systemLight.addEventListener('change', (e) => {
      if (load('theme') == null) setTheme(e.matches ? 'light' : 'dark', { persist: false });
    });
  }
  for (const b of document.querySelectorAll('[data-lang]')) {
    b.addEventListener('click', () => changeLang(b.dataset.lang));
  }
  document.getElementById('conn').addEventListener('click', () => openStatusPanel());
  for (const b of document.querySelectorAll('[data-open-status]')) b.addEventListener('click', () => openStatusPanel());
  document.getElementById('home-select').addEventListener('change', (e) => setHome(e.target.value));
  document.getElementById('brand-link').addEventListener('click', (e) => {
    e.preventDefault();
    window.scrollTo({ top: 0, behavior: 'smooth' });
  });
  renderHeaderStatic();
}

function setTheme(theme, { persist = true } = {}) {
  state.theme = theme;
  document.documentElement.dataset.theme = theme;
  if (persist) save('theme', theme);
  renderHeaderStatic();
  emit('theme', theme);
}

function changeLang(lang) {
  if (lang === getLang()) return;
  setLang(lang);
  state.lang = lang;
  applyStatic();
  renderHeaderStatic();
  if (state.meta) {
    renderHomeSelect();
    renderFooter();
    renderDemoBanner();
  }
  emit('lang', lang);
  renderConn();
}

function renderHeaderStatic() {
  const themeBtn = document.getElementById('theme-btn');
  const label = state.theme === 'dark' ? t('theme.toLight') : t('theme.toDark');
  themeBtn.setAttribute('aria-label', label);
  themeBtn.title = label;
  themeBtn.replaceChildren(uiIcon(state.theme === 'dark' ? 'sun' : 'moon', { size: 18 }));
  for (const b of document.querySelectorAll('[data-lang]')) b.setAttribute('aria-pressed', String(b.dataset.lang === getLang()));
  const metaTheme = document.querySelector('meta[name="theme-color"]');
  if (metaTheme) metaTheme.setAttribute('content', state.theme === 'dark' ? '#0b0f17' : '#f3f5f9');
}

function renderHomeSelect() {
  const select = document.getElementById('home-select');
  const fiat = allAssets().filter((a) => a.category === 'FIAT');
  select.replaceChildren(...fiat.map((a) => h('option', { value: a.code, selected: a.code === state.home }, `${a.code} – ${assetName(a)}`)));
  select.value = state.home;
  const flag = document.getElementById('home-flag');
  const asset = getAsset(state.home);
  flag.replaceChildren(asset ? assetIcon(asset, 'xs') : '');
  setText(document.getElementById('home-code'), state.home);
  select.title = t('home.label');
}
on('home', () => renderHomeSelect());

// connection indicator ("Live · updated 3s ago")
/** Connected to the server, but no data source answers: say so instead of "Live". */
function sourcesDown() {
  return (state.conn === 'live' || state.conn === 'polling') && sourcesUnreachable();
}

function renderConn() {
  const el = document.getElementById('conn');
  const down = sourcesDown();
  const label = down ? t('conn.sourcesDown') : t(`conn.${state.conn}`);
  el.dataset.state = down ? 'sources-down' : state.conn;
  setText(document.getElementById('conn-label'), label);
  el.setAttribute('aria-label', `${label}. ${t('status.open')}`);
  el.title = t('status.open');
  renderConnAge();
}

/** "updated 3s ago" - the word "updated" is dropped on narrow screens (CSS: .conn-age-word). */
function renderConnAge() {
  if (document.hidden) return;
  const age = document.getElementById('conn-age');
  if (sourcesDown()) {
    const key = `down|${getLang()}`;
    if (age.dataset.key === key) return;
    age.dataset.key = key;
    age.replaceChildren(t('conn.sourcesDownHint'));
    return;
  }
  const text = state.lastUpdate ? t('conn.updated', { time: '\u0000' }) : '';
  const [word, rest] = text.split('\u0000');
  const key = `${getLang()}|${state.lastUpdate ? fmtRelative(state.lastUpdate) : ''}`;
  if (age.dataset.key === key) return;
  age.dataset.key = key;
  age.replaceChildren(...(text ? [h('span', { class: 'conn-age-word' }, word), fmtRelative(state.lastUpdate), rest || ''] : []));
}

// ------------------------------------------------------------------ banner, footer, fatal error
function renderDemoBanner() {
  const banner = document.getElementById('demo-banner');
  const demo = state.meta && state.meta.app && state.meta.app.mode === 'demo';
  banner.hidden = !demo;
  document.body.classList.toggle('is-demo', !!demo);
}

function renderFooter() {
  const host = document.getElementById('footer-sources');
  const links = getProviders()
    .filter((p) => p.website)
    .map((p) => h('a', { href: p.website, target: '_blank', rel: 'noopener noreferrer' }, providerName(p.id) || p.name));
  const parts = [];
  links.forEach((a, i) => {
    if (i) parts.push(h('span', { class: 'sep', 'aria-hidden': 'true' }, '·'));
    parts.push(a);
  });
  host.replaceChildren(...parts);
  const version = document.getElementById('footer-version');
  const app = (state.meta && state.meta.app) || {};
  setText(version, `${app.name || 'Currency Calculator'} ${app.version ? `v${app.version}` : ''}${app.mode === 'demo' ? ` · ${t('status.modeDemo')}` : ''}`);
}

function showFatal(attempt) {
  const el = document.getElementById('fatal');
  el.hidden = false;
  setText(el.querySelector('.fatal-text'), attempt > 0 ? t('fatal.retrying') : t('fatal.text'));
  setConn('offline');
  renderConn();
}

function hideFatal() {
  document.getElementById('fatal').hidden = true;
}

document.getElementById('fatal-retry').addEventListener('click', () => location.reload());
