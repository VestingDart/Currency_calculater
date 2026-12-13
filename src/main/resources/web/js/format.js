/**
 * Number, date and time formatting - always in the UI language (en: 1,234.56 / de: 1.234,56).
 * Every function returns a plain string for textContent.
 */
import { getLang } from './i18n.js';

export const DASH = '—';

/** ["XAU", "EUR"] -> "XAU and EUR" / "XAU und EUR". */
export function fmtList(items) {
  try {
    return new Intl.ListFormat(getLang(), { type: 'conjunction' }).format(items);
  } catch {
    return items.join(', ');
  }
}

const numberFormats = new Map();
/** Cached Intl.NumberFormat for the current UI language. */
export function nf(options = {}) {
  const key = getLang() + JSON.stringify(options);
  let f = numberFormats.get(key);
  if (!f) {
    f = new Intl.NumberFormat(getLang(), options);
    numberFormats.set(key, f);
  }
  return f;
}

const dateFormats = new Map();
/** Cached Intl.DateTimeFormat for the current UI language (local time zone). */
export function dtf(options = {}) {
  const key = getLang() + JSON.stringify(options);
  let f = dateFormats.get(key);
  if (!f) {
    f = new Intl.DateTimeFormat(getLang(), options);
    dateFormats.set(key, f);
  }
  return f;
}

/**
 * "Smart precision": number of decimals so that a price shows about five significant digits.
 *   3451.23 -> 2,  158.21 -> 2,  43.746 -> 3,  1.0786 -> 4,  0.9271 -> 4,  0.00002084 -> 8
 */
export function smartDigits(value) {
  const a = Math.abs(value);
  if (!Number.isFinite(a) || a === 0) return 2;
  if (a >= 100) return 2;
  if (a >= 10) return 3;
  if (a >= 1) return 4;
  const lead = Math.floor(Math.log10(a)); // 0.92 -> -1, 0.0000208 -> -5
  return Math.min(12, -lead + 3);
}

/** Price with a fixed number of decimals (default: smart precision). */
export function fmtPrice(value, digits = smartDigits(value)) {
  if (value == null || !Number.isFinite(value)) return DASH;
  return nf({ minimumFractionDigits: digits, maximumFractionDigits: digits }).format(value);
}

/** Converter amounts: smart precision, but no pointless trailing zeros beyond two decimals. */
export function fmtAmount(value) {
  if (value == null || !Number.isFinite(value)) return DASH;
  const d = smartDigits(value);
  return nf({ minimumFractionDigits: Math.min(2, d), maximumFractionDigits: d }).format(value);
}

/** Plain number as typed by a user (used to re-format the amount field). */
export function fmtInputNumber(value) {
  if (value == null || !Number.isFinite(value)) return '';
  return nf({ maximumFractionDigits: 10 }).format(value);
}

/** Signed number, e.g. "+12.34" / "−0.0021". */
export function fmtSigned(value, digits = smartDigits(value)) {
  if (value == null || !Number.isFinite(value)) return DASH;
  return nf({ minimumFractionDigits: digits, maximumFractionDigits: digits, signDisplay: 'exceptZero' }).format(value);
}

/** Percentage from a percent value (0.36 -> "+0.36%"; de: "+0,36 %"). */
export function fmtPct(value, { digits = 2, sign = true } = {}) {
  if (value == null || !Number.isFinite(value)) return DASH;
  return nf({
    style: 'percent',
    minimumFractionDigits: digits,
    maximumFractionDigits: digits,
    signDisplay: sign ? 'exceptZero' : 'auto',
  }).format(value / 100);
}

/** Compact number for quick-amount chips: 1, 10, 100, 1,000 / 1.000. */
export function fmtInteger(value) {
  return nf({ maximumFractionDigits: 0 }).format(value);
}

/** Direction of a change: 'up' | 'down' | 'flat' | null (unknown). */
export function direction(changePct) {
  if (changePct == null || !Number.isFinite(changePct)) return null;
  if (Math.abs(changePct) < 0.005) return 'flat';
  return changePct > 0 ? 'up' : 'down';
}

// ------------------------------------------------------------------ dates & times
const sameDay = (a, b) => a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();

/** 14:32:05 */
export function fmtTime(ms, { seconds = true } = {}) {
  if (!ms) return DASH;
  return dtf({ hour: '2-digit', minute: '2-digit', ...(seconds ? { second: '2-digit' } : {}) }).format(new Date(ms));
}

/** "as of" time: just the time for today, otherwise date + time. */
export function fmtAsOf(ms) {
  if (!ms) return DASH;
  const d = new Date(ms);
  if (sameDay(d, new Date())) return fmtTime(ms);
  return dtf({ day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' }).format(d);
}

/** Chart tooltip / table label. Intraday ranges show the time, daily ranges the date. */
export function fmtPointTime(ms, intraday) {
  const d = new Date(ms);
  if (intraday) return dtf({ weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' }).format(d);
  // Daily, weekly and monthly points sit at midnight UTC of their day: show that day everywhere.
  return dtf({ weekday: 'short', day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' }).format(d);
}

export function fmtDateTime(ms) {
  if (!ms) return DASH;
  return dtf({ dateStyle: 'medium', timeStyle: 'short' }).format(new Date(ms));
}

/** "5s ago", "3m ago" / "vor 5 s" - compact relative time. */
export function fmtRelative(ms, now = Date.now()) {
  if (!ms) return DASH;
  const rtf = new Intl.RelativeTimeFormat(getLang(), { numeric: 'auto', style: 'narrow' });
  const diff = Math.round((ms - now) / 1000); // negative = past
  const abs = Math.abs(diff);
  if (abs < 60) return rtf.format(diff, 'second');
  if (abs < 3600) return rtf.format(Math.round(diff / 60), 'minute');
  if (abs < 86400) return rtf.format(Math.round(diff / 3600), 'hour');
  return rtf.format(Math.round(diff / 86400), 'day');
}

/** "2 h 05 min" style durations for the status panel. */
export function fmtDuration(ms) {
  const minutes = Math.max(0, Math.round(ms / 60000));
  const d = Math.floor(minutes / 1440);
  const hrs = Math.floor((minutes % 1440) / 60);
  const min = minutes % 60;
  const unit = (value, u) => nf({ style: 'unit', unit: u, unitDisplay: 'narrow' }).format(value);
  if (d) return `${unit(d, 'day')} ${unit(hrs, 'hour')}`;
  if (hrs) return `${unit(hrs, 'hour')} ${unit(min, 'minute')}`;
  return unit(min, 'minute');
}

// ------------------------------------------------------------------ parsing user input
/**
 * Parses an amount typed by the user. Accepts "1.234,56", "1,234.56", "1 234,5", "1'234.5",
 * ".5", "1e3" and the suffixes k / m (thousand / million).
 *
 * The rules, in order:
 *  - both "." and "," present: the one that comes last is the decimal separator.
 *  - only one kind, appearing several times: it is a thousands separator ("1.234.567").
 *  - only one kind, once: if exactly three digits follow and it is the UI language's grouping
 *    character (en ",", de "."), it groups thousands ("1,234" in en, "1.234" in de);
 *    otherwise it is the decimal separator ("1,5" and "1.5" both mean 1.5).
 * Returns NaN if the text is not a number.
 */
export function parseAmount(input, lang = getLang()) {
  if (input == null) return NaN;
  let s = String(input).trim().replace(/[\s  '’_]/g, '').replace(/^\+/, '').replace(/−/g, '-');
  if (!s) return NaN;
  let factor = 1;
  const suffix = /(k|m)$/i.exec(s);
  if (suffix) {
    factor = suffix[1].toLowerCase() === 'k' ? 1e3 : 1e6;
    s = s.slice(0, -1);
  }
  if (/^-?\d+(\.\d+)?e[+-]?\d+$/i.test(s)) return Number(s) * factor;
  if (!/^-?[\d.,]*\d[\d.,]*$/.test(s) && !/^-?[.,]\d+$/.test(s)) return NaN;

  const lastDot = s.lastIndexOf('.');
  const lastComma = s.lastIndexOf(',');
  let decimal = null;
  if (lastDot >= 0 && lastComma >= 0) {
    decimal = lastDot > lastComma ? '.' : ',';
  } else if (lastDot >= 0 || lastComma >= 0) {
    const sep = lastDot >= 0 ? '.' : ',';
    const parts = s.split(sep);
    if (parts.length > 2) {
      decimal = null; // "1.234.567"
    } else {
      const [intPart, frac] = parts;
      const looksGrouped = frac.length === 3 && /^-?\d{1,3}$/.test(intPart) && !/^-?0$/.test(intPart);
      const groupChar = lang === 'de' ? '.' : ',';
      decimal = looksGrouped && sep === groupChar ? null : sep;
    }
  }
  let normalized;
  if (decimal) {
    const group = decimal === '.' ? ',' : '.';
    normalized = s.split(group).join('');
    if (normalized.split(decimal).length > 2) return NaN;
    normalized = normalized.replace(decimal, '.');
  } else {
    normalized = s.replace(/[.,]/g, '');
  }
  const value = Number(normalized);
  return Number.isFinite(value) ? value * factor : NaN;
}
