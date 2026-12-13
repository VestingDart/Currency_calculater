/**
 * Price chart (TradingView Lightweight Charts v5, global `LightweightCharts`).
 *
 *  - Range tabs 1D … MAX load /api/history (cached in api.js).
 *  - One area series, colored by the direction of the visible period (up / down).
 *  - Crosshair tooltip (date + value + change vs. period start), keyboard navigation
 *    (focus the chart, then ← / →), and a table view as the accessible twin of the chart.
 *  - Range stats (open, high, low, last, change) and live updates of the last point.
 *  - First load shows a skeleton; later loads keep the previous chart dimmed (no layout jump).
 */
import { h, setText, clear, prefersReducedMotion } from './dom.js';
import { t, getLang } from './i18n.js';
import { state, on, setRange, RANGES, sourcesUnreachable } from './state.js';
import { getHistory, normalizePoints } from './api.js';
import { assetName, pairQuote } from './assets.js';
import { fmtPrice, fmtPct, smartDigits, fmtPointTime, dtf, direction } from './format.js';
import { uiIcon, trendArrow } from './icons.js';

const INTRADAY = new Set(['1D', '1W', '1M']);

let LW = null;
let chart = null;
let series = null;
let openLine = null;
let els = {};
let points = []; // [{ t: ms, v: number }]
let view = { base: null, quote: null, range: null, intraday: false, digits: 2, dir: 'up' };
let loadToken = 0;
/** Why the chart shows a message instead of a line: empty | noPrice | offline | error | lib (null: no message). */
let failReason = null;
let showTable = false;
let kbIndex = -1;

// ------------------------------------------------------------------ helpers
const cssVar = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();

/** "#43dd9a" + 0.2 -> "rgba(67, 221, 154, 0.2)" */
function withAlpha(color, alpha) {
  const m = /^#([0-9a-f]{6})$/i.exec(color);
  if (!m) return color;
  const n = parseInt(m[1], 16);
  return `rgba(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}, ${alpha})`;
}

const toChartTime = (ms) => Math.floor(ms / 1000);

// ------------------------------------------------------------------ init
export function initChart(root) {
  LW = window.LightweightCharts || null;
  const heading = h('h2', { id: 'chart-heading', class: 'sr-only' });
  const tabs = h('div', { class: 'seg range-tabs', role: 'radiogroup' });
  for (const r of RANGES) {
    const b = h('button', { type: 'button', role: 'radio', class: 'seg-btn', dataset: { range: r } });
    b.addEventListener('click', () => setRange(r));
    tabs.append(b);
  }
  tabs.addEventListener('keydown', onTabsKey);

  const summary = h('div', { class: 'chart-summary' });
  const tableBtn = h('button', { type: 'button', class: 'icon-btn', 'aria-pressed': 'false', onclick: toggleTable }, uiIcon('table', { size: 18 }));

  // a group, not an image: the library puts a (focusable) attribution link inside
  const host = h('div', { class: 'chart-host', tabindex: '0', role: 'group' });
  const tip = h('div', { class: 'chart-tip', hidden: true, 'aria-hidden': 'true' });
  const skeleton = h('div', { class: 'chart-overlay chart-skeleton', 'aria-hidden': 'true' });
  skeleton.innerHTML = '<svg viewBox="0 0 400 160" preserveAspectRatio="none"><path d="M0 120 C40 112 60 80 100 88 S160 120 200 96 S260 40 300 52 S360 70 400 36 L400 160 L0 160Z"/></svg>';
  const spinner = h('div', { class: 'chart-spinner', hidden: true, 'aria-hidden': 'true' });
  const message = h('div', { class: 'chart-overlay chart-message', hidden: true });
  const tableWrap = h('div', { class: 'chart-table-wrap', hidden: true, tabindex: '0' });
  const live = h('div', { class: 'sr-only', 'aria-live': 'polite' });
  const body = h('div', { class: 'chart-body is-loading' }, host, tip, skeleton, spinner, message, tableWrap, live);

  const stats = h('dl', { class: 'stats' });
  for (const key of ['open', 'high', 'low', 'last', 'change']) {
    stats.append(h('div', { class: `stat stat-${key}` }, h('dt', null), h('dd', null, h('span', { class: 'sk-text' }))));
  }

  root.replaceChildren(heading, h('div', { class: 'chart-head' }, tabs, summary, tableBtn), body, stats);
  root.classList.remove('is-skeleton');
  els = { root, heading, tabs, summary, tableBtn, host, tip, skeleton, spinner, message, tableWrap, live, body, stats };

  createChart();
  host.addEventListener('keydown', onChartKey);
  host.addEventListener('focus', () => {
    if (points.length && kbIndex < 0) moveCrosshair(points.length - 1);
  });
  host.addEventListener('blur', () => {
    kbIndex = -1;
    if (chart) chart.clearCrosshairPosition();
    hideTip();
  });

  on('pair', () => load());
  on('range', () => {
    syncTabs();
    load();
  });
  on('quotes', onQuotes);
  on('theme', applyTheme);
  on('lang', onLang);
  on('status', onStatus);

  syncTabs();
  renderStatic();
  load();
}

function createChart() {
  if (!LW) {
    failReason = 'lib';
    showMessage();
    return;
  }
  chart = LW.createChart(els.host, {
    autoSize: true,
    layout: {
      background: { type: LW.ColorType.Solid, color: 'transparent' },
      textColor: cssVar('--chart-text'),
      fontSize: 11,
      fontFamily: getComputedStyle(document.body).fontFamily,
      attributionLogo: true, // required by the library's Apache-2.0 licence (TradingView attribution)
    },
    grid: {
      vertLines: { visible: false },
      horzLines: { color: cssVar('--chart-grid'), style: LW.LineStyle.Solid },
    },
    rightPriceScale: { borderVisible: false, scaleMargins: { top: 0.14, bottom: 0.08 }, entireTextOnly: true },
    timeScale: {
      borderVisible: false,
      fixLeftEdge: true,
      fixRightEdge: true,
      lockVisibleTimeRangeOnResize: true,
      rightOffset: 0,
      tickMarkFormatter: tickFormatter,
    },
    crosshair: {
      mode: LW.CrosshairMode.Magnet,
      vertLine: { color: cssVar('--chart-crosshair'), width: 1, style: LW.LineStyle.Solid, labelVisible: false },
      horzLine: { color: cssVar('--chart-crosshair'), width: 1, style: LW.LineStyle.Dashed, labelBackgroundColor: cssVar('--chart-label-bg') },
    },
    localization: {
      locale: getLang(),
      priceFormatter: (p) => fmtPrice(p, view.digits),
      timeFormatter: (time) => fmtPointTime(time * 1000, view.intraday),
    },
    // The page must keep scrolling with the mouse wheel / vertical swipes over the chart.
    handleScroll: { mouseWheel: false, pressedMouseMove: true, horzTouchDrag: true, vertTouchDrag: false },
    handleScale: { mouseWheel: false, pinch: true, axisPressedMouseMove: true, axisDoubleClickReset: true },
  });
  series = chart.addSeries(LW.AreaSeries, {
    lineWidth: 2,
    lineType: LW.LineType.Simple,
    priceLineVisible: true,
    priceLineWidth: 1,
    priceLineStyle: LW.LineStyle.Dotted,
    lastValueVisible: true,
    crosshairMarkerRadius: 4.5,
    crosshairMarkerBorderWidth: 2,
    lastPriceAnimation: prefersReducedMotion() ? LW.LastPriceAnimationMode.Disabled : LW.LastPriceAnimationMode.OnDataUpdate,
  });
  chart.subscribeCrosshairMove(onCrosshair);
  applyTheme();
}

/** Axis labels in the UI language (local time zone). */
function tickFormatter(time, type) {
  const d = new Date(time * 1000);
  // daily points sit at midnight UTC of their day (see fmtPointTime)
  const zone = view.intraday ? {} : { timeZone: 'UTC' };
  switch (type) {
    case 0: return dtf({ year: 'numeric', ...zone }).format(d);
    case 1: return dtf({ month: 'short', ...zone }).format(d);
    case 2: return dtf({ day: 'numeric', month: 'short', ...zone }).format(d);
    case 3: return dtf({ hour: '2-digit', minute: '2-digit' }).format(d);
    default: return dtf({ hour: '2-digit', minute: '2-digit', second: '2-digit' }).format(d);
  }
}

// ------------------------------------------------------------------ theme & language
function applyTheme() {
  if (!chart) return;
  chart.applyOptions({
    layout: { textColor: cssVar('--chart-text') },
    grid: { horzLines: { color: cssVar('--chart-grid') } },
    crosshair: {
      vertLine: { color: cssVar('--chart-crosshair') },
      horzLine: { color: cssVar('--chart-crosshair'), labelBackgroundColor: cssVar('--chart-label-bg') },
    },
  });
  applySeriesColors();
  if (openLine) openLine.applyOptions({ color: cssVar('--chart-ref') });
}

function applySeriesColors() {
  if (!series) return;
  const color = cssVar(view.dir === 'down' ? '--down' : '--up');
  const surface = cssVar('--surface');
  series.applyOptions({
    lineColor: color,
    topColor: withAlpha(color, document.documentElement.dataset.theme === 'light' ? 0.2 : 0.26),
    bottomColor: withAlpha(color, 0.01),
    crosshairMarkerBackgroundColor: color,
    crosshairMarkerBorderColor: surface,
    priceLineColor: withAlpha(color, 0.7),
  });
}

function onLang() {
  renderStatic();
  if (chart) {
    chart.applyOptions({ localization: { locale: getLang() } });
    // re-applying the formatter forces the scales to re-render in the new language
    series.applyOptions({ priceFormat: priceFormat() });
  }
  if (openLine) openLine.applyOptions({ title: t('chart.open') });
  updateSummary();
  updateStats();
  updateAria();
  if (showTable) renderTable();
  if (!els.message.hidden && failReason) showMessage();
}

function renderStatic() {
  els.tabs.setAttribute('aria-label', t('chart.range'));
  for (const b of els.tabs.children) {
    b.textContent = t(`range.${b.dataset.range}`);
    b.title = t(`range.long.${b.dataset.range}`);
    b.setAttribute('aria-label', t(`range.long.${b.dataset.range}`));
  }
  const labels = { open: t('stats.open'), high: t('stats.high'), low: t('stats.low'), last: t('stats.last'), change: t('stats.change') };
  for (const [key, label] of Object.entries(labels)) setText(els.stats.querySelector(`.stat-${key} dt`), label);
  const tableLabel = showTable ? t('chart.showChart') : t('chart.showTable');
  els.tableBtn.setAttribute('aria-label', tableLabel);
  els.tableBtn.title = tableLabel;
  setText(els.heading, t('chart.heading', { pair: `${state.pair.base}/${state.pair.quote}` }));
}

function syncTabs() {
  for (const b of els.tabs.children) {
    const on = b.dataset.range === state.range;
    b.setAttribute('aria-checked', String(on));
    b.tabIndex = on ? 0 : -1;
  }
}

function onTabsKey(e) {
  const keys = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1, Home: -99, End: 99 };
  if (!(e.key in keys)) return;
  e.preventDefault();
  const i = RANGES.indexOf(state.range);
  let next = keys[e.key] === -99 ? 0 : keys[e.key] === 99 ? RANGES.length - 1 : (i + keys[e.key] + RANGES.length) % RANGES.length;
  setRange(RANGES[next]);
  els.tabs.children[next].focus();
}

// ------------------------------------------------------------------ loading
async function load() {
  const { base, quote } = state.pair;
  const range = state.range;
  const token = ++loadToken;
  setText(els.heading, t('chart.heading', { pair: `${base}/${quote}` }));
  const samePair = view.base === base && view.quote === quote;
  setBusy(points.length ? 'dim' : 'skeleton');
  if (!samePair) hideTip();
  try {
    const data = await getHistory(base, quote, range);
    if (token !== loadToken) return;
    const pts = normalizePoints(data && data.points);
    if (pts.length < 2) {
      fail('empty', { base, quote, range });
      return;
    }
    view = { ...view, base, quote, range, intraday: data.intraday ?? INTRADAY.has(range) };
    points = pts;
    failReason = null;
    appendLivePoint();
    draw();
    setBusy(null);
  } catch (err) {
    if (token !== loadToken) return;
    fail(err && (err.status === 503 || err.status === 404) ? 'empty' : 'error', { base, quote, range });
  }
}

function fail(kind, { base, quote, range }) {
  failReason = kind === 'empty' ? emptyReason(base, quote) : kind;
  view = { ...view, base, quote, range };
  points = [];
  if (series) series.setData([]);
  if (openLine) {
    series.removePriceLine(openLine);
    openLine = null;
  }
  setBusy(null);
  showMessage();
  updateSummary();
  updateStats();
  updateAria();
  if (showTable) renderTable();
}

/** Status events say whether any data source answers: reload once one does, or explain the gap. */
function onStatus() {
  if (failReason === 'offline' && !sourcesUnreachable()) {
    load();
  } else if ((failReason === 'empty' || failReason === 'noPrice') && sourcesUnreachable()) {
    failReason = 'offline';
    showMessage();
  }
}

/** No history: because no source answers at all, because this pair has no price either, or just none. */
function emptyReason(base, quote) {
  if (sourcesUnreachable()) return 'offline';
  if (state.missing.has(base) || state.missing.has(quote)) return 'noPrice';
  return 'empty';
}

function setBusy(mode) {
  els.body.classList.toggle('is-loading', mode === 'skeleton');
  els.body.classList.toggle('is-refreshing', mode === 'dim');
  els.skeleton.hidden = mode !== 'skeleton';
  els.spinner.hidden = mode !== 'dim';
  els.body.setAttribute('aria-busy', String(!!mode));
  if (mode) {
    els.message.hidden = true;
    els.message.dataset.kind = '';
  }
}

const MESSAGES = {
  empty: { title: 'chart.empty', sub: 'chart.emptyHint' },
  noPrice: { title: 'chart.empty', sub: 'chart.noPriceHint' },
  offline: { title: 'chart.sourcesDown', sub: 'chart.sourcesDownHint', retry: true },
  error: { title: 'chart.error', retry: true },
  lib: { title: 'chart.libMissing' },
};

function showMessage() {
  const msg = MESSAGES[failReason] || MESSAGES.error;
  const kind = failReason === 'empty' || failReason === 'noPrice' ? 'empty' : 'error';
  els.message.hidden = false;
  els.message.dataset.kind = kind;
  const parts = [
    h('div', { class: 'chart-message-icon' }, uiIcon(kind === 'empty' ? 'chart' : 'wifiOff', { size: 26 })),
    h('p', { class: 'chart-message-title' }, t(msg.title)),
  ];
  if (msg.sub) parts.push(h('p', { class: 'chart-message-sub' }, t(msg.sub)));
  if (msg.retry) {
    parts.push(h('button', { type: 'button', class: 'btn btn-sm', onclick: () => load() }, uiIcon('refresh', { size: 16 }), t('common.retry')));
  }
  els.message.replaceChildren(...parts);
}

// ------------------------------------------------------------------ drawing
function priceFormat() {
  const digits = view.digits;
  return { type: 'custom', minMove: Number((10 ** -digits).toFixed(digits)), formatter: (p) => fmtPrice(p, digits) };
}

function draw() {
  if (!series) return;
  els.message.hidden = true;
  const last = points[points.length - 1].v;
  view.digits = smartDigits(last);
  view.dir = last >= points[0].v ? 'up' : 'down';
  series.applyOptions({ priceFormat: priceFormat() });
  applySeriesColors();
  chart.applyOptions({ timeScale: { timeVisible: view.intraday, secondsVisible: false } });
  series.setData(points.map((p) => ({ time: toChartTime(p.t), value: p.v })));
  chart.timeScale().fitContent();
  const ref = { price: points[0].v, color: cssVar('--chart-ref'), lineWidth: 1, lineStyle: LW.LineStyle.Dashed, axisLabelVisible: true, title: t('chart.open') };
  if (openLine) openLine.applyOptions(ref);
  else openLine = series.createPriceLine(ref);
  kbIndex = -1;
  updateSummary();
  updateStats();
  updateAria();
  if (showTable) renderTable();
}

/** If the live price is newer than the last history point, show it as the last point. */
function appendLivePoint() {
  const pq = pairQuote(view.base, view.quote);
  if (!pq.ok || !points.length) return;
  const last = points[points.length - 1];
  const now = Date.now();
  if (now - last.t > spacing() && now > last.t) points.push({ t: now, v: pq.price });
  else last.v = pq.price;
}

/** Typical distance between points (median of the last gaps). */
function spacing() {
  const n = points.length;
  if (n < 3) return 60000;
  const gaps = [];
  for (let i = Math.max(1, n - 12); i < n; i++) gaps.push(points[i].t - points[i - 1].t);
  gaps.sort((a, b) => a - b);
  return Math.max(30000, gaps[Math.floor(gaps.length / 2)]);
}

function onQuotes(changed) {
  if (!series || !points.length) return;
  const { base, quote, range } = view;
  if (state.pair.base !== base || state.pair.quote !== quote || state.range !== range) return;
  if (changed !== 'all' && !changed.has(base) && !changed.has(quote)) return;
  const pq = pairQuote(base, quote);
  if (!pq.ok) return;
  const last = points[points.length - 1];
  const now = Date.now();
  let point;
  if (now - last.t >= spacing() && toChartTime(now) > toChartTime(last.t)) {
    point = { t: now, v: pq.price };
    points.push(point);
  } else {
    last.v = pq.price;
    point = last;
  }
  try {
    series.update({ time: toChartTime(point.t), value: point.v });
  } catch {
    return;
  }
  const dir = point.v >= points[0].v ? 'up' : 'down';
  if (dir !== view.dir) {
    view.dir = dir;
    applySeriesColors();
  }
  updateSummary();
  updateStats();
}

// ------------------------------------------------------------------ summary, stats, a11y
function rangeStats() {
  if (!points.length) return null;
  let high = -Infinity;
  let low = Infinity;
  for (const p of points) {
    if (p.v > high) high = p.v;
    if (p.v < low) low = p.v;
  }
  const first = points[0].v;
  const last = points[points.length - 1].v;
  return { first, last, high, low, changePct: (last / first - 1) * 100 };
}

function updateSummary() {
  const s = rangeStats();
  if (!s) {
    els.summary.replaceChildren();
    return;
  }
  const dir = direction(s.changePct);
  els.summary.replaceChildren(
    h('span', { class: `chg chg-pill chg-${dir}` }, trendArrow(dir), fmtPct(s.changePct)),
    h('span', { class: 'chart-summary-label' }, t(`range.period.${view.range}`)),
  );
}

function updateStats() {
  const s = rangeStats();
  const values = s
    ? { open: fmtPrice(s.first, view.digits), high: fmtPrice(s.high, view.digits), low: fmtPrice(s.low, view.digits), last: fmtPrice(s.last, view.digits), change: fmtPct(s.changePct) }
    : { open: '—', high: '—', low: '—', last: '—', change: '—' };
  for (const [key, text] of Object.entries(values)) {
    const dd = els.stats.querySelector(`.stat-${key} dd`);
    if (dd.firstElementChild && dd.firstElementChild.classList.contains('sk-text')) dd.replaceChildren();
    setText(dd, text);
    if (key === 'change') {
      const dir = s ? direction(s.changePct) : null;
      dd.className = dir ? `chg-text chg-${dir}` : '';
    }
  }
}

function updateAria() {
  const { base, quote } = state.pair;
  const s = rangeStats();
  const pairText = t('pair.heading', { base: assetName(base), quote: assetName(quote) });
  const label = s
    ? t('chart.aria', {
      pair: pairText,
      period: t(`range.long.${view.range}`),
      from: fmtPrice(s.first, view.digits),
      to: fmtPrice(s.last, view.digits),
      change: fmtPct(s.changePct),
      low: fmtPrice(s.low, view.digits),
      high: fmtPrice(s.high, view.digits),
    })
    : `${pairText}: ${t('chart.empty')}`;
  els.host.setAttribute('aria-label', `${label} ${t('chart.keyboardHint')}`);
}

// ------------------------------------------------------------------ crosshair tooltip
function onCrosshair(param) {
  if (!param || !param.point || param.time == null || !series) {
    if (kbIndex < 0) hideTip();
    return;
  }
  const data = param.seriesData.get(series);
  if (!data || data.value == null) {
    hideTip();
    return;
  }
  showTip(param.point.x, Number(param.time) * 1000, data.value);
}

function showTip(x, ms, value) {
  const first = points.length ? points[0].v : value;
  const pct = (value / first - 1) * 100;
  const dir = direction(pct);
  els.tip.replaceChildren(
    h('span', { class: 'tip-value' }, `${fmtPrice(value, view.digits)} ${view.quote || ''}`),
    h('span', { class: `tip-change chg-text chg-${dir}` }, fmtPct(pct)),
    h('span', { class: 'tip-time' }, fmtPointTime(ms, view.intraday)),
  );
  els.tip.hidden = false;
  const bodyWidth = els.body.clientWidth;
  const tipWidth = els.tip.offsetWidth;
  const left = Math.max(6, Math.min(bodyWidth - tipWidth - 64, x - tipWidth / 2));
  els.tip.style.transform = `translateX(${Math.round(left)}px)`;
}

function hideTip() {
  els.tip.hidden = true;
}

function onChartKey(e) {
  if (!points.length || !chart) return;
  const steps = { ArrowLeft: -1, ArrowRight: 1, PageUp: -10, PageDown: 10 };
  let idx = kbIndex < 0 ? points.length - 1 : kbIndex;
  if (e.key in steps) idx += steps[e.key] * (e.shiftKey ? 10 : 1);
  else if (e.key === 'Home') idx = 0;
  else if (e.key === 'End') idx = points.length - 1;
  else if (e.key === 'Escape') {
    kbIndex = -1;
    chart.clearCrosshairPosition();
    hideTip();
    return;
  } else return;
  e.preventDefault();
  moveCrosshair(Math.max(0, Math.min(points.length - 1, idx)));
}

function moveCrosshair(idx) {
  kbIndex = idx;
  const p = points[idx];
  chart.setCrosshairPosition(p.v, toChartTime(p.t), series);
  const x = chart.timeScale().timeToCoordinate(toChartTime(p.t));
  if (x != null) showTip(x, p.t, p.v);
  setText(els.live, `${fmtPointTime(p.t, view.intraday)}: ${fmtPrice(p.v, view.digits)} ${view.quote}`);
}

// ------------------------------------------------------------------ table view (accessible twin)
function toggleTable() {
  showTable = !showTable;
  els.tableBtn.setAttribute('aria-pressed', String(showTable));
  els.body.classList.toggle('show-table', showTable);
  els.tableWrap.hidden = !showTable;
  renderStatic();
  if (showTable) renderTable();
}

function renderTable() {
  const caption = h('caption', { class: 'sr-only' }, t('chart.heading', { pair: `${view.base}/${view.quote}` }));
  if (!points.length) {
    els.tableWrap.replaceChildren(h('p', { class: 'chart-table-empty' }, t('chart.empty')));
    return;
  }
  // newest first, at most ~250 rows (evenly sampled)
  const max = 250;
  const step = Math.max(1, Math.ceil(points.length / max));
  const rows = [];
  for (let i = points.length - 1; i >= 0; i -= step) rows.push(points[i]);
  const first = points[0].v;
  const tbody = h('tbody', null, rows.map((p) => {
    const pct = (p.v / first - 1) * 100;
    const dir = direction(pct);
    return h('tr', null,
      h('th', { scope: 'row' }, fmtPointTime(p.t, view.intraday)),
      h('td', { class: 'num' }, fmtPrice(p.v, view.digits)),
      h('td', { class: `num chg-text chg-${dir}` }, fmtPct(pct)));
  }));
  const table = h('table', { class: 'data-table' },
    caption,
    h('thead', null, h('tr', null,
      h('th', { scope: 'col' }, t('chart.colTime')),
      h('th', { scope: 'col', class: 'num' }, `${t('chart.colValue')} (${view.quote})`),
      h('th', { scope: 'col', class: 'num' }, t('chart.colChange')))),
    tbody);
  clear(els.tableWrap).append(table);
}
