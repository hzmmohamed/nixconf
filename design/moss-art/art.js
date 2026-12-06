// design/moss-art/art.js: sketches for the Moss generative-art gallery (2026-12-06).
// A JS mirror of apps/phone/moss/.../model/Generative.kt on branch moss-generative-backdrops:
// every piece writes per-pixel t (0 = ground paper, 1 = mark paper) and two hue weights a, b;
// paint() mixes ground→mark in linear light, adds hue at zero WCAG luminance, then film grain on t.
// No DOM in this file: build.py inlines it into moss-art.html, and test.js runs it under node.
"use strict";
const MossArt = (() => {
  const TAU = Math.PI * 2;
  const clamp01 = v => (v < 0 ? 0 : v > 1 ? 1 : v);
  const lerp = (a, b, t) => a + (b - a) * t;
  const fract = x => x - Math.floor(x);
  const smooth = (e0, e1, x) => { const t = clamp01((x - e0) / (e1 - e0)); return t * t * (3 - 2 * t); };

  function rng(seed) { // mulberry32
    let s = seed >>> 0;
    const f = () => {
      s = (s + 0x6D2B79F5) >>> 0;
      let t = s;
      t = Math.imul(t ^ (t >>> 15), t | 1);
      t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
      return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
    f.range = (a, b) => a + (b - a) * f();
    f.int = n => Math.floor(f() * n);
    f.pick = arr => arr[f.int(arr.length)];
    f.sign = () => (f() < 0.5 ? -1 : 1);
    f.gauss = () => { let u = 0; for (let i = 0; i < 4; i++) u += f(); return (u - 2) * 1.732; };
    return f;
  }
  // Order-free randomness for stipple: the same cell always gets the same value.
  function hash2(x, y, s) {
    let h = (Math.imul(x | 0, 374761393) + Math.imul(y | 0, 668265263) + Math.imul(s | 0, 1442695041)) | 0;
    h = Math.imul(h ^ (h >>> 13), 1274126177);
    h ^= h >>> 16;
    return (h >>> 0) / 4294967296;
  }

  class Noise { // Perlin gradient noise, as in Generative.kt
    constructor(seed) {
      const r = rng(seed ^ 0x9e3779b9), base = Array.from({ length: 256 }, (_, i) => i);
      for (let i = 255; i > 0; i--) { const j = r.int(i + 1); [base[i], base[j]] = [base[j], base[i]]; }
      this.p = new Uint8Array(512);
      for (let i = 0; i < 512; i++) this.p[i] = base[i & 255];
    }
    at(x, y) {
      const xf = Math.floor(x), yf = Math.floor(y), xi = xf & 255, yi = yf & 255, dx = x - xf, dy = y - yf;
      const u = dx * dx * dx * (dx * (dx * 6 - 15) + 10), v = dy * dy * dy * (dy * (dy * 6 - 15) + 10), p = this.p;
      const g = (h, a, b) => { switch (h & 7) { case 0: return a + b; case 1: return -a + b; case 2: return a - b; case 3: return -a - b; case 4: return a; case 5: return -a; case 6: return b; default: return -b; } };
      const aa = p[p[xi] + yi], ab = p[p[xi] + yi + 1], ba = p[p[xi + 1] + yi], bb = p[p[xi + 1] + yi + 1];
      const x1 = lerp(g(aa, dx, dy), g(ba, dx - 1, dy), u), x2 = lerp(g(ab, dx, dy - 1), g(bb, dx - 1, dy - 1), u);
      return lerp(x1, x2, v);
    }
    fbm(x, y, oct) {
      let sum = 0, amp = 0.5;
      for (let i = 0; i < oct; i++) { sum += amp * this.at(x, y); x = x * 2.03 + 17.1; y = y * 2.03 + 5.3; amp *= 0.5; }
      return sum * 1.6;
    }
  }

  // The date as the pieces use it: several of them are driven by the calendar, not only by the seed.
  function dateOf(epochDay) {
    const d = new Date(epochDay * 86400000), y = d.getUTCFullYear(), m = d.getUTCMonth(), dom = d.getUTCDate();
    const jan1 = Date.UTC(y, 0, 1) / 86400000, doy = epochDay - jan1; // 0-based
    const leap = (y % 4 === 0 && y % 100 !== 0) || y % 400 === 0;
    const moon = fract((epochDay + 0.5 - 10962.76) / 29.530588); // 0 = new, 0.5 = full (new moon 2000-01-06 18:14 UTC)
    return { epochDay, y, m, dom, doy, dow: (d.getUTCDay() + 6) % 7, daysInYear: leap ? 366 : 365, moon,
      daysInMonth: new Date(Date.UTC(y, m + 1, 0)).getUTCDate() };
  }
  const DAYS = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"];
  const MONTHS = ["january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"];
  const ORD = ["", "first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth", "eleventh", "twelfth",
    "thirteenth", "fourteenth", "fifteenth", "sixteenth", "seventeenth", "eighteenth", "nineteenth", "twentieth", "twentyfirst",
    "twentysecond", "twentythird", "twentyfourth", "twentyfifth", "twentysixth", "twentyseventh", "twentyeighth", "twentyninth",
    "thirtieth", "thirtyfirst"];
  // Hours of daylight on a day of the year at a latitude (degrees).
  function dayLength(doy, lat) {
    const decl = -23.44 * Math.cos(TAU * (doy + 10) / 365) * Math.PI / 180, phi = lat * Math.PI / 180;
    return 24 / Math.PI * Math.acos(Math.max(-1, Math.min(1, -Math.tan(phi) * Math.tan(decl))));
  }

  class Cv {
    constructor(w, h, unit, seed, date) {
      this.w = w; this.h = h; this.unit = unit; this.n = w * h; this.seed = seed | 0; this.date = date;
      this.t = new Float32Array(this.n); this.a = new Float32Array(this.n); this.b = new Float32Array(this.n);
      this.c2 = null; this.c3 = null; // third and fourth hue planes, made when a piece asks for them
      this.grain = 0.3; this.cgrain = 0; this.sat = 1; this.rnd = rng(seed); this.noise = new Noise(seed);
      this.m = Math.min(w, h); this.tall = h / this.m;
    }
    plane(k) { return k === 0 ? this.a : k === 1 ? this.b : k === 2 ? (this.c2 || (this.c2 = new Float32Array(this.n))) : (this.c3 || (this.c3 = new Float32Array(this.n))); }
    // Blur that is grain: every pixel takes its value from a random neighbour within the radius (pixels; a
    // number, or a per-pixel array). Averaged by the eye it is a blur; up close it is the picture, sandblasted.
    soften(radius, dirX = 1, dirY = 1) {
      const { w, h, n } = this, r = rng(this.seed ^ 0xb1a5), T = 4096, ox = new Float32Array(T), oy = new Float32Array(T);
      for (let k = 0; k < T; k++) { const rad = Math.min(2.2, Math.abs(r.gauss())), th = r() * TAU; ox[k] = Math.cos(th) * rad * dirX; oy[k] = Math.sin(th) * rad * dirY; }
      const planes = [this.t, this.a, this.b, this.c2, this.c3].filter(Boolean), src = planes.map(q => q.slice()), per = typeof radius !== "number";
      let s = (this.seed | 1) >>> 0;
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        s ^= s << 13; s >>>= 0; s ^= s >>> 17; s ^= s << 5; s >>>= 0;
        const i = y * w + x, k = s & (T - 1), rr = per ? radius[i] : radius;
        if (rr <= 0) continue;
        const sx = Math.max(0, Math.min(w - 1, Math.round(x + ox[k] * rr))), sy = Math.max(0, Math.min(h - 1, Math.round(y + oy[k] * rr))), j = sy * w + sx;
        for (let q = 0; q < planes.length; q++) planes[q][i] = src[q][j];
      }
    }
    // Even-odd polygon fill into a buffer of its own size, adding alpha where keep(x, y) allows.
    fillPoly(acc, aw, ah, xs, ys, alpha, keep) {
      const rows = this._rows && this._rows.length === ah ? this._rows : (this._rows = Array.from({ length: ah }, () => []));
      let y0 = ah, y1 = -1;
      for (let i = 0, n = xs.length; i < n; i++) {
        let ax = xs[i], ay = ys[i], bx = xs[(i + 1) % n], by = ys[(i + 1) % n];
        if (ay === by) continue;
        if (ay > by) { const tx = ax, ty = ay; ax = bx; ay = by; bx = tx; by = ty; }
        const from = Math.max(0, Math.ceil(ay - 0.5)), to = Math.min(ah - 1, Math.ceil(by - 0.5) - 1), sl = (bx - ax) / (by - ay);
        for (let y = from; y <= to; y++) rows[y].push(ax + (y + 0.5 - ay) * sl);
        if (from < y0) y0 = from; if (to > y1) y1 = to;
      }
      for (let y = y0; y <= y1; y++) {
        const r = rows[y]; r.sort((p, q) => p - q);
        for (let k = 0; k + 1 < r.length; k += 2) {
          const xa = Math.max(0, Math.ceil(r[k] - 0.5)), xb = Math.min(aw - 1, Math.ceil(r[k + 1] - 0.5) - 1);
          for (let x = xa; x <= xb; x++) if (!keep || keep(x, y)) acc[y * aw + x] += alpha;
        }
        r.length = 0;
      }
    }
    // A smooth field sampled every few pixels, bilinearly filled in. f gets pixel coordinates.
    field(step, f) {
      const { w, h } = this, cw = Math.floor(w / step) + 2, ch = Math.floor(h / step) + 2, coarse = new Float32Array(cw * ch);
      for (let j = 0; j < ch; j++) for (let i = 0; i < cw; i++) coarse[j * cw + i] = f(i * step, j * step);
      const out = new Float32Array(w * h);
      for (let y = 0; y < h; y++) {
        const fy = y / step, j = Math.floor(fy), ty = fy - j;
        for (let x = 0; x < w; x++) {
          const fx = x / step, i = Math.floor(fx), tx = fx - i, p = j * cw + i;
          const top = coarse[p] + (coarse[p + 1] - coarse[p]) * tx, bot = coarse[p + cw] + (coarse[p + cw + 1] - coarse[p + cw]) * tx;
          out[y * w + x] = top + (bot - top) * ty;
        }
      }
      return out;
    }
    // Several smooth fields from one function that fills `into` with k values.
    fields(step, k, f) {
      const { w, h } = this, cw = Math.floor(w / step) + 2, ch = Math.floor(h / step) + 2, coarse = Array.from({ length: k }, () => new Float32Array(cw * ch)), tmp = new Float32Array(k);
      for (let j = 0; j < ch; j++) for (let i = 0; i < cw; i++) { f(i * step, j * step, tmp); for (let q = 0; q < k; q++) coarse[q][j * cw + i] = tmp[q]; }
      return coarse.map(cq => {
        const out = new Float32Array(w * h);
        for (let y = 0; y < h; y++) {
          const fy = y / step, j = Math.floor(fy), ty = fy - j;
          for (let x = 0; x < w; x++) {
            const fx = x / step, i = Math.floor(fx), tx = fx - i, p = j * cw + i;
            const top = cq[p] + (cq[p + 1] - cq[p]) * tx, bot = cq[p + cw] + (cq[p + cw + 1] - cq[p + cw]) * tx;
            out[y * w + x] = top + (bot - top) * ty;
          }
        }
        return out;
      });
    }
    // A table of blur offsets and a cheap index into it: for pieces that blur by moving the sample point.
    jitter() {
      const r = rng(this.seed ^ 0x7177e2), T = 4096, ox = new Float32Array(T), oy = new Float32Array(T);
      for (let k = 0; k < T; k++) { const rad = Math.min(2.2, Math.abs(r.gauss())), th = r() * TAU; ox[k] = Math.cos(th) * rad; oy[k] = Math.sin(th) * rad; }
      let s = (this.seed | 1) >>> 0;
      return { ox, oy, next: () => { s ^= s << 13; s >>>= 0; s ^= s >>> 17; s ^= s << 5; s >>>= 0; return s & (T - 1); } };
    }
    // Screen-space gradient length of a field at pixel i (for one-pixel-soft contour edges).
    grad(f, x, y) {
      const { w, h } = this, i = y * w + x;
      const gx = f[x + 1 < w ? i + 1 : i] - f[x > 0 ? i - 1 : i], gy = f[y + 1 < h ? i + w : i] - f[y > 0 ? i - w : i];
      return Math.hypot(gx, gy) * 0.5 + 1e-9;
    }
    dot(arr, x, y, r, v) { // antialiased disc, strongest wins
      const { w, h } = this, x0 = Math.max(0, Math.floor(x - r - 1)), x1 = Math.min(w - 1, Math.ceil(x + r + 1));
      const y0 = Math.max(0, Math.floor(y - r - 1)), y1 = Math.min(h - 1, Math.ceil(y + r + 1));
      for (let yy = y0; yy <= y1; yy++) for (let xx = x0; xx <= x1; xx++) {
        const cov = clamp01(r - Math.hypot(xx - x, yy - y) + 0.5) * v, i = yy * w + xx;
        if (cov > arr[i]) arr[i] = cov;
      }
    }
    seg(arr, ax, ay, bx, by, hw, v, add) { // antialiased capsule; add = accumulate instead of strongest wins
      const { w, h } = this, x0 = Math.max(0, Math.floor(Math.min(ax, bx) - hw - 1)), x1 = Math.min(w - 1, Math.ceil(Math.max(ax, bx) + hw + 1));
      const y0 = Math.max(0, Math.floor(Math.min(ay, by) - hw - 1)), y1 = Math.min(h - 1, Math.ceil(Math.max(ay, by) + hw + 1));
      const dx = bx - ax, dy = by - ay, ll = dx * dx + dy * dy || 1e-9;
      for (let yy = y0; yy <= y1; yy++) for (let xx = x0; xx <= x1; xx++) {
        const u = clamp01(((xx - ax) * dx + (yy - ay) * dy) / ll), d = Math.hypot(xx - ax - u * dx, yy - ay - u * dy);
        const cov = clamp01(hw - d + 0.5) * v, i = yy * w + xx;
        if (add) arr[i] += cov; else if (cov > arr[i]) arr[i] = cov;
      }
    }
    splat(arr, x, y, v) { // one grain, bilinear
      const xi = Math.floor(x), yi = Math.floor(y);
      if (xi < 0 || yi < 0 || xi >= this.w - 1 || yi >= this.h - 1) return;
      const fx = x - xi, fy = y - yi, p = yi * this.w + xi;
      arr[p] += (1 - fx) * (1 - fy) * v; arr[p + 1] += fx * (1 - fy) * v; arr[p + this.w] += (1 - fx) * fy * v; arr[p + this.w + 1] += fx * fy * v;
    }
    // t and the hue planes → RGBA. Returns the pixels and the luminance range actually painted.
    // Hue is a zero-luminance offset, so more saturation never moves a pixel out of the band. Past the edge of
    // sRGB the offset is shortened, not clipped: clipping one channel would change the luminance, shortening cannot.
    paint(ink, tints, opt = {}) {
      const g = lin(ink.ground), mk = lin(ink.mark), ymid = (lum(g) + lum(mk)) / 2;
      const planes = [this.a, this.b, this.c2, this.c3].filter(Boolean), cs = planes.map((_, q) => chroma(lin(tints[q] || tints[0])));
      const k = ink.chroma * ymid * this.sat * (opt.sat || 1), out = new Uint8ClampedArray(this.n * 4), r = rng(this.seed ^ 0x51ed27), gr = this.grain, cg = this.cgrain;
      let ymin = 1, ymax = 0, held = 0;
      for (let i = 0; i < this.n; i++) {
        const tt = clamp01(this.t[i] + (r() - 0.5) * gr), cgr = cg ? 1 + (r() - 0.5) * 2 * cg : 1;
        let dr = 0, dg = 0, db = 0;
        for (let q = 0; q < planes.length; q++) { const wq = k * clamp01(planes[q][i]) * cgr; if (wq) { dr += wq * cs[q][0]; dg += wq * cs[q][1]; db += wq * cs[q][2]; } }
        const br = g[0] + (mk[0] - g[0]) * tt, bg = g[1] + (mk[1] - g[1]) * tt, bb = g[2] + (mk[2] - g[2]) * tt;
        let sc = 1;
        if (br + dr > 1) sc = Math.min(sc, (1 - br) / dr); else if (br + dr < 0) sc = Math.min(sc, br / -dr);
        if (bg + dg > 1) sc = Math.min(sc, (1 - bg) / dg); else if (bg + dg < 0) sc = Math.min(sc, bg / -dg);
        if (bb + db > 1) sc = Math.min(sc, (1 - bb) / db); else if (bb + db < 0) sc = Math.min(sc, bb / -db);
        if (sc < 1) held++;
        const R = srgb(br + dr * sc), G = srgb(bg + dg * sc), B = srgb(bb + db * sc);
        out[i * 4] = R; out[i * 4 + 1] = G; out[i * 4 + 2] = B; out[i * 4 + 3] = 255;
        const y = 0.2126 * TO_LIN[R] + 0.7152 * TO_LIN[G] + 0.0722 * TO_LIN[B];
        if (y < ymin) ymin = y; if (y > ymax) ymax = y;
      }
      return { rgba: out, ymin, ymax, held: held / this.n };
    }
  }

  const TO_LIN = Float32Array.from({ length: 256 }, (_, i) => { const s = i / 255; return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4); });
  const lin = c => [TO_LIN[c[0]], TO_LIN[c[1]], TO_LIN[c[2]]];
  const lum = l => 0.2126 * l[0] + 0.7152 * l[1] + 0.0722 * l[2];
  const srgb = l => { const v = l <= 0 ? 0 : l >= 1 ? 1 : l; return Math.round((v <= 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1 / 2.4) - 0.055) * 255); };
  function chroma(l) { // a colour's hue as a zero-luminance direction, largest channel 1
    const y = lum(l), c = [l[0] - y, l[1] - y, l[2] - y], mx = Math.max(Math.abs(c[0]), Math.abs(c[1]), Math.abs(c[2]));
    return mx < 1e-6 ? [0, 0, 0] : [c[0] / mx, c[1] / mx, c[2] / mx];
  }

  // ───────────────────────────────── 1 · Suminagashi ─────────────────────────────────
  // Floating-ink rings. Each drop pushes the earlier ones outward by an area-preserving map
  // (Lu, Jaffer et al. 2012); a tine drags the sheet past a line with exponential falloff
  // (Jaffer, "The Mathematics of Marbling"). Rendered by running the maps backwards per pixel.
  function suminagashi(c, v) {
    const { w, h, m, unit, rnd, noise } = c, o = rnd() * 100;
    const tines = [];
    const tine = (bx, by, ang, z, L) => tines.push({ bx, by, mx: Math.cos(ang), my: Math.sin(ang), z, L });
    if (v === "B") { // a rake: parallel tines pulled up, then a looser pass down between them
      const n = 5, sp = w / n, off = rnd() * sp;
      for (let i = -1; i <= n; i++) tine(off + i * sp, 0, -Math.PI / 2, 0.2 * m, 0.045 * m);
      for (let i = -1; i <= n; i++) tine(off + (i + 0.5) * sp, 0, Math.PI / 2, 0.11 * m, 0.04 * m);
    } else {
      const n = v === "A" ? 2 : 3;
      for (let i = 0; i < n; i++) tine(rnd.range(0.15, 0.85) * w, rnd.range(0.15, 0.85) * h, rnd.range(0, TAU), rnd.range(0.1, 0.24) * m, rnd.range(0.1, 0.22) * m);
    }
    const unwarp = (x, y) => { // back through the breath of the water, then the tines, last stroke first
      const u = x / m, vv = y / m;
      x += 0.05 * m * noise.fbm(u * 1.3 + o, vv * 1.3, 3); y += 0.05 * m * noise.fbm(u * 1.3 + o + 7.7, vv * 1.3 + 3.1, 3);
      for (let i = tines.length - 1; i >= 0; i--) {
        const q = tines[i], d = Math.abs((x - q.bx) * -q.my + (y - q.by) * q.mx), s = q.z * Math.exp(-d / q.L);
        x -= s * q.mx; y -= s * q.my;
      }
      return [x, y];
    };
    if (v === "C") { // two or three stones: drops land in turn on different sites, each shouldering the rest aside
      const sites = [], ns = 2 + rnd.int(2);
      for (let i = 0; i < ns; i++) sites.push([rnd.range(0.12, 0.88) * w, (0.15 + 0.7 * (i + rnd()) / ns) * h, 0]);
      const N = 46, r = 0.085 * m, drops = [];
      for (let i = 0; i < N; i++) { const s = sites[rnd() < 0.55 ? 0 : 1 + rnd.int(ns - 1)]; drops.push({ x: s[0], y: s[1], ink: s[2] % 2 === 0, tone: rnd.range(0.35, 1), hue: rnd() }); s[2]++; }
      const sx = c.field(3, (x, y) => unwarp(x, y)[0]), sy = c.field(3, (x, y) => unwarp(x, y)[1]), r2 = r * r;
      for (let i = 0; i < c.n; i++) {
        let x = sx[i], y = sy[i];
        for (let k = N - 1; k >= 0; k--) {
          const d = drops[k], dx = x - d.x, dy = y - d.y, dd = dx * dx + dy * dy;
          if (dd < r2) { if (d.ink) { c.t[i] = 0.55 * d.tone; c.a[i] = d.hue < 0.6 ? 0.9 * d.tone : 0; c.b[i] = d.hue >= 0.6 ? 0.9 : 0; } break; }
          const f = Math.sqrt(1 - r2 / dd); x = d.x + dx * f; y = d.y + dy * f;
        }
      }
      c.grain = 0.3;
      return ["info", "warning"];
    }
    // One stone: n equal drops on one spot leave ring k between radii r0·√k and r0·√(k+1).
    const cx = rnd.range(0.2, 0.8) * w, cy = rnd.range(0.28, 0.66) * h;
    const far = Math.max(Math.hypot(cx, cy), Math.hypot(w - cx, cy), Math.hypot(cx, h - cy), Math.hypot(w - cx, h - cy));
    const K = v === "A" ? 70 : 54, r0 = far / Math.sqrt(K), salt = rnd.int(1e6);
    const s = c.field(3, (x, y) => { const p = unwarp(x, y); return ((p[0] - cx) ** 2 + (p[1] - cy) ** 2) / (r0 * r0); });
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const i = y * w + x, k = Math.floor(s[i]), f = s[i] - k, g = c.grad(s, x, y);
      const duty = 0.22 + 0.5 * hash2(k, 1, salt), tone = 0.3 + 0.7 * hash2(k, 2, salt);
      const cov = clamp01(Math.min(f, duty - f) / g + 0.5); // inked for 0 ≤ f < duty, one pixel soft
      const far01 = clamp01(k / K);
      c.t[i] = cov * tone * (0.75 - 0.25 * far01); c.a[i] = cov * (1 - far01) * 0.9; c.b[i] = cov * far01 * 0.9;
    }
    c.grain = 0.28;
    return v === "B" ? ["accent", "info"] : ["info", "warning"];
  }

  // ───────────────────────────────── 2 · Chladni ─────────────────────────────────
  // Sand on a ringing plate: grains gather on the nodal lines of
  // cos(nπx)cos(mπy) − cos(mπx)cos(nπy) (Bourke, "Chladni Plate Mathematics, 2D"). The modes come from the date.
  function chladni(c, v) {
    const { w, h, m, unit, rnd, noise, date } = c, o = rnd() * 100;
    const n1 = 2 + (date.dom - 1) % 6, m1 = n1 + 1 + date.m % 4; // today's mode: n ≠ m always
    const n2 = 1 + rnd.int(5), m2 = n2 + 2 + rnd.int(3), mixv = v === "A" ? 0 : rnd.range(0.3, 0.55);
    const L = v === "A" ? h : rnd.range(1.5, 2.0) * m; // the plate: the whole screen, or one larger than it
    const ox = v === "A" ? (w - L) / 2 : -rnd.range(0.1, 0.5) * (L - w), oy = v === "A" ? 0 : -rnd() * Math.max(0, L - h);
    const mode = (n, mm, X, Y) => Math.cos(n * Math.PI * X) * Math.cos(mm * Math.PI * Y) - Math.cos(mm * Math.PI * X) * Math.cos(n * Math.PI * Y);
    const f = c.field(2, (x, y) => {
      let X = (x - ox) / L, Y = (y - oy) / L;
      if (v !== "A") { X += 0.035 * noise.fbm(x / m * 0.9 + o, y / m * 0.9, 2); Y += 0.035 * noise.fbm(x / m * 0.9 + o + 4, y / m * 0.9 + 9, 2); }
      return (1 - mixv) * mode(n1, m1, X, Y) + mixv * mode(n2, m2, X, Y);
    });
    const gs = Math.max(1, Math.round(1.1 * unit)), salt = rnd.int(1e6), lw = 0.6 * unit;
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const i = y * w + x, fv = f[i], g = c.grad(f, x, y), dpx = Math.abs(fv) / g; // distance to the nodal line, in pixels
      if (v === "C") { // the nodal line itself, drawn, with sand only as a halo
        const line = clamp01(lw - dpx + 0.5), halo = Math.exp(-((dpx / (9 * unit)) ** 2));
        const grainOn = hash2(Math.floor(x / gs), Math.floor(y / gs), salt) < 0.22 * halo ? 1 : 0;
        c.t[i] = Math.max(line, 0.8 * grainOn); c.a[i] = Math.max(line, grainOn); c.b[i] = fv > 0 ? 0.4 : 0;
      } else {
        const dens = 0.9 * Math.exp(-((dpx / (5.5 * unit)) ** 2)) + 0.025;
        const on = hash2(Math.floor(x / gs), Math.floor(y / gs), salt) < dens ? 1 : 0;
        c.t[i] = on; c.a[i] = on * 0.9; c.b[i] = fv > 0 ? 0.35 : 0;
      }
    }
    c.grain = 0.16;
    return ["warning", "info"];
  }

  // ───────────────────────────────── 3 · Hitomezashi ─────────────────────────────────
  // One-stitch sashiko: every grid line is a dashed running stitch, started on or off by one bit.
  // The rows read today's date (vowel = start with a stitch), as in MacDonald's Numberphile demonstration.
  function hitomezashi(c, v) {
    const { w, h, unit, rnd, date } = c;
    const g = (v === "C" ? 26 : v === "B" ? 20 : 16) * unit, cols = Math.ceil(w / g) + 2, rows = Math.ceil(h / g) + 2;
    const text = (DAYS[date.dow] + "the" + ORD[date.dom] + "of" + MONTHS[date.m]).split("");
    const rbit = new Uint8Array(rows + 1), cbit = new Uint8Array(cols + 1);
    for (let j = 0; j <= rows; j++) {
      const fromDate = "aeiou".includes(text[j % text.length]) ? 1 : 0;
      rbit[j] = v === "C" && rnd() < j / rows ? rnd.int(2) : fromDate; // C: the date at the top, unravelling towards the bottom
    }
    for (let i = 0; i <= cols; i++) cbit[i] = v === "C" ? (rnd() < i / cols * 0.6 ? rnd.int(2) : i & 1) : rnd.int(2);
    // Regions are two-colourable: crossing a stitch flips the colour. Prefix counts give the colour of a cell directly.
    const evC = new Int32Array(cols + 1), odC = new Int32Array(cols + 1), row0 = new Uint8Array(rows + 1);
    for (let i = 1; i <= cols; i++) { evC[i] = evC[i - 1] + (cbit[i] === 0 ? 1 : 0); odC[i] = odC[i - 1] + (cbit[i] === 1 ? 1 : 0); }
    for (let j = 1; j <= rows; j++) row0[j] = row0[j - 1] ^ (rbit[j] === 0 ? 1 : 0);
    const V = (i, j) => ((j + cbit[i]) & 1) === 0, H = (i, j) => ((i + rbit[j]) & 1) === 0;
    const hw = 0.55 * unit, inset = 0.16 * g, ox = -rnd() * g, oy = -rnd() * g;
    const cap = (px, py, len) => { // distance to a stitch lying along x from inset to len − inset
      const qx = px < inset ? inset - px : px > len - inset ? px - (len - inset) : 0;
      return Math.hypot(qx, py);
    };
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const gx = (x - ox) / g, gy = (y - oy) / g, i = Math.floor(gx), j = Math.floor(gy), fx = (gx - i) * g, fy = (gy - j) * g;
      let d = 1e9;
      if (V(i, j)) d = Math.min(d, cap(fy, fx, g));
      if (V(i + 1, j)) d = Math.min(d, cap(fy, g - fx, g));
      if (H(i, j)) d = Math.min(d, cap(fx, fy, g));
      if (H(i, j + 1)) d = Math.min(d, cap(fx, g - fy, g));
      const cov = clamp01(hw - d + 0.5), col = row0[j] ^ (((j & 1) === 0 ? evC[i] : odC[i]) & 1), p = y * w + x;
      c.t[p] = cov * 0.95;
      if (v === "A") { c.a[p] = 0.45 + 0.55 * cov; c.b[p] = 0; } // indigo cloth, pale thread
      else { c.a[p] = col ? 0.75 : 0; c.b[p] = col ? 0 : 0.6; c.t[p] = Math.max(c.t[p], v === "C" && col ? 0.14 : 0); }
    }
    c.grain = 0.3;
    return v === "A" ? ["info", "info"] : ["info", "accent"];
  }

  // ───────────────────────────────── 4 · Overprint ─────────────────────────────────
  // Two risograph plates: flat shapes, grain-touch ink, and the second plate a few dp off register,
  // so a sliver of bare paper opens on one side of every knock-out and a doubled sliver on the other.
  function overprint(c, v) {
    const { w, h, m, unit, rnd, noise } = c, o = rnd() * 100;
    const mis = rnd.range(2, 4.5) * unit, ma = rnd.range(0, TAU), mx = mis * Math.cos(ma), my = mis * Math.sin(ma), rot = rnd.range(-0.004, 0.004);
    const wob = (x, y, s) => 0.012 * m * noise.fbm(x / m * 2.2 + o + s, y / m * 2.2 + s, 2);
    let A, B; // signed distance to each plate's inked area, negative inside
    if (v === "A") { // a sun sitting in a field: the field is knocked out around it
      const sx = rnd.range(0.3, 0.7) * w, sy = rnd.range(0.36, 0.5) * h, sr = rnd.range(0.2, 0.27) * m, hz = sy + rnd.range(-0.2, 0.6) * sr;
      A = (x, y) => Math.hypot(x - sx, y - sy) - sr;
      B = (x, y) => Math.max(hz + wob(x, y, 3) - y, sr - Math.hypot(x - sx, y - sy));
    } else if (v === "B") { // arches: a grid of large modules, each a quarter or half disc on one plate or the other
      const cell = w / 2, gw = 3, gh = Math.ceil(h / cell) + 1, mod = [];
      for (let i = 0; i < gw * gh; i++) mod.push({ kind: rnd.int(5), plate: rnd.int(2), corner: rnd.int(4) });
      const shape = plate => (x, y) => {
        const i = Math.floor(x / cell), j = Math.floor(y / cell), q = mod[Math.max(0, Math.min(gh - 1, j)) * gw + Math.max(0, Math.min(gw - 1, i))];
        if (q.plate !== plate || q.kind === 4) return 1e9;
        const fx = x - i * cell, fy = y - j * cell, ccx = q.corner & 1 ? cell : 0, ccy = q.corner & 2 ? cell : 0;
        if (q.kind === 0) return Math.hypot(fx - ccx, fy - ccy) - cell; // quarter disc
        if (q.kind === 1) return Math.hypot(fx - cell / 2, fy - ccy) - cell / 2; // half disc
        if (q.kind === 2) return cell * 0.28 - Math.hypot(fx - ccx, fy - ccy) > 0 ? 1e9 : Math.hypot(fx - ccx, fy - ccy) - cell; // quarter ring
        return Math.max(Math.abs(fx - cell / 2), Math.abs(fy - cell / 2)) - cell * 0.5; // full block
      };
      A = shape(0); B = shape(1);
    } else { // torn bands: flat strips with deckled edges, alternating plates, overlapping by design
      const n = 5, ys = [];
      for (let i = 0; i <= n; i++) ys.push((0.08 + 0.86 * (i + rnd.range(-0.25, 0.25)) / n) * h);
      const band = plate => (x, y) => {
        let d = 1e9;
        for (let i = plate; i < n; i += 2) { const top = ys[i] + 3 * wob(x, y, i * 9), bot = ys[i + 1] + (plate ? 0.035 : -0.02) * h + 3 * wob(x, y, i * 9 + 50); d = Math.min(d, Math.max(top - y, y - bot)); }
        return d;
      };
      A = band(0); B = band(1);
    }
    const gs = Math.max(1, Math.round(0.9 * unit)), s1 = rnd.int(1e6), s2 = rnd.int(1e6);
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const i = y * w + x, xb = x - mx - rot * (y - h / 2), yb = y - my + rot * (x - w / 2);
      const ca = clamp01(0.5 - A(x, y)), cb = clamp01(0.5 - B(xb, yb));
      // grain-touch: ink lands as a random screen, thinner where the drum ran dry (slow streaks along the feed)
      const da = 0.8 + 0.16 * noise.fbm(x / m * 0.4 + o, y / m * 14, 2), db = 0.8 + 0.16 * noise.fbm(x / m * 0.4 + o + 31, y / m * 14 + 5, 2);
      const ia = hash2(Math.floor(x / gs), Math.floor(y / gs), s1) < da ? ca : 0, ib = hash2(Math.floor(xb / gs), Math.floor(yb / gs), s2) < db ? cb : 0;
      c.a[i] = ia; c.b[i] = ib; c.t[i] = 0.4 * ia + 0.4 * ib + 0.15 * ia * ib;
    }
    c.grain = 0.18;
    return v === "B" ? ["info", "warning"] : v === "C" ? ["accent", "info"] : ["warning", "info"];
  }

  // ───────────────────────────────── 5 · Equal light ─────────────────────────────────
  // Nothing but hue: t stays on the ground, so there is no luminance structure for text to compete with
  // (Livingstone on Monet's sun: equal-luminance shapes are seen by colour alone and seem to hover).
  function equalLight(c, v) {
    const { w, h, m, unit, rnd, noise, date } = c, o = rnd() * 100;
    const alt = 60 + 23.44 * -Math.cos(TAU * (date.doy + 10) / 365); // noon sun height at 30°N: 36.6° in December, 83.4° in June
    const sx = rnd.range(0.28, 0.72) * w, sy = lerp(0.58, 0.16, (alt - 36.56) / 46.88) * h, sr = 0.19 * m;
    if (v === "C") { // drift: plateaus of two hues, like a camouflage with no tone
      const f = c.field(4, (x, y) => { const u = x / m, vv = y / m, q = noise.fbm(u * 0.8 + o, vv * 0.8, 3); return noise.fbm(u * 1.0 + 1.6 * q + o, vv * 1.0 + 1.6 * q, 3) * 0.75 + 0.5; });
      for (let i = 0; i < c.n; i++) { const l = Math.min(4, Math.floor(clamp01(f[i]) * 5)); c.a[i] = [0.9, 0.45, 0, 0, 0.2][l]; c.b[i] = [0, 0, 0, 0.5, 0.9][l]; }
    } else {
      const hz = sy + (v === "A" ? rnd.range(0.9, 1.6) * sr : 9 * h);
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        const i = y * w + x, d = Math.hypot(x - sx, y - sy);
        if (v === "A") {
          const disc = clamp01(sr - d + 0.5), below = clamp01(y - hz + 0.5);
          // under the horizon the sun comes back as broken strokes, the way water returns it
          const band = Math.floor((y - hz) / (5 * unit)), bw = sr * (1.15 - 0.08 * band) * (0.55 + 0.45 * hash2(band, 7, c.seed));
          const glint = below && band >= 0 && band < 12 && (band & 1) === 0 && Math.abs(x - sx - 0.3 * sr * (hash2(band, 3, c.seed) - 0.5)) < bw ? 1 : 0;
          c.a[i] = Math.max(disc * (1 - below), glint);
          c.b[i] = (1 - c.a[i]) * (below ? 0.85 : 0.25 + 0.4 * y / hz);
        } else { // halo: stepped rings of hue around the sun, the steps widening as they leave it
          const k = Math.floor(Math.sqrt(Math.max(0, d - sr) / (7 * unit)));
          c.a[i] = d < sr ? 1 : k < 9 && (k & 1) === 1 ? 0.75 - 0.07 * k : 0;
          c.b[i] = d < sr ? 0 : (k & 1) === 0 ? Math.min(0.9, 0.2 + 0.09 * k) : 0;
        }
      }
    }
    c.grain = 0.3;
    return ["warning", "info"];
  }

  // ───────────────────────────────── 6 · Lichen ─────────────────────────────────
  // Crustose colonies racing across a rock: each pixel goes to the colony that reaches it first, and
  // colonies stop where they meet (the mosaic of "Competition on the Rocks", PLOS ONE 2010).
  // The seed is the month; the day of the month is the age, so it grows a ring a day and starts over each month.
  function lichen(c, v) {
    const { w, h, m, unit, date, noise } = c, rnd = rng(date.y * 12 + date.m + 7919 * (c.seed & 0xff00)), o = rnd() * 100;
    const age = date.dom + 0.5, N = v === "A" ? 46 : v === "B" ? 9 : 26, col = [];
    for (let i = 0; i < N; i++) {
      let x = rnd() * w, y = rnd() * h;
      if (v === "C") { const e = rnd(); if (e < 0.5) y = h * (1 - 0.3 * rnd() * rnd()); else x = w * (1 - 0.35 * rnd() * rnd()); } // creeping in from the bottom and the end edge
      col.push({ x, y, born: v === "B" ? rnd.range(-6, 6) : rnd.range(-8, 20), rate: rnd.range(0.6, 1.4) * (v === "A" ? 0.0105 : v === "B" ? 0.022 : 0.015) * m,
        hue: rnd(), tone: rnd.range(0.12, 0.4), k1: rnd.range(-0.5, 0.5), k2: rnd.range(-0.5, 0.5), k3: rnd.range(0.06, 0.2) });
    }
    const id = new Int16Array(c.n), step = 2;
    let who = 0;
    const arrive = (x, y, second) => { // the day the first (or second) colony gets here
      let t1 = 1e9, t2 = 1e9; who = -1;
      // the rock is not even: two slow fields every colony feels differently, and a fine one that scallops the edge
      const wx = noise.fbm(x / m * 2.4 + o, y / m * 2.4, 3), wy = noise.fbm(x / m * 2.4 + o + 11, y / m * 2.4 + 4, 3), wf = noise.fbm(x / m * 11 + o, y / m * 11 + 2, 2);
      for (let i = 0; i < N; i++) {
        const q = col[i], d = Math.hypot(x - q.x, y - q.y);
        const tt = q.born + d * Math.max(0.35, 1 + q.k1 * wx + q.k2 * wy + q.k3 * wf) / q.rate;
        if (tt < t1) { t2 = t1; t1 = tt; who = i; } else if (tt < t2) t2 = tt;
      }
      return second ? t2 : t1;
    };
    const T1 = c.field(step, (x, y) => arrive(x, y, false)), T2 = c.field(step, (x, y) => arrive(x, y, true));
    for (let y = 0; y < h; y += step) for (let x = 0; x < w; x += step) { arrive(x, y, false); for (let yy = y; yy < Math.min(h, y + step); yy++) for (let xx = x; xx < Math.min(w, x + step); xx++) id[yy * w + xx] = who; }
    const lw = 0.55 * unit, salt = c.seed;
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const i = y * w + x, t1 = T1[i];
      if (t1 > age) continue; // bare rock still
      const q = col[id[i]], g = c.grad(T1, x, y), rimPx = (age - t1) / g; // pixels in from the growing edge
      const ring = clamp01(lw - Math.abs(fract(t1 + 0.5) - 0.5) / g + 0.5); // one ring per day of growth
      const meet = T2[i] <= age ? clamp01(1.1 * unit - (T2[i] - t1) / (2 * g) + 0.5) : 0; // the dark line where two colonies meet
      const rim = clamp01(1 - rimPx / (3 * unit)), old = age - t1;
      const spore = old > 5 && hash2(Math.floor(x / (3.2 * unit)), Math.floor(y / (3.2 * unit)), salt) < 0.07 ? clamp01(1.1 * unit - Math.hypot(fract(x / (3.2 * unit)) - 0.5, fract(y / (3.2 * unit)) - 0.5) * 3.2 * unit + 0.5) : 0;
      c.t[i] = Math.max(q.tone + 0.25 * rim, 0.6 * ring, meet, 0.9 * spore);
      c.a[i] = q.hue < 0.45 ? 0.85 : 0; c.b[i] = q.hue > 0.7 ? 0.8 : 0;
    }
    c.grain = 0.34;
    return ["accent", "warning"];
  }

  // ───────────────────────────────── 7 · Washi ─────────────────────────────────
  // The sheet itself: clouded formation, long kozo fibres, and either a laid-and-chain watermark with
  // tonight's moon, or flecks of petal and bark couched into the pulp.
  function washi(c, v) {
    const { w, h, m, unit, rnd, noise, date } = c, o = rnd() * 100;
    const cloud = c.field(4, (x, y) => 0.5 + 0.55 * noise.fbm(x / m * 1.6 + o, y / m * 1.6, 4));
    const fib = new Float32Array(c.n), nf = v === "A" ? 520 : v === "B" ? 160 : 260;
    for (let k = 0; k < nf; k++) {
      let x = rnd() * w, y = rnd() * h, ang = rnd() * TAU; const len = rnd.range(0.12, 0.5) * m, st = 3 * unit, hw = rnd.range(0.2, 0.5) * unit, al = rnd.range(0.25, 0.8), curl = rnd.range(-0.12, 0.12);
      for (let s = 0; s < len; s += st) {
        ang += curl * 0.4 + 0.18 * rnd.gauss();
        const nx = x + Math.cos(ang) * st, ny = y + Math.sin(ang) * st;
        c.seg(fib, x, y, nx, ny, hw, al); x = nx; y = ny;
      }
    }
    const base = v === "B" ? 0.5 : 0.16;
    for (let i = 0; i < c.n; i++) c.t[i] = clamp01(base + 0.3 * (cloud[i] - 0.5) + 0.75 * fib[i]);
    if (v === "A") for (let i = 0; i < c.n; i++) c.b[i] = 0.3 + 0.3 * clamp01(cloud[i]);
    if (v === "B") { // the mould's wires, and the moon as a watermark: thinner paper, so nearer the ground tone
      const laid = 2.6 * unit, chain = 27 * unit, cxo = rnd() * chain, mr = 0.21 * m, mxc = rnd.range(0.32, 0.68) * w, myc = rnd.range(0.3, 0.5) * h;
      const ph = date.moon, lit = ph < 0.5 ? ph * 2 : (1 - ph) * 2, waxing = ph < 0.5; // lit: 0 new … 1 full
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        const i = y * w + x, sag = 1.2 * unit * Math.sin((x + cxo) / chain * TAU);
        const chainD = Math.abs(fract((x + cxo) / chain + 0.5) - 0.5) * chain;
        let tt = c.t[i] + 0.1 * Math.cos((y + sag) / laid * TAU) + 0.22 * clamp01(0.7 * unit - chainD + 0.5);
        const dx = x - mxc, dy = y - myc, d = Math.hypot(dx, dy);
        if (d < mr + 1) {
          const lim = Math.sqrt(Math.max(0, mr * mr - dy * dy)), term = lim * (1 - 2 * lit) * (waxing ? 1 : -1); // the terminator: an ellipse across the disc
          const inLit = waxing ? dx > term : dx < term, edge = clamp01(mr - d + 0.5);
          const rimLine = clamp01(0.6 * unit - Math.abs(d - mr) + 0.5);
          tt = tt - 0.34 * edge * (inLit ? 1 : 0) - 0.07 * edge + 0.3 * rimLine;
          c.b[i] = inLit ? 0.7 * edge : 0;
        }
        c.t[i] = clamp01(tt); c.a[i] = 0.18;
      }
    }
    if (v === "C") { // chiri: petals and bark
      const n = 70;
      for (let k = 0; k < n; k++) {
        const x = rnd() * w, y = rnd() * h, r = rnd.range(1.6, 5) * unit, ang = rnd() * TAU, kind = rnd(), el = rnd.range(1.4, 3.2);
        const ca = Math.cos(ang), sa = Math.sin(ang), R = Math.ceil(r * el + 2);
        for (let yy = Math.max(0, Math.floor(y - R)); yy <= Math.min(h - 1, y + R); yy++) for (let xx = Math.max(0, Math.floor(x - R)); xx <= Math.min(w - 1, x + R); xx++) {
          const dx = xx - x, dy = yy - y, px = (dx * ca + dy * sa) / el, py = -dx * sa + dy * ca;
          const cov = clamp01(r * (1 + 0.25 * noise.at(xx / unit * 0.5 + k, yy / unit * 0.5)) - Math.hypot(px, py) + 0.5), i = yy * w + xx;
          if (cov <= 0) continue;
          if (kind < 0.42) c.a[i] = Math.max(c.a[i], cov); else if (kind < 0.8) c.b[i] = Math.max(c.b[i], cov);
          c.t[i] = Math.max(c.t[i], cov * (kind < 0.8 ? 0.5 : 1));
        }
      }
      for (let k = 0; k < 500; k++) c.dot(c.t, rnd() * w, rnd() * h, rnd.range(0.3, 0.9) * unit, rnd.range(0.5, 1));
    }
    c.grain = v === "B" ? 0.2 : 0.3;
    return v === "C" ? ["warning", "accent"] : ["accent", "warning"];
  }

  // ───────────────────────────────── 8 · Silt ─────────────────────────────────
  // Only grains: no line, no fill, no gradient that is not a count of grains.
  function silt(c, v) {
    const { w, h, m, unit, rnd, noise } = c, o = rnd() * 100, dens = new Float32Array(c.n);
    const dyed = v === "D" || v === "E" || v === "F";
    if (dyed) { c.plane(2); c.plane(3); c.sat = 2.4; c.cgrain = 0.35; }
    const pl = dyed ? [c.a, c.b, c.c2, c.c3] : null;
    if (v === "A" || v === "D") { // veils: splines drawn again and again as scattered grains, their wobble growing along the line (after Hoff's sand splines)
      const strands = 5, own = dyed ? Array.from({ length: 4 }, () => new Float32Array(c.n)) : null, h0 = rnd.int(4);
      for (let s = 0; s < strands; s++) {
        const np = 9, base = (0.14 + 0.72 * (s + rnd()) / strands) * h, px = [], py = [], off = new Float32Array(np), dir = rnd.sign();
        for (let i = 0; i < np; i++) { px.push(lerp(-0.4, 1.4, i / (np - 1)) * w); py.push(base + rnd.range(-0.07, 0.07) * m); }
        const reps = 260, grains = Math.round(1.5 * w * unit);
        for (let r = 0; r < reps; r++) {
          for (let i = 0; i < np; i++) { const along = dir > 0 ? i / (np - 1) : 1 - i / (np - 1); off[i] += rnd.gauss() * 0.0034 * m * (0.02 + 5 * along * along * along); }
          for (let gI = 0; gI < grains; gI++) {
            const u = rnd() * (np - 3), i = Math.floor(u), f = u - i; // Catmull–Rom through the middle points
            const y0 = py[i] + off[i], y1 = py[i + 1] + off[i + 1], y2 = py[i + 2] + off[i + 2], y3 = py[i + 3] + off[i + 3];
            const y = 0.5 * (2 * y1 + (y2 - y0) * f + (2 * y0 - 5 * y1 + 4 * y2 - y3) * f * f + (3 * y1 - y0 - 3 * y2 + y3) * f * f * f);
            const gx = lerp(px[i + 1], px[i + 2], f);
            c.splat(dens, gx, y, 1);
            if (dyed) c.splat(own[(h0 + s + (rnd() < gx / w * 0.5 ? 1 : 0)) % 4], gx, y, 1); // D: each strand has its dye, and takes on the next one as it crosses the page
          }
        }
      }
      for (let i = 0; i < c.n; i++) {
        const d = 1 - Math.exp(-dens[i] * 0.11); c.t[i] = d;
        if (dyed) { if (dens[i] > 0) for (let q = 0; q < 4; q++) pl[q][i] = Math.min(1, d * 1.8) * own[q][i] / dens[i]; }
        else { c.a[i] = Math.min(1, d * 1.6); c.b[i] = 0.3 * (1 - d); }
      }
      c.grain = 0.14;
      return dyed ? ["info", "error", "warning", "accent"] : ["info", "warning"];
    }
    if (v === "B" || v === "E") { // dust on a strange attractor (Clifford): a few million visits, counted
      const sets = [[-1.4, 1.6, 1.0, 0.7], [1.7, 1.7, 0.6, 1.2], [-1.7, 1.3, -0.1, -1.21], [1.5, -1.8, 1.6, 0.9], [-1.8, -2.0, -0.5, -0.9], [1.6, -0.6, -1.2, 1.6], [-1.3, -1.3, -1.8, -1.9]];
      const P = rnd.pick(sets).map(q => q + rnd.range(-0.04, 0.04)), [pa, pb, pc, pd] = P;
      let x = 0.1, y = 0.1; const ex = 1 + Math.abs(pc), ey = 1 + Math.abs(pd), sc = Math.min(w / (2 * ey), h / (2 * ex)) * 0.94, iters = Math.round(c.n * 2.2);
      const vel = new Float32Array(c.n), turn = dyed ? new Float32Array(c.n) : null;
      for (let k = 0; k < iters; k++) {
        const nx = Math.sin(pa * y) + pc * Math.cos(pa * x), ny = Math.sin(pb * x) + pd * Math.cos(pb * y), sp = Math.hypot(nx - x, ny - y); const rising = ny > y ? 1 : 0;
        x = nx; y = ny;
        if (k > 20) { const sxp = w / 2 + y * sc, syp = h / 2 + x * sc; c.splat(dens, sxp, syp, 1); c.splat(vel, sxp, syp, sp); if (dyed) c.splat(turn, sxp, syp, rising); } // turned a quarter, to stand in a portrait screen
      }
      for (let i = 0; i < c.n; i++) {
        const d = clamp01(Math.log(1 + dens[i] * 0.9) / 3.2), sp = dens[i] > 0.01 ? clamp01(vel[i] / dens[i] / 2.4) : 0; c.t[i] = d;
        if (dyed) { const tr = dens[i] > 0.01 ? turn[i] / dens[i] : 0, dd = Math.min(1, d * 1.7); pl[0][i] = dd * (1 - sp) * tr; pl[1][i] = dd * sp * tr; pl[2][i] = dd * (1 - sp) * (1 - tr); pl[3][i] = dd * sp * (1 - tr); } // E: dyed by how fast and which way the point was moving
        else { c.a[i] = d * (1 - sp); c.b[i] = d * sp; }
      }
      c.grain = 0.16;
      return dyed ? ["info", "accent", "error", "warning"] : ["info", "accent"];
    }
    // ripples: wind-combed sand seen from above, crests forking where the warp pinches them
    const ang = rnd.range(-0.35, 0.35), ca = Math.cos(ang), sa = Math.sin(ang), wl = rnd.range(26, 36) * unit;
    const ph = c.field(3, (x, y) => { const u = x / m, vv = y / m; return ((-x * sa + y * ca) / wl + 1.7 * noise.fbm(u * 1.1 + o, vv * 0.5, 3) + 0.25 * noise.fbm(u * 5 + o, vv * 2.4 + 8, 2)) * TAU; });
    const gs = Math.max(1, Math.round(1.05 * unit)), salt = rnd.int(1e6);
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const i = y * w + x, s = 0.5 + 0.5 * Math.sin(ph[i]), d = 0.04 + 0.8 * s * s * s; // sharp crests, long quiet troughs
      const on = hash2(Math.floor(x / gs), Math.floor(y / gs), salt) < d ? 1 : 0;
      c.t[i] = on;
      if (dyed) { const u = y / h + 0.25 * Math.sin(ph[i] * 0.07), k0 = Math.min(2, Math.floor(clamp01(u) * 3)), f = clamp01(u) * 3 - k0; pl[k0][i] = (1 - f) * (0.35 + 0.65 * on); pl[k0 + 1][i] = f * (0.35 + 0.65 * on); } // F: the dunes pass through four hues from top to bottom, strongest on the crests
      else { c.a[i] = on * 0.8; c.b[i] = 0.35 * (1 - s); }
    }
    c.grain = 0.12;
    return dyed ? ["info", "error", "warning", "accent"] : ["warning", "info"];
  }

  // ───────────────────────────────── 9 · Interference ─────────────────────────────────
  // Two or three pebbles in still water. Drawn either as the fine rings themselves, whose crossings beat
  // into moiré, or as the summed field cut into bands.
  function interference(c, v) {
    const { w, h, m, unit, rnd, noise } = c, o = rnd() * 100, src = [], ns = 2;
    for (let i = 0; i < ns; i++) src.push([rnd.range(-0.1, 1.1) * w, (0.1 + 0.8 * (i + rnd()) / ns) * h]);
    if (v === "A") { // ring sets: periods a little apart, so the beat is slow and wide
      const per = [4.2 * unit, 4.2 * unit * rnd.range(1.04, 1.1)], hw = 0.55 * unit;
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        const i = y * w + x; let tt = 0, both = 1;
        for (let k = 0; k < 2; k++) { const d = Math.hypot(x - src[k][0], y - src[k][1]), q = Math.abs(fract(d / per[k]) - 0.5) * per[k], cov = clamp01(hw - (per[k] / 2 - q) + 0.5); tt = Math.max(tt, cov); both *= cov; if (k === 0) c.a[i] = cov; else c.b[i] = cov; }
        c.t[i] = 0.75 * tt + 0.25 * both;
      }
      c.grain = 0.2;
      return ["info", "accent"];
    }
    if (v === "C") { // ruled paper, twice: one sheet bowed against the other
      const per = 3.6 * unit, hw = 0.5 * unit, tilt = rnd.range(0.02, 0.05) * rnd.sign();
      const bow = c.field(4, (x, y) => 0.09 * m * noise.fbm(x / m * 0.7 + o, y / m * 0.7, 2));
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        const i = y * w + x, l1 = y, l2 = y + tilt * x + bow[i];
        const c1 = clamp01(hw - Math.abs(fract(l1 / per) - 0.5) * per + 0.5), c2 = clamp01(hw - Math.abs(fract(l2 / (per * 1.03)) - 0.5) * per * 1.03 + 0.5);
        c.t[i] = 0.7 * Math.max(c1, c2) + 0.3 * c1 * c2; c.a[i] = c1; c.b[i] = c2;
      }
      c.grain = 0.2;
      return ["info", "warning"];
    }
    // the ripple tank: sum the waves, cut the sum into a few flat bands, hairline at each cut
    const wl = rnd.range(52, 70) * unit;
    const f = c.field(3, (x, y) => { let s = 0; for (const p of src) s += Math.cos(Math.hypot(x - p[0], y - p[1]) / wl * TAU); return s; });
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const i = y * w + x, g = c.grad(f, x, y), crest = clamp01(f[i] / g + 0.5), strong = clamp01((f[i] - 1.1) / g + 0.5);
      const line = clamp01(0.5 * unit - Math.abs(f[i]) / g + 0.5);
      c.t[i] = Math.max(0.16 * crest + 0.2 * strong, 0.8 * line); c.a[i] = crest * (0.45 + 0.4 * strong); c.b[i] = (1 - crest) * 0.45;
    }
    c.grain = 0.3;
    return ["info", "accent"];
  }

  // ───────────────────────────────── 10 · Labyrinth ─────────────────────────────────
  // Turing's stripes and spots, the cheap way: a sum of random plane waves of one wavelength is a
  // band-limited field, and its level sets are the same labyrinths a reaction–diffusion run settles into.
  function labyrinth(c, v) {
    const { w, h, m, unit, rnd, noise } = c, o = rnd() * 100, nw = 28, kx = [], ky = [], ph = [];
    const wl = (v === "C" ? 15 : v === "B" ? 30 : 40) * unit, grainDir = rnd() * Math.PI;
    for (let i = 0; i < nw; i++) {
      const ang = v === "C" ? grainDir + rnd.gauss() * 0.3 : rnd() * Math.PI, k = TAU / wl * rnd.range(0.93, 1.07);
      kx.push(Math.cos(ang) * k); ky.push(Math.sin(ang) * k); ph.push(rnd() * TAU);
    }
    const F = c.field(v === "C" ? 2 : 3, (x, y) => {
      if (v === "C") { const u = x / m, vv = y / m, bx = 0.5 * m * noise.fbm(u * 0.5 + o, vv * 0.5, 2), by = 0.5 * m * noise.fbm(u * 0.5 + o + 3, vv * 0.5 + 7, 2); x += bx; y += by; } // whorls: the ridges bend together
      let s = 0; for (let i = 0; i < nw; i++) s += Math.cos(kx[i] * x + ky[i] * y + ph[i]);
      return s / Math.sqrt(nw / 2);
    });
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const i = y * w + x, g = c.grad(F, x, y);
      if (v === "C") { // ridges as hairlines
        const line = clamp01(0.55 * unit - Math.abs(F[i]) / g + 0.5);
        c.t[i] = line * 0.9; c.a[i] = line; c.b[i] = 0.3 * y / h;
        continue;
      }
      const thr = v === "B" ? lerp(1.25, -1.25, y / h) : 0, d = (F[i] - thr) / g; // B: spots at the top, a maze in the middle, holes at the bottom
      const inside = clamp01(d + 0.5), edge = clamp01(0.5 * unit - Math.abs(d) + 0.5);
      if (v === "A") { c.t[i] = 0.85 * edge; c.a[i] = inside * 0.85; c.b[i] = (1 - inside) * 0.5; }
      else { c.t[i] = Math.max(0.5 * inside, 0.9 * edge); c.a[i] = inside * 0.8; c.b[i] = (1 - inside) * 0.3 * y / h; }
    }
    c.grain = 0.3;
    return v === "B" ? ["warning", "info"] : ["accent", "info"];
  }

  // ───────────────────────────────── 11 · Creases ─────────────────────────────────
  // A sheet that was folded, then opened flat again: each panel leans a different way to the light,
  // and each fold keeps a bright edge and a shadowed one. Tone only from relief, like a blind deboss.
  function creases(c, v) {
    const { w, h, m, unit, rnd, noise } = c, o = rnd() * 100;
    const cloud = c.field(4, (x, y) => 0.07 * noise.fbm(x / m * 1.4 + o, y / m * 1.4, 3));
    const fold = (d, sign) => sign * (d < 0 ? -1 : 1) * Math.exp(-Math.abs(d) / (5 * unit)) * 0.34 + clamp01(0.45 * unit - Math.abs(d) + 0.5) * 0.3;
    if (v === "C") { // crumpled: facets around random points, each with its own lean
      const n = 34, pts = [];
      for (let i = 0; i < n; i++) pts.push([rnd() * w, rnd() * h, rnd.range(-0.22, 0.22), rnd.range(-1, 1), rnd.range(-1, 1)]);
      const gap = c.field(2, (x, y) => { let d1 = 1e9, d2 = 1e9; for (const p of pts) { const d = Math.hypot(x - p[0], y - p[1]); if (d < d1) { d2 = d1; d1 = d; } else if (d < d2) d2 = d; } return (d2 - d1) / 2; });
      for (let y = 0; y < h; y += 1) for (let x = 0; x < w; x++) {
        const i = y * w + x; let d1 = 1e9, q = null;
        for (const p of pts) { const d = (x - p[0]) ** 2 + (y - p[1]) ** 2; if (d < d1) { d1 = d; q = p; } }
        const lean = q[2] + 0.001 / unit * ((x - q[0]) * q[3] + (y - q[1]) * q[4]);
        c.t[i] = clamp01(0.42 + lean + cloud[i] + clamp01(0.5 * unit - gap[i] + 0.5) * 0.35 - Math.exp(-gap[i] / (4 * unit)) * 0.12);
      }
      c.grain = 0.26;
      for (let i = 0; i < c.n; i++) c.b[i] = 0.25;
      return ["info", "warning"];
    }
    const hf = [], vf = [];
    if (v === "A") { // a letter: folded in three, then once down the middle, none of it quite square
      hf.push([rnd.range(0.3, 0.36) * h, rnd.range(-0.012, 0.012), 1], [rnd.range(0.63, 0.69) * h, rnd.range(-0.012, 0.012), -1]);
      vf.push([rnd.range(0.47, 0.53) * w, rnd.range(-0.008, 0.008), 1]);
    } else { // a map: an accordion one way, folded again the other
      const nv = 3, nh = 5;
      for (let i = 1; i < nv; i++) vf.push([(i / nv + rnd.range(-0.012, 0.012)) * w, rnd.range(-0.005, 0.005), i & 1 ? 1 : -1]);
      for (let j = 1; j < nh; j++) hf.push([(j / nh + rnd.range(-0.008, 0.008)) * h, rnd.range(-0.006, 0.006), j & 1 ? 1 : -1]);
    }
    const tiltSalt = rnd.int(1e6);
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const i = y * w + x; let tt = 0.42 + cloud[i], pi = 0, pj = 0;
      for (const f of hf) { const d = y - f[0] - f[1] * (x - w / 2); if (d > 0) pj++; tt += fold(d, f[2]) * (v === "B" ? ((x > (vf[0] ? vf[0][0] : 0) ? 1 : -1) * (vf[1] && x > vf[1][0] ? -1 : 1)) : 1); }
      for (const f of vf) { const d = x - f[0] - f[1] * (y - h / 2); if (d > 0) pi++; tt += fold(d, f[2]) * (v === "B" && (pj & 1) ? -1 : 1); }
      tt += (hash2(pi, pj, tiltSalt) - 0.5) * 0.3; // the panel's own lean
      c.t[i] = clamp01(tt); c.a[i] = 0.22; c.b[i] = 0;
    }
    c.grain = 0.24;
    return ["warning", "info"];
  }

  // ───────────────────────────────── 12 · Almanac ─────────────────────────────────
  // The year as a printed sheet: one mark per day, sized by that day's hours of light, inked up to today.
  function almanac(c, v) {
    const { w, h, m, unit, rnd, date } = c, lat = 30, doyNow = date.doy, N = date.daysInYear;
    const dl = d => (dayLength(d, lat) - dayLength(355, lat)) / (dayLength(172, lat) - dayLength(355, lat)); // 0 shortest … 1 longest
    if (v === "A") { // twelve rows, a dot a day
      const mx = 26 * unit, top = 0.1 * h, rowH = (0.8 * h) / 12, sp = (w - 2 * mx) / 30; let d = 0;
      for (let mo = 0; mo < 12; mo++) {
        const dim = new Date(Date.UTC(date.y, mo + 1, 0)).getUTCDate();
        for (let k = 0; k < dim; k++, d++) {
          const x = mx + k * sp, y = top + (mo + 0.5) * rowH, r = lerp(1.1, 4.3, dl(d)) * unit;
          if (d < doyNow) { c.dot(c.t, x, y, r, 0.85); c.dot(c.b, x, y, r, 0.5); }
          else if (d === doyNow) { c.dot(c.a, x, y, r + 3.2 * unit, 1); c.dot(c.t, x, y, r, 1); }
          else c.dot(c.t, x, y, 0.55 * unit, 0.6);
        }
      }
      c.grain = 0.22;
      return ["warning", "info"];
    }
    if (v === "B") { // a year ring: days as strokes round a spiral, twelve turns, length by daylight
      const cx = w / 2, cy = 0.47 * h, r0 = 0.1 * m, r1 = 0.47 * m;
      for (let d = 0; d < N; d++) {
        const mo = d / N * 12, ang = -Math.PI / 2 + fract(mo) * TAU, r = lerp(r0, r1, mo / 12), len = lerp(2.5, 9.5, dl(d)) * unit;
        const ax = cx + Math.cos(ang) * (r - len / 2), ay = cy + Math.sin(ang) * (r - len / 2), bx = cx + Math.cos(ang) * (r + len / 2), by = cy + Math.sin(ang) * (r + len / 2);
        if (d < doyNow) { c.seg(c.t, ax, ay, bx, by, 0.5 * unit, 0.85); c.seg(c.b, ax, ay, bx, by, 0.5 * unit, 0.6); }
        else if (d === doyNow) { c.seg(c.t, ax, ay, bx, by, 0.9 * unit, 1); c.dot(c.a, (ax + bx) / 2, (ay + by) / 2, len * 0.9, 1); }
        else c.dot(c.t, (ax + bx) / 2, (ay + by) / 2, 0.5 * unit, 0.5);
      }
      c.grain = 0.22;
      return ["warning", "info"];
    }
    // tally: a row a week, a stroke a day, drawn by a hand that is not a ruler; nothing yet for days to come
    const mx = 44 * unit, top = 0.07 * h, rows = 53, rowH = (0.86 * h) / rows, sp = (w - 2 * mx) / 6, first = (date.dow - doyNow % 7 + 7) % 7; // weekday of 1 January
    for (let d = 0; d <= doyNow; d++) {
      const cell = d + first, wk = Math.floor(cell / 7), wd = cell % 7, x = mx + wd * sp + rnd.gauss() * 0.6 * unit, y = top + (wk + 0.5) * rowH;
      const len = lerp(0.3, 0.78, dl(d)) * rowH, lean = rnd.gauss() * 0.07 + 0.08, today = d === doyNow;
      c.seg(c.t, x - lean * len / 2, y - len / 2, x + lean * len / 2, y + len / 2, (today ? 0.9 : 0.5) * unit, today ? 1 : rnd.range(0.55, 0.9));
      c.seg(today ? c.a : c.b, x - lean * len / 2, y - len / 2, x + lean * len / 2, y + len / 2, (today ? 4 : 0.5) * unit, today ? 1 : 0.5);
    }
    c.grain = 0.24;
    return ["warning", "info"];
  }

  // ───────────────────────────────── 13 · Aura ─────────────────────────────────
  // A grainy mesh gradient: a handful of colour points, each owning the paper near it, the borders between
  // them soft, the whole thing warped and then dusted. Up to four palette hues, well past the usual saturation.
  function aura(c, v) {
    const { w, h, m, unit, rnd, noise } = c, o = rnd() * 100, nb = v === "B" ? 7 : 6, blobs = [];
    for (let i = 0; i < nb; i++) blobs.push({ x: rnd.range(-0.1, 1.1) * w, y: (i + rnd()) / nb * h, s: rnd.range(0.3, 0.55) * m, hue: i % 4, wgt: rnd.range(0.6, 1.2) });
    const warpK = v === "B" ? 0.55 : 0.16;
    const f = c.fields(4, 4, (x, y, into) => {
      const u = x / m, vv = y / m;
      if (v === "B") { // silk: the mesh pulled along one slow current, so colour runs in ribbons
        const q = noise.fbm(u * 0.7 + o, vv * 0.35, 3); x += warpK * m * q; y += 0.5 * warpK * m * noise.fbm(u * 0.5 + o + 9, vv * 1.6 + 2 * q, 3);
      } else { x += warpK * m * noise.fbm(u * 0.9 + o, vv * 0.9, 3); y += warpK * m * noise.fbm(u * 0.9 + o + 5, vv * 0.9 + 3, 3); }
      let sum = 0.004; into[0] = into[1] = into[2] = into[3] = 0; // weights raised to a power: each point owns its ground outright, and opposite hues meet in a narrow seam instead of a wide grey
      for (const q of blobs) { const d2 = (x - q.x) ** 2 + (y - q.y) ** 2, wq = (q.wgt * Math.exp(-d2 / (2 * q.s * q.s))) ** 2.4; sum += wq; into[q.hue] += wq; }
      for (let k = 0; k < 4; k++) into[k] /= sum;
    });
    const steps = 4;
    for (let k = 0; k < 4; k++) {
      const pl = c.plane(k);
      for (let i = 0; i < c.n; i++) pl[i] = v === "C" ? Math.round(f[k][i] * steps) / steps : f[k][i]; // C: posterised, the steps dissolved below
    }
    const tone = c.field(4, (x, y) => 0.22 + 0.3 * noise.fbm(x / m * 0.6 + o + 20, y / m * 0.6, 2));
    for (let i = 0; i < c.n; i++) c.t[i] = clamp01(tone[i]);
    if (v === "C") c.soften(7 * unit);
    c.grain = 0.5; c.cgrain = 0.45; c.sat = 3;
    return ["info", "warning", "accent", "error"];
  }

  // ───────────────────────────────── 14 · Wash ─────────────────────────────────
  // Watercolour, by Tyler Hobbs's recipe: deform a polygon by repeated midpoint displacement, then stack
  // dozens of faint, differently deformed copies, each through its own blotchy mask. Colour only; the paper keeps its tone.
  function wash(c, v) {
    const { w, h, m, unit, rnd, noise } = c, aw = Math.ceil(w / 2), ah = Math.ceil(h / 2), o = rnd() * 100;
    const deform = (xs, ys, vs, rounds) => {
      for (let r = 0; r < rounds; r++) {
        const n = xs.length, nx = new Float32Array(n * 2), ny = new Float32Array(n * 2), nv = new Float32Array(n * 2);
        for (let i = 0; i < n; i++) {
          const j = (i + 1) % n, len = Math.hypot(xs[j] - xs[i], ys[j] - ys[i]), sd = len * vs[i] * 0.55;
          nx[2 * i] = xs[i]; ny[2 * i] = ys[i]; nx[2 * i + 1] = (xs[i] + xs[j]) / 2 + rnd.gauss() * sd; ny[2 * i + 1] = (ys[i] + ys[j]) / 2 + rnd.gauss() * sd;
          nv[2 * i] = vs[i] * rnd.range(0.75, 1.02); nv[2 * i + 1] = vs[i] * rnd.range(0.75, 1.02); // children inherit the edge's softness, a little less
        }
        xs = nx; ys = ny; vs = nv;
      }
      return [xs, ys, vs];
    };
    const blobs = [], nb = v === "A" ? 3 : v === "B" ? 9 : 2;
    for (let i = 0; i < nb; i++) {
      const big = v !== "B";
      blobs.push({ x: (v === "C" ? 0.5 : rnd.range(0.15, 0.85)) * aw, y: (v === "C" ? 0.2 + 0.35 * i : (i + rnd()) / nb * 0.8 + 0.1) * ah,
        rx: (v === "C" ? 0.62 : big ? rnd.range(0.28, 0.42) : rnd.range(0.08, 0.17)) * m / 2, ry: (v === "C" ? 0.2 : big ? rnd.range(0.28, 0.42) : rnd.range(0.08, 0.17)) * m / 2, hue: (i + rnd.int(2)) % 4 });
    }
    const layers = 34;
    blobs.forEach((q, bi) => {
      const sides = 10; let xs = new Float32Array(sides), ys = new Float32Array(sides), vs = new Float32Array(sides);
      for (let k = 0; k < sides; k++) { const a = k / sides * TAU; xs[k] = q.x + Math.cos(a) * q.rx; ys[k] = q.y + Math.sin(a) * q.ry; vs[k] = rnd.range(0.25, 1); } // some edges stay crisp, some run
      [xs, ys, vs] = deform(xs, ys, vs, 5);
      const acc = new Float32Array(aw * ah);
      for (let l = 0; l < layers; l++) {
        const [lx, ly] = deform(xs, ys, vs, 3), mo = o + l * 7.31 + bi * 31, mf = 2.6 / (m / 2);
        c.fillPoly(acc, aw, ah, lx, ly, 1 / layers, (x, y) => noise.at(x * mf * 3 + mo, y * mf * 3) > -0.28); // the mask: where this layer's water did not reach
      }
      const pl = c.plane(q.hue);
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
        const fx = Math.min(aw - 1.001, x / 2), fy = Math.min(ah - 1.001, y / 2), xi = Math.floor(fx), yi = Math.floor(fy), tx = fx - xi, ty = fy - yi, p = yi * aw + xi;
        const cov = lerp(lerp(acc[p], acc[p + 1], tx), lerp(acc[p + aw], acc[p + aw + 1], tx), ty), i = y * w + x;
        pl[i] = Math.min(1, pl[i] + cov * 1.25);
        c.t[i] = Math.max(c.t[i], 0.3 * smooth(0.25, 0.6, cov) * (1 - smooth(0.6, 0.95, cov)) + 0.1 * cov); // pigment gathers just inside the edge
      }
    });
    c.grain = 0.36; c.cgrain = 0.5; c.sat = 2.2;
    return ["info", "warning", "accent", "error"];
  }

  // ───────────────────────────────── 15 · Bokeh ─────────────────────────────────
  // Lights out of focus: flat discs of colour with a slightly brighter rim, adding where they overlap,
  // under heavy grain, as a fast film would give them.
  function bokeh(c, v) {
    const { w, h, m, unit, rnd, noise } = c;
    const n = v === "A" ? 60 : v === "B" ? 11 : 34, ang = rnd.range(-0.5, 0.5), cy = rnd.range(0.35, 0.6) * h, tone = new Float32Array(c.n);
    for (let k = 0; k < n; k++) {
      const along = rnd.range(-0.2, 1.2) * w, spread = rnd.gauss() * (v === "B" ? 0.42 : 0.2) * h;
      const x = along, y = cy + (along - w / 2) * Math.tan(ang) + spread;
      const r = (v === "A" ? rnd.range(5, 17) : v === "B" ? rnd.range(34, 78) : rnd.range(7, 20)) * unit * (1 + 0.6 * Math.abs(spread) / h * 3);
      const pl = c.plane(rnd.int(4)), al = rnd.range(0.35, 0.8), sy = v === "C" ? rnd.range(2.2, 4) : 1, R = Math.ceil(r * sy + 2);
      for (let yy = Math.max(0, Math.floor(y - R)); yy <= Math.min(h - 1, y + R); yy++) for (let xx = Math.max(0, Math.floor(x - r - 2)); xx <= Math.min(w - 1, x + r + 2); xx++) {
        const d = Math.hypot(xx - x, (yy - y) / sy), cov = clamp01((r - d) / (1.5 * unit) + 0.5), i = yy * w + xx;
        if (cov <= 0) continue;
        const rim = clamp01(1 - Math.abs(r - 1.6 * unit - d) / (1.4 * unit));
        pl[i] = Math.min(1, pl[i] + al * cov); tone[i] += 0.14 * cov + 0.16 * rim * cov;
      }
    }
    for (let i = 0; i < c.n; i++) c.t[i] = clamp01(tone[i]);
    if (v === "C") c.soften(5 * unit, 0.15, 1); // rain on the glass: the lights smear downwards
    c.grain = 0.46; c.cgrain = 0.4; c.sat = 2.3;
    return ["warning", "info", "error", "accent"];
  }

  // ───────────────────────────────── 16 · Afterglow ─────────────────────────────────
  // Blur made of grain. A hard-edged picture is drawn first, then every pixel is swapped for a random
  // neighbour: near the top the neighbours are close and the edge holds, lower down they are far and it dissolves.
  function afterglow(c, v) {
    const { w, h, m, unit, rnd } = c;
    const jt = c.jitter(), p2 = c.plane(2), p3 = c.plane(3);
    if (v === "A") { // a sun going down into its own haze
      const sx = rnd.range(0.3, 0.7) * w, sy = rnd.range(0.3, 0.42) * h, sr = rnd.range(0.2, 0.27) * m, hz = sy + sr * rnd.range(0.2, 0.7);
      for (let py = 0; py < h; py++) for (let px = 0; px < w; px++) {
        const i = py * w + px, k = jt.next(), rr = unit * lerp(1.5, 46, smooth(sy - sr, hz + 0.25 * h, py)), x = px + jt.ox[k] * rr, y = py + jt.oy[k] * rr; // the picture is read at a point nearby, further off lower down
        const d = Math.hypot(x - sx, y - sy), disc = clamp01(sr - d + 0.5), halo = clamp01(1 - (d - sr) / (1.3 * sr));
        c.a[i] = disc; p3[i] = (1 - disc) * halo * halo * 0.9; c.b[i] = (1 - disc) * (0.25 + 0.75 * smooth(hz - 0.1 * h, h, y));
        p2[i] = y > hz ? 0.35 * (1 - disc) : 0; c.t[i] = 0.3 * disc + (y > hz ? 0.12 : 0);
      }
    } else if (v === "B") { // colour bars, each one sharp at one end and gone at the other
      const n = 4, xs = [0], pl = [c.a, c.b, p2, p3];
      for (let i = 1; i < n; i++) xs.push((i / n + rnd.range(-0.07, 0.07)) * w);
      xs.push(w);
      const top = xs.map((_, k) => (0.12 + 0.1 * hash2(k, 1, c.seed)) * h), bot = xs.map((_, k) => (0.7 + 0.22 * hash2(k, 2, c.seed)) * h);
      const bar = x => { let k = 0; while (k < n - 1 && x >= xs[k + 1]) k++; return k; };
      for (let py = 0; py < h; py++) for (let px = 0; px < w; px++) {
        const i = py * w + px, j = jt.next(), rr = unit * lerp(1, 40, (bar(px) & 1) ? py / h : 1 - py / h), x = px + jt.ox[j] * rr, y = py + jt.oy[j] * rr, k = bar(x);
        if (y > top[k] && y < bot[k]) { pl[(k + (c.seed & 3)) % 4][i] = 0.95; c.t[i] = 0.22; }
      }
    } else { // long exposure: blobs of colour dragged sideways across the frame
      const nb = 7;
      for (let k = 0; k < nb; k++) {
        const x = rnd() * w, y = (k + rnd()) / nb * h, rx = rnd.range(0.1, 0.3) * m, ry = rnd.range(0.03, 0.08) * m, pl = c.plane(k % 4);
        for (let yy = Math.max(0, Math.floor(y - ry)); yy <= Math.min(h - 1, y + ry); yy++) for (let xx = Math.max(0, Math.floor(x - rx)); xx <= Math.min(w - 1, x + rx); xx++) {
          if (((xx - x) / rx) ** 2 + ((yy - y) / ry) ** 2 < 1) { const i = yy * w + xx; pl[i] = 0.95; c.t[i] = 0.28; }
        }
      }
      c.soften(60 * unit, 1, 0.07);
      c.soften(3 * unit);
    }
    c.grain = 0.3; c.cgrain = 0.3; c.sat = 2.6;
    return ["warning", "info", "accent", "error"];
  }

  // ───────────────────────────────── Now · three of the six pieces already in PR 74 ─────────────────────────────────
  // Ported from Generative.kt as a yardstick, for the eye and for the clock. Same maths, different random numbers.
  function existing(c, v) {
    const { w, h, m, unit, rnd, noise } = c, o = rnd() * 100, tall = c.tall;
    if (v === "A") { // Mist: domain-warped noise
      const f = 0.8, k = 2.2, warp = (u, vv) => noise.fbm(u * f + o, vv * f, 3);
      const q = c.field(4, (x, y) => clamp01(warp(x / m, y / m) * 0.5 + 0.5));
      const n = c.field(4, (x, y) => {
        const u = x / m, vv = y / m, qx = warp(u, vv), qy = noise.fbm(u * f + o + 5.2, vv * f + 1.3, 3);
        const rx = noise.fbm(u * f + k * qx + 1.7 + o, vv * f + k * qy + 9.2, 3), ry = noise.fbm(u * f + k * qx + 8.3 + o, vv * f + k * qy + 2.8, 3);
        return noise.fbm(u * f + k * rx + o, vv * f + k * ry, 3);
      });
      for (let i = 0; i < c.n; i++) { c.t[i] = smooth(-0.35, 0.55, n[i]); c.a[i] = q[i] * q[i]; c.b[i] = clamp01(c.t[i] - q[i]) * 1.4; }
      c.grain = 0.4;
      return ["info", "accent"];
    }
    if (v === "B") { // Flow: particles along a noise field
      const angle = c.field(6, (x, y) => noise.fbm(x / m * 1.4 + o, y / m * 1.4, 3) * 2.4 * Math.PI), dens = new Float32Array(c.n);
      const particles = Math.floor(c.n / 900), step = 0.9 * unit;
      for (let p = 0; p < particles; p++) {
        let x = rnd() * w, y = rnd() * h; const life = 60 + rnd.int(140);
        for (let s = 0; s < life; s++) {
          const xi = Math.floor(x), yi = Math.floor(y);
          if (xi < 0 || yi < 0 || xi >= w - 1 || yi >= h - 1) break;
          c.splat(dens, x, y, 1);
          const ang = angle[yi * w + xi]; x += Math.cos(ang) * step; y += Math.sin(ang) * step;
        }
      }
      for (let i = 0; i < c.n; i++) { const d = 1 - Math.exp(-dens[i] * 0.9); c.t[i] = d; c.a[i] = d; c.b[i] = 0.35 * Math.floor(i / w) / h; }
      c.grain = 0.2;
      return ["accent", "warning"];
    }
    const levels = 7; // Terraces: quantised noise, a hairline at each step
    const n = c.field(4, (x, y) => { const u = x / m, vv = y / m, wx = noise.fbm(u * 0.9 + o, vv * 0.9, 3); return clamp01(noise.fbm(u * 1.1 + 1.8 * wx + o, vv * 1.1 + 1.8 * wx, 4) * 0.75 + 0.5); });
    const lvl = i => Math.min(levels - 1, Math.floor(n[i] * levels));
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const i = y * w + x, l = lvl(i), edge = (x + 1 < w && lvl(i + 1) !== l) || (y + 1 < h && lvl(i + w) !== l);
      c.t[i] = edge ? 1 : 0.62 * l / (levels - 1); c.a[i] = l % 2 === 1 ? 0.55 : 0; c.b[i] = l % 2 === 0 ? 0.15 + 0.45 * l / (levels - 1) : 0;
    }
    c.grain = 0.45;
    return ["accent", "warning"];
  }

  const ARTS = {
    0: { name: "Now", fn: existing, variants: { A: "Mist", B: "Flow", C: "Terraces" } },
    1: { name: "Suminagashi", fn: suminagashi, variants: { A: "One stone", B: "Raked", C: "Three stones" } },
    2: { name: "Chladni", fn: chladni, variants: { A: "Today's mode", B: "Detuned", C: "Nodal line" } },
    3: { name: "Hitomezashi", fn: hitomezashi, variants: { A: "Indigo", B: "Two fields", C: "Unravelling" } },
    4: { name: "Overprint", fn: overprint, variants: { A: "Sun in a field", B: "Arches", C: "Torn bands" } },
    5: { name: "Equal light", fn: equalLight, variants: { A: "Sun and water", B: "Halo", C: "Drift" } },
    6: { name: "Lichen", fn: lichen, variants: { A: "Map", B: "Rosettes", C: "From the edge" } },
    7: { name: "Washi", fn: washi, variants: { A: "Kozo", B: "Moon watermark", C: "Petal" } },
    8: { name: "Silt", fn: silt, variants: { A: "Veils", B: "Attractor", C: "Ripples", D: "Dyed veils", E: "Dyed attractor", F: "Dunes at dusk" } },
    9: { name: "Interference", fn: interference, variants: { A: "Ring sets", B: "Ripple tank", C: "Ruled twice" } },
    10: { name: "Labyrinth", fn: labyrinth, variants: { A: "Coral", B: "Spots to maze", C: "Whorl" } },
    11: { name: "Creases", fn: creases, variants: { A: "Letter fold", B: "Map fold", C: "Crumpled" } },
    12: { name: "Almanac", fn: almanac, variants: { A: "Dot a day", B: "Year ring", C: "Tally" } },
    13: { name: "Aura", fn: aura, variants: { A: "Mesh", B: "Silk", C: "Steps" } },
    14: { name: "Wash", fn: wash, variants: { A: "Three washes", B: "Blooms", C: "Bleed" } },
    15: { name: "Bokeh", fn: bokeh, variants: { A: "Far lights", B: "Close", C: "Rain" } },
    16: { name: "Afterglow", fn: afterglow, variants: { A: "Sun into haze", B: "Bars", C: "Long exposure" } },
  };

  // ink: { ground, mark, accent, info, warning, error: [r,g,b] 0..255, chroma }. day: days since 1970-01-01.
  // opt.sat multiplies the saturation; opt.soften (dp) puts a grain blur over the finished piece.
  function render(art, variant, w, h, ink, day, unit, opt = {}) {
    const a = ARTS[art], c = new Cv(w, h, unit, Math.imul(day | 0, 31) + art * 131 + variant.charCodeAt(0), dateOf(day));
    const t0 = Date.now(), hues = a.fn(c, variant);
    if (opt.soften) c.soften(opt.soften * unit);
    const t1 = Date.now(), out = c.paint(ink, hues.map(n => ink[n] || ink.accent), opt);
    return { rgba: out.rgba, ymin: out.ymin, ymax: out.ymax, held: out.held, ms: t1 - t0, paintMs: Date.now() - t1 };
  }
  return { ARTS, render, dateOf, lum: c => lum(lin(c)) };
})();
if (typeof module !== "undefined") module.exports = MossArt;
