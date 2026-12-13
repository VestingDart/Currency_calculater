/**
 * Hero card: pair selector (base ⇄ quote), quick-pick chips and the big live price
 * "1 XAU = 3,451.23 EUR" with change vs. previous close, inverse rate, freshness and sources.
 */
import { h, setText, flash, copyText, toast } from './dom.js';
import { t } from './i18n.js';
import { state, on, setPair, swapPair, toggleWatch, isWatched, sourcesUnreachable } from './state.js';
import { getAsset, assetName, pairQuote, pairSpark, popularPairs, priceCurrency } from './assets.js';
import { assetIcon, pairIcon, uiIcon, trendArrow } from './icons.js';
import { fmtPrice, fmtSigned, fmtPct, fmtAsOf, smartDigits, direction, fmtList } from './format.js';
import { openPicker } from './pairPicker.js';
import { freshnessBadge } from './badges.js';
import { openStatusPanel } from './statusPanel.js';

let els = {};
let shown = { key: '', price: null };

export function initHero(root) {
  const heading = h('h2', { id: 'hero-heading', class: 'sr-only' });
  const baseBtn = assetButton('base');
  const quoteBtn = assetButton('quote');
  const swapBtn = h('button', { type: 'button', class: 'swap-btn', onclick: () => swapPair() }, uiIcon('swap', { size: 18 }));
  const starBtn = h('button', { type: 'button', class: 'icon-btn star-btn', 'aria-pressed': 'false', onclick: onStar }, uiIcon('star', { size: 19 }));
  const linkBtn = h('button', { type: 'button', class: 'icon-btn', onclick: onCopyLink }, uiIcon('link', { size: 18 }));
  const baseLabel = h('span', { class: 'slot-label', id: 'base-label' });
  const quoteLabel = h('span', { class: 'slot-label', id: 'quote-label' });

  const pairbar = h('div', { class: 'pairbar' },
    h('div', { class: 'pair-slot' }, baseLabel, baseBtn),
    swapBtn,
    h('div', { class: 'pair-slot' }, quoteLabel, quoteBtn),
    h('div', { class: 'pair-actions' }, starBtn, linkBtn));

  const lead = h('span', { class: 'price-lead' });
  const value = h('span', { class: 'price-value' });
  const ccy = h('span', { class: 'price-ccy' });
  const change = h('span', { class: 'chg chg-lg' });
  const changeNote = h('span', { class: 'price-note' });
  const inverse = h('span', { class: 'price-inverse' });
  const badge = h('span', { class: 'badge-slot' });
  const sources = h('span', { class: 'price-sources' });
  const asOf = h('span', { class: 'price-asof' });
  const message = h('p', { class: 'price-message', hidden: true });

  const priceBlock = h('div', { class: 'price-block', 'aria-live': 'off' },
    h('div', { class: 'price-line' }, lead, value, ccy),
    h('div', { class: 'price-change' }, change, changeNote),
    message,
    h('div', { class: 'price-meta' }, inverse, h('span', { class: 'meta-sep', 'aria-hidden': 'true' }), badge, sources, asOf));

  // previous close + today's range (low ... high with a marker at the current price)
  const prevLabel = h('dt');
  const prevValue = h('dd', { class: 'ps-value' });
  const rangeLabel = h('dt');
  const rangeLow = h('span');
  const rangeHigh = h('span');
  const rangeMarker = h('span', { class: 'rng-marker' });
  const rangeItem = h('div', { class: 'ps-item ps-range' }, rangeLabel,
    h('dd', null,
      h('span', { class: 'rng-nums' }, rangeLow, rangeHigh),
      h('span', { class: 'rng-bar', 'aria-hidden': 'true' }, rangeMarker)));
  const side = h('dl', { class: 'price-side' }, h('div', { class: 'ps-item' }, prevLabel, prevValue), rangeItem);

  const quickLabel = h('span', { class: 'quick-label', id: 'quick-label' });
  const chips = h('div', { class: 'chips', role: 'group', 'aria-labelledby': 'quick-label' });

  root.replaceChildren(heading, pairbar, h('div', { class: 'price-row' }, priceBlock, side), h('div', { class: 'quick' }, quickLabel, chips));
  root.classList.remove('is-skeleton');

  els = {
    root, heading, baseBtn, quoteBtn, swapBtn, starBtn, linkBtn, baseLabel, quoteLabel, lead, value, ccy, change, changeNote,
    inverse, badge, sources, asOf, message, quickLabel, chips, priceBlock, side, prevLabel, prevValue, rangeLabel, rangeLow,
    rangeHigh, rangeMarker, rangeItem,
  };

  on('pair', () => render());
  on('lang', () => render());
  on('home', () => renderChips());
  on('watchlist', () => renderStar());
  on('quotes', (changed) => {
    const { base, quote } = state.pair;
    if (changed === 'all' || changed.has(base) || changed.has(quote)) renderPrice();
  });
  // the "no price" message mentions unreachable data sources, which the status events report
  on('status', () => {
    if (shown.price == null) renderPrice();
  });
  render();
}

// ------------------------------------------------------------------ pair bar
function assetButton(side) {
  const btn = h('button', { type: 'button', class: 'asset-btn', id: `${side}-btn`, 'aria-haspopup': 'dialog', 'aria-expanded': 'false' });
  btn.addEventListener('click', () => {
    openPicker({
      anchor: btn,
      mode: side,
      current: state.pair[side],
      other: side === 'quote' ? state.pair.base : null,
      onSelect: (code) => selectSide(side, code),
    });
  });
  return btn;
}

/**
 * Picking the asset that is already on the other side swaps the pair.
 * A stock index picked as base is shown in its own currency (DAX in EUR, Nikkei in JPY).
 */
function selectSide(side, code) {
  let { base, quote } = state.pair;
  if (side === 'base') {
    if (code === quote) quote = base;
    base = code;
    const ccy = getAsset(code) && getAsset(code).category === 'INDEX' ? priceCurrency(code) : null;
    if (ccy) quote = ccy;
  } else {
    if (code === base) base = quote;
    quote = code;
  }
  setPair(base, quote);
}

function renderAssetButton(btn, side) {
  const code = state.pair[side];
  const asset = getAsset(code);
  const name = assetName(asset || code);
  btn.replaceChildren(
    asset ? assetIcon(asset, 'lg') : null,
    h('span', { class: 'ab-text' }, h('span', { class: 'ab-code' }, code), ' ', h('span', { class: 'ab-name' }, name)),
    uiIcon('chevronDown', { size: 18, className: 'ab-chev' }),
  );
  // starts with the visible text, so speech control ("click XAU") finds the button
  btn.setAttribute('aria-label', t(side === 'base' ? 'pair.chooseBase' : 'pair.chooseQuote', { asset: `${code} ${name}` }));
}

function render() {
  const { base, quote } = state.pair;
  setText(els.baseLabel, t('pair.base'));
  setText(els.quoteLabel, t('pair.quote'));
  renderAssetButton(els.baseBtn, 'base');
  renderAssetButton(els.quoteBtn, 'quote');
  els.swapBtn.setAttribute('aria-label', t('pair.swap'));
  els.swapBtn.title = t('pair.swap');
  els.linkBtn.setAttribute('aria-label', t('pair.copyLink'));
  els.linkBtn.title = t('pair.copyLink');
  setText(els.heading, t('pair.heading', { base: assetName(base), quote: assetName(quote) }));
  setText(els.quickLabel, t('pair.popular'));
  setText(els.prevLabel, t('hero.prevClose'));
  setText(els.rangeLabel, t('hero.dayRange'));
  renderStar();
  renderChips();
  shown = { key: '', price: null };
  renderPrice();
}

function renderStar() {
  const { base, quote } = state.pair;
  const on = isWatched(base, quote);
  els.starBtn.setAttribute('aria-pressed', String(on));
  const label = on ? t('watch.remove', { pair: `${base}/${quote}` }) : t('watch.add', { pair: `${base}/${quote}` });
  els.starBtn.setAttribute('aria-label', label);
  els.starBtn.title = label;
}

function onStar() {
  const { base, quote } = state.pair;
  const added = toggleWatch(base, quote);
  toast(added ? t('watch.added', { pair: `${base}/${quote}` }) : t('watch.removed', { pair: `${base}/${quote}` }));
}

async function onCopyLink() {
  const ok = await copyText(location.href);
  toast(ok ? t('pair.linkCopied') : t('common.copyFailed'));
}

function renderChips() {
  const { base, quote } = state.pair;
  els.chips.replaceChildren(...popularPairs().map(([b, q]) => {
    const active = b === base && q === quote;
    const chip = h('button', {
      type: 'button',
      class: 'chip chip-pair',
      'aria-pressed': String(active),
      title: t('pair.heading', { base: assetName(b), quote: assetName(q) }),
      onclick: () => setPair(b, q),
    }, pairIcon(getAsset(b), getAsset(q), 'xs'), h('span', null, `${b}/${q}`));
    return chip;
  }));
}

// ------------------------------------------------------------------ price
/** Previous close and today's range (from the intraday sparkline data of both legs). */
function renderSide(pq, digits) {
  const { base, quote } = state.pair;
  setText(els.prevValue, pq.prev != null ? `${fmtPrice(pq.prev, digits)} ${quote}` : '—');
  const values = pairSpark(base, quote);
  if (values.length < 2) {
    els.rangeItem.hidden = true;
    els.side.classList.remove('is-long');
    return;
  }
  els.rangeItem.hidden = false;
  const low = Math.min(...values);
  const high = Math.max(...values);
  const lowText = fmtPrice(low, digits);
  const highText = fmtPrice(high, digits);
  setText(els.rangeLow, lowText);
  setText(els.rangeHigh, highText);
  // very large numbers (e.g. BTC in IDR) stack the two items on narrow screens
  els.side.classList.toggle('is-long', lowText.length + highText.length > 20);
  const pos = high > low ? (pq.price - low) / (high - low) : 0.5;
  els.rangeMarker.style.left = `${(Math.max(0, Math.min(1, pos)) * 100).toFixed(1)}%`;
}

/** "No price available right now for XAU and EUR." - and why, when no data source answers. */
function renderNoPrice(missing) {
  const text = t('hero.noPrice', { assets: fmtList(missing) });
  if (!sourcesUnreachable()) {
    els.message.replaceChildren(text);
    return;
  }
  els.message.replaceChildren(
    `${text} ${t('hero.sourcesDown')} `,
    h('button', { type: 'button', class: 'inline-link', onclick: () => openStatusPanel() }, t('hero.statusLink')),
  );
}

function renderPrice() {
  const { base, quote } = state.pair;
  const key = `${base}/${quote}`;
  const pq = pairQuote(base, quote);
  const loading = !Object.keys(state.quotes).length;
  els.priceBlock.classList.toggle('is-loading', loading);
  els.side.hidden = loading || !pq.ok;
  setText(els.lead, `1 ${base} =`);
  setText(els.ccy, quote);

  if (loading) {
    setText(els.value, '');
    els.message.hidden = true;
    return;
  }
  if (!pq.ok) {
    setText(els.value, t('common.na'));
    els.value.classList.add('is-na');
    els.message.hidden = false;
    renderNoPrice(pq.missing);
    els.change.replaceChildren();
    els.change.removeAttribute('aria-label');
    els.change.className = 'chg chg-lg';
    setText(els.changeNote, '');
    setText(els.inverse, '');
    els.badge.replaceChildren();
    setText(els.sources, '');
    setText(els.asOf, '');
    document.title = `${key} · Currency Calculator`;
    shown = { key, price: null };
    return;
  }
  els.value.classList.remove('is-na');
  els.message.hidden = true;

  const digits = smartDigits(pq.price);
  const text = fmtPrice(pq.price, digits);
  setText(els.value, text);
  // very long numbers (0.000000001135, 880,693,929.33 ...) get a slightly smaller size
  els.value.classList.toggle('is-long', text.replace(/\D/g, '').length > 11);
  if (shown.key === key && shown.price != null && pq.price !== shown.price) {
    flash(els.value, pq.price > shown.price ? 'up' : 'down');
  }
  shown = { key, price: pq.price };

  // change vs previous close
  const dir = direction(pq.changePct);
  els.change.className = `chg chg-lg ${dir ? `chg-${dir}` : 'chg-none'}`;
  if (pq.changePct == null) {
    els.change.replaceChildren(h('span', null, '—'));
    els.change.setAttribute('aria-label', t('hero.changeUnknown'));
    setText(els.changeNote, t('hero.changeUnknown'));
  } else {
    const text = `${fmtSigned(pq.change, digits)} (${fmtPct(pq.changePct)})`;
    els.change.replaceChildren(trendArrow(dir), h('span', null, text));
    els.change.setAttribute('aria-label', `${t(dir === 'up' ? 'a11y.up' : dir === 'down' ? 'a11y.down' : 'a11y.flat')} ${text}`);
    setText(els.changeNote, t('hero.vsPrevClose'));
  }

  setText(els.inverse, `1 ${quote} = ${fmtPrice(1 / pq.price)} ${base}`);
  const fresh = pq.freshness || '';
  if (els.badge.dataset.fresh !== fresh || els.badge.dataset.lang !== document.documentElement.lang) {
    els.badge.replaceChildren(freshnessBadge(fresh));
    els.badge.dataset.fresh = fresh;
    els.badge.dataset.lang = document.documentElement.lang;
  }
  setText(els.sources, pq.sources.length ? pq.sources.join(' · ') : '');
  setText(els.asOf, t('hero.asOf', { time: fmtAsOf(pq.time) }));
  renderSide(pq, digits);
  if (!document.hidden) document.title = `${fmtPrice(pq.price, digits)} ${quote} · ${key} · Currency Calculator`;
}
