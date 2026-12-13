/**
 * Searchable asset picker - an ARIA 1.2 combobox (text input + listbox) in a popover.
 *
 * Used for: base / quote of the main pair, converter from / to, and the global search
 * ("/" or Ctrl+K) which also understands whole pair queries such as "gold eur", "btc vs gold",
 * "DAX in USD" or "1 g gold in chf".
 *
 * Keyboard: type to filter, ↑/↓ (PageUp/PageDown) to move, Enter to pick, Esc to close.
 */
import { h, clear, nextId } from './dom.js';
import { t } from './i18n.js';
import { state, on } from './state.js';
import {
  allAssets, getAsset, assetName, categoryLabel, getCategories, searchAssets, parsePairQuery,
  pairQuote, unitRate, massUnitLabel, quoteOf,
} from './assets.js';
import { assetIcon, pairIcon, uiIcon } from './icons.js';
import { fmtPrice, fmtAmount, fmtInputNumber, parseAmount } from './format.js';

let root;
let backdrop;
let input;
let list;
let cats;
let titleEl;
let statusEl;
let opts = null;
let items = [];
let active = -1;
let category = '';
let returnFocus = null;
const listId = 'picker-list';

export const isPickerOpen = () => !!opts;

export function initPicker() {
  root = document.getElementById('picker');
  backdrop = document.getElementById('picker-backdrop');
  const titleId = nextId('pk-title');
  titleEl = h('div', { class: 'pk-title', id: titleId });
  input = h('input', {
    type: 'text',
    class: 'pk-input',
    role: 'combobox',
    'aria-autocomplete': 'list',
    'aria-expanded': 'true',
    'aria-controls': listId,
    'aria-labelledby': titleId,
    autocomplete: 'off',
    autocapitalize: 'off',
    spellcheck: 'false',
    enterkeyhint: 'go',
  });
  const closeBtn = h('button', { type: 'button', class: 'pk-close icon-btn icon-btn-sm', onclick: () => closePicker() }, uiIcon('close', { size: 16 }));
  cats = h('div', { class: 'pk-cats', role: 'group' });
  list = h('div', { class: 'pk-list', id: listId, role: 'listbox' });
  statusEl = h('div', { class: 'sr-only', role: 'status', 'aria-live': 'polite' });
  const foot = h('div', { class: 'pk-foot', 'aria-hidden': 'true' });

  root.setAttribute('role', 'dialog');
  root.setAttribute('aria-labelledby', titleId);
  root.replaceChildren(
    h('div', { class: 'pk-head' },
      titleEl,
      h('div', { class: 'pk-search' }, uiIcon('search', { size: 18, className: 'pk-search-icon' }), input, h('kbd', { class: 'pk-esc' }, 'Esc'), closeBtn)),
    cats,
    list,
    foot,
    statusEl,
  );

  input.addEventListener('input', () => {
    render();
  });
  input.addEventListener('keydown', onKeyDown);
  // Keep focus in the input while clicking options.
  list.addEventListener('mousedown', (e) => e.preventDefault());
  list.addEventListener('click', (e) => {
    const opt = e.target.closest('[role="option"]');
    if (opt) choose(Number(opt.dataset.idx));
  });
  list.addEventListener('pointermove', (e) => {
    const opt = e.target.closest('[role="option"]');
    if (opt && Number(opt.dataset.idx) !== active) setActive(Number(opt.dataset.idx), false);
  });
  root.addEventListener('focusout', (e) => {
    if (opts && e.relatedTarget && !root.contains(e.relatedTarget)) closePicker({ restoreFocus: false });
  });
  document.addEventListener('pointerdown', (e) => {
    if (!opts) return;
    if (root.contains(e.target)) return;
    if (opts.anchor && opts.anchor.contains(e.target)) return;
    closePicker({ restoreFocus: false });
  }, true);
  backdrop.addEventListener('click', () => closePicker());
  window.addEventListener('resize', () => opts && position());
  window.addEventListener('scroll', () => opts && position(), { passive: true });
  on('lang', () => {
    if (opts) {
      renderStatic();
      render();
    }
  });
  on('quotes', () => {
    // keep prices in the list fresh, but never rebuild while the user is moving through it
    if (opts) refreshPrices();
  });
}

/**
 * Opens the picker.
 * @param {object} o
 * @param {HTMLElement} o.anchor   element to attach the popover to (focus returns there)
 * @param {'base'|'quote'|'from'|'to'|'global'} o.mode
 * @param {string} [o.current]     currently selected asset code (gets a check mark)
 * @param {string} [o.other]       the other side of the pair (to show rates in the list)
 * @param {function} o.onSelect    called with an asset code, or with {base, quote, amount, unit} for pair suggestions
 */
export function openPicker(o) {
  if (opts) closePicker({ restoreFocus: false });
  opts = o;
  returnFocus = o.anchor || document.activeElement;
  category = '';
  input.value = '';
  root.hidden = false;
  root.dataset.mode = o.mode;
  if (o.anchor) o.anchor.setAttribute('aria-expanded', 'true');
  renderStatic();
  render();
  position();
  backdrop.hidden = !root.classList.contains('pk-sheet');
  requestAnimationFrame(() => {
    root.classList.add('open');
    input.focus({ preventScroll: true });
    scrollActiveIntoView('center');
  });
}

export function closePicker({ restoreFocus = true } = {}) {
  if (!opts) return;
  const anchor = opts.anchor;
  opts = null;
  root.classList.remove('open');
  root.hidden = true;
  backdrop.hidden = true;
  input.removeAttribute('aria-activedescendant');
  if (anchor) anchor.setAttribute('aria-expanded', 'false');
  if (restoreFocus && returnFocus && document.contains(returnFocus)) returnFocus.focus({ preventScroll: true });
}

// ------------------------------------------------------------------ rendering
function renderStatic() {
  const titles = {
    base: t('picker.titleBase'),
    quote: t('picker.titleQuote'),
    from: t('picker.titleFrom'),
    to: t('picker.titleTo'),
    global: t('picker.titleGlobal'),
  };
  titleEl.textContent = titles[opts.mode] || titles.global;
  input.placeholder = opts.mode === 'global' ? t('picker.placeholderGlobal') : t('picker.placeholder');
  root.querySelector('.pk-close').setAttribute('aria-label', t('picker.close'));
  list.setAttribute('aria-label', t('picker.listLabel'));
  cats.setAttribute('aria-label', t('picker.categories'));
  const counts = new Map();
  for (const a of allAssets()) counts.set(a.category, (counts.get(a.category) || 0) + 1);
  clear(cats);
  const mk = (id, label) => {
    const b = h('button', { type: 'button', class: 'chip chip-sm', 'aria-pressed': String(category === id), dataset: { cat: id } }, label);
    b.addEventListener('click', () => {
      category = category === id ? '' : id;
      for (const c of cats.children) c.setAttribute('aria-pressed', String(c.dataset.cat === category));
      render();
      input.focus({ preventScroll: true });
    });
    return b;
  };
  cats.append(mk('', t('cat.ALL')));
  for (const c of getCategories()) if (counts.get(c.id)) cats.append(mk(c.id, categoryLabel(c.id)));
  const foot = root.querySelector('.pk-foot');
  foot.replaceChildren(
    h('span', null, h('kbd', null, '↑'), h('kbd', null, '↓'), ' ', t('picker.hintMove')),
    h('span', null, h('kbd', null, '↵'), ' ', t('picker.hintSelect')),
    h('span', null, h('kbd', null, 'Esc'), ' ', t('picker.hintClose')),
  );
}

function render() {
  const query = input.value.trim();
  items = [];
  clear(list);
  let idx = 0;

  // 1) whole-pair suggestions ("gold eur", "1 g gold in chf") in the global search
  if (opts.mode === 'global' && query) {
    const pairs = parsePairQuery(query);
    if (pairs.length) {
      const group = groupEl(t('picker.groupPairs'));
      for (const p of pairs) {
        group.append(pairOption(p, idx));
        items.push({ type: 'pair', ...p });
        idx += 1;
      }
      list.append(group);
    }
  }

  // 2) assets, grouped by category
  let results = searchAssets(query.replace(/^-?[\d.,]+\s+/, ''), { category: category || null });
  if (query && !results.length) results = searchAssets(query, { category: category || null });
  const groups = new Map();
  for (const r of results) {
    if (!groups.has(r.asset.category)) groups.set(r.asset.category, []);
    groups.get(r.asset.category).push(r);
  }
  // Without a query keep the catalog's category order; with a query the best match decides.
  const order = query
    ? [...groups.keys()]
    : getCategories().map((c) => c.id).filter((id) => groups.has(id));
  for (const cat of order) {
    const group = groupEl(categoryLabel(cat));
    for (const r of groups.get(cat)) {
      group.append(assetOption(r.asset, r.via, idx));
      items.push({ type: 'asset', code: r.asset.code });
      idx += 1;
    }
    list.append(group);
  }

  if (!items.length) {
    list.append(h('div', { class: 'pk-empty' }, uiIcon('search', { size: 22 }), h('p', null, t('picker.noResults', { query }))));
  }
  // initial active option: best match while searching, otherwise the current selection
  let first = 0;
  if (!query && opts.current) {
    const cur = items.findIndex((it) => it.type === 'asset' && it.code === opts.current);
    if (cur >= 0) first = cur;
  }
  setActive(items.length ? first : -1, false);
  statusEl.textContent = t('picker.results', { n: items.length });
}

function groupEl(label) {
  const id = nextId('pk-g');
  return h('div', { class: 'pk-group', role: 'group', 'aria-labelledby': id }, h('div', { class: 'pk-group-label', id, role: 'presentation' }, label));
}

/** Price shown on the right side of an option. */
function optionPrice(code) {
  if (!quoteOf(code)) return { text: t('common.na'), na: true };
  if ((opts.mode === 'quote' || opts.mode === 'to') && opts.other && opts.other !== code) {
    const pq = pairQuote(opts.other, code);
    return pq.ok ? { text: `${fmtPrice(pq.price)} ${code}`, title: `1 ${opts.other} = ${fmtPrice(pq.price)} ${code}` } : { text: t('common.na'), na: true };
  }
  const home = state.home;
  if (code === home) return { text: '' };
  const pq = pairQuote(code, home);
  return pq.ok ? { text: `${fmtPrice(pq.price)} ${home}` } : { text: t('common.na'), na: true };
}

function assetOption(asset, via, idx) {
  const isCurrent = asset.code === opts.current;
  const price = optionPrice(asset.code);
  const name = assetName(asset);
  const showAlias = via && via.toLowerCase() !== name.toLowerCase() && via.toUpperCase() !== asset.code;
  return h('div', {
    class: 'pk-opt' + (isCurrent ? ' is-current' : ''),
    role: 'option',
    id: `pk-opt-${idx}`,
    'aria-selected': 'false',
    dataset: { idx: String(idx), code: asset.code },
  },
  assetIcon(asset, 'md'),
  h('span', { class: 'pk-text' },
    h('span', { class: 'pk-line1' },
      h('span', { class: 'pk-code' }, asset.code),
      showAlias ? h('span', { class: 'pk-alias' }, `“${via.toLowerCase()}”`) : null),
    h('span', { class: 'pk-name' }, name)),
  h('span', { class: 'pk-price' + (price.na ? ' is-na' : ''), title: price.title || null }, price.text),
  isCurrent ? h('span', { class: 'pk-check' }, uiIcon('check', { size: 16 }), h('span', { class: 'sr-only' }, ` (${t('picker.current')})`)) : h('span', { class: 'pk-check' }));
}

function pairOption(p, idx) {
  const base = getAsset(p.base);
  const quote = getAsset(p.quote);
  let detail;
  let label = `${p.base}/${p.quote}`;
  if (p.amount != null) {
    const amount = parseAmount(p.amount);
    const rate = unitRate(p.base, p.unit, p.quote, null);
    const unitText = p.unit ? `${massUnitLabel(p.unit)} ` : '';
    label = `${fmtInputNumber(amount)} ${unitText}${p.base} → ${p.quote}`;
    detail = rate != null && Number.isFinite(amount) ? `= ${fmtAmount(amount * rate)} ${p.quote}` : t('common.na');
  } else {
    const pq = pairQuote(p.base, p.quote);
    detail = pq.ok ? `${fmtPrice(pq.price)} ${p.quote}` : t('common.na');
  }
  return h('div', {
    class: 'pk-opt pk-pair',
    role: 'option',
    id: `pk-opt-${idx}`,
    'aria-selected': 'false',
    dataset: { idx: String(idx) },
  },
  pairIcon(base, quote, 'md'),
  h('span', { class: 'pk-text' },
    h('span', { class: 'pk-line1' }, h('span', { class: 'pk-code' }, label)),
    h('span', { class: 'pk-name' }, t('picker.pairName', { base: assetName(base), quote: assetName(quote) }))),
  h('span', { class: 'pk-price' }, detail),
  h('span', { class: 'pk-check' }, uiIcon('chart', { size: 16 })));
}

function refreshPrices() {
  for (const opt of list.querySelectorAll('.pk-opt:not(.pk-pair)')) {
    const code = opt.dataset.code;
    const el = opt.querySelector('.pk-price');
    if (!code || !el) continue;
    const price = optionPrice(code);
    if (el.textContent !== price.text) el.textContent = price.text;
  }
}

// ------------------------------------------------------------------ keyboard & selection
function setActive(idx, scroll = true) {
  const prev = list.querySelector('.pk-opt.is-active');
  if (prev) {
    prev.classList.remove('is-active');
    prev.setAttribute('aria-selected', 'false');
  }
  active = idx;
  if (idx < 0) {
    input.removeAttribute('aria-activedescendant');
    return;
  }
  const el = list.querySelector(`#pk-opt-${idx}`);
  if (!el) return;
  el.classList.add('is-active');
  el.setAttribute('aria-selected', 'true');
  input.setAttribute('aria-activedescendant', el.id);
  if (scroll) scrollActiveIntoView();
}

function scrollActiveIntoView(block = 'nearest') {
  const el = list.querySelector('.pk-opt.is-active');
  if (!el) return;
  if (block === 'center') {
    list.scrollTop = Math.max(0, el.offsetTop - list.clientHeight / 2 + el.offsetHeight / 2);
    return;
  }
  const top = el.offsetTop;
  const bottom = top + el.offsetHeight;
  // leave room for the sticky group label
  const stickyPad = 30;
  if (top - stickyPad < list.scrollTop) list.scrollTop = Math.max(0, top - stickyPad);
  else if (bottom > list.scrollTop + list.clientHeight) list.scrollTop = bottom - list.clientHeight + 4;
}

function move(delta) {
  if (!items.length) return;
  let next = active + delta;
  if (Math.abs(delta) === 1) next = (next + items.length) % items.length; // wrap
  else next = Math.max(0, Math.min(items.length - 1, next));
  setActive(next);
}

function onKeyDown(e) {
  switch (e.key) {
    case 'ArrowDown':
      e.preventDefault();
      move(1);
      break;
    case 'ArrowUp':
      e.preventDefault();
      move(-1);
      break;
    case 'PageDown':
      e.preventDefault();
      move(8);
      break;
    case 'PageUp':
      e.preventDefault();
      move(-8);
      break;
    case 'Enter':
      e.preventDefault();
      if (active >= 0) choose(active);
      break;
    case 'Escape':
      e.preventDefault();
      e.stopPropagation();
      if (input.value) {
        input.value = '';
        render();
      } else {
        closePicker();
      }
      break;
    case 'Tab':
      if (e.shiftKey) {
        e.preventDefault();
        closePicker();
      }
      break;
    default:
  }
}

function choose(idx) {
  const item = items[idx];
  if (!item || !opts) return;
  const { onSelect } = opts;
  closePicker();
  if (item.type === 'pair') onSelect({ base: item.base, quote: item.quote, amount: item.amount, unit: item.unit });
  else onSelect(item.code);
}

// ------------------------------------------------------------------ positioning
function position() {
  const vw = window.innerWidth;
  const vh = window.innerHeight;
  const anchor = opts.anchor;
  if (vw < 640 || !anchor) {
    root.classList.add('pk-sheet');
    root.style.left = root.style.top = root.style.bottom = root.style.width = root.style.maxHeight = '';
    backdrop.hidden = false;
    return;
  }
  root.classList.remove('pk-sheet');
  backdrop.hidden = true;
  const r = anchor.getBoundingClientRect();
  const width = Math.min(opts.mode === 'global' ? 560 : 460, vw - 16);
  const left = Math.min(Math.max(8, opts.mode === 'global' ? r.left + r.width / 2 - width / 2 : r.left), vw - width - 8);
  const below = vh - r.bottom - 16;
  const above = r.top - 16;
  if (below >= 340 || below >= above) {
    root.style.top = `${Math.round(r.bottom + 8)}px`;
    root.style.bottom = '';
    root.style.maxHeight = `${Math.round(Math.min(560, below))}px`;
  } else {
    // open upwards, glued to the anchor's top edge
    root.style.top = '';
    root.style.bottom = `${Math.round(vh - r.top + 8)}px`;
    root.style.maxHeight = `${Math.round(Math.min(560, above))}px`;
  }
  root.style.left = `${Math.round(left)}px`;
  root.style.width = `${Math.round(width)}px`;
}
