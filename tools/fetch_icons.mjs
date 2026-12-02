// Generates the launcher's linear icon set from Lucide (ISC licensed).
//
// Every icon is normalised to a 24x24 viewport, stroked with round caps and
// joins and given a solid stroke colour so the Compose layer can tint it with
// the active theme. Run with:  node tools/fetch_icons.mjs
import { writeFileSync, mkdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const outDir = join(root, 'app', 'src', 'main', 'res', 'drawable');
mkdirSync(outDir, { recursive: true });

// Launcher icon category -> Lucide icon name.
const MAP = {
  phone: 'phone',
  contacts: 'users',
  message: 'message-square',
  browser: 'globe',
  camera: 'camera',
  gallery: 'image',
  music: 'eighth-notes',
  video: 'video',
  media: 'circle-play',
  maps: 'map-pin',
  settings: 'settings',
  notes: 'sticky-note',
  files: 'folder',
  calendar: 'calendar',
  mail: 'mail',
  clock: 'clock',
  calculator: 'calculator',
  weather: 'cloud-sun',
  game: 'gamepad-2',
  store: 'shopping-bag',
  social: 'share-2',
  chat: 'message-circle',
  fitness: 'dumbbell',
  health: 'heart-pulse',
  wallet: 'wallet',
  finance: 'landmark',
  recorder: 'mic',
  scanner: 'scan-line',
  documents: 'file-text',
  package: 'package',
  podcast: 'headphones',
  book: 'book-open',
  coffee: 'coffee',
  network: 'wifi',
  battery: 'battery-charging',
  security: 'shield-check',
  terminal: 'terminal',
  radio: 'radio',
  news: 'newspaper',
  travel: 'plane',
  transport: 'bus',
  briefcase: 'briefcase',
  education: 'graduation-cap',
  translate: 'languages',
  app: 'layout-grid',
};

const FALLBACK = 'square';

function num(v, d = 0) {
  const n = parseFloat(v);
  return Number.isFinite(n) ? n : d;
}

function circleToPath(el) {
  const cx = num(el.cx), cy = num(el.cy), r = num(el.r);
  return `M ${cx - r},${cy} a ${r},${r} 0 1,0 ${2 * r},0 a ${r},${r} 0 1,0 ${-2 * r},0`;
}

function ellipseToPath(el) {
  const cx = num(el.cx), cy = num(el.cy), rx = num(el.rx), ry = num(el.ry);
  return `M ${cx - rx},${cy} a ${rx},${ry} 0 1,0 ${2 * rx},0 a ${rx},${ry} 0 1,0 ${-2 * rx},0`;
}

function lineToPath(el) {
  return `M ${num(el.x1)},${num(el.y1)} L ${num(el.x2)},${num(el.y2)}`;
}

function rectToPath(el) {
  const x = num(el.x), y = num(el.y), w = num(el.width), h = num(el.height);
  let rx = num(el.rx);
  if (rx > 0) {
    rx = Math.min(rx, w / 2, h / 2);
    return `M ${x + rx},${y} h ${w - 2 * rx} a ${rx},${rx} 0 0,1 ${rx},${rx} v ${h - 2 * rx} `
      + `a ${rx},${rx} 0 0,1 ${-rx},${rx} h ${-(w - 2 * rx)} a ${rx},${rx} 0 0,1 ${-rx},${-rx} `
      + `v ${-(h - 2 * rx)} a ${rx},${rx} 0 0,1 ${rx},${-rx} z`;
  }
  return `M ${x},${y} h ${w} v ${h} h ${-w} z`;
}

function pointsToPath(points, close) {
  const pts = points.trim().split(/[\s,]+/).map(Number).filter((n) => Number.isFinite(n));
  let d = '';
  for (let i = 0; i + 1 < pts.length; i += 2) {
    d += (i === 0 ? 'M ' : 'L ') + pts[i] + ',' + pts[i + 1] + ' ';
  }
  return d.trim() + (close ? ' Z' : '');
}

function attrsOf(tag) {
  const attrs = {};
  const re = /([\w-]+)="([^"]*)"/g;
  let m;
  while ((m = re.exec(tag)) !== null) attrs[m[1]] = m[2];
  return attrs;
}

function svgToPaths(svg) {
  const body = svg.slice(svg.indexOf('>') + 1, svg.lastIndexOf('</svg>'));
  const elements = body.match(/<([a-zA-Z]+)([^>]*?)\/?>/g) || [];
  const paths = [];
  for (const raw of elements) {
    const name = /^<([a-zA-Z]+)/.exec(raw)[1].toLowerCase();
    if (['g', 'title', 'desc', 'defs', 'style', 'clipPath', 'mask'].includes(name)) continue;
    const a = attrsOf(raw);
    switch (name) {
      case 'path':
        if (a.d) paths.push(a.d);
        break;
      case 'circle':
        paths.push(circleToPath(a));
        break;
      case 'ellipse':
        paths.push(ellipseToPath(a));
        break;
      case 'line':
        paths.push(lineToPath(a));
        break;
      case 'rect':
        paths.push(rectToPath(a));
        break;
      case 'polyline':
        if (a.points) paths.push(pointsToPath(a.points, false));
        break;
      case 'polygon':
        if (a.points) paths.push(pointsToPath(a.points, true));
        break;
      default:
        break;
    }
  }
  return paths;
}

function vectorXml(paths) {
  const body = paths
    .map(
      (d) => `    <path\n        android:pathData="${d}"\n        android:fillColor="#00000000"\n`
        + `        android:strokeColor="#FF000000"\n        android:strokeWidth="2"\n`
        + `        android:strokeLineCap="round"\n        android:strokeLineJoin="round" />`,
    )
    .join('\n');
  return `<?xml version="1.0" encoding="utf-8"?>\n`
    + `<!-- Generated from Lucide (ISC). Do not edit by hand. -->\n`
    + `<vector xmlns:android="http://schemas.android.com/apk/res/android"\n`
    + `    android:width="24dp"\n    android:height="24dp"\n`
    + `    android:viewportWidth="24"\n    android:viewportHeight="24">\n`
    + `${body}\n</vector>\n`;
}

async function fetchIcon(name) {
  const url = `https://raw.githubusercontent.com/lucide-icons/lucide/main/icons/${name}.svg`;
  const res = await fetch(url);
  if (!res.ok) return null;
  return res.text();
}

const entries = Object.entries(MAP);
let ok = 0;
let fallbacks = 0;
for (const [key, iconName] of entries) {
  let svg = await fetchIcon(iconName);
  if (!svg) {
    console.warn(`! ${key}: '${iconName}' not found, using '${FALLBACK}'`);
    svg = await fetchIcon(FALLBACK);
    fallbacks++;
  }
  if (!svg) {
    console.error(`x ${key}: could not fetch any icon`);
    continue;
  }
  const paths = svgToPaths(svg);
  if (paths.length === 0) {
    console.error(`x ${key}: no drawable paths parsed`);
    continue;
  }
  writeFileSync(join(outDir, `ic_forge_${key}.xml`), vectorXml(paths), 'utf8');
  ok++;
}

console.log(`Generated ${ok}/${entries.length} icons (${fallbacks} fallbacks).`);
