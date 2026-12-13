/**
 * "Data sources & status" dialog: where the prices come from and how each provider is doing
 * (from /api/status and the SSE "status" events).
 *
 * While open it refreshes every few seconds. Parts that contain links are not rebuilt while the
 * keyboard focus is inside them, so tabbing through the dialog is never interrupted.
 */
import { h, setText } from './dom.js';
import { t } from './i18n.js';
import { state, on } from './state.js';
import { api } from './api.js';
import { getProviders, providerName } from './assets.js';
import { uiIcon } from './icons.js';
import { fmtRelative, fmtDateTime, fmtDuration, fmtTime, fmtInteger } from './format.js';
import { freshnessBadge, stateChip } from './badges.js';

let dialog;
let titleEl;
let closeBtn;
let tilesHost;
let providersHost;
let factsHost;
let aboutHost;
let tick = null;

export function initStatusPanel(dialogEl) {
  dialog = dialogEl;
  titleEl = h('h2', { id: 'status-title', class: 'dlg-title' });
  closeBtn = h('button', { type: 'button', class: 'icon-btn', onclick: () => dialog.close() }, uiIcon('close', { size: 18 }));
  tilesHost = h('div', { class: 'st-tiles' });
  providersHost = h('div', { class: 'st-providers' });
  factsHost = h('div', { class: 'st-facts' });
  aboutHost = h('div', { class: 'st-about' });
  const body = h('div', { class: 'dlg-body' }, tilesHost, providersHost, factsHost, aboutHost);
  dialog.setAttribute('aria-labelledby', 'status-title');
  dialog.replaceChildren(h('div', { class: 'dlg-head' }, h('div', { class: 'dlg-head-icon' }, uiIcon('activity', { size: 20 })), titleEl, closeBtn), body);
  // close when clicking the backdrop (the dialog element itself, outside its content)
  dialog.addEventListener('click', (e) => {
    if (e.target === dialog) dialog.close();
  });
  dialog.addEventListener('close', () => clearInterval(tick));
  on('status', () => dialog.open && render());
  on('conn', () => dialog.open && render());
  on('lang', () => dialog.open && render({ full: true }));
}

export async function openStatusPanel() {
  render({ full: true });
  if (!dialog.open) dialog.showModal();
  clearInterval(tick);
  tick = setInterval(() => dialog.open && render(), 5000);
  try {
    state.status = await api.status();
    if (dialog.open) render();
  } catch {
    /* keep what we have (SSE status events) */
  }
}

const focusInside = (el) => el.contains(document.activeElement);

function render({ full = false } = {}) {
  setText(titleEl, t('status.title'));
  closeBtn.setAttribute('aria-label', t('common.close'));
  const s = state.status;
  const meta = state.meta || {};
  const mode = (s && s.mode) || (meta.app && meta.app.mode) || 'live';

  tilesHost.replaceChildren(
    tile(t('status.mode'), mode === 'demo' ? t('status.modeDemo') : t('status.modeLive'), mode === 'demo' ? 'demo' : 'live'),
    tile(t('status.connection'), t(`conn.${state.conn}`), state.conn === 'live' ? 'ok' : state.conn === 'offline' ? 'down' : 'warn'),
    tile(t('status.assets'), s && s.assets ? `${fmtInteger(s.assets.priced)} / ${fmtInteger(s.assets.total)}` : '—'),
    tile(t('status.refresh'), s && s.refresh ? t('status.refreshValue', { hot: s.refresh.hotSeconds, cold: Math.max(1, Math.round(s.refresh.coldSeconds / 60)) }) : '—'),
  );

  if (full || !focusInside(providersHost)) providersHost.replaceChildren(h('h3', { class: 'dlg-h3' }, t('status.providers')), providersTable(s));

  const missing = (s && s.assets && s.assets.missing) || [...state.missing];
  const facts = [];
  if (missing.length) facts.push(h('p', { class: 'st-note' }, uiIcon('alert', { size: 16 }), h('span', null, t('status.missing', { list: missing.join(', ') }))));
  if (s && s.started) {
    facts.push(h('p', { class: 'st-note st-muted' }, uiIcon('clock', { size: 16 }),
      h('span', null, t('status.uptime', { since: fmtDateTime(s.started), duration: fmtDuration((s.now || Date.now()) - s.started), version: s.version || (meta.app && meta.app.version) || '' }))));
  }
  factsHost.replaceChildren(...facts);

  if (full || !aboutHost.firstChild) {
    const legend = h('dl', { class: 'fresh-legend' },
      ...['LIVE', 'DELAYED', 'DAILY', 'SIMULATED'].map((f) => {
        const kind = { LIVE: 'live', DELAYED: 'delayed', DAILY: 'daily', SIMULATED: 'demo' }[f];
        return h('div', null, h('dt', null, freshnessBadge(f, { compact: true })), h('dd', null, t(`fresh.${kind}.tip`)));
      }));
    aboutHost.replaceChildren(
      h('h3', { class: 'dlg-h3' }, t('status.howTitle')),
      h('p', { class: 'st-text' }, t('status.how1')),
      h('p', { class: 'st-text' }, t('status.how2')),
      legend,
      mode === 'demo' ? h('p', { class: 'st-text st-demo' }, uiIcon('flask', { size: 16 }), h('span', null, t('status.demoNote'))) : null,
    );
  }
}

function providersTable(s) {
  const providers = (s && s.providers) || getProviders().map((p) => ({ ...p, state: 'idle' }));
  const rows = providers.map((p) => {
    const label = providerName(p.id) || p.name || p.id;
    const name = p.website
      ? h('a', { href: p.website, target: '_blank', rel: 'noopener noreferrer', class: 'st-link' }, label, uiIcon('external', { size: 13 }))
      : h('span', null, label);
    let detail = '—';
    if (p.lastError) {
      detail = h('span', { class: 'st-error' },
        h('span', { class: 'st-error-msg' }, p.lastError),
        p.lastErrorAt ? h('span', { class: 'st-muted' }, ` · ${fmtRelative(p.lastErrorAt)}`) : null);
    }
    const extra = [];
    if (p.state === 'cooldown' && p.cooldownUntil) extra.push(t('status.cooldownUntil', { time: fmtTime(p.cooldownUntil, { seconds: false }) }));
    if (p.successCount != null || p.errorCount != null) extra.push(t('status.counts', { ok: fmtInteger(p.successCount || 0), err: fmtInteger(p.errorCount || 0) }));
    return h('tr', null,
      h('th', { scope: 'row' }, name, extra.length ? h('span', { class: 'st-sub' }, extra.join(' · ')) : null),
      h('td', null, stateChip(p.state)),
      h('td', { title: p.lastSuccess ? fmtDateTime(p.lastSuccess) : null }, p.lastSuccess ? fmtRelative(p.lastSuccess) : t('status.never')),
      h('td', { class: 'st-err-cell' }, detail));
  });
  return h('div', { class: 'table-scroll' }, h('table', { class: 'data-table st-table' },
    h('caption', { class: 'sr-only' }, t('status.providers')),
    h('thead', null, h('tr', null,
      h('th', { scope: 'col' }, t('status.colProvider')),
      h('th', { scope: 'col' }, t('status.colState')),
      h('th', { scope: 'col' }, t('status.colSuccess')),
      h('th', { scope: 'col' }, t('status.colError')))),
    h('tbody', null, rows)));
}

function tile(label, value, tone) {
  return h('div', { class: `st-tile${tone ? ` tone-${tone}` : ''}` },
    h('span', { class: 'st-tile-label' }, label),
    h('span', { class: 'st-tile-value' }, tone ? h('span', { class: 'st-dot', 'aria-hidden': 'true' }) : null, value));
}
