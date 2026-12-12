/**
 * Small shared status elements: the freshness badge (LIVE / DELAYED / DAILY / DEMO) and the
 * provider state chip (ok / degraded / down / cooldown / idle). Both always show a text label
 * (and a dot or icon), so the meaning never depends on color alone.
 */
import { h } from './dom.js';
import { t } from './i18n.js';
import { uiIcon } from './icons.js';

const FRESH_KIND = { LIVE: 'live', DELAYED: 'delayed', DAILY: 'daily', SIMULATED: 'demo' };

/**
 * @param {string} freshness LIVE | DELAYED | DAILY | SIMULATED
 * @param {object} [o]
 * @param {boolean} [o.compact] table variant: not focusable, native tooltip only
 */
export function freshnessBadge(freshness, { compact = false } = {}) {
  const kind = FRESH_KIND[freshness] || 'unknown';
  const label = t(`fresh.${kind}`);
  const tip = t(`fresh.${kind}.tip`);
  return h('span', {
    class: `badge badge-${kind}${compact ? ' badge-compact' : ''}`,
    tabindex: compact ? null : '0',
    'data-tip': compact ? null : tip,
    title: compact ? tip : null,
  },
  h('span', { class: 'badge-dot', 'aria-hidden': 'true' }),
  h('span', { class: 'badge-label' }, label),
  h('span', { class: 'sr-only' }, ` – ${tip}`));
}

const STATE_ICON = { ok: 'check', degraded: 'alert', down: 'close', cooldown: 'clock', idle: 'info' };

/** Provider state chip for the status panel. */
export function stateChip(stateId) {
  const id = STATE_ICON[stateId] ? stateId : 'idle';
  return h('span', { class: `state-chip state-${id}` }, uiIcon(STATE_ICON[id], { size: 14 }), h('span', null, t(`state.${id}`)));
}
