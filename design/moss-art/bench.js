// Times every sketch at phone size, next to ports of three pieces that already ship in PR 74.
//   node design/moss-art/bench.js [width=1440]
// Reports the draw step (the piece's own maths) and paint() apart: paint() is the same for all.
const A = require("./art.js");
const w = +(process.argv[2] || 1440), h = Math.round(w * 844 / 390), unit = w / 390, day = 20793;
const ink = { ground: [0x18, 0x18, 0x25], mark: [0x30, 0x30, 0x42], accent: [0xa6, 0xe3, 0xa1], info: [0x89, 0xb4, 0xfa], warning: [0xfa, 0xb3, 0x87], error: [0xf3, 0x8b, 0xa8], chroma: 0.35 };
const lo = A.lum(ink.ground), hi = A.lum(ink.mark), step = A.lum(ink.mark.map(c => c + 1)) - hi;
const rows = [];
for (const art of Object.keys(A.ARTS)) for (const v of Object.keys(A.ARTS[art].variants)) {
  let best = 1e9, r;
  for (let k = 0; k < 3; k++) { r = A.render(+art, v, w, h, ink, day + k, unit); best = Math.min(best, r.ms); }
  rows.push({ id: (art === "0" ? "Now " : art) + v, name: A.ARTS[art].name + " / " + A.ARTS[art].variants[v], ms: best, ok: r.ymin >= lo - step && r.ymax <= hi + step });
}
const mist = rows[0].ms, flow = rows[1].ms;
console.log(`${w}×${h}, unit ${unit.toFixed(2)}; draw step, best of 3; Mist = ${mist} ms, Flow = ${flow} ms`);
for (const r of rows) console.log(`${r.id.padEnd(6)} ${r.name.padEnd(34)} ${String(r.ms).padStart(5)} ms  ${(r.ms / mist).toFixed(1).padStart(5)}× Mist  ${(r.ms / flow).toFixed(1).padStart(5)}× Flow  ${r.ok ? "in band" : "OUT OF BAND"}`);
