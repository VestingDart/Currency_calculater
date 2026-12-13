/**
 * Icons.
 *
 *  - Asset icons: country flags (flag-icons, MIT) and crypto logos (cryptocurrency-icons, CC0) are
 *    vendored SVG files under icons/. Metals, energy and agriculture use our own small badges:
 *    metallic "coins" with the element symbol (Au, Ag, Pt, Pd, Cu) and simple glyphs on a tinted
 *    disc. Stock indices show their country flag with a small chart badge.
 *  - UI icons: a handful of simple stroke icons drawn for this app.
 *
 * Every icon is decorative (aria-hidden) - the code / name is always shown next to it.
 */
import { h, fromHTML } from './dom.js';

// ------------------------------------------------------------------ UI icons (24x24, stroke)
const UI = {
  search: '<circle cx="11" cy="11" r="6.5"/><path d="M16 16l4 4"/>',
  swap: '<path d="M4 8h14M14.5 4.5L18 8l-3.5 3.5M20 16H6M9.5 12.5L6 16l3.5 3.5"/>',
  swapVertical: '<path d="M8 4v15M4.5 15.5L8 19l3.5-3.5M16 20V5M12.5 8.5L16 5l3.5 3.5"/>',
  star: '<path d="M12 3.7l2.32 5.7 6.14.45-4.7 3.97 1.47 5.98L12 16.55 6.77 19.8l1.47-5.98-4.7-3.97 6.14-.45z" stroke-linejoin="round"/>',
  link: '<path d="M10 14a4 4 0 0 0 5.66 0l3-3a4 4 0 0 0-5.66-5.66l-1.2 1.2M14 10a4 4 0 0 0-5.66 0l-3 3a4 4 0 0 0 5.66 5.66l1.2-1.2"/>',
  copy: '<rect x="8.5" y="8.5" width="11" height="11" rx="2.2"/><path d="M15.5 8.5V6.7a2.2 2.2 0 0 0-2.2-2.2H6.7a2.2 2.2 0 0 0-2.2 2.2v6.6a2.2 2.2 0 0 0 2.2 2.2h1.8"/>',
  check: '<path d="M5 12.5l4.5 4.5L19 7.5"/>',
  close: '<path d="M6.5 6.5l11 11M17.5 6.5l-11 11"/>',
  sun: '<circle cx="12" cy="12" r="4"/><path d="M12 2.8v2.1M12 19.1v2.1M2.8 12h2.1M19.1 12h2.1M5.5 5.5l1.5 1.5M17 17l1.5 1.5M5.5 18.5L7 17M17 7l1.5-1.5"/>',
  moon: '<path d="M19.5 14.6A7.8 7.8 0 0 1 9.4 4.5a7.8 7.8 0 1 0 10.1 10.1z"/>',
  chevronDown: '<path d="M7 10l5 5 5-5"/>',
  info: '<circle cx="12" cy="12" r="8.5"/><path d="M12 11v5.2M12 7.6v.2"/>',
  activity: '<path d="M3.5 12h3.6l2.6-6.5 4.6 13 2.6-6.5h3.6"/>',
  refresh: '<path d="M19.5 12a7.5 7.5 0 1 1-2.2-5.3M19.5 4.5v4.6h-4.6"/>',
  table: '<rect x="4" y="5" width="16" height="14" rx="2"/><path d="M4 10h16M4 14.5h16M10 10v9"/>',
  chart: '<path d="M4.5 4.5v15h15"/><path d="M8 15l3.5-4 3 2.5 4.5-6"/>',
  flask: '<path d="M9.5 3.5h5M10.5 3.5v5.2l-4.9 8.6a2.2 2.2 0 0 0 1.9 3.2h9a2.2 2.2 0 0 0 1.9-3.2l-4.9-8.6V3.5M8 14h8"/>',
  external: '<path d="M14 4.5h5.5V10M19.5 4.5l-8 8M17.5 14v3.8a1.7 1.7 0 0 1-1.7 1.7H6.2a1.7 1.7 0 0 1-1.7-1.7V8.2a1.7 1.7 0 0 1 1.7-1.7H10"/>',
  plus: '<path d="M12 5.5v13M5.5 12h13"/>',
  clock: '<circle cx="12" cy="12" r="8.5"/><path d="M12 7.5V12l3 2"/>',
  calendar: '<rect x="4.5" y="5.5" width="15" height="14" rx="2"/><path d="M4.5 10h15M8.5 3.5v4M15.5 3.5v4"/>',
  keyboard: '<rect x="3" y="6" width="18" height="12" rx="2"/><path d="M7 10h.01M11 10h.01M15 10h.01M7 14h10"/>',
  alert: '<path d="M12 4.5l8.5 15h-17z" stroke-linejoin="round"/><path d="M12 10v4.2M12 16.8v.2"/>',
  wifiOff: '<path d="M4 4l16 16M8.5 12.6a5.5 5.5 0 0 1 6.4-.8M5 9.3a10 10 0 0 1 4.3-2.4M19 9.3a10 10 0 0 0-5.2-2.6M12 17.5v.1"/>',
};

/** Returns a UI icon as an <svg> element. */
export function uiIcon(name, { size = 18, className = '' } = {}) {
  const body = UI[name] || UI.info;
  return fromHTML(
    `<svg class="ui-icon ${className}" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">${body}</svg>`,
  );
}

/** Small filled triangle used next to price changes (shape + sign carry the meaning, not only color). */
export function trendArrow(dir) {
  const path = dir === 'up' ? 'M12 6.5l6 9.5H6z' : dir === 'down' ? 'M12 17.5L6 8h12z' : 'M6 11h12v2H6z';
  return fromHTML(`<svg class="trend-arrow" width="10" height="10" viewBox="0 0 24 24" aria-hidden="true" focusable="false"><path d="${path}" fill="currentColor"/></svg>`);
}

// ------------------------------------------------------------------ commodity glyphs (24x24, filled)
const GLYPHS = {
  // crude oil drop with a highlight
  oil: '<path d="M12 3.8c-3 3.7-5.2 6.6-5.2 9.5a5.2 5.2 0 0 0 10.4 0c0-2.9-2.2-5.8-5.2-9.5z" fill="currentColor"/><path d="M9.5 13.6a2.7 2.7 0 0 0 2.1 2.6" fill="none" stroke="#fff" stroke-opacity=".6" stroke-width="1.4" stroke-linecap="round"/>',
  // gas flame with an inner flame
  gas: '<path d="M12 3c1.6 3.1 5.6 5.5 5.6 10.6A5.6 5.6 0 0 1 12 19.4a5.6 5.6 0 0 1-5.6-5.6c0-2.6 1.5-4.2 2.8-5.4.1 1.8.8 2.9 1.9 3.2-.5-3 0-6 .9-8.6z" fill="currentColor"/><path d="M12 12.4c.9 1.4 2.6 2.3 2.6 4.1a2.6 2.6 0 0 1-5.2 0c0-1.7 1.7-2.6 2.6-4.1z" fill="#fff" fill-opacity=".45"/>',
  // fuel pump
  fuel: '<rect x="5.6" y="4.4" width="8.4" height="15" rx="1.4" fill="currentColor"/><rect x="7.3" y="6.3" width="5" height="3.7" rx=".7" fill="#000" fill-opacity=".3"/><rect x="4.6" y="18.4" width="10.4" height="1.8" rx=".6" fill="currentColor"/><path d="M14 8.6h1.5a1.3 1.3 0 0 1 1.3 1.3v6.2a1.15 1.15 0 0 0 2.3 0V9.6L17 7.3" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round"/>',
  // wheat ear
  wheat: '<path d="M12 20.6V8.6" stroke="currentColor" stroke-width="1.5" stroke-linecap="round"/><ellipse cx="12" cy="5.6" rx="1.45" ry="2.4" fill="currentColor"/><g fill="currentColor"><ellipse cx="9.9" cy="9.3" rx="1.35" ry="2.3" transform="rotate(-38 9.9 9.3)"/><ellipse cx="14.1" cy="9.3" rx="1.35" ry="2.3" transform="rotate(38 14.1 9.3)"/><ellipse cx="9.9" cy="12.6" rx="1.35" ry="2.3" transform="rotate(-38 9.9 12.6)"/><ellipse cx="14.1" cy="12.6" rx="1.35" ry="2.3" transform="rotate(38 14.1 12.6)"/><ellipse cx="9.9" cy="15.9" rx="1.35" ry="2.3" transform="rotate(-38 9.9 15.9)"/><ellipse cx="14.1" cy="15.9" rx="1.35" ry="2.3" transform="rotate(38 14.1 15.9)"/></g>',
  // corn cob with leaves
  corn: '<path d="M12 3.4c2.3 0 3.6 2.9 3.6 7.1S14.3 18 12 18s-3.6-3.3-3.6-7.5S9.7 3.4 12 3.4z" fill="currentColor"/><path d="M9.2 8h5.6M8.8 11h6.4M9.2 14h5.6M12 3.8V17.6" stroke="#000" stroke-opacity=".22" stroke-width=".9"/><path d="M12 20.8c-3.3-.8-5.8-3.9-6.2-8.6 1.6 2.4 3.4 3.9 6.2 4.8 2.8-.9 4.6-2.4 6.2-4.8-.4 4.7-2.9 7.8-6.2 8.6z" fill="#fff" fill-opacity=".9"/>',
  // soybean pod with three beans
  soy: '<path d="M5.4 15.6c0-5.2 5-10.2 11.1-10.2 1.5 0 2.4 1 2.1 2.3-1 5.3-5.8 10.3-11 11-1.3.2-2.2-1.2-2.2-3.1z" fill="currentColor"/><g fill="#000" fill-opacity=".22"><circle cx="9.1" cy="14.9" r="1.85"/><circle cx="12.1" cy="11.9" r="1.85"/><circle cx="15.1" cy="8.9" r="1.85"/></g>',
  // coffee bean
  coffee: '<g transform="rotate(35 12 12)"><ellipse cx="12" cy="12" rx="5.3" ry="7.4" fill="currentColor"/><path d="M12 4.8c-1.9 2.2-1.9 4.6 0 7.2s1.9 5 0 7.2" fill="none" stroke="#000" stroke-opacity=".38" stroke-width="1.4" stroke-linecap="round"/></g>',
  // cocoa pod
  cocoa: '<g transform="rotate(32 12 12.5)"><path d="M12 4.6c3 0 4.9 3.6 4.9 8s-2 7.6-4.9 7.6-4.9-3.2-4.9-7.6 1.9-8 4.9-8z" fill="currentColor"/><path d="M12 5.2v14.6M9.6 6.6c-.9 3.8-.9 7.6 0 11.6M14.4 6.6c.9 3.8.9 7.6 0 11.6" fill="none" stroke="#000" stroke-opacity=".26" stroke-width="1"/><path d="M12 4.7V2.6" stroke="currentColor" stroke-width="1.5" stroke-linecap="round"/></g>',
  // sugar cube
  sugar: '<path d="M12 4.6l6.4 3.4L12 11.4 5.6 8z" fill="currentColor"/><path d="M5.6 8L12 11.4v7.9l-6.4-3.4z" fill="currentColor" fill-opacity=".72"/><path d="M18.4 8L12 11.4v7.9l6.4-3.4z" fill="currentColor" fill-opacity=".5"/><g fill="#000" fill-opacity=".14"><circle cx="9" cy="13" r=".6"/><circle cx="8" cy="15.4" r=".6"/><circle cx="15" cy="13.2" r=".6"/><circle cx="16" cy="15.5" r=".6"/><circle cx="12" cy="7.6" r=".6"/></g>',
};

const METAL_SYMBOLS = { au: 'Au', ag: 'Ag', pt: 'Pt', pd: 'Pd', cu: 'Cu' };

const INDEX_BADGE = '<svg viewBox="0 0 12 12" aria-hidden="true" focusable="false"><path d="M2 8.6l2.6-2.7 1.9 1.6L10 3.6" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"/></svg>';

/**
 * Asset icon as a <span class="asset-icon"> (size via CSS: .ai-sm / .ai-md / .ai-lg).
 * @param asset  asset object from /api/meta
 */
export function assetIcon(asset, size = 'md') {
  const icon = (asset && asset.icon) || '';
  const [kind, id] = icon.split(':');
  const wrap = h('span', { class: `asset-icon ai-${size}`, 'aria-hidden': 'true' });

  if (kind === 'flag' && id) {
    wrap.classList.add('ai-img');
    wrap.append(iconImage(`icons/flags/${id}.svg`, wrap, asset));
    if (asset.category === 'INDEX') {
      wrap.classList.add('ai-index');
      wrap.append(h('span', { class: 'ai-badge' }, fromHTML(INDEX_BADGE)));
    }
  } else if (kind === 'crypto' && id) {
    wrap.classList.add('ai-img', 'ai-crypto');
    wrap.append(iconImage(`icons/crypto/${id}.svg`, wrap, asset));
  } else if (kind === 'metal' && METAL_SYMBOLS[id]) {
    wrap.classList.add('ai-metal', `ai-metal-${id}`);
    // drawn by CSS (::before), so it is no text that could clash with a button's accessible name
    wrap.append(h('span', { class: 'ai-sym', 'data-sym': METAL_SYMBOLS[id] }));
  } else if ((kind === 'energy' || kind === 'agri') && GLYPHS[id]) {
    wrap.classList.add('ai-glyph', `ai-g-${id}`);
    wrap.append(fromHTML(`<svg viewBox="0 0 24 24" aria-hidden="true" focusable="false">${GLYPHS[id]}</svg>`));
  } else {
    // Unknown icon: monogram
    monogram(wrap, asset);
  }
  return wrap;
}

function monogram(wrap, asset) {
  wrap.classList.remove('ai-img', 'ai-crypto', 'ai-index');
  wrap.classList.add('ai-mono');
  wrap.replaceChildren(h('span', { class: 'ai-sym', 'data-sym': ((asset && asset.code) || '?').slice(0, 2) }));
}

// The icon files are tiny and local, so they load eagerly (no pop-in while scrolling).
// A file that is missing (e.g. a new asset the backend added later) falls back to the monogram.
function iconImage(src, wrap, asset) {
  return h('img', { src, alt: '', decoding: 'async', draggable: 'false', onerror: () => monogram(wrap, asset) });
}

/** Two overlapping icons for a pair: the base icon, with the smaller quote icon at its lower right. */
export function pairIcon(baseAsset, quoteAsset, size = 'md') {
  return h('span', { class: `pair-icon pi-${size}`, 'aria-hidden': 'true' }, assetIcon(baseAsset, size), assetIcon(quoteAsset, 'xs'));
}
