/**
 * Minimal SVG sparklines for watchlist tiles and the markets table.
 * Color comes from CSS (.spark-up / .spark-down / .spark-flat) - the direction is first vs. last value.
 * Sparklines are decorative (aria-hidden): the same numbers are always shown as text next to them.
 */
const NS = 'http://www.w3.org/2000/svg';

/** Keeps at most `max` points (evenly spaced, always including the last one). */
function downsample(values, max) {
  if (values.length <= max) return values;
  const out = [];
  const step = (values.length - 1) / (max - 1);
  for (let i = 0; i < max; i++) out.push(values[Math.round(i * step)]);
  return out;
}

export function sparkline(values, { width = 96, height = 28, area = true, dot = true } = {}) {
  const svg = document.createElementNS(NS, 'svg');
  svg.setAttribute('class', 'spark');
  svg.setAttribute('width', String(width));
  svg.setAttribute('height', String(height));
  svg.setAttribute('viewBox', `0 0 ${width} ${height}`);
  svg.setAttribute('aria-hidden', 'true');
  svg.setAttribute('focusable', 'false');
  const fill = document.createElementNS(NS, 'path');
  fill.setAttribute('class', 'spark-area');
  const line = document.createElementNS(NS, 'path');
  line.setAttribute('class', 'spark-line');
  const end = document.createElementNS(NS, 'circle');
  end.setAttribute('class', 'spark-dot');
  end.setAttribute('r', '2.2');
  if (area) svg.append(fill);
  svg.append(line);
  if (dot) svg.append(end);
  svg._spark = { width, height, fill, line, end };
  updateSparkline(svg, values);
  return svg;
}

/**
 * Redraws an existing sparkline with new values.
 * @param dir optional 'up' | 'down' | 'flat' to color it like the change shown next to it
 *            (otherwise: first vs. last value)
 */
export function updateSparkline(svg, rawValues, dir = null) {
  const { width, height, fill, line, end } = svg._spark;
  const values = downsample((rawValues || []).filter((v) => Number.isFinite(v)), 64);
  svg.classList.remove('spark-up', 'spark-down', 'spark-flat', 'spark-empty');
  if (values.length < 2) {
    svg.classList.add('spark-empty');
    const mid = (height / 2).toFixed(1);
    line.setAttribute('d', `M2 ${mid}H${width - 2}`);
    fill.setAttribute('d', '');
    end.setAttribute('cx', '-10');
    end.setAttribute('cy', '-10');
    return;
  }
  let min = Math.min(...values);
  let max = Math.max(...values);
  if (max - min < Math.abs(max) * 1e-9) {
    // flat line: centre it
    min -= 1;
    max += 1;
  }
  const padX = 3;
  const padY = 3.5;
  const w = width - padX * 2;
  const hgt = height - padY * 2;
  const x = (i) => padX + (i / (values.length - 1)) * w;
  const y = (v) => padY + (1 - (v - min) / (max - min)) * hgt;
  let d = '';
  values.forEach((v, i) => {
    d += `${i ? 'L' : 'M'}${x(i).toFixed(1)} ${y(v).toFixed(1)}`;
  });
  line.setAttribute('d', d);
  fill.setAttribute('d', `${d}L${x(values.length - 1).toFixed(1)} ${height}L${padX} ${height}Z`);
  end.setAttribute('cx', x(values.length - 1).toFixed(1));
  end.setAttribute('cy', y(values[values.length - 1]).toFixed(1));
  const first = values[0];
  const last = values[values.length - 1];
  const rel = (last - first) / first;
  const own = Math.abs(rel) < 0.00005 ? 'flat' : rel > 0 ? 'up' : 'down';
  svg.classList.add(`spark-${dir || own}`);
}
