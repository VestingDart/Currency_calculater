/**
 * Watchlist: tiles for favourite pairs with price, change and an intraday sparkline.
 * Click a tile to load the pair; × removes it; the ☆ on the hero card adds the current pair.
 * Sparklines use /api/history?range=1D (cached ~2 min) and fall back to the quotes' spark data.
 */
import { h, setText, flash } from './dom.js';
import { t } from './i18n.js';
import { state, on, setPair, setWatchlist, toggleWatch, pairKey } from './state.js';
import { getAsset, assetName, pairQuote, pairSpark } from './assets.js';
import { getHistory, normalizePoints } from './api.js';
import { pairIcon, uiIcon, trendArrow } from './icons.js';
import { fmtPrice, fmtPct, smartDigits, direction } from './format.js';
import { sparkline, updateSparkline } from './sparkline.js';

const SPARK_MAX_AGE = 2 * 60 * 1000;

let els = {};
/** key -> { li, main, price, change, spark, lastPrice, history: number[] | null } */
const tiles = new Map();
let refreshTimer = null;

export function initWatchlist(root) {
  const heading = h('h2', { id: 'wl-heading', class: 'card-title' });
  const count = h('span', { class: 'count-badge' });
  const addBtn = h('button', { type: 'button', class: 'btn btn-sm btn-ghost', onclick: () => toggleWatch(state.pair.base, state.pair.quote) });
  const list = h('ul', { class: 'wl-list', role: 'list' });
  const empty = h('div', { class: 'wl-empty', hidden: true });
  root.replaceChildren(h('div', { class: 'card-head' }, h('div', { class: 'card-title-row' }, heading, count), addBtn), list, empty);
  root.classList.remove('is-skeleton');
  els = { root, heading, count, addBtn, list, empty };

  on('watchlist', render);
  on('lang', render);
  on('pair', () => {
    markActive();
    renderAddButton();
  });
  on('quotes', (changed) => updatePrices(changed));
  render();

  // refresh 1D sparklines every two minutes while the page is visible
  refreshTimer = setInterval(() => {
    if (!document.hidden) loadSparks(true);
  }, SPARK_MAX_AGE);
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) loadSparks(false);
  });
}

function parseKey(key) {
  const [base, quote] = String(key).split('/');
  return { base, quote };
}

function render() {
  setText(els.heading, t('watch.title'));
  const keys = state.watchlist.filter((k) => {
    const { base, quote } = parseKey(k);
    return getAsset(base) && getAsset(quote) && base !== quote;
  });
  setText(els.count, String(keys.length));
  els.count.setAttribute('aria-label', t('watch.count', { n: keys.length }));
  renderAddButton();

  // keep existing tiles (their sparkline data) and rebuild the list in order
  for (const key of [...tiles.keys()]) if (!keys.includes(key)) tiles.delete(key);
  const items = keys.map((key) => {
    const tile = tiles.get(key) || createTile(key);
    tiles.set(key, tile);
    renderTileStatic(tile, key);
    return tile.li;
  });
  els.list.replaceChildren(...items);
  els.empty.hidden = keys.length > 0;
  if (!keys.length) {
    els.empty.replaceChildren(
      h('div', { class: 'wl-empty-icon' }, uiIcon('star', { size: 22 })),
      h('p', { class: 'wl-empty-title' }, t('watch.emptyTitle')),
      h('p', { class: 'wl-empty-text' }, t('watch.emptyText')),
    );
  }
  markActive();
  updatePrices('all');
  loadSparks(false);
}

function renderAddButton() {
  const { base, quote } = state.pair;
  const watched = state.watchlist.includes(pairKey(base, quote));
  els.addBtn.replaceChildren(uiIcon(watched ? 'check' : 'plus', { size: 16 }), h('span', null, watched ? t('watch.inList') : t('watch.addShort')));
  els.addBtn.setAttribute('aria-pressed', String(watched));
  els.addBtn.title = watched ? t('watch.remove', { pair: `${base}/${quote}` }) : t('watch.add', { pair: `${base}/${quote}` });
}

function createTile(key) {
  const { base, quote } = parseKey(key);
  const name = h('span', { class: 'wl-pair' });
  const sub = h('span', { class: 'wl-sub' });
  const price = h('span', { class: 'wl-price' });
  const change = h('span', { class: 'chg chg-pill' });
  const spark = sparkline([], { width: 76, height: 30 });
  const main = h('button', { type: 'button', class: 'wl-main', onclick: () => setPair(base, quote) },
    pairIcon(getAsset(base), getAsset(quote), 'md'),
    h('span', { class: 'wl-names' }, name, sub),
    h('span', { class: 'wl-spark' }, spark),
    h('span', { class: 'wl-nums' }, price, change));
  const remove = h('button', {
    type: 'button',
    class: 'wl-remove icon-btn icon-btn-xs',
    onclick: () => setWatchlist(state.watchlist.filter((k) => k !== key)),
  }, uiIcon('close', { size: 14 }));
  const li = h('li', { class: 'wl-item', dataset: { key } }, main, remove);
  return { li, main, name, sub, price, change, spark, remove, lastPrice: null, history: null, loading: false };
}

function renderTileStatic(tile, key) {
  const { base, quote } = parseKey(key);
  setText(tile.name, `${base}/${quote}`);
  setText(tile.sub, `${assetName(base)} · ${assetName(quote)}`);
  tile.remove.setAttribute('aria-label', t('watch.remove', { pair: `${base}/${quote}` }));
  tile.remove.title = t('watch.remove', { pair: `${base}/${quote}` });
}

function markActive() {
  const current = pairKey(state.pair.base, state.pair.quote);
  for (const [key, tile] of tiles) {
    const active = key === current;
    tile.li.classList.toggle('is-active', active);
    if (active) tile.main.setAttribute('aria-current', 'true');
    else tile.main.removeAttribute('aria-current');
  }
}

function updatePrices(changed) {
  for (const [key, tile] of tiles) {
    const { base, quote } = parseKey(key);
    if (changed !== 'all' && !changed.has(base) && !changed.has(quote)) continue;
    const pq = pairQuote(base, quote);
    if (!pq.ok) {
      setText(tile.price, t('common.na'));
      tile.change.className = 'chg chg-pill chg-none';
      tile.change.replaceChildren('—');
      tile.li.classList.add('is-missing');
      tile.main.setAttribute('aria-label', `${base}/${quote}: ${t('common.naLong')}`);
      updateSparkline(tile.spark, []);
      continue;
    }
    tile.li.classList.remove('is-missing');
    const digits = smartDigits(pq.price);
    setText(tile.price, fmtPrice(pq.price, digits));
    if (tile.lastPrice != null && pq.price !== tile.lastPrice && changed !== 'all') flash(tile.price, pq.price > tile.lastPrice ? 'up' : 'down');
    tile.lastPrice = pq.price;
    const dir = direction(pq.changePct);
    tile.dir = dir;
    tile.change.className = `chg chg-pill ${dir ? `chg-${dir}` : 'chg-none'}`;
    tile.change.replaceChildren(dir ? trendArrow(dir) : '', fmtPct(pq.changePct));
    tile.main.setAttribute('aria-label', `${base}/${quote}, ${assetName(base)} ${t('pair.in')} ${assetName(quote)}: ${fmtPrice(pq.price, digits)} ${quote}, ${fmtPct(pq.changePct)}`);
    drawSpark(tile, base, quote, pq.price);
  }
}

/** Sparkline: 1D history if we have it (last point follows the live price), else the quotes' spark. */
function drawSpark(tile, base, quote, livePrice) {
  let values;
  if (tile.history && tile.history.length > 1) {
    values = tile.history.slice();
    values[values.length - 1] = livePrice;
  } else {
    values = pairSpark(base, quote);
  }
  // same color as the change pill next to it (change vs. previous close)
  updateSparkline(tile.spark, values, tile.dir);
}

let queue = [];
let running = 0;
function loadSparks(force) {
  queue = [];
  for (const [key, tile] of tiles) {
    if (tile.loading) continue;
    if (!force && tile.history && Date.now() - (tile.historyAt || 0) < SPARK_MAX_AGE) continue;
    queue.push(key);
  }
  pump();
}

function pump() {
  while (running < 2 && queue.length) {
    const key = queue.shift();
    const tile = tiles.get(key);
    if (!tile) continue;
    const { base, quote } = parseKey(key);
    running += 1;
    tile.loading = true;
    getHistory(base, quote, '1D', { maxAge: SPARK_MAX_AGE })
      .then((data) => {
        const pts = normalizePoints(data && data.points);
        tile.history = pts.length > 1 ? pts.map((p) => p.v) : null;
        tile.historyAt = Date.now();
      })
      .catch(() => {
        tile.history = null;
        tile.historyAt = Date.now();
      })
      .finally(() => {
        tile.loading = false;
        running -= 1;
        const pq = pairQuote(base, quote);
        if (pq.ok && tiles.get(key) === tile) drawSpark(tile, base, quote, pq.price);
        pump();
      });
  }
}

export function stopWatchlistTimers() {
  clearInterval(refreshTimer);
}
