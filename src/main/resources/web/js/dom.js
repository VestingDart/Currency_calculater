/**
 * Tiny DOM helpers - no framework, just a few conveniences.
 *
 * h('button', { class: 'x', type: 'button', onclick: fn, 'aria-label': 'Close' }, 'text', childNode)
 * creates an element. Text children are always inserted as text nodes (never as HTML), so
 * data from the API can never inject markup.
 */

/** Creates an element with attributes, event handlers and children. */
export function h(tag, props = null, ...children) {
  const el = document.createElement(tag);
  if (props) {
    for (const [key, value] of Object.entries(props)) {
      if (value == null || value === false) continue;
      if (key === 'class') el.className = value;
      else if (key === 'text') el.textContent = value;
      else if (key === 'dataset') Object.assign(el.dataset, value);
      else if (key === 'style' && typeof value === 'object') Object.assign(el.style, value);
      else if (key.startsWith('on') && typeof value === 'function') el.addEventListener(key.slice(2), value);
      else if (value === true) el.setAttribute(key, '');
      else el.setAttribute(key, String(value));
    }
  }
  append(el, children);
  return el;
}

function append(el, children) {
  for (const child of children) {
    if (child == null || child === false) continue;
    if (Array.isArray(child)) append(el, child);
    else el.append(child instanceof Node ? child : document.createTextNode(String(child)));
  }
}

/** Parses a trusted, static SVG/HTML string that is part of this code base (icons). */
export function fromHTML(markup) {
  const tpl = document.createElement('template');
  tpl.innerHTML = markup.trim();
  return tpl.content.firstElementChild;
}

/** Removes all children of an element. */
export function clear(el) {
  while (el.firstChild) el.removeChild(el.firstChild);
  return el;
}

export const $ = (selector, root = document) => root.querySelector(selector);
export const $$ = (selector, root = document) => [...root.querySelectorAll(selector)];

/** Sets textContent only when it changed (avoids needless layout work on live ticks). */
export function setText(el, text) {
  const value = text == null ? '' : String(text);
  if (el.textContent !== value) el.textContent = value;
}

/** Toggles a class and returns the element (chainable). */
export function toggleClass(el, name, on) {
  el.classList.toggle(name, !!on);
  return el;
}

/** Calls fn at most once per animation frame. */
export function rafThrottle(fn) {
  let scheduled = false;
  let lastArgs;
  return (...args) => {
    lastArgs = args;
    if (scheduled) return;
    scheduled = true;
    requestAnimationFrame(() => {
      scheduled = false;
      fn(...lastArgs);
    });
  };
}

export function debounce(fn, ms) {
  let timer;
  return (...args) => {
    clearTimeout(timer);
    timer = setTimeout(() => fn(...args), ms);
  };
}

export const prefersReducedMotion = () => window.matchMedia('(prefers-reduced-motion: reduce)').matches;

/**
 * Briefly highlights an element (green / red) after a live price change.
 * Re-triggers the CSS animation even if the class is already present.
 */
export function flash(el, direction) {
  if (!el || !direction) return;
  el.classList.remove('flash-up', 'flash-down');
  // Reading offsetWidth forces a reflow so the animation restarts.
  void el.offsetWidth;
  el.classList.add(direction === 'up' ? 'flash-up' : 'flash-down');
}

/** Small toast notification at the bottom of the screen (announced politely to screen readers). */
export function toast(message, { timeout = 2600 } = {}) {
  const host = document.getElementById('toasts');
  if (!host) return;
  const item = h('div', { class: 'toast' }, message);
  host.append(item);
  requestAnimationFrame(() => item.classList.add('show'));
  setTimeout(() => {
    item.classList.remove('show');
    setTimeout(() => item.remove(), 300);
  }, timeout);
}

/** Copies text to the clipboard, with a fallback for non-secure contexts. */
export async function copyText(text) {
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    /* fall through to the legacy path */
  }
  const area = h('textarea', { style: { position: 'fixed', opacity: '0', left: '-9999px' }, readonly: true });
  area.value = text;
  document.body.append(area);
  area.select();
  let ok = false;
  try {
    ok = document.execCommand('copy');
  } catch {
    ok = false;
  }
  area.remove();
  return ok;
}

/** True if the keyboard event happens inside a text field (shortcuts must not fire there). */
export function isTypingTarget(target) {
  if (!target || !(target instanceof Element)) return false;
  if (target.isContentEditable) return true;
  const tag = target.tagName;
  if (tag === 'TEXTAREA' || tag === 'SELECT') return true;
  if (tag === 'INPUT') {
    const type = (target.getAttribute('type') || 'text').toLowerCase();
    return !['button', 'checkbox', 'radio', 'submit', 'reset', 'range', 'color'].includes(type);
  }
  return false;
}

let uid = 0;
/** Unique id for aria relationships. */
export const nextId = (prefix = 'id') => `${prefix}-${++uid}`;
