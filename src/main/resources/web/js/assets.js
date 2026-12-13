/**
 * Everything about assets: lookup, localized names, search, and the price math.
 *
 * Every price from the backend is a USD price, so the price of A in B is simply usd(A) / usd(B).
 * Mass assets (gramsPerUnit) can be converted in any mass unit (troy oz, g, kg, lb, t).
 */
import { state } from './state.js';
import { getLang, t } from './i18n.js';

let assets = [];
let byCode = new Map();
let massUnits = [];
let providers = new Map();
let categories = [];

/** Freshness from best to worst - a cross rate is only as fresh as its weakest leg. */
const FRESHNESS_ORDER = ['LIVE', 'DELAYED', 'DAILY', 'SIMULATED'];

export function setMeta(meta) {
  assets = (meta.assets || []).map((a) => ({
    ...a,
    names: a.names || {},
    aliases: a.aliases || [],
    sources: Array.isArray(a.sources) ? a.sources : Object.keys(a.sources || {}),
  }));
  byCode = new Map(assets.map((a) => [a.code, a]));
  massUnits = meta.massUnits && meta.massUnits.length ? meta.massUnits : [
    { id: 'oz', label: 'troy oz', grams: 31.1034768 },
    { id: 'g', label: 'g', grams: 1 },
    { id: 'kg', label: 'kg', grams: 1000 },
    { id: 'lb', label: 'lb', grams: 453.59237 },
    { id: 't', label: 't', grams: 1000000 },
  ];
  providers = new Map((meta.providers || []).map((p) => [p.id, p]));
  categories = meta.categories && meta.categories.length ? meta.categories : [
    { id: 'FIAT' }, { id: 'METAL' }, { id: 'ENERGY' }, { id: 'AGRICULTURE' }, { id: 'INDEX' }, { id: 'CRYPTO' },
  ];
  searchIndex = null;
}

export const allAssets = () => assets;
export const getAsset = (code) => byCode.get(code) || null;
export const getCategories = () => categories;
export const getMassUnits = () => massUnits;
export const getProvider = (id) => providers.get(id) || null;
export const getProviders = () => [...providers.values()];

// ------------------------------------------------------------------ names & labels
const displayNames = new Map();
function currencyDisplayName(code, lang) {
  try {
    let dn = displayNames.get(lang);
    if (!dn) {
      dn = new Intl.DisplayNames([lang], { type: 'currency', fallback: 'none' });
      displayNames.set(lang, dn);
    }
    return dn.of(code) || null;
  } catch {
    return null;
  }
}

/** Localized asset name: fiat via Intl.DisplayNames, everything else via names[lang] from /api/meta. */
export function assetName(assetOrCode, lang = getLang()) {
  const a = typeof assetOrCode === 'string' ? getAsset(assetOrCode) : assetOrCode;
  if (!a) return String(assetOrCode || '');
  if (a.category === 'FIAT') {
    const n = currencyDisplayName(a.code, lang);
    if (n && n !== a.code) return n;
  }
  return (a.names && a.names[lang]) || a.name || a.code;
}

export function categoryLabel(id) {
  const key = `cat.${id}`;
  const text = t(key);
  if (text !== key) return text;
  const c = categories.find((x) => x.id === id);
  return (c && c.label) || id;
}

/** "troy oz" -> "Feinunze" etc. Unknown units are shown as they come. */
export function unitLabel(unit) {
  if (!unit) return '';
  const key = `unit.${unit}`;
  const text = t(key);
  return text === key ? unit : text;
}

/** "per troy oz" / "je Feinunze" - only for commodities. */
export function perUnitLabel(asset) {
  if (!asset || !asset.unit) return '';
  if (!['METAL', 'ENERGY', 'AGRICULTURE'].includes(asset.category)) return '';
  return t('unit.per', { unit: unitLabel(asset.unit) });
}

export function providerName(id) {
  if (!id || id === 'fixed') return null;
  if (id === 'demo') return t('source.demo');
  const p = providers.get(id);
  return p ? p.name : id;
}

/**
 * The currency an asset is normally quoted in (/api/meta "priceCurrency"): the exchange's currency
 * for stock indices (DAX -> EUR, Nikkei 225 -> JPY), USD for everything else.
 */
export function priceCurrency(assetOrCode) {
  const a = typeof assetOrCode === 'string' ? getAsset(assetOrCode) : assetOrCode;
  const ccy = a && a.priceCurrency;
  return ccy && ccy !== a.code && byCode.has(ccy) ? ccy : null;
}

/**
 * Sensible quote for an asset that was picked on its own: indices in their own currency
 * (points converted into another currency are correct but unfamiliar), everything else in
 * the home currency (or USD / EUR if the asset IS the home currency).
 */
export function defaultQuoteFor(code, home = state.home) {
  const a = getAsset(code);
  if (a && a.category === 'INDEX' && priceCurrency(a)) return priceCurrency(a);
  if (code !== home) return home;
  return code === 'USD' ? 'EUR' : 'USD';
}

/** Mass unit that corresponds to the asset's own unit (XAU -> oz, XCU -> lb, COCOA -> t). */
export function nativeMassUnit(asset) {
  if (!asset || !asset.gramsPerUnit) return null;
  const match = massUnits.find((u) => Math.abs(u.grams - asset.gramsPerUnit) / asset.gramsPerUnit < 1e-6);
  return match ? match.id : null;
}

export function massUnit(id) {
  return massUnits.find((u) => u.id === id) || null;
}

export function massUnitLabel(id) {
  const key = `mass.${id}`;
  const text = t(key);
  if (text !== key) return text;
  const u = massUnit(id);
  return u ? u.label : id;
}

// ------------------------------------------------------------------ resolving & search
/** Lower-case, without accents ("Öl" -> "ol", "Türkische" -> "turkische"). */
export function normalize(text) {
  return String(text || '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/ß/g, 'ss')
    .toLowerCase()
    .trim();
}

let searchIndex = null;
function buildIndex() {
  searchIndex = assets.map((a, order) => {
    const names = new Set([a.name, ...Object.values(a.names || {})]);
    if (a.category === 'FIAT') {
      for (const lang of ['en', 'de']) {
        const n = currencyDisplayName(a.code, lang);
        if (n) names.add(n);
      }
    }
    return {
      asset: a,
      order,
      code: normalize(a.code),
      aliases: a.aliases.map(normalize),
      names: [...names].filter(Boolean).map(normalize),
      symbol: a.symbol ? a.symbol.toLowerCase() : null,
    };
  });
}

/**
 * Scores how well a query matches an asset (0 = no match).
 * Returns { score, via } where via is the alias that matched (shown as a hint).
 */
function scoreEntry(entry, q) {
  if (!q) return { score: 1, via: null };
  let best = 0;
  let via = null;
  const consider = (score, hint = null) => {
    if (score > best) {
      best = score;
      via = hint;
    }
  };
  if (entry.code === q) consider(100);
  else if (entry.code.startsWith(q)) consider(80 - (entry.code.length - q.length));
  for (let i = 0; i < entry.aliases.length; i++) {
    const al = entry.aliases[i];
    if (al === q) consider(95, entry.asset.aliases[i]);
    else if (al.startsWith(q) && q.length >= 2) consider(70 - (al.length - q.length) * 0.5, entry.asset.aliases[i]);
  }
  for (const n of entry.names) {
    if (n === q) consider(92);
    else if (n.startsWith(q)) consider(75 - Math.min(10, (n.length - q.length) * 0.2));
    else if (q.length >= 2 && n.split(/[\s\-().,/&]+/).some((w) => w.startsWith(q))) consider(62);
    else if (q.length >= 3 && n.includes(q)) consider(40);
  }
  if (entry.symbol && entry.symbol === q) consider(85);
  return { score: best, via };
}

/** Searches assets by code, alias, localized names (en + de) and symbol. Sorted by relevance. */
export function searchAssets(query, { category = null } = {}) {
  if (!searchIndex) buildIndex();
  const q = normalize(query);
  const out = [];
  for (const entry of searchIndex) {
    if (category && entry.asset.category !== category) continue;
    const { score, via } = scoreEntry(entry, q);
    if (score > 0) out.push({ asset: entry.asset, score, via, order: entry.order });
  }
  if (q) out.sort((a, b) => b.score - a.score || a.order - b.order);
  return out;
}

/** Best single asset for a piece of text, or null. Requires a reasonably good match. */
export function resolveAsset(text, minScore = 60) {
  const q = normalize(text);
  if (!q) return null;
  const direct = getAsset(String(text).trim().toUpperCase());
  if (direct) return direct;
  const [best] = searchAssets(q);
  return best && best.score >= minScore ? best.asset : null;
}

/** Resolves a code or alias exactly (for URL hashes): "gold" -> XAU. */
export function resolveCode(text) {
  if (!text) return null;
  const upper = String(text).trim().toUpperCase();
  if (byCode.has(upper)) return upper;
  const n = normalize(text);
  const hit = assets.find((a) => a.aliases.some((al) => normalize(al) === n));
  return hit ? hit.code : null;
}

const SEPARATORS = /\s*(?:\/|\\|→|->|=>|=|\bvs\.?|\bversus\b|\bin\b|\bto\b|\binto\b|\bgegen\b|\bnach\b|\bzu\b|\bin\b)\s*/i;

/**
 * Understands pair queries like "gold eur", "XAU/EUR", "btc vs gold", "1 g gold in chf",
 * "100 usd to eur". Returns up to three { base, quote, amount, unit, score } suggestions.
 */
export function parsePairQuery(query) {
  let text = String(query || '').trim();
  if (!text) return [];
  // optional leading amount ("100", "2,5", "1.000") and mass unit ("g", "kg", "oz", "lb", "t")
  let amount = null;
  let unit = null;
  const amountMatch = /^(-?[\d.,]+(?:\s*[km])?)\s+(.*)$/i.exec(text);
  if (amountMatch) {
    amount = amountMatch[1];
    text = amountMatch[2];
    const unitMatch = /^(g|kg|oz|lb|t|gramm?|gram|grams|unze|unzen|ounce|ounces|tonne|tonnen|ton|tons)\s+(.*)$/i.exec(text);
    if (unitMatch) {
      const u = normalize(unitMatch[1]);
      unit = { g: 'g', gram: 'g', gramm: 'g', grams: 'g', kg: 'kg', oz: 'oz', unze: 'oz', unzen: 'oz', ounce: 'oz', ounces: 'oz', lb: 'lb', t: 't', tonne: 't', tonnen: 't', ton: 't', tons: 't' }[u] || null;
      text = unitMatch[2];
    }
  }
  const candidates = [];
  const parts = text.split(SEPARATORS).filter(Boolean);
  if (parts.length === 2) candidates.push(parts);
  const words = text.split(/\s+/).filter(Boolean);
  for (let i = 1; i < words.length; i++) candidates.push([words.slice(0, i).join(' '), words.slice(i).join(' ')]);

  const results = [];
  const seen = new Set();
  for (const [left, right] of candidates) {
    const a = searchAssets(left)[0];
    const b = searchAssets(right)[0];
    if (!a || !b || a.asset.code === b.asset.code) continue;
    if (a.score < 40 || b.score < 40) continue;
    const key = `${a.asset.code}/${b.asset.code}`;
    if (seen.has(key)) continue;
    seen.add(key);
    results.push({
      base: a.asset.code,
      quote: b.asset.code,
      amount,
      unit: unit && a.asset.gramsPerUnit ? unit : null,
      score: Math.min(a.score, b.score),
    });
  }
  results.sort((x, y) => y.score - x.score);
  return results.slice(0, 3);
}

// ------------------------------------------------------------------ prices
export function quoteOf(code) {
  const q = state.quotes[code];
  return q && Number.isFinite(q.usd) && q.usd > 0 ? q : null;
}

export const usd = (code) => {
  const q = quoteOf(code);
  return q ? q.usd : null;
};

export function worseFreshness(a, b) {
  const ia = FRESHNESS_ORDER.indexOf(a);
  const ib = FRESHNESS_ORDER.indexOf(b);
  if (ia < 0) return b || null;
  if (ib < 0) return a || null;
  return ia >= ib ? a : b;
}

/**
 * Everything the UI needs to show a pair:
 * { ok, price, prev, change, changePct, freshness, time, sources[], missing[] }
 */
export function pairQuote(base, quote) {
  const qb = quoteOf(base);
  const qq = quoteOf(quote);
  if (!qb || !qq) {
    return { ok: false, missing: [!qb && base, !qq && quote].filter(Boolean) };
  }
  const price = qb.usd / qq.usd;
  const prevB = base === 'USD' ? 1 : qb.prev;
  const prevQ = quote === 'USD' ? 1 : qq.prev;
  const prev = prevB != null && prevQ != null && prevB > 0 && prevQ > 0 ? prevB / prevQ : null;
  const change = prev != null ? price - prev : null;
  const changePct = prev != null ? (price / prev - 1) * 100 : null;
  const times = [qb, qq].filter((x, i) => (i === 0 ? base : quote) !== 'USD').map((x) => x.time).filter(Boolean);
  const sources = [...new Set([qb.source, qq.source].map(providerName).filter(Boolean))];
  const freshness = base === 'USD' ? qq.freshness : quote === 'USD' ? qb.freshness : worseFreshness(qb.freshness, qq.freshness);
  return {
    ok: true,
    price,
    prev,
    change,
    changePct,
    freshness,
    time: times.length ? Math.min(...times) : qb.time || qq.time,
    sources,
  };
}

/** Grams per selected unit divided by grams per native unit (1 for non-mass assets). */
function unitFactor(asset, unitId) {
  if (!asset || !asset.gramsPerUnit || !unitId) return 1;
  const u = massUnit(unitId);
  return u ? u.grams / asset.gramsPerUnit : 1;
}

/** Price of ONE fromUnit of `from`, expressed in toUnit of `to`. */
export function unitRate(from, fromUnit, to, toUnit) {
  const pf = usd(from);
  const pt = usd(to);
  if (pf == null || pt == null) return null;
  return (pf * unitFactor(getAsset(from), fromUnit)) / (pt * unitFactor(getAsset(to), toUnit));
}

/** Extracts plain numbers from a spark array ([1.1, ...] or [[t, v], ...] or [{v}, ...]). */
export function sparkValues(spark) {
  if (!Array.isArray(spark)) return [];
  const out = [];
  for (const p of spark) {
    const v = typeof p === 'number' ? p : Array.isArray(p) ? p[1] : p && (p.v ?? p.value ?? p.usd ?? p.price);
    if (Number.isFinite(v) && v > 0) out.push(v);
  }
  return out;
}

/** Approximate intraday series of a pair from both legs' USD sparklines (aligned from the end). */
export function pairSpark(base, quote) {
  const qb = quoteOf(base);
  const qq = quoteOf(quote);
  if (!qb || !qq) return [];
  const sb = base === 'USD' ? [] : sparkValues(qb.spark);
  const sq = quote === 'USD' ? [] : sparkValues(qq.spark);
  let values;
  if (sb.length && sq.length) {
    const n = Math.min(sb.length, sq.length);
    const b = sb.slice(-n);
    const q = sq.slice(-n);
    values = b.map((v, i) => v / q[i]);
  } else if (sb.length) {
    values = sb.map((v) => v / qq.usd);
  } else if (sq.length) {
    values = sq.map((v) => qb.usd / v);
  } else {
    return [];
  }
  values.push(qb.usd / qq.usd);
  return values;
}

/**
 * Popular pairs for the quick-pick chips, in the user's home currency where that makes sense
 * (home EUR: EUR/USD, XAU/EUR, XAG/EUR, BTC/EUR, BRENT/USD, USD/JPY, BTC/XAU, DAX/EUR).
 */
export function popularPairs(home = state.home) {
  const H = getAsset(home) ? home : 'USD';
  const list = [['EUR', 'USD']];
  if (H !== 'EUR' && H !== 'USD') list.push(['EUR', H]);
  list.push(['XAU', H], ['XAG', H], ['BTC', H], ['BRENT', 'USD'], ['USD', 'JPY'], ['BTC', 'XAU'], ['DAX', priceCurrency('DAX') || 'EUR']);
  const seen = new Set();
  return list.filter(([b, q]) => {
    const key = `${b}/${q}`;
    if (b === q || seen.has(key) || !getAsset(b) || !getAsset(q)) return false;
    seen.add(key);
    return true;
  });
}
