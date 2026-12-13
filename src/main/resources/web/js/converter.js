/**
 * Converter: amount in one asset -> any other asset, computed instantly on the client from the
 * live USD prices (usd(A) / usd(B), plus mass-unit factors for metals, coffee, cocoa, sugar).
 *
 * The amount field accepts "1.234,56" as well as "1,234.56" (see parseAmount in format.js).
 * From / to follow the selected pair until the user picks something else.
 */
import { h, setText, flash, copyText, toast, debounce } from './dom.js';
import { t } from './i18n.js';
import { state, on, emit, load, save } from './state.js';
import { getAsset, assetName, unitRate, nativeMassUnit, getMassUnits, massUnitLabel, pairQuote } from './assets.js';
import { assetIcon, uiIcon } from './icons.js';
import { fmtAmount, fmtInputNumber, fmtInteger, parseAmount, fmtList } from './format.js';
import { openPicker } from './pairPicker.js';
import { freshnessBadge } from './badges.js';

const QUICK = [1, 10, 100, 1000, 10000];

let els = {};
const conv = {
  from: 'XAU',
  to: 'USD',
  fromUnit: null,
  toUnit: null,
  /** remembered mass unit per asset, e.g. { XAU: 'g' } */
  units: {},
  lastResult: null,
};

/** Assets used by the converter (the page marks them as "hot" on the server). */
export const converterAssets = () => [conv.from, conv.to];

export function initConverter(root) {
  const saved = load('conv', {});
  conv.units = saved.units || {};

  const heading = h('h2', { id: 'conv-heading', class: 'card-title' });
  const amountLabel = h('label', { class: 'field-label', for: 'conv-amount' });
  const amount = h('input', {
    id: 'conv-amount',
    class: 'conv-amount',
    type: 'text',
    inputmode: 'decimal',
    autocomplete: 'off',
    spellcheck: 'false',
    'aria-describedby': 'conv-hint',
  });
  amount.value = saved.amountText || '1';
  const hint = h('p', { class: 'field-hint', id: 'conv-hint' });
  const fromUnit = h('select', { class: 'unit-select', hidden: true });
  const toUnit = h('select', { class: 'unit-select', hidden: true });
  const fromBtn = assetButton('from');
  const toBtn = assetButton('to');
  const swapBtn = h('button', { type: 'button', class: 'swap-btn swap-btn-v', onclick: swap }, uiIcon('swapVertical', { size: 18 }));
  const resultLabel = h('span', { class: 'field-label', id: 'conv-result-label' });
  // <output> is a live region by default; live ticks would be far too chatty, so we announce
  // only user-initiated changes through a separate, debounced region.
  const result = h('output', { class: 'conv-result', id: 'conv-result', for: 'conv-amount', 'aria-live': 'off', 'aria-labelledby': 'conv-result-label' });
  const copyBtn = h('button', { type: 'button', class: 'icon-btn icon-btn-sm conv-copy', onclick: onCopy }, uiIcon('copy', { size: 17 }));
  const quick = h('div', { class: 'quick-amounts', role: 'group' });
  const explain = h('p', { class: 'conv-explain' });
  const meta = h('div', { class: 'conv-meta' });
  const announcer = h('div', { class: 'sr-only', 'aria-live': 'polite' });

  root.replaceChildren(
    h('div', { class: 'card-head' }, heading, meta),
    h('div', { class: 'conv-box conv-from' },
      amountLabel,
      h('div', { class: 'conv-row' }, h('div', { class: 'conv-field' }, amount), fromUnit, fromBtn),
      hint),
    h('div', { class: 'conv-swap' }, swapBtn),
    h('div', { class: 'conv-box conv-to' },
      resultLabel,
      h('div', { class: 'conv-row' }, h('div', { class: 'conv-field conv-field-result' }, result, copyBtn), toUnit, toBtn)),
    quick,
    explain,
    announcer,
  );
  root.classList.remove('is-skeleton');
  els = { root, heading, amountLabel, amount, hint, fromUnit, toUnit, fromBtn, toBtn, swapBtn, resultLabel, result, copyBtn, quick, explain, meta, announcer };

  amount.addEventListener('input', () => {
    compute({ announce: true });
    persist();
  });
  amount.addEventListener('blur', () => {
    const v = parseAmount(amount.value);
    if (Number.isFinite(v)) amount.value = fmtInputNumber(v);
    persist();
  });
  amount.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      const v = parseAmount(amount.value);
      if (Number.isFinite(v)) amount.value = fmtInputNumber(v);
    }
  });
  fromUnit.addEventListener('change', () => {
    conv.fromUnit = fromUnit.value;
    conv.units[conv.from] = fromUnit.value;
    persist();
    compute({ announce: true });
  });
  toUnit.addEventListener('change', () => {
    conv.toUnit = toUnit.value;
    conv.units[conv.to] = toUnit.value;
    persist();
    compute({ announce: true });
  });

  on('pair', ({ base, quote }) => setAssets(base, quote));
  on('lang', () => {
    // keep the typed amount, but show it in the new language's format
    const v = parseAmount(els.amount.value, document.documentElement.lang === 'de' ? 'en' : 'de');
    if (Number.isFinite(v)) els.amount.value = fmtInputNumber(v);
    renderStatic();
    renderAssets();
    compute();
  });
  on('quotes', (changed) => {
    if (changed === 'all' || changed.has(conv.from) || changed.has(conv.to)) compute({ live: true });
  });

  setAssets(state.pair.base, state.pair.quote, { silent: true });
  renderStatic();
}

function assetButton(side) {
  const btn = h('button', { type: 'button', class: 'asset-btn asset-btn-sm', 'aria-haspopup': 'dialog', 'aria-expanded': 'false' });
  btn.addEventListener('click', () => {
    openPicker({
      anchor: btn,
      mode: side,
      current: conv[side],
      other: side === 'to' ? conv.from : null,
      onSelect: (code) => {
        let { from, to } = conv;
        if (side === 'from') {
          if (code === to) to = from;
          from = code;
        } else {
          if (code === from) from = to;
          to = code;
        }
        setAssets(from, to);
      },
    });
  });
  return btn;
}

/** Programmatic amount (e.g. from the global search "1 g gold in chf"). */
export function setConverterAmount(amountText, unit) {
  const v = parseAmount(amountText);
  if (!Number.isFinite(v)) return;
  els.amount.value = fmtInputNumber(v);
  if (unit && getAsset(conv.from) && getAsset(conv.from).gramsPerUnit) {
    conv.fromUnit = unit;
    conv.units[conv.from] = unit;
  }
  renderAssets();
  compute({ announce: true });
  persist();
}

function setAssets(from, to, { silent = false } = {}) {
  conv.from = from;
  conv.to = to;
  conv.fromUnit = unitFor(from);
  conv.toUnit = unitFor(to);
  renderAssets();
  compute({ announce: !silent });
  emit('convAssets', [from, to]);
}

function unitFor(code) {
  const asset = getAsset(code);
  if (!asset || !asset.gramsPerUnit) return null;
  const remembered = conv.units[code];
  if (remembered && getMassUnits().some((u) => u.id === remembered)) return remembered;
  return nativeMassUnit(asset) || 'g';
}

function swap() {
  const v = parseAmount(els.amount.value);
  const result = conv.lastResult;
  setAssets(conv.to, conv.from);
  // keep the numbers meaningful: the old result becomes the new amount
  if (Number.isFinite(v) && Number.isFinite(result)) {
    els.amount.value = fmtInputNumber(Number(result.toPrecision(10)));
    compute();
    persist();
  }
}

function persist() {
  save('conv', { amountText: els.amount.value, units: conv.units });
}

// ------------------------------------------------------------------ rendering
function renderStatic() {
  setText(els.heading, t('conv.title'));
  setText(els.amountLabel, t('conv.amount'));
  setText(els.resultLabel, t('conv.result'));
  els.swapBtn.setAttribute('aria-label', t('conv.swap'));
  els.swapBtn.title = t('conv.swap');
  els.copyBtn.setAttribute('aria-label', t('conv.copy'));
  els.copyBtn.title = t('conv.copy');
  els.amount.placeholder = t('conv.placeholder');
  els.quick.setAttribute('aria-label', t('conv.quick'));
  els.quick.replaceChildren(...QUICK.map((v) => h('button', {
    type: 'button',
    class: 'chip chip-sm',
    onclick: () => {
      els.amount.value = fmtInputNumber(v);
      compute({ announce: true });
      persist();
    },
  }, fmtInteger(v))));
}

function renderAssets() {
  for (const side of ['from', 'to']) {
    const code = conv[side];
    const asset = getAsset(code);
    const btn = side === 'from' ? els.fromBtn : els.toBtn;
    const name = assetName(asset || code);
    btn.replaceChildren(
      asset ? assetIcon(asset, 'sm') : null,
      h('span', { class: 'ab-code' }, code),
      uiIcon('chevronDown', { size: 16, className: 'ab-chev' }),
    );
    btn.title = name;
    btn.setAttribute('aria-label', t(side === 'from' ? 'conv.chooseFrom' : 'conv.chooseTo', { asset: `${code}, ${name}` }));

    const select = side === 'from' ? els.fromUnit : els.toUnit;
    const unit = side === 'from' ? conv.fromUnit : conv.toUnit;
    if (asset && asset.gramsPerUnit) {
      select.hidden = false;
      select.replaceChildren(...getMassUnits().map((u) => h('option', { value: u.id, selected: u.id === unit }, massUnitLabel(u.id))));
      select.value = unit;
      select.setAttribute('aria-label', t('conv.unitFor', { asset: name }));
    } else {
      select.hidden = true;
      select.replaceChildren();
    }
  }
}

const announce = debounce((text) => setText(els.announcer, text), 700);

function compute({ live = false, announce: speak = false } = {}) {
  const amountValue = parseAmount(els.amount.value);
  const empty = !els.amount.value.trim();
  const invalid = !empty && !Number.isFinite(amountValue);
  els.amount.setAttribute('aria-invalid', String(invalid));
  els.root.classList.toggle('is-invalid', invalid);
  setText(els.hint, invalid ? t('conv.invalid', { example: t('conv.example') }) : '');
  els.hint.hidden = !invalid;

  const rate = unitRate(conv.from, conv.fromUnit, conv.to, conv.toUnit);
  const loading = !Object.keys(state.quotes).length;
  els.result.classList.toggle('is-loading', loading);
  if (loading) {
    setText(els.result, '');
    setText(els.explain, '');
    return;
  }
  if (rate == null) {
    conv.lastResult = null;
    setText(els.result, t('common.na'));
    const missing = [conv.from, conv.to].filter((c) => !state.quotes[c]);
    setText(els.explain, t('hero.noPrice', { assets: missing.length ? fmtList(missing) : `${conv.from}/${conv.to}` }));
    els.meta.replaceChildren();
    els.meta.dataset.fresh = '';
    return;
  }
  const value = empty || invalid ? null : amountValue * rate;
  const previous = conv.lastResult;
  conv.lastResult = value;
  setText(els.result, value == null ? '—' : fmtAmount(value));
  if (live && value != null && previous != null && value !== previous) flash(els.result, value > previous ? 'up' : 'down');

  // "1 g Gold = 110.96 EUR · 1 EUR = 0.009012 g Gold"
  const fromLabel = sideLabel(conv.from, conv.fromUnit);
  const toLabel = sideLabel(conv.to, conv.toUnit);
  const forward = `1 ${fromLabel} = ${fmtAmount(rate)} ${conv.toUnit ? `${massUnitLabel(conv.toUnit)} ` : ''}${conv.to}`;
  const backward = `1 ${toLabel} = ${fmtAmount(1 / rate)} ${conv.fromUnit ? `${massUnitLabel(conv.fromUnit)} ` : ''}${conv.from}`;
  els.explain.replaceChildren(h('span', null, forward), h('span', { class: 'conv-explain-sep', 'aria-hidden': 'true' }, '·'), h('span', { class: 'conv-explain-inverse' }, backward));

  const pq = pairQuote(conv.from, conv.to);
  const fresh = pq.ok ? pq.freshness : null;
  if (fresh && els.meta.dataset.fresh !== `${fresh}|${document.documentElement.lang}`) {
    els.meta.replaceChildren(freshnessBadge(fresh));
    els.meta.dataset.fresh = `${fresh}|${document.documentElement.lang}`;
  }
  if (speak && value != null) {
    announce(`${els.amount.value} ${conv.fromUnit ? `${massUnitLabel(conv.fromUnit)} ` : ''}${conv.from} = ${fmtAmount(value)} ${conv.toUnit ? `${massUnitLabel(conv.toUnit)} ` : ''}${conv.to}`);
  }
}

/** "g Gold" for mass assets, otherwise the code ("BTC"). */
function sideLabel(code, unit) {
  if (!unit) return code;
  return `${massUnitLabel(unit)} ${assetName(code)}`;
}

async function onCopy() {
  if (conv.lastResult == null) return;
  const text = `${els.result.textContent} ${conv.toUnit ? `${massUnitLabel(conv.toUnit)} ` : ''}${conv.to}`;
  const ok = await copyText(text);
  toast(ok ? t('conv.copied', { value: text }) : t('common.copyFailed'));
}
