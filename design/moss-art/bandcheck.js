// Every cut, both modes, every saturation and soften setting the gallery offers, on three dates:
// is each painted pixel's luminance inside the band (one 8-bit step of rounding allowed)?
//   node design/moss-art/bandcheck.js
const A = require("./art.js");
const INK = {
  light: { ground: [0xef, 0xf1, 0xf5], mark: [0xe6, 0xe9, 0xef], accent: [0x29, 0x78, 0x16], info: [0x13, 0x5c, 0xea], warning: [0xaf, 0x48, 0x16], error: [0xce, 0x04, 0x36], chroma: 0.09 },
  dark: { ground: [0x18, 0x18, 0x25], mark: [0x30, 0x30, 0x42], accent: [0xa6, 0xe3, 0xa1], info: [0x89, 0xb4, 0xfa], warning: [0xfa, 0xb3, 0x87], error: [0xf3, 0x8b, 0xa8], chroma: 0.35 },
};
let n = 0, bad = 0, worst = 0;
for (const mode of ["light", "dark"]) {
  const ink = INK[mode], a = A.lum(ink.ground), b = A.lum(ink.mark), lo = Math.min(a, b), hi = Math.max(a, b);
  const step = Math.max(A.lum(ink.ground.map(c => c + 1)) - a, A.lum(ink.mark.map(c => c + 1)) - b);
  for (const art of Object.keys(A.ARTS)) for (const v of Object.keys(A.ARTS[art].variants)) for (const sat of [1, 2, 4]) for (const soften of [0, 18]) for (const day of [20793, 20811, 20999]) {
    const r = A.render(+art, v, 195, 422, ink, day, 0.5, { sat, soften }), over = Math.max(lo - r.ymin, r.ymax - hi) / step;
    n++; worst = Math.max(worst, over);
    if (over > 1) { bad++; console.log(`OUT ${mode} ${art}${v} sat ${sat} soften ${soften} day ${day}: Y ${r.ymin.toFixed(4)}..${r.ymax.toFixed(4)} vs ${lo.toFixed(4)}..${hi.toFixed(4)}`); }
  }
}
console.log(`${n} renders, ${bad} out of band; worst excursion ${worst.toFixed(2)} of one 8-bit step`);
process.exit(bad ? 1 : 0);
