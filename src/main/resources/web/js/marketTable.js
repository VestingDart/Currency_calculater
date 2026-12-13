/**
 * Markets table: every asset priced in the home currency, with category tabs, a text filter,
 * sortable columns, an intraday sparkline, unit, freshness and source.
 * Stock indices are shown in their own currency (DAX in EUR, Nikkei 225 in JPY) with a small
 * currency tag - their points converted into another currency would be correct but unfamiliar.
 * Clicking a row selects the pair asset / home currency (indices: asset / own currency).
 *
 * Rows are created once; filtering/sorting only re-orders them and live ticks only touch the
 * cells of assets whose price changed (cheap even with many updates).
 */
import { h, setText, flash, debounce, prefersReducedMotion } from './dom.js';
import { t, getLang } from './i18n.js';
import { state, on, setPair, load, save } from './state.js';
import {
  allAssets, getAsset, assetName, categoryLabel, getCategories, searchAssets, quoteOf, perUnitLabel, providerName,
  sparkValues, priceCurrency, defaultQuoteFor,
} from './assets.js';
import { assetIcon, uiIcon, trendArrow } from './icons.js';
import { fmtPrice, fmtPct, smartDigits, direction } from './format.js';
import { sparkline, updateSparkline } from './sparkline.js';
import { freshnessBadge } from './badges.js';

let els = {};
const rows = new Map(); // code -> row parts
const prefs = { category: '', sort: null, dir: 'asc', query: '' };

export function initMarketTable(root) {
  Object.assign(prefs, load('markets', {}), { query: '' });
  const heading = h('h2', { id: 'mk-heading', class: 'card-title' });
  const sub = h('p', { class: 'card-sub', id: 'mk-sub' });
  const tabs = h('div', { class: 'tabs', role: 'group' });
  const filterLabel = h('label', { class: 'sr-only', for: 'mk-filter' });
  const filter = h('input', { id: 'mk-filter', class: 'input input-search', type: 'search', autocomplete: 'off', spellcheck: 'false' });
  const filterWrap = h('div', { class: 'search-field' }, uiIcon('search', { size: 16, className: 'search-field-icon' }), filterLabel, filter);

  const thead = h('thead');
  const tbody = h('tbody');
  const table = h('table', { class: 'mk-table', 'aria-labelledby': 'mk-heading', 'aria-describedby': 'mk-sub' }, thead, tbody);
  const empty = h('div', { class: 'mk-empty', hidden: true });
  const status = h('div', { class: 'sr-only', role: 'status', 'aria-live': 'polite' });

  root.replaceChildren(
    h('div', { class: 'card-head mk-head' }, h('div', null, heading, sub), h('div', { class: 'mk-tools' }, tabs, filterWrap)),
    h('div', { class: 'table-wrap' }, table),
    empty,
    status,
  );
  root.classList.remove('is-skeleton');
  els = { root, heading, sub, tabs, filter, filterLabel, thead, tbody, table, empty, status };

  filter.addEventListener('input', debounce(() => {
    prefs.query = filter.value.trim();
    renderBody();
  }, 120));
  tbody.addEventListener('click', (e) => {
    const tr = e.target.closest('tr[data-code]');
    if (tr) select(tr.dataset.code);
  });

  for (const a of allAssets()) rows.set(a.code, createRow(a));

  on('lang', () => {
    renderStatic();
    for (const a of allAssets()) renderRowStatic(a.code);
    renderBody();
    updateAll();
  });
  on('home', () => {
    renderStatic();
    updateAll();
    renderBody();
  });
  on('quotes', (changed) => {
    if (changed === 'all' || changed.has(state.home)) {
      updateAll();
      return;
    }
    for (const code of changed) updateRow(code, true);
    // indices are priced in their own currency: refresh them when that currency moves
    for (const a of allAssets()) {
      if (!changed.has(a.code) && displayCurrency(a) !== state.home && changed.has(displayCurrency(a))) updateRow(a.code, true);
    }
  });

  renderStatic();
  for (const a of allAssets()) renderRowStatic(a.code);
  updateAll();
  renderBody();
}

function persist() {
  save('markets', { category: prefs.category, sort: prefs.sort, dir: prefs.dir });
}

/** Currency a row is priced in: the index's own currency, otherwise the home currency. */
function displayCurrency(asset) {
  if (asset && asset.category === 'INDEX' && priceCurrency(asset)) return priceCurrency(asset);
  return state.home;
}

// ------------------------------------------------------------------ header, tabs, sorting
function renderStatic() {
  setText(els.heading, t('markets.title'));
  setText(els.sub, t('markets.sub', { home: state.home, name: assetName(state.home) }));
  els.filter.placeholder = t('markets.filter');
  setText(els.filterLabel, t('markets.filter'));
  els.tabs.setAttribute('aria-label', t('markets.categories'));

  const counts = new Map();
  for (const a of allAssets()) counts.set(a.category, (counts.get(a.category) || 0) + 1);
  const tabs = [{ id: '', label: t('cat.ALL'), n: allAssets().length }, ...getCategories().filter((c) => counts.get(c.id)).map((c) => ({ id: c.id, label: categoryLabel(c.id), n: counts.get(c.id) }))];
  els.tabs.replaceChildren(...tabs.map((tab) => {
    const b = h('button', { type: 'button', class: 'tab', 'aria-pressed': String(prefs.category === tab.id), dataset: { cat: tab.id } },
      h('span', null, tab.label), h('span', { class: 'tab-count' }, String(tab.n)));
    b.addEventListener('click', () => {
      prefs.category = tab.id;
      persist();
      for (const x of els.tabs.children) x.setAttribute('aria-pressed', String(x.dataset.cat === prefs.category));
      renderBody();
    });
    return b;
  }));

  const col = (key, label, cls = '', short = null) => {
    const sortable = ['name', 'price', 'change'].includes(key);
    const active = prefs.sort === key;
    const th = h('th', { scope: 'col', class: `col-${key} ${cls}`, 'aria-sort': sortable ? (active ? (prefs.dir === 'asc' ? 'ascending' : 'descending') : 'none') : null });
    // narrow screens show a short label; the full one stays available to screen readers
    const text = short
      ? [h('span', { class: 'lbl-full' }, label), h('span', { class: 'lbl-short', 'aria-hidden': 'true' }, short)]
      : [h('span', null, label)];
    if (!sortable) {
      th.append(...text);
      return th;
    }
    const icon = uiIcon('chevronDown', { size: 14, className: 'sort-icon' });
    const btn = h('button', { type: 'button', class: `sort-btn${active ? ` is-sorted sort-${prefs.dir}` : ''}` }, ...text, icon);
    btn.addEventListener('click', () => {
      if (prefs.sort === key) {
        if ((key === 'name' && prefs.dir === 'desc') || (key !== 'name' && prefs.dir === 'asc')) prefs.sort = null; // third click: back to default order
        else prefs.dir = prefs.dir === 'asc' ? 'desc' : 'asc';
      } else {
        prefs.sort = key;
        prefs.dir = key === 'name' ? 'asc' : 'desc';
      }
      persist();
      renderStatic();
      renderBody();
      els.thead.querySelector(`.col-${key} .sort-btn`).focus();
    });
    th.append(btn);
    return th;
  };
  els.thead.replaceChildren(h('tr', null,
    col('name', t('markets.colAsset')),
    col('price', t('markets.colPrice', { home: state.home }), 'num', t('markets.colPriceShort')),
    col('change', t('markets.colChange'), 'num', t('markets.colChangeShort')),
    col('spark', t('markets.colSpark'), 'col-hide-sm'),
    col('source', t('markets.colSource'), 'col-hide-md')));
}

// ------------------------------------------------------------------ rows
function createRow(asset) {
  const code = asset.code;
  const name = h('span', { class: 'mk-name' });
  const btn = h('button', { type: 'button', class: 'mk-asset' }, assetIcon(asset, 'md'), h('span', { class: 'mk-asset-text' }, h('span', { class: 'mk-code' }, code), ' ', name));
  const price = h('span', { class: 'mk-price' });
  const ccy = h('span', { class: 'mk-ccy', hidden: true });
  const unit = h('span', { class: 'mk-unit' });
  const change = h('span', { class: 'chg chg-pill' });
  const spark = sparkline([], { width: 104, height: 30 });
  const fresh = h('span', { class: 'mk-fresh' });
  const source = h('span', { class: 'mk-source' });
  const tr = h('tr', { dataset: { code } },
    h('th', { scope: 'row', class: 'col-name' }, btn),
    h('td', { class: 'num col-price' }, price, ccy, unit),
    h('td', { class: 'num col-change' }, change),
    h('td', { class: 'col-spark col-hide-sm' }, spark),
    h('td', { class: 'col-source col-hide-md' }, fresh, source));
  return { tr, btn, name, price, ccy, unit, change, spark, fresh, source, last: null, sortPrice: null, sortChange: null, freshKey: '' };
}

function renderRowStatic(code) {
  const r = rows.get(code);
  if (!r) return;
  const asset = getAsset(code);
  setText(r.name, assetName(asset));
  setText(r.unit, perUnitLabel(asset));
}

function updateAll() {
  for (const code of rows.keys()) updateRow(code, false);
}

function updateRow(code, animate) {
  const r = rows.get(code);
  if (!r) return;
  const home = state.home;
  const ccyCode = displayCurrency(getAsset(code));
  const q = quoteOf(code);
  const hq = quoteOf(ccyCode);
  const missing = !q || !hq;
  r.tr.classList.toggle('is-missing', missing);
  r.tr.classList.toggle('is-home', code === home);
  r.ccy.hidden = ccyCode === home;
  setText(r.ccy, ccyCode);
  if (missing) {
    r.sortPrice = null;
    r.sortChange = null;
    setText(r.price, t('common.na'));
    r.change.className = 'chg chg-pill chg-none';
    r.change.replaceChildren('—');
    updateSparkline(r.spark, []);
    r.fresh.replaceChildren();
    r.freshKey = '';
    setText(r.source, q ? '' : t('common.naLong'));
    r.btn.setAttribute('aria-label', `${code} ${assetName(code)}: ${t('common.naLong')}`);
    r.last = null;
    return;
  }
  const price = code === ccyCode ? 1 : q.usd / hq.usd;
  const digits = smartDigits(price);
  setText(r.price, fmtPrice(price, digits));
  if (animate && r.last != null && price !== r.last) flash(r.price, price > r.last ? 'up' : 'down');
  r.last = price;
  // sorting by price always compares home-currency values (also for indices)
  const homeQuote = quoteOf(home);
  r.sortPrice = homeQuote ? q.usd / homeQuote.usd : null;

  // change of the asset measured in the currency it is shown in
  let changePct = null;
  if (code !== ccyCode) {
    const prevA = code === 'USD' ? 1 : q.prev;
    const prevH = ccyCode === 'USD' ? 1 : hq.prev;
    if (prevA && prevH) changePct = (price / (prevA / prevH) - 1) * 100;
  }
  r.sortChange = changePct;
  const dir = direction(changePct);
  r.change.className = `chg chg-pill ${dir ? `chg-${dir}` : 'chg-none'}`;
  r.change.replaceChildren(dir ? trendArrow(dir) : '', fmtPct(changePct));

  // intraday sparkline: the asset's USD spark divided by the home currency's USD price
  const values = code === 'USD' ? [] : sparkValues(q.spark).map((v) => v / hq.usd);
  if (values.length) values.push(price);
  updateSparkline(r.spark, code === ccyCode ? [] : values, dir);

  const freshKey = `${q.freshness}|${getLang()}`;
  if (r.freshKey !== freshKey) {
    r.fresh.replaceChildren(code === 'USD' && home === 'USD' ? '' : freshnessBadge(q.freshness, { compact: true }));
    r.freshKey = freshKey;
  }
  setText(r.source, providerName(q.source) || '');
  // starts with the visible text (code and name), see WCAG "label in name"
  r.btn.setAttribute('aria-label', `${code} ${assetName(code)}: ${fmtPrice(price, digits)} ${ccyCode}${changePct != null ? `, ${fmtPct(changePct)}` : ''}`);
}

// ------------------------------------------------------------------ filtering & ordering
function renderBody() {
  const q = prefs.query;
  let list;
  if (q) {
    const hits = searchAssets(q, { category: prefs.category || null });
    list = hits.map((x) => x.asset);
  } else {
    list = allAssets().filter((a) => !prefs.category || a.category === prefs.category);
  }
  if (prefs.sort) {
    const dirMul = prefs.dir === 'asc' ? 1 : -1;
    const collator = new Intl.Collator(getLang(), { sensitivity: 'base' });
    const val = (a) => {
      const r = rows.get(a.code);
      if (prefs.sort === 'price') return r.sortPrice;
      if (prefs.sort === 'change') return r.sortChange;
      return null;
    };
    list = [...list].sort((a, b) => {
      if (prefs.sort === 'name') return dirMul * collator.compare(assetName(a), assetName(b));
      const va = val(a);
      const vb = val(b);
      if (va == null && vb == null) return 0;
      if (va == null) return 1; // unknown values always last
      if (vb == null) return -1;
      return dirMul * (va - vb);
    });
  }

  const showGroups = !q && !prefs.sort && !prefs.category;
  const out = [];
  let lastCat = null;
  for (const a of list) {
    if (showGroups && a.category !== lastCat) {
      lastCat = a.category;
      const n = list.filter((x) => x.category === a.category).length;
      out.push(h('tr', { class: 'mk-group' }, h('th', { colspan: '5', scope: 'colgroup' }, h('span', null, categoryLabel(a.category)), h('span', { class: 'mk-group-count' }, String(n)))));
    }
    const r = rows.get(a.code);
    if (r) out.push(r.tr);
  }
  els.tbody.replaceChildren(...out);
  els.empty.hidden = list.length > 0;
  els.table.hidden = list.length === 0;
  if (!list.length) els.empty.replaceChildren(uiIcon('search', { size: 22 }), h('p', null, t('markets.noMatch', { query: q })));
  setText(els.status, q || prefs.category ? t('markets.count', { n: list.length }) : '');
}

function select(code) {
  setPair(code, defaultQuoteFor(code));
  const hero = document.getElementById('hero');
  if (hero) {
    hero.scrollIntoView({ behavior: prefersReducedMotion() ? 'auto' : 'smooth', block: 'start' });
    hero.focus({ preventScroll: true });
  }
}
