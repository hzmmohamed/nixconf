# Moss backgrounds: generative art around grain (research, 2026-12-06)

Question: what should Moss draw behind the home page next, beyond the six
pieces in the generative-backdrops branch (PR #74: Dusk, Mist, Flow,
Ridgelines, Halftone, Terraces)? The brief was grain in every sense: film
grain, risograph, stipple, dither, noise and mesh gradients, paper, halftone.

Look first, read second: **`design/moss-art/moss-art.html`** draws all sixteen
proposals live, under the real home page, in light and dark, for any date,
with saturation and blur controls. This document is the reasoning and the
sources behind it.

Two notes from the owner arrived while the work was in progress and changed
its shape: *more colour, gradients and colour blobs, more saturation*; and
*blur with grain*. A third named the favourite sheet so far: Silt. Sections 3
and 4 answer the first two; Silt leads the ranking.

## 0. The constraint, in numbers

From `2026-12-06-moss-wallpapers-research.md` §0 and `Backdrop.kt`: every pixel
stays between two paper tones, opaque, no scrim.

| | Ground (t = 0) | Mark (t = 1) | Luminance Y | CIE L\* | What the band is worth |
|---|---|---|---|---|---|
| Light | `#eff1f5` | `#e6e9ef` | 0.879 → 0.813 | 95.1 → 92.3 | under 3 L\*: a whisper. Tone can only suggest |
| Dark | `#181825` | `#303042` | 0.010 → 0.031 | 8.8 → 20.6 | about 12 L\*: plainly visible. Tone can draw |

Hue is added at zero luminance, so it is free as far as contrast goes. What
limits it is the edge of sRGB, and the two modes differ completely there:

- **Light paper can only carry pastels.** At Y ≈ 0.85 the blue channel has
  about 0.087 of headroom and the current `LIGHT_CHROMA` (0.09) uses 0.076 of
  it: blue is already close to the wall. Orange and red have a little more room;
  only yellow and yellow-green stay saturated that high up. Turning saturation
  up on light paper mostly turns up how often the colour has to be held back.
- **Dark paper has room for deep, saturated colour.** At Y ≈ 0.02 a pure blue,
  red or green exists in sRGB. Blue on the ground tone only reaches the wall at
  about seven times `DARK_CHROMA`.
- **Saturated colour looks lighter than its luminance says** (the
  Helmholtz–Kohlrausch effect). The WCAG numbers do not move, but a strongly
  saturated field reads as brighter than grey paper of the same luminance, and
  hue-fixed text (warning orange, error red) loses its colour difference on a
  field of its own hue. Judge high saturation by eye, with the text on.

## 1. Findings

### 1.1 The field, 2024–2026

- **fxhash is gone.** It went bankrupt and closed on 17 August 2026; its 2.7 M
  tokens survive on chain, and the source of all 28,193 generative programs by
  5,532 artists was salvaged into Software Heritage
  ([Baudry, Bezklynska, Monperrus, arXiv 2611.29604](https://arxiv.org/abs/2611.29604);
  [Estorick, Right Click Save, 24 Aug 2026](https://www.rightclicksave.com/article/farewell-to-fxhash-a-heartbreaking-moment-in-the-history-of-digital-art)).
  The long-form, mint-on-demand era that produced most of the "grain" craft
  below is now a closed chapter with an archive, which is a good moment to
  borrow its techniques rather than its look.
- **The leading artists moved towards the physical mark.** Tyler Hobbs's
  series since QQL are plotted and painted (*QQL: Analogs* 2023, *From Noise*
  2025, *Please Respond* 2026 on [his works page](https://www.tylerxhobbs.com/works);
  [Pace on the plotter paintings](https://www.pacegallery.com/exhibitions/tyler-hobbs-qql-analogs/)).
  William Mapan draws daily, annotates each gesture and translates it to code,
  photographs his oil pastels to map how colours mix, and has scanned painted
  textures into digital work
  ([V&A, 23 Nov 2026](https://www.vam.ac.uk/blog/museum-life/curating-abundance-matt-deslaurs-and-william-mapan-part-2);
  [Art Basel, 30 Sep 2025](https://www.artbasel.com/stories/william-mapan-blurring-code-paint-generative-art?lang=en)).
  Matt DesLauriers lays thousands of strokes over a virtual terrain
  (*Meridian*, *Serac*: [Art Blocks](https://www.artblocks.io/artist/matt-deslauriers)).
  The shared lesson: **texture is built from many small imperfect marks, not
  laid over a clean image.**
- **Zach Lieberman is the reference for colour as subject.** His daily
  sketches turned into the *Cone Gradient Study* and *Color Blinds Study*
  series ([Verse](https://verse.works/exhibitions/Lichtrequisit)), shown in
  *Infinite Images* at the Toledo Museum of Art in 2025
  ([artist page](https://infiniteimages.toledomuseum.org/artist/zach-lieberman))
  and at [Heft, *Computational Works*](https://heftgallery.com/exhibition/computational-works-2025).
  Light, gradient and a single geometric idea per image.
- **The older vocabulary still holds:** Anders Hoff's sand splines and
  differential line ([*On Generative Algorithms*](https://inconvergent.net/generative/)),
  Manolo Gamboa Naon's dense colour ([profile](https://www.raster.art/artist/manolo-gamboa-naon/about)),
  Kjetil Golid's open-sourced structures
  ([Artnome interview](https://www.artnome.com/news/2020/10/11/interview-with-generative-artist-kjetil-golid)).

### 1.2 Design trends: grain became a material

- **Grain, dither and mesh gradient are now stock components.**
  [Paper Shaders](https://shaders.paper.design/) ships *grain gradient*,
  *mesh gradient*, *static mesh gradient*, *dithering*, *paper texture*,
  *halftone dots* and *halftone cmyk* as ready shaders. Figma's own shader set
  has Dither (Bayer, blue noise, threshold; blue noise "closest to film
  grain"), Halftone and fractal-noise fills
  ([Figma Learn](https://help.figma.com/hc/en-us/articles/41409034424215)), and
  its Config 2026 recap names "Gradient map, Riso print and Luminance
  particles" as showcase shaders and calls a shader fill "a new material"
  ([Figma, 24 Jun 2026](https://www.figma.com/blog/config-2026-recap/)).
  Apple added `MeshGradient` to SwiftUI in iOS 18
  ([docs](https://developer.apple.com/documentation/swiftui/meshgradient)).
- **Grain that moves pixels, not grain that sits on top.** Ana Tudor's
  [*Grainy Gradients* (13 Jun 2025)](https://frontendmasters.com/blog/grainy-gradients/)
  feeds noise into a displacement map so the gradient's own pixels are
  scattered; the older overlay method
  ([CSS-Tricks](https://css-tricks.com/grainy-gradients/)) shifts the colours.
  That idea, taken literally, is the grain blur in §3.
- **Blue noise over Bayer for anything meant to look like grain.** Free CC0
  blue-noise textures, made with Ulichney's void-and-cluster method, are at
  [Moments in Graphics](https://momentsingraphics.de/BlueNoise.html); the
  popular account of the family is Surma's
  [*Ditherpunk*](https://surma.dev/things/ditherpunk/), and the game that made
  one-bit dither fashionable again is *Return of the Obra Dinn*
  ([Pope on its art](https://blog.playstation.com/2019/10/17/return-of-the-obra-dinn-adventures-in-one-bit-out-tomorrow/)).
  The sketches use a per-cell hash, which is white noise; a 64² blue-noise
  tile as a constant array would make every stipple here more even at no
  run-time cost.

### 1.3 Techniques, and what each gives inside the band

| Technique | Source | What it gives Moss | Used in |
|---|---|---|---|
| Sand splines | [Hoff](https://inconvergent.net/generative/) | form from grain counts alone | 8 Silt |
| Strange attractor density | the Clifford attractor | dust with fine internal structure | 8 Silt |
| Mesh gradient, normalised blobs | [Paper Shaders](https://shaders.paper.design/), SwiftUI | colour at screen scale only | 13 Aura |
| Stochastic blur / jittered sampling | after [Tudor](https://frontendmasters.com/blog/grainy-gradients/) | blur that *is* grain, for the price of one lookup | 16 Afterglow, Soften |
| Watercolour by polygon deformation | [Hobbs 2017](https://www.tylerxhobbs.com/words/a-guide-to-simulating-watercolor-paint-with-generative-art) | colour blobs with a living edge | 14 Wash |
| Closed-form marbling | [Jaffer](https://people.csail.mit.edu/jaffer/Marbling/Mathematics); [Lu, Jaffer et al. 2012](https://people.csail.mit.edu/jaffer/Marbling/) | fluid ink with no simulation | 1 Suminagashi |
| Chladni figures | [Bourke](https://paulbourke.net/geometry/chladni/) | a figure that is literally sand | 2 Chladni |
| Hitomezashi | [Numberphile / MacDonald](https://www.numberphile.com/videos/hitomezashi-stitch-patterns); [Defant & Kravitz](https://arxiv.org/abs/2201.03461) | pattern from the date's own letters | 3 Hitomezashi |
| Riso grain-touch and misregistration | print-shop guides, e.g. [CCS](https://campus.collegeforcreativestudies.edu/imaging-center/2021/06/22/registration-trapping/) | flat colour with a human slip | 4 Overprint |
| Equiluminant colour | [Livingstone](https://www.harvardmagazine.com/2003/07/the-neurobiology-of-art-html) | a picture in the channel text does not use | 5 Equal light |
| Weighted Voronoi growth | [Competition on the Rocks](https://www.ncbi.nlm.nih.gov/pmc/articles/PMC2948004/); [Desbenoit et al. 2004](https://perso.liris.cnrs.fr/egalin/Articles/2004-lichen.pdf) | a picture that grows day by day | 6 Lichen |
| Random-wave fields for Turing patterns | [McCabe 2010](https://archive.bridgesmathart.org/2010/bridges2010-387.html) for the real thing | labyrinths without a simulation | 10 Labyrinth |
| Domain warping | [Quilez](https://iquilezles.org/articles/warp/) | already in Mist; reused for wobble | several |
| Flow fields | [Hobbs 2020](https://www.tylerxhobbs.com/words/flow-fields) | already in Flow | — |

Considered and left out: multi-scale Truchet tiles
([Carlson 2018](https://archive.bridgesmathart.org/2018/bridges2018-39.html):
handsome, but a tiling at 30–60 dp is a second layout under the favourites);
weighted Voronoi stippling
([Secord 2002](https://www.cs.ubc.ca/labs/imager/tr/2002/secord2002b/secord.2002b.pdf):
iterative, and blue-noise thresholding gets most of the look for free);
differential growth and Physarum (hundreds of simulation steps; out of a 1 s
budget in plain Kotlin); real reaction–diffusion (same).

### 1.4 How artists get richness from a near-flat palette

- **Agnes Martin**: hand-ruled pencil lines over pale washes; the picture is in
  the tremor of the line and the faint change of the wash
  ([Pace](https://www.pacegallery.com/artists/agnes-martin/)). → Washi, Creases.
- **Ad Reinhardt's black paintings**: near-equal dark tones that separate into
  hues only on a long look
  ([Whitney](https://whitney.org/exhibitions/america-is-hard-to-see/art?section=16)).
  This is Moss's dark mode exactly: a narrow tone band, hue doing the work.
- **Equal-luminance colour.** Livingstone's reading of Monet's *Impression,
  Sunrise*: the sun "has the same value, or luminance, as the sky", so the
  luminance-driven "Where" system (colour-blind, and the one that reads
  position and edges) cannot place it, and it "may seem to vibrate"
  ([Harvard Magazine, 2003](https://www.harvardmagazine.com/2003/07/the-neurobiology-of-art-html)).
  Moss's painter adds hue at zero luminance: every hue-only mark is such a sun.
- **Paper as the image**: laid and chain lines from the mould
  ([Laid paper](https://en.wikipedia.org/wiki/Laid_paper)), watermarks as
  thinner paper, fibres and inclusions; suminagashi's rings of ink and
  surfactant, moved by blowing or a hair
  ([Paper marbling](https://en.wikipedia.org/wiki/Paper_marbling)).
- **Oklab**, for anyone who wants hue drift that keeps perceived lightness:
  "L, C and h should be perceived as orthogonal"
  ([Ottosson, 2020](https://bottosson.github.io/posts/oklab/)). Moss keeps WCAG
  luminance constant instead, which is the contract text needs; the two differ
  slightly, and that difference is the Helmholtz–Kohlrausch caveat of §0.

### 1.5 What makes a background hard to read on

Scharff, Ahumada and Hill measured reading speed on textured backgrounds:
background RMS contrast correlated at r = −.78, and background energy in the
spatial-frequency bands of **letters** and of **lines of text** at r = −.80
([SPIE 1999](https://laurenscharff.com/research/spie99.html); the authors call
the band result suggestive, not firm). The band of §0 already caps contrast.
The second finding gives a rule for structure:

> **Two scales, nothing between.** Put structure well below a letter's stroke
> (under about 2 dp: it reads as grain) or well above a line of text (over
> about 60 dp: it reads as composition). Avoid 4–30 dp.

Blur with grain is this rule made into a technique: the blur removes the
middle scales, the grain supplies the finest one. The ranking in §5 leans on
it, and it is why Hitomezashi, Labyrinth and Interference rank low however
good they look bare.

## 2. The sketches and how to trust them

`design/moss-art/art.js` is a JS mirror of `Generative.kt`: the same `t`, hue
weights, linear-light mix, zero-luminance hue and grain on `t`. It also ports
Mist, Flow and Terraces as a yardstick. `moss-art.html` draws each canvas at
the pixels it occupies on screen, and prints under each cut whether every
pixel's luminance is in the band (one 8-bit step of rounding allowed), the
share of pixels where colour was held at the edge of sRGB, and the draw time.
`node design/moss-art/bench.js` times every cut at 1440 × 3116.

`node design/moss-art/bandcheck.js` paints all 51 new cuts and the three ports
in both modes, at saturation ×1, ×2 and ×4, with and without the 18 dp soften,
on three dates: 1,944 renders, none out of the band, the worst pixel half of
one 8-bit step past it (rounding to 8 bits; §3.2 is why it cannot be more).

## 3. Changes to the painter these pieces ask for

None of this is implemented; it is what the colour pieces need.

1. **Four hue planes instead of two**, and `error` as a fourth tint. A mesh
   gradient needs at least three hues. Memory: at 1440 × 3116 a `FloatArray`
   plane is 18 MB and the app already holds three; hue is smooth, so store hue
   planes as bytes or at half size.
2. **Gamut-safe chroma: shorten, never clip.** Today a channel that leaves
   0..1 is clamped, which changes the pixel's luminance (slightly, but it is
   the one way out of the band). Instead scale the whole zero-luminance offset
   by the largest factor ≤ 1 that keeps all three channels in range. Luminance
   is then exact at any saturation. Six comparisons a pixel.
3. **A saturation factor per piece** (Aura 3×, Afterglow 2.6×, Silt dyed 2.4×,
   Wash 2.2× of the current chroma), safe because of 2. Possibly a user
   setting: *Colour: quiet · full*.
4. **Grain on colour** as well as on tone (`cgrain`): one more random number a
   pixel scales the hue offset by ±45 %. It is what makes a gradient look
   printed rather than rendered.
5. **Grain blur.** Either read the picture at a jittered point (free when the
   picture is a formula: Afterglow), or, for a finished piece, copy each pixel
   from a random neighbour within a radius (`soften`: one lookup a plane a
   pixel). The radius may vary across the page. The gallery offers it on every
   piece.
6. **A blue-noise tile** for stipple thresholds, in place of the hash.

## 4. Proposals

Sixteen pieces. Each has two to six cuts, labelled as in the gallery (8A, 13C).
Cost is the piece's own drawing at 1440 × 3116 as a multiple of Mist on the
same machine (§6); the shared paint step is extra and equal for all.

### 8 · Silt — only grains

*No line, no fill, no gradient that is not a count of grains.* The owner's
favourite sheet.

- **Technique.** A: veils, after Hoff's sand splines: draw a spline as random
  grains, nudge its control points, repeat 260 times, the nudges growing along
  the line so a strand starts as a thread and ends as smoke. B: a Clifford
  attractor visited a few million times and counted. C: wind ripples, a stipple
  of a warped sine with sharp crests. D–F: the same three, dyed.
- **In the model.** Grains are splatted bilinearly into a density buffer;
  `t = 1 − exp(−k·density)`. The dyed cuts keep a count per hue and write four
  hue planes at 2.4× saturation; D gives each strand its own dye and lets it
  take the next one as it crosses the page, E colours the attractor by speed
  and direction of travel, F runs the dunes through four hues top to bottom.
- **Cost.** A 1.8×, D 3.0×, C 0.8×, F 1.1×; B 3.7× and E 4.8× (about 10 M trig
  steps): a third of the visits with larger grains would do.
- **Behind text.** Veils: thin strands, bare paper between, edges that fade.
  Ripples: even texture near line spacing (the weakest of the three). The
  attractor is a figure and lands where it lands.
- **Day to day.** New strands and dyes; a different attractor from a small
  vetted family of parameters.

### 13 · Aura — the grainy mesh gradient

*A few colour points own the page; soft seams; heavy dust.*

- **Technique.** Six points with Gaussian reach; each pixel's hue weights are
  the normalised, sharpened (power 2.4) weights of the points, so opposite
  hues meet in a narrow seam instead of cancelling to grey across the page.
  Domain-warped first. B pulls the mesh along one current into ribbons; C
  posterises it and dissolves the steps with grain blur.
- **In the model.** Tone low and nearly flat (0.2 ± 0.15). Four hue planes,
  3× saturation, grain 0.5 on tone and 0.45 on colour.
- **Cost.** 1.7× Mist (all fields smooth, every 4 px); C 2.9×.
- **Behind text.** The safest colour piece: nothing between dust and the
  whole screen.
- **Day to day.** The points move and the hues rotate through the palette.

### 16 · Afterglow — blur made of grain

*A hard-edged picture whose pixels trade places with their neighbours.*

- **Technique.** Stochastic blur. A: a sun, a halo and a horizon, read at a
  point jittered by a radius that grows from 1.5 dp at the top to 46 dp at the
  bottom, so the disc is crisp above and dust below. B: colour bars, each
  sharp at one end and gone at the other. C: blobs smeared sideways.
- **In the model.** Shapes go to tone and four hue planes at the jittered
  point; 2.6× saturation.
- **Cost.** A 0.9×, B 0.5× (the blur is free for a formula); C 2.1×.
- **Behind text.** Detail falls away exactly where the favourites start.
- **Day to day.** Sun and horizon move; hues rotate.

### 6 · Lichen — it grows

*Colonies race across the rock and stop where they meet. One ring a day; a new
rock each month.*

- **Technique.** A weighted Voronoi race: arrival time = birth + distance ÷
  rate, the distance bent by three noise fields so fronts scallop. Pixels whose
  arrival time is later than today are bare.
- **In the model.** Tone: a fill per colony; a hairline at each whole day of
  arrival (the growth rings are days); the dark line where two colonies meet,
  from the gap between first and second arrival; a rim at the growing edge; a
  stipple of spores on growth older than five days. Hue per colony, some grey.
- **Cost.** 12× Mist as sketched (46 colonies tested at every second pixel).
  Bin the colonies on a coarse grid, or sample at 4 px, and it falls by about
  that factor. **The one piece that needs engineering first.**
- **Behind text.** Flat fills, hairline rings; plenty of bare paper until late
  in the month.
- **Day to day.** The month seeds it; the day of the month is its age. It is
  the only piece where yesterday's picture is still there. Step the day in the
  gallery to watch. And it is the app's namesake.

### 1 · Suminagashi — floating ink

*Rings bold at the stone, thinning to hairlines, dragged by a few slow strokes.*

- **Technique.** Jaffer's closed-form marbling. A drop of radius r at C must
  conserve area, so a point at distance d moves to √(d² + r²); n equal drops on
  one spot therefore leave ring k between r·√k and r·√(k+1), thinner with
  distance. A tine moves points along its line by z·u^d, d the distance from
  the line. Each map is undone per pixel, last stroke first. B rakes with ten
  tines; C drops on three sites in turn, 46 inverse drops a pixel.
- **In the model.** Tone is the inked part of each ring (duty and strength
  hashed per ring), one pixel soft from the field's gradient; hue drifts from
  the first tint at the stone to the second at the rim.
- **Cost.** A 1.1×, B 2.2×, C 10× (half-size, or fewer drops).
- **Behind text.** Far from the stone, hairlines 2–3 dp apart read as texture.
- **Day to day.** Where the stone falls, how the water was dragged.

### 14 · Wash — watercolour blobs

*Dozens of faint, differently torn layers of one stain.*

- **Technique.** Hobbs's recipe: midpoint displacement with a Gaussian, each
  edge carrying its own softness to its children, then 30–100 layers at about
  4 % opacity, each deformed further and cut by its own mask. The sketch uses
  five rounds for the base, three per layer, 34 layers and a noise mask.
- **In the model.** Each stain adds to one of four hue planes (they mix where
  they overlap); tone rises only in a thin band just inside the edge, where
  pigment gathers. 2.2× saturation.
- **Cost.** 2.2× (three stains) to 3.3× (nine); polygon fill at half size.
- **Behind text.** Calm inside and outside a stain; the torn edge is busy.
- **Day to day.** New stains, hues and overlaps.

### 2 · Chladni — sand on a ringing plate

*Grains gather on the lines that do not move. The date picks the note.*

- **Technique.** cos(nπx)cos(mπy) − cos(mπx)cos(nπy) = 0, with
  n = 2 + (day − 1) mod 6 and m = n + 1 + month mod 4. B mixes in a second mode
  on a plate larger than the screen, which breaks the symmetry.
- **In the model.** One-bit tone in ~1 dp cells, density falling off with the
  pixel distance to the zero line (field ÷ gradient).
- **Cost.** 1.5–1.9×.
- **Behind text.** Soft sandy lines 40–90 dp apart.
- **Day to day.** The same date always rings the same figure.

### 7 · Washi — the sheet itself

*Clouded pulp, kozo fibres, flecks of petal and bark.*

- **Technique.** Fractal cloud; a few hundred wandering strokes; B adds laid
  and chain lines and tonight's real moon as a watermark (thinner paper, so
  nearer the ground tone); C adds seventy flecks.
- **In the model.** Tone: cloud ± 0.15, fibres to 0.75. Flecks write hue.
- **Cost.** 0.6–0.8×; B 1.6×.
- **Behind text.** Very good: hair-thin or page-wide.
- **Day to day.** A new sheet; the moon is the real one.

### 3 · Hitomezashi — the date, stitched

- **Technique.** One bit per row and column: stitch-gap or gap-stitch. Rows
  read "sunday the sixth of december", vowel = start with a stitch. The regions
  are two-colourable; a prefix count gives each cell's colour directly.
- **In the model.** Thread is a 1.1 dp capsule in tone; the two region colours
  are the two hue planes at equal tone (cut B).
- **Cost.** 0.9×. **Behind text.** A 16–26 dp grid: against the rule of §1.5.
- **Day to day.** A different cloth every date, the same cloth on the same date.

### 4 · Overprint — two plates, slipped

- **Technique.** Signed-distance shapes through a random screen, thinner in
  slow streaks; the second plate 2–4.5 dp off and a fraction of a degree
  turned, so each knock-out opens a sliver of paper on one side.
- **In the model.** Plate one and two are the hue planes; tone 0.4 for one
  layer, 0.95 for both. **Cost.** 2.3–2.6×; C 7.6× until its edge noise is a
  field. **Behind text.** Long edges, flat areas; C's bands run with the text.
- **Day to day.** Shapes and the direction of the slip.

### 15 · Bokeh — lights out of focus

- **Technique.** Additive discs with a soft edge and a brighter rim along a
  tilted band. **In the model.** Four hue planes, a little tone, 2.3×
  saturation, heavy grain. **Cost.** 0.1×. **Behind text.** Large discs fine;
  sixty small ones are word-sized. **Day to day.** New lights.

### 5 · Equal light — hue only

- **Technique.** t = 0 everywhere. A: a disc and its broken reflection at the
  noon height of the sun for the date at 30°N. B: stepped rings. C: plateaus.
- **Cost.** 0.4×. **Behind text.** The best possible, by construction.
- **Caveat.** Nearly invisible on light paper at today's chroma.

### 12 · Almanac — the year as a sheet

- **Technique.** A dot a day in twelve rows, radius by hours of daylight,
  inked up to today, today ringed in hue. **Cost.** Almost free.
- **Caveat.** It is information more than art.

### 10 · Labyrinth, 11 · Creases, 9 · Interference

- **Labyrinth.** A sum of 28 random plane waves of one wavelength; its level
  sets are Turing's stripes, and sliding the level turns them to spots. 1.8×.
  Blobs at letter size: busiest piece.
- **Creases.** A folded sheet opened flat: a lean per panel, a bright and a
  shadowed side per fold. Tone only. 1.4×. Barely a picture.
- **Interference.** Two rulings 3–4 % apart beating into wide bands. 0.4×.
  Ideal on paper by §1.5, fragile in practice: it aliases unless drawn at
  exactly the screen's pixels.

## 5. Ranking

By what the owner asked for (grain, then colour and blur), the rule of §1.5,
and cost.

| # | Cut | One line |
|---|---|---|
| 1 | **8A Veils** (+ 8D dyed, 8B attractor) | Grain alone makes the form; the sheet the owner picked |
| 2 | **13A Aura / Mesh** | The grainy mesh gradient; colour with nothing at letter size |
| 3 | **16A Afterglow / Sun into haze** | Blur made of grain, sharp above and dust below |
| 4 | **6A Lichen / Map** | Grows a ring a day; needs a faster search first |
| 5 | **1A Suminagashi / One stone** | Ink rings from closed-form maps; cheap and rich |
| 6 | 14A Wash / Three washes | Colour blobs with a living edge |
| 7 | 2B Chladni / Detuned | Sand figures; the date picks the note |
| 8 | 7C Washi / Petal | The quietest; closest to "paper, not glass" |
| 9 | 3B Hitomezashi / Two fields | The date stitched; grid at the wrong scale |
| 10 | 4C Overprint / Torn bands | Riso bands that run with the text |
| 11 | 15B Bokeh / Close | Cheap colour; least like paper |
| 12 | 5A Equal light / Sun and water | Purest idea; too faint on light paper |
| 13 | 12A Almanac / Dot a day | Never random; more calendar than art |
| 14 | 10B Labyrinth / Spots to maze | Good bare, busy under text |
| 15 | 11A Creases / Letter fold | Safe, and nearly nothing |
| 16 | 9C Interference / Ruled twice | Fragile to scaling |

**First batch:** 8A, 8D, 8B, 13A, 16A, 6A, 1A.

## 6. Cost table

`node design/moss-art/bench.js 1440`, V8 on butternut, draw step only, best of
three. Mist, Flow and Terraces are ports of the shipping pieces.

| Cut | ms | × Mist | | Cut | ms | × Mist |
|---|---|---|---|---|---|---|
| Now: Mist | 174 | 1.0 | | 8E Dyed attractor | 829 | 4.8 |
| Now: Flow | 117 | 0.7 | | 8F Dunes at dusk | 195 | 1.1 |
| Now: Terraces | 106 | 0.6 | | 9A / 9B / 9C | 148 / 150 / 69 | 0.9 / 0.9 / 0.4 |
| 1A / 1B / 1C | 191 / 382 / 1829 | 1.1 / 2.2 / 10.5 | | 10A / 10B / 10C | 285 / 315 / 583 | 1.6 / 1.8 / 3.4 |
| 2A / 2B / 2C | 263 / 332 / 330 | 1.5 / 1.9 / 1.9 | | 11A / 11B / 11C | 244 / 444 / 828 | 1.4 / 2.6 / 4.8 |
| 3A / 3B / 3C | 144 / 157 / 154 | 0.8 / 0.9 / 0.9 | | 12A / 12B / 12C | 7 / 10 / 5 | ~0 |
| 4A / 4B / 4C | 452 / 396 / 1320 | 2.6 / 2.3 / 7.6 | | 13A / 13B / 13C | 298 / 304 / 512 | 1.7 / 1.7 / 2.9 |
| 5A / 5B / 5C | 77 / 61 / 108 | 0.4 / 0.4 / 0.6 | | 14A / 14B / 14C | 383 / 567 / 299 | 2.2 / 3.3 / 1.7 |
| 6A / 6B / 6C | 2150 / 741 / 1376 | 12.4 / 4.3 / 7.9 | | 15A / 15B / 15C | 24 / 21 / 209 | 0.1 / 0.1 / 1.2 |
| 7A / 7B / 7C | 133 / 276 / 109 | 0.8 / 1.6 / 0.6 | | 16A / 16B / 16C | 148 / 79 / 364 | 0.9 / 0.5 / 2.1 |
| 8A / 8B / 8C / 8D | 310 / 647 / 139 / 525 | 1.8 / 3.7 / 0.8 / 3.0 | | | | |

Reading it: a cut at about 2× Mist or less is as safe as what ships. Over 3×
(1C, 4C, 6A–C, 8B, 8E, 10C, 11C, 14B) needs the fix named in its section. The
ratio is the evidence; milliseconds on the phone are not known (§7).

## 7. Not verified

- **Phone timings.** Nothing was run in Kotlin or on the phone. The table is
  desktop V8; only the ratio to Mist is meant to carry over, and even that
  assumes ART treats trig, noise and random memory access as V8 does. Whether
  Mist itself meets the 1 s budget on the phone was taken from the brief.
- **The ports of Mist, Flow and Terraces** use the same maths as the app with
  different random numbers and were not compared pixel-for-pixel with it.
- **The ink-drop formula** (√(d² + r²)) is derived here from conservation of
  area and matches what search summaries say of Lu, Jaffer et al. 2012; the
  page that states it (Jaffer's *Dropping Paint*) was not read. The tine and
  homeomorphism statements were read.
- **Pages that would not load** and are cited from search results only:
  Lieberman's *Daily Sketches in 2025* (403), Hoff's *On Generative Algorithms*
  (403), Surma's *Ditherpunk*, CSS-Tricks *Grainy Gradients*, Scharff &
  Ahumada's 2002 Journal of Vision paper (403; the 1999 paper was read), Pope's
  TIGSource devlog (403). Also cited without being opened: the PLOS ONE lichen
  paper, Desbenoit 2004, Defant & Kravitz, Secord 2002, Apple's `MeshGradient`
  page, the PlayStation post on *Obra Dinn*, the CCS registration guide, the
  Art Blocks, Whitney, Pace, Verse, Heft, Toledo, Raster and Artnome pages.
- **Hobbs's 2024–2026 series** are titles and years from his works page; their
  content was not read. *From Noise* is named here only as a title.
- **Helmholtz–Kohlrausch and hue-on-hue text** (§0) are stated from general
  colour science, not measured on this palette. High saturation needs an eye
  test on the phone, text on.
- **The gallery was checked** in headless Chromium at 390 and 1280 px, light
  and dark, with saturation and soften set by URL; not on a phone, and not in
  Firefox.
- **Moon phase, sun height and day length** use short closed-form
  approximations (mean synodic month; a cosine declination; 30°N assumed).
  Good to a day or a degree, not an ephemeris.
