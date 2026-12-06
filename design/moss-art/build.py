#!/usr/bin/env python3
"""Build design/moss-art/moss-art.html from the ui-mockups template, the paper kit and art.js.

    python3 design/moss-art/build.py . ~/.claude/skills/ui-mockups/template.html

The page is a gallery, so it bends the template in one place (see the Appendix): a view per
piece with its cuts side by side, instead of a view per cut. Numbers and letters still name
every cut (6A, 13C), and Decide takes several ticks per piece.
"""
import html
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
tpl = pathlib.Path(sys.argv[2]).read_text()
kit = (root / "design/_kit/paper.css").read_text()
art_js = (root / "design/moss-art/art.js").read_text()

# ---------- the pieces ----------
# n, name, pitch, cost, recommended cut, tag, why, principles, gives up, not the others, cuts, notes
P = [
    dict(n=13, name="Aura", group="colour", rec="A", tag="Recommended",
         pitch="A grainy mesh gradient: a few colour points own the page, soft seams, heavy dust.",
         cost="1.7× Mist",
         why="Colour only at the scale of the whole screen and at the scale of dust, nothing at the size of a letter.",
         principles=["Figure and ground", "Signal to noise"],
         gives_up="No drawing at all: on a quiet day it is close to Dusk with more hues.",
         others=[("13B Silk", "ribbons give the eye an edge to follow under the favourites."),
                 ("13C Steps", "posterised seams are the loudest of the three behind small hints.")],
         cuts=[("A", "Mesh", "Six colour points, warped, four palette hues."),
               ("B", "Silk", "The same mesh pulled along one current into ribbons."),
               ("C", "Steps", "Posterised into steps, the steps dissolved by grain blur.")],
         notes=[("Technique", "Normalised Gaussian weights around six points (a mesh gradient), the weights raised to a power so opposite hues meet in a narrow seam instead of a wide grey. Domain-warped first. After the grainy mesh gradients of 2024–26 interface design and Zach Lieberman's gradient studies."),
                ("In Moss's model", "Tone stays low and nearly flat. Four hue planes instead of two; saturation 3× the current setting. Grain 0.5 on tone, plus grain on colour."),
                ("Cost", "All fields are smooth and sampled every 4 px: 1.7× Mist. Steps adds the grain blur pass: 2.9×."),
                ("Behind text", "The safest of the colour pieces: nothing between 2 dp and 100 dp."),
                ("Day to day", "The points move, the hues rotate through the palette.")]),
    dict(n=14, name="Wash", group="colour", rec="A", tag="Recommended",
         pitch="Watercolour: dozens of faint, differently torn layers of one blob, pigment pooling at the edge.",
         cost="2.2× Mist",
         why="Three large stains leave most of the paper bare, so the favourites sit on plain ground or inside one calm colour.",
         principles=["One focal point", "Figure and ground"],
         gives_up="The torn edge has detail at letter size where a stain passes behind text.",
         others=[("14B Blooms", "nine small stains put an edge behind almost every line."),
                 ("14C Bleed", "the wide band sits exactly where the favourites are.")],
         cuts=[("A", "Three washes", "Three large stains that mix where they overlap."),
               ("B", "Blooms", "Nine small ones, scattered."),
               ("C", "Bleed", "Two wide bands running across the page.")],
         notes=[("Technique", "Tyler Hobbs's watercolour recipe: deform a polygon by recursive midpoint displacement, then stack 30–100 low-opacity copies, each deformed a little further and cut by its own blotchy mask."),
                ("In Moss's model", "Each stain adds to one hue plane; tone only rises in a thin band just inside the edge. Saturation 2.2×."),
                ("Cost", "Scan-line polygon fill at half size, 34 layers a stain: 2.2× Mist for three stains, 3.3× for nine."),
                ("Behind text", "Good inside and outside a stain; the edge itself is busy for a few dp."),
                ("Day to day", "New stains, new hues, new overlaps.")]),
    dict(n=15, name="Bokeh", group="colour", rec="B", tag="Recommended",
         pitch="Lights out of focus: flat discs of colour with a brighter rim, adding where they overlap.",
         cost="0.1× Mist",
         why="A few large discs read as light, not as objects, and their edges are long gentle arcs.",
         principles=["Figure and ground"],
         gives_up="It is the most photographic piece: least like paper.",
         others=[("15A Far lights", "sixty small discs are close to the size of a word."),
                 ("15C Rain", "the smear costs the discs their clean rim.")],
         cuts=[("A", "Far lights", "Sixty small discs along a band."),
               ("B", "Close", "Eleven large ones."),
               ("C", "Rain", "Stretched and smeared downwards.")],
         notes=[("Technique", "Additive discs with a soft edge and a slightly brighter rim, placed along a tilted band; heavy grain on tone and on colour."),
                ("In Moss's model", "Each disc adds to one of four hue planes and a little to tone; the rim adds a little more tone. Saturation 2.3×."),
                ("Cost", "Only the discs' own pixels are touched: 0.1× Mist. Rain adds the blur pass: 1.2×."),
                ("Behind text", "Large discs: fine. Small discs: word-sized blobs behind words."),
                ("Day to day", "Different lights; the band tilts.")]),
    dict(n=16, name="Afterglow", group="colour", rec="A", tag="Recommended",
         pitch="Blur made of grain: a hard-edged picture whose pixels trade places with random neighbours.",
         cost="0.9× Mist",
         why="The sun is crisp where the page is empty and has dissolved into dust by the time it reaches the favourites.",
         principles=["Progressive disclosure", "Figure and ground"],
         gives_up="A sun over a horizon is the most familiar picture here.",
         others=[("16B Bars", "strong vertical edges cross every line of text."),
                 ("16C Long exposure", "sparse; on many days it is nearly empty.")],
         cuts=[("A", "Sun into haze", "Sharp at the top, dust at the bottom."),
               ("B", "Bars", "Colour bars, each sharp at one end and gone at the other."),
               ("C", "Long exposure", "Blobs dragged sideways.")],
         notes=[("Technique", "Stochastic blur: every pixel copies a random neighbour within a radius, and the radius grows down the page. One lookup a pixel, no convolution. Related to Ana Tudor's displacement-map grain for CSS gradients, where grain moves the gradient's pixels instead of sitting on top."),
                ("In Moss's model", "Draw hard shapes into tone and four hue planes, then swap pixels. Saturation 2.6×."),
                ("Cost", "The blur costs nothing when the picture is a formula: read it at a jittered point instead of the pixel's own. 0.5–0.9× Mist. As a pass over a finished piece (Soften, and 16C) it is one random lookup a pixel in each plane, about 1–2× Mist more."),
                ("Behind text", "Good: detail falls away exactly where text starts."),
                ("Day to day", "The sun's place and the horizon move; hues rotate.")]),
    dict(n=1, name="Suminagashi", group="structure", rec="A", tag="Recommended",
         pitch="Floating-ink rings, bold at the stone and thinning to hairlines, then dragged by a few slow strokes.",
         cost="1.1× Mist",
         why="One centre, and the rings get finer the further they are from it, so most of the page is near-even texture.",
         principles=["One focal point", "Continuity"],
         gives_up="Bold bands near the stone, if the stone lands under the favourites.",
         others=[("1B Raked", "chevrons across the whole page: no quiet area."),
                 ("1C Three stones", "the most beautiful, and seven times the cost as sketched.")],
         cuts=[("A", "One stone", "Equal drops on one spot; two slow drags."),
               ("B", "Raked", "The same rings combed up and down."),
               ("C", "Three stones", "Drops land in turn on three spots and shoulder each other aside.")],
         notes=[("Technique", "The closed-form marbling maps of Lu, Jaffer and others (2012): a drop pushes everything outward by an area-preserving formula, a tine drags the sheet past a line with exponential falloff. Each is undone per pixel, last stroke first. n equal drops on one spot leave ring k between r·√k and r·√(k+1), which is why the rings thin with distance."),
                ("In Moss's model", "Tone is the inked part of each ring, one pixel soft; hue drifts from the first tint at the stone to the second at the rim."),
                ("Cost", "1A is one smooth field every 3 px: 1.1× Mist. 1B, with its ten tines, 2.2×. 1C runs 46 inverse drops at every pixel: 10× Mist as sketched, so it needs half-size rendering or fewer drops before it ships."),
                ("Behind text", "Hairlines 2–3 dp apart far from the stone read as texture; the first few bands are bold."),
                ("Day to day", "Where the stone drops, how the water was dragged, which rings took ink.")]),
    dict(n=2, name="Chladni", group="structure", rec="B", tag="Recommended",
         pitch="Sand on a ringing plate: grains gather on the lines that do not move. Today's date picks the note.",
         cost="1.9× Mist",
         why="The figure is drawn in grain, so its lines have no hard edge; detuning breaks the symmetry that pulls the eye.",
         principles=["Figure and ground"],
         gives_up="Less obviously the day's own figure than 2A.",
         others=[("2A Today's mode", "a centred, symmetric figure competes with the text as a second layout."),
                 ("2C Nodal line", "drawn lines are sharper than sand and closer to the old Contours.")],
         cuts=[("A", "Today's mode", "One pure mode from the day and month, plate centred."),
               ("B", "Detuned", "Two modes mixed on a plate larger than the screen."),
               ("C", "Nodal line", "The line itself, with sand as a halo.")],
         notes=[("Technique", "Chladni's plate, cos(nπx)cos(mπy) − cos(mπx)cos(nπy) = 0 (as given by Paul Bourke). Sand is a stipple whose density falls off with the distance to that zero line."),
                ("In Moss's model", "Tone is one-bit: a grain or no grain, in cells of about 1 dp. First hue on the sand, second faintly on the regions that swing one way."),
                ("Cost", "One smooth field every 2 px and a hash a pixel: 1.5–1.9× Mist."),
                ("Behind text", "Soft sandy lines 40–90 dp apart; a line will cross the favourites somewhere."),
                ("Day to day", "n = 2 + (day − 1) mod 6, m = n + 1 + month mod 4: the same date always rings the same note.")]),
    dict(n=3, name="Hitomezashi", group="structure", rec="B", tag="Recommended",
         pitch="One-stitch sashiko: every grid line is a running stitch, switched on or off by the letters of today's date.",
         cost="0.9× Mist",
         why="The fields are filled with hue at equal tone, so the pattern is seen in colour and barely in light.",
         principles=["Figure and ground", "Consistency"],
         gives_up="A regular 20 dp grid is the nearest of all pieces to the size of a line of text.",
         others=[("3A Indigo", "stitches alone are fine lines at letter scale across the whole page."),
                 ("3C Unravelling", "large blocks with a tone step: the loudest.")],
         cuts=[("A", "Indigo", "Stitches only, pale thread on blue cloth."),
               ("B", "Two fields", "The enclosed regions filled with two hues."),
               ("C", "Unravelling", "Today's date at the top, chance creeping in below.")],
         notes=[("Technique", "Hitomezashi as Ayliean MacDonald showed it on Numberphile: each row and column gets one bit, a stitch then a gap or a gap then a stitch. The regions are two-colourable (Defant and Kravitz, 2024), and a prefix count gives a cell's colour directly."),
                ("In Moss's model", "Tone is the thread (a 1.1 dp capsule, distance computed per pixel). The two hue planes are the two region colours."),
                ("Cost", "Per pixel, no loops: 0.8–0.9× Mist."),
                ("Behind text", "Honest risk: structure at 16–26 dp. The hue-filled cut keeps the tone flat."),
                ("Day to day", "Rows read “sunday the sixth of december”, a vowel starts with a stitch. Columns are the day's random bits.")]),
    dict(n=4, name="Overprint", group="structure", rec="C", tag="Recommended",
         pitch="Two risograph plates, flat shapes, the second a few dp off register.",
         cost="2.3–7.6× Mist",
         why="Horizontal bands run with the lines of text, so no edge crosses a word.",
         principles=["Continuity", "Common region"],
         gives_up="A favourite can sit half on a band and half off.",
         others=[("4A Sun in a field", "good, but 5A and 16A already have a sun."),
                 ("4B Arches", "the module grid draws a second layout under the real one.")],
         cuts=[("A", "Sun in a field", "A disc knocked out of a field, and slipped."),
               ("B", "Arches", "Large quarter and half discs on a grid."),
               ("C", "Torn bands", "Strips with deckled edges, overlapping by design.")],
         notes=[("Technique", "Each plate is a signed-distance shape printed through a random screen (the Riso's Grain Touch), thinner where the drum ran dry. The second plate is shifted 2–4.5 dp and turned a fraction of a degree, so every knock-out shows a sliver of bare paper on one side and a doubled sliver on the other."),
                ("In Moss's model", "Plate one is the first hue plane, plate two the second; tone is 0.4 for one layer of ink and 0.95 where both land."),
                ("Cost", "4A and 4B about 2.5× Mist. 4C calls noise six times a pixel as sketched (7.6×): sample the edge wobble as a field first and it joins the others."),
                ("Behind text", "Large flat areas; edges are long and few."),
                ("Day to day", "Shapes, which plate goes first, and which way the paper slipped.")]),
    dict(n=5, name="Equal light", group="structure", rec="A", tag="Recommended",
         pitch="Nothing but hue: the tone never leaves the ground, so text has no luminance structure under it at all.",
         cost="0.4× Mist",
         why="Reading runs on luminance; a picture made only of hue sits in a channel the letters are not using.",
         principles=["Figure and ground", "Signal to noise"],
         gives_up="On light paper at today's saturation it is almost invisible: try Saturation ×4.",
         others=[("5B Halo", "the rings centre on one point, which then wants to be the middle of the screen."),
                 ("5C Drift", "close to Mist without the tone.")],
         cuts=[("A", "Sun and water", "A disc and its broken reflection, at noon height for the date."),
               ("B", "Halo", "Stepped rings of hue, widening outward."),
               ("C", "Drift", "Plateaus of two hues, no tone.")],
         notes=[("Technique", "Margaret Livingstone's reading of Monet's Impression, Sunrise: the sun has the same luminance as the sky, so the colour-blind “where” system cannot place it and it seems to hover."),
                ("In Moss's model", "t = 0 everywhere; only the hue planes are written. It is the paint step's guarantee used as the subject."),
                ("Cost", "The cheapest drawn piece: 0.4–0.6× Mist."),
                ("Behind text", "By construction the best: contrast is the same on every pixel."),
                ("Day to day", "The sun stands at its noon height for the day of the year at 30°N: low in December, high in June.")]),
    dict(n=6, name="Lichen", group="structure", rec="A", tag="Recommended",
         pitch="Colonies race across the rock and stop where they meet. They grow one ring a day and start over each month.",
         cost="needs work: 12× Mist",
         why="Yesterday's picture is still there, one ring larger: the only piece you can watch, and it is the app's namesake.",
         principles=["Recognition over recall", "Continuity"],
         gives_up="The first days of a month are nearly bare, and it needs a faster nearest-colony search.",
         others=[("6B Rosettes", "nine big colonies cover the page by the 20th."),
                 ("6C From the edge", "keeps the top clear, but looks unfinished most of the month.")],
         cuts=[("A", "Map", "Forty-six small colonies: a map of little countries by month's end."),
               ("B", "Rosettes", "Nine large ones."),
               ("C", "From the edge", "Creeping in from the bottom and the end edge.")],
         notes=[("Technique", "A weighted Voronoi race: each pixel goes to the colony that arrives first, arrival = birth + distance ÷ rate, the distance bent by noise so fronts scallop. The mosaic is the one in “Competition on the Rocks” (PLOS ONE, 2010)."),
                ("In Moss's model", "Tone: a fill per colony, a hairline at each whole day of arrival (growth rings), the dark line where two colonies meet, a rim at the growing edge, a stipple of spores on old growth. Hue per colony."),
                ("Cost", "The sketch tests every colony at every second pixel: 12× Mist for the Map, 4× for Rosettes. With colonies binned on a grid, or the fields at 4 px, it comes down by about the same factor. This is the piece that most needs engineering before it ships."),
                ("Behind text", "Rings and borders are fine lines; fills are flat. Mid-month there is plenty of bare paper."),
                ("Day to day", "The month is the seed, the day of the month is the age. Step the day forward in this page to watch it.")]),
    dict(n=7, name="Washi", group="structure", rec="C", tag="Recommended",
         pitch="The sheet itself: clouded pulp, long kozo fibres, flecks of petal and bark.",
         cost="0.6× Mist",
         why="Closest to the app's own rule, paper not glass: it is still a blank page, with a few flecks of colour.",
         principles=["Consistency", "Signal to noise"],
         gives_up="The least like a picture; some days you will not notice it.",
         others=[("7A Kozo", "fibres alone are hair-thin lines everywhere."),
                 ("7B Moon watermark", "lovely, but the moon wants the middle of the screen.")],
         cuts=[("A", "Kozo", "Fibres and cloud only."),
               ("B", "Moon watermark", "Laid and chain lines, and tonight's moon as a watermark."),
               ("C", "Petal", "Fewer fibres, seventy flecks of two hues.")],
         notes=[("Technique", "Fractal cloud for the formation of the sheet; fibres as wandering strokes; the laid cut adds the mould's fine laid lines and wide chain lines and a watermark, which is thinner paper and so nearer the ground tone."),
                ("In Moss's model", "Tone: cloud ± 0.15, fibres up to 0.75. Flecks write the two hue planes; bark specks are tone only."),
                ("Cost", "A few hundred antialiased strokes and a field: 0.6–0.8× Mist (the watermark cut 1.6×)."),
                ("Behind text", "Very good: everything is either hair-thin or page-wide."),
                ("Day to day", "A new sheet daily. The watermark shows the real phase of the moon.")]),
    dict(n=8, name="Silt", group="grain", rec="A", tag="Recommended",
         pitch="Only grains: no line, no fill, no gradient that is not a count of grains. Your favourite sheet so far.",
         cost="0.8–4.8× Mist",
         why="Five thin strands with wide bare paper between them; each fans into dust instead of ending in an edge.",
         principles=["Figure and ground", "Signal to noise"],
         gives_up="A strand can underline a favourite by accident.",
         others=[("8B, 8E Attractor", "one dense figure mid-screen, different in kind every day: ship it as the wild card."),
                 ("8C, 8F Ripples", "even texture over the whole page, close to line spacing."),
                 ("8D Dyed veils", "nothing wrong: tick it with 8A if you want the colour.")],
         cuts=[("A", "Veils", "Splines redrawn hundreds of times as scattered grains."),
               ("B", "Attractor", "Millions of visits to a strange attractor, counted."),
               ("C", "Ripples", "Wind-combed sand from above."),
               ("D", "Dyed veils", "Each strand in its own dye, taking the next one as it crosses."),
               ("E", "Dyed attractor", "Coloured by how fast and which way the point moved."),
               ("F", "Dunes at dusk", "Ripples passing through four hues down the page.")],
         notes=[("Technique", "Veils follow Anders Hoff's sand splines: draw a spline as random grains, nudge its control points a little, repeat, and let the nudges grow along the line. The attractor is Clifford's (x′ = sin(a·y) + c·cos(a·x), y′ = sin(b·x) + d·cos(b·y)); ripples are a stipple of a warped sine."),
                ("In Moss's model", "Grains are splatted into a density buffer; tone = 1 − exp(−density). No antialiasing: it is all grain. The dyed cuts keep a second count per hue and use four hue planes at 2.4× saturation."),
                ("Cost", "Veils 1.8× Mist, dyed 3.0×. Ripples 0.8×, dyed 1.1×. The attractor is the heaviest: 3.7× (10 million trig steps at phone size), dyed 4.8×; a third of the visits with larger grains would do."),
                ("Behind text", "Veils and ripples good; the attractor is a figure and sits where it likes."),
                ("Day to day", "New strands; a different attractor from a small vetted family; new dyes.")]),
    dict(n=9, name="Interference", group="structure", rec="C", tag="If any",
         pitch="Two rulings a little out of step: the slow bands between them are the picture.",
         cost="0.4× Mist",
         why="The lines are finer than a stroke of text and the bands are wider than a paragraph.",
         principles=["Signal to noise"],
         gives_up="Fine rulings alias when the bitmap is scaled; it must be drawn at exactly the screen's pixels.",
         others=[("9A Ring sets", "two bullseyes on the page."),
                 ("9B Ripple tank", "a bold chequered figure at about the size of a favourite.")],
         cuts=[("A", "Ring sets", "Two families of fine rings."),
               ("B", "Ripple tank", "The summed waves cut into bands."),
               ("C", "Ruled twice", "Two sheets of ruled paper, one bowed.")],
         notes=[("Technique", "Moiré: two gratings with periods 4 % apart beat with a period 25 times longer. The ripple tank sums two point sources instead and draws the result."),
                ("In Moss's model", "Each grating is one hue plane; tone is the stronger of the two and a little more where they cross."),
                ("Cost", "Per pixel, no fields: 0.4–0.9× Mist."),
                ("Behind text", "In principle ideal (very fine and very coarse, nothing between); in practice fragile. Lowest in my ranking."),
                ("Day to day", "The bow of the second sheet, and so every band.")]),
    dict(n=10, name="Labyrinth", group="structure", rec="B", tag="If any",
         pitch="Turing's spots and stripes, from a sum of random waves instead of a slow simulation.",
         cost="1.8× Mist",
         why="Sparse spots where the hints sit, a maze in the empty middle, calm again under the favourites.",
         principles=["Progressive disclosure"],
         gives_up="Blobs 15 dp wide are the size of letters; this is the busiest piece.",
         others=[("10A Coral", "an even maze over the whole page."),
                 ("10C Whorl", "fine ridges everywhere, close to the existing Flow.")],
         cuts=[("A", "Coral", "An even maze, two hues, a hairline between."),
               ("B", "Spots to maze", "The threshold slides down the page."),
               ("C", "Whorl", "Ridges as hairlines, bending together.")],
         notes=[("Technique", "A sum of 28 plane waves of one wavelength and random direction is a band-limited random field; its level sets are the labyrinths a reaction–diffusion run settles into. Sliding the level turns stripes into spots (Turing 1952; Jonathan McCabe's multi-scale patterns are the richer, slower relative)."),
                ("In Moss's model", "The field is sampled every 3 px; tone and hue come from its level, one pixel soft at the edge."),
                ("Cost", "28 cosines a sample: 1.6–1.8× Mist; the whorl, sampled finer, 3.4×."),
                ("Behind text", "The weakest here: structure at 15–20 dp."),
                ("Day to day", "A new field; the maze never repeats.")]),
    dict(n=11, name="Creases", group="structure", rec="A", tag="If any",
         pitch="A sheet that was folded and opened flat again: tone only from relief, like a blind deboss.",
         cost="1.4× Mist",
         why="Three folds and six flat panels: the quietest structured piece, and the favourites sit inside one panel.",
         principles=["Common region"],
         gives_up="Barely a picture; no hue at all.",
         others=[("11B Map fold", "fifteen panels: a grid again."),
                 ("11C Crumpled", "facets everywhere, and 4.4× Mist as sketched.")],
         cuts=[("A", "Letter fold", "In three, then once down the middle."),
               ("B", "Map fold", "An accordion, folded again."),
               ("C", "Crumpled", "Facets around random points.")],
         notes=[("Technique", "Each panel leans its own way to the light (a small constant in tone); each fold has a bright side and a shadowed side that fade over 5 dp, and a hairline at the crease."),
                ("In Moss's model", "Tone only, around the middle of the band so there is room for both highlight and shadow."),
                ("Cost", "Per pixel over a handful of folds: 1.4× Mist, the map fold 2.6×. Crumpled searches 34 facets a pixel: 4.8×."),
                ("Behind text", "Very good: long straight edges, flat panels."),
                ("Day to day", "The folds are never quite square, and never the same.")]),
    dict(n=12, name="Almanac", group="structure", rec="A", tag="If any",
         pitch="The year as a printed sheet: one mark a day, sized by that day's hours of light, inked up to today.",
         cost="almost free",
         why="Twelve even rows of dots are a ruled page; today's dot is the only colour.",
         principles=["Visibility of system status"],
         gives_up="It is information, not art: it shows the date the clock already shows.",
         others=[("12B Year ring", "a sunburst in the middle of the screen."),
                 ("12C Tally", "seven columns of strokes read as text.")],
         cuts=[("A", "Dot a day", "Twelve rows; dots swell towards midsummer."),
               ("B", "Year ring", "Strokes round a twelve-turn spiral."),
               ("C", "Tally", "A row a week, a stroke a day, nothing yet for days to come.")],
         notes=[("Technique", "A halftone whose picture is the year: dot radius follows the length of the day at 30°N. Past days are inked, today has a ring of hue, the days to come are pinpricks."),
                ("In Moss's model", "365 antialiased dots into tone; today's ring into the first hue plane."),
                ("Cost", "A few milliseconds."),
                ("Behind text", "Dots 11 dp apart run under the favourites; faint, but regular."),
                ("Day to day", "One more dot. It is the only piece that is never random.")]),
]
ORDER = [8, 13, 16, 6, 1, 14, 2, 7, 3, 4, 15, 5, 12, 10, 11, 9]  # my ranking, best first
BY_N = {p["n"]: p for p in P}
FIRST_BATCH = [(8, "A"), (8, "D"), (8, "B"), (13, "A"), (16, "A"), (6, "A"), (1, "A")]

# ---------- the Moss home page that sits on top (design/moss, decisions 1D and 2B) ----------
SYS = '<div class="sys-bar"><span>09:41</span><span>5G · 78%</span></div>'
PILL = '<div class="sys-pill"></div>'
FAVS = ["Termux", "Grove", "WhatsApp", "YouTube", "Maps", "KeePassDX"]
HINTS = ['<span class="hint">2.4G today</span>', '<span class="hint warn"><b>butternut</b> relay</span>',
         '<span class="hint warn">T3 <b>3</b> working · <b>1</b> waiting</span>',
         '<span class="hint err"><b>butternut</b> on battery 64%</span>']
HOME = (SYS + '<div style="position:relative"><div style="position:absolute;left:24px;top:16px">'
        '<div class="t-headline">09:41</div><div class="t-body-m muted">Sun 6 Dec</div></div>'
        '<div style="display:flex;flex-direction:column;align-items:flex-end;gap:4px;padding:16px 24px 0">' + "".join(HINTS) + "</div></div>"
        '<div style="flex:1"></div><div style="padding:0 24px">' + "".join(f'<span class="fav">{n}</span>' for n in FAVS) + "</div>"
        '<div style="height:24px"></div><div style="padding:0 16px 40px"><div class="prompt">Type an app, host or command</div></div>')


def frame(n, v, key=False, text=True, cls=""):
    k = " data-key" if key else ""
    body = f'<div class="scr">{HOME}</div>{PILL}' if text else ""
    return (f'<div class="rv-frame {cls}" data-w="390" data-h="844"{k}><div class="app">'
            f'<canvas class="art" data-art="{n}" data-v="{v}"></canvas>{body}</div></div>')


def decide_card(p):
    n, rec = p["n"], p["rec"]
    opts = ""
    for letter, name, _ in p["cuts"]:
        is_rec = letter == rec
        first = (n, letter) in FIRST_BATCH
        tag = f'<span class="rv-tag">{"First batch" if first else p["tag"] if p["tag"] != "Recommended" else "Best cut"}</span>' if is_rec or first else ""
        opts += (f'<label{" class=\"rec\"" if is_rec or first else ""}><input type="checkbox" name="q{n}" value="{letter}">'
                 f'<span><b>{n}{letter}</b> {name}</span>{tag}</label>')
    pr = "".join(f'<span class="rv-principle">{x}</span>' for x in p["principles"])
    others = "".join(f"<li><b>Not {a}:</b> {b}</li>" for a, b in p["others"])
    return (f'<article class="rv-q" data-q="{n}" data-status="open">'
            f'{frame(n, rec, text=False, cls="art-peek")}'
            f'<h3><b>{n}</b>{p["name"]}: which cuts ship? <a href="#{n}">look</a></h3>'
            f'<div class="rv-opts">{opts}</div>'
            f'<p class="rv-why" data-why><b>Why {n}{rec}:</b> {p["why"]} {pr}</p>'
            f'<details><summary>What {n}{rec} gives up, and why not the others</summary><ul class="rv-notes">'
            f'<li><b>{n}{rec} gives up:</b> {p["gives_up"]}</li>{others}</ul></details></article>')


def view(p):
    n = p["n"]
    cells = ""
    for letter, name, idea in p["cuts"]:
        is_rec = letter == p["rec"]
        star = ' <span class="rv-tag">★</span>' if is_rec else ""
        cells += (f'<figure class="art-cell">{frame(n, letter, key=is_rec)}'
                  f'<figcaption><b>{n}{letter}</b> {name}{star}<br><small>{idea}</small><span class="art-meta"></span></figcaption></figure>')
    notes = "".join(f"<li><b>{a}:</b> {b}</li>" for a, b in p["notes"])
    return (f'<section class="rv-view" id="{n}" data-decision="wall">'
            f'<p class="rv-lede"><b>{n} {p["name"]}</b> · {p["pitch"]} · {p["cost"]}</p>'
            f'<div class="art-grid">{cells}</div>'
            f'<details><summary>How it is made, what it costs, how it reads</summary><ul class="rv-notes">{notes}</ul></details></section>')


# ---------- Compare matrix: one row a piece ----------
M = {  # behind text, colour, changes with the day, cost  (cls, text)
    13: (("best", "Nothing at letter size"), ("best", "Four hues, 3× saturation"), ("", "New mesh daily"), ("", "1.7× Mist")),
    16: (("best", "Dissolves where text starts"), ("best", "Four hues, 2.6×"), ("", "Sun and horizon move"), ("best", "0.9× Mist")),
    6: (("", "Fine rings, flat fills"), ("", "Two hues, some grey"), ("best", "Grows a ring a day"), ("worst", "12× Mist: needs work")),
    1: (("", "Bold only near the stone"), ("", "Two hues, drifting"), ("", "New stone, new drag"), ("", "1.1× Mist")),
    14: (("", "Busy only at stain edges"), ("best", "Four hues, 2.2×"), ("", "New stains daily"), ("", "2.2× Mist")),
    2: (("", "Soft lines 40–90 dp apart"), ("", "Two hues"), ("best", "The date picks the note"), ("", "1.9× Mist")),
    7: (("best", "Hair-thin or page-wide"), ("", "Flecks of two hues"), ("", "New sheet; real moon"), ("best", "0.6× Mist")),
    3: (("worst", "Grid at line-of-text size"), ("", "Two hues, flat tone"), ("best", "Stitched from the date"), ("best", "0.9× Mist")),
    4: (("", "Long edges, flat areas"), ("", "Two hues overprinted"), ("", "Shapes and slip change"), ("worst", "7.6× Mist as sketched")),
    15: (("", "Large discs fine, small not"), ("best", "Four hues, 2.3×"), ("", "New lights daily"), ("best", "0.1× Mist")),
    5: (("best", "Zero tone under text"), ("", "Hue only; faint on light"), ("best", "Sun at the season's height"), ("best", "0.4× Mist")),
    8: (("", "Strands with bare paper"), ("best", "One hue, or four dyed"), ("", "New strands daily"), ("", "1.8× Mist (veils)")),
    12: (("", "Faint dots every 11 dp"), ("worst", "One coloured dot"), ("best", "One more dot"), ("best", "Almost free")),
    10: (("worst", "Blobs at letter size"), ("", "Two hues"), ("", "New maze daily"), ("", "1.8× Mist")),
    11: (("best", "Three folds, flat panels"), ("worst", "None"), ("", "Folds shift"), ("", "1.4× Mist")),
    9: (("worst", "Aliases unless pixel-exact"), ("", "Two hues"), ("", "Bands shift"), ("best", "0.4× Mist")),
}
rows = ""
for n in ORDER:
    p = BY_N[n]
    cells = "".join(f'<td{" class=\"" + c + "\"" if c else ""}>{t}</td>' for c, t in M[n])
    rows += f'<tr><th><a href="#{n}">{n}{p["rec"]} {p["name"]}</a></th>{cells}</tr>'
matrix = ('<div class="rv-scroll"><table class="rv-matrix"><thead><tr><th>Best cut, my order</th><th>Behind text</th><th>Colour</th>'
          f'<th>Changes with the day</th><th>Draw cost</th></tr></thead><tbody>{rows}</tbody></table></div>')

# ---------- page ----------
head, rest = tpl.split("<body>", 1)
head = head.replace("FEATURE — design review, round 1", "Moss backgrounds — sixteen studies, round 1")
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
GALLERY_CSS = """
/* gallery: the frames hold a live canvas under the real home page */
.rv-frame[data-w="390"] { max-width: 390px; }
.rv-view { scroll-margin-top: 160px; }
.rv-frame .app .scr { background: none; }
canvas.art { position: absolute; inset: 0; width: 100%; height: 100%; display: block; }
body.notext .rv-frame .scr, body.notext .rv-frame .sys-pill { visibility: hidden; }
.art-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(230px, 1fr)); gap: 12px; align-items: start; }
.art-cell { margin: 0; }
.art-cell figcaption { font-size: 13px; padding: 6px 2px; }
.art-cell small { color: var(--rv-dim); }
.art-meta { display: block; color: var(--rv-dim); font: 12px ui-monospace, monospace; min-height: 16px; }
.art-meta.bad { color: var(--rv-warn); }
.art-peek { float: inline-end; width: 92px; margin: 0 0 6px 12px; }
.rv-q h3 a { font-weight: 400; font-size: 13px; margin-inline-start: 6px; color: var(--rv-mark); }
.rv-q::after { content: ""; display: block; clear: both; }
.art-ctl { display: flex; gap: 10px; align-items: center; overflow-x: auto; padding: 6px 0 8px; font-size: 13px; color: var(--rv-dim); white-space: nowrap; }
.art-ctl .seg { display: inline-flex; border: 1px solid var(--rv-line); border-radius: 8px; overflow: hidden; flex: none; }
.art-ctl button { font: inherit; padding: 6px 10px; border: 0; background: none; color: var(--rv-dim); cursor: pointer; min-height: 32px; }
.art-ctl button[aria-pressed="true"] { background: var(--rv-ink); color: var(--rv-bg); }
.art-ctl output { color: var(--rv-ink); min-width: 118px; text-align: center; flex: none; }
.art-batch { background: var(--rv-mark-bg); border: 1px solid var(--rv-line); border-radius: 10px; padding: 10px 14px; margin-bottom: 12px; }
"""
head = head.replace("/* review:end */", GALLERY_CSS + "/* review:end */")
tpl_script = re.search(r"<script>[\s\S]*</script>", rest).group(0)
old_compose = re.search(r"    const parts = \$\(\"\.rv-q\"\)\.map\(q => \{[\s\S]*?\}\)\.filter\(Boolean\);", tpl_script).group(0)
tpl_script = tpl_script.replace(old_compose, '    const parts = $(".rv-q input:checked").map(c => c.closest(".rv-q").dataset.q + c.value); // several cuts a piece')
tpl_script = tpl_script.replace('if (parts.length) out.textContent = parts.join(" ");', 'out.textContent = parts.length ? parts.join(" ") : "Tick the cuts to ship, then paste this in the chat";')

nav = '<a href="#decide">Decide</a><a href="#compare">Compare</a><a href="#Now">Now</a>'
for n in ORDER:
    nav += f'<a href="#{n}"{" class=\"rec\"" if any(a == n for a, _ in FIRST_BATCH) else ""}>{n} {BY_N[n]["name"]}</a>'
nav += '<a href="#appendix">Appendix</a>'

CTL = """
  <div class="art-ctl" id="art-ctl">
    <span class="seg" data-set="mode"><button data-v="light">Light</button><button data-v="dark">Dark</button></span>
    <span class="seg"><button data-day="-1" aria-label="Previous day">◀</button><button data-day="0">Today</button><button data-day="1" aria-label="Next day">▶</button><button data-day="r">Reseed</button></span>
    <output id="art-day"></output>
    <span>Saturation</span><span class="seg" data-set="sat"><button data-v="1">×1</button><button data-v="2">×2</button><button data-v="4">×4</button></span>
    <span>Soften</span><span class="seg" data-set="soften"><button data-v="0">off</button><button data-v="6">6 dp</button><button data-v="18">18 dp</button></span>
    <span class="seg" data-set="text"><button data-v="1">Text</button><button data-v="0">No text</button></span>
  </div>"""

batch = " ".join(f"{n}{v}" for n, v in FIRST_BATCH)
decide = (
    '<section class="rv-view" id="decide">'
    '<p class="rv-lede">Sixteen new backgrounds for Moss, three cuts each, all drawn live inside the paper band. '
    'Tick what should ship. Silt first (the sheet you liked most), then colour and blur (your notes), then the rest.</p>'
    f'<div class="art-batch"><b>My first batch:</b> {batch}. Silt three ways, the mesh gradient, the grain blur, '
    'the lichen that grows, the ink rings. <button id="art-pick">Tick these</button></div>'
    '<h2>Grain only</h2>' + "".join(decide_card(p) for p in P if p["group"] == "grain") +
    '<h2>Colour, gradient and blur</h2>' + "".join(decide_card(p) for p in P if p["group"] == "colour")
    + '<h2>Structure and grain</h2>' + "".join(decide_card(p) for p in P if p["group"] == "structure")
    + '<details><summary>Already decided (0)</summary><ul class="rv-notes"></ul></details>'
    '<div class="rv-answer"><output id="rv-answer">Tick the cuts to ship, then paste this in the chat</output><button id="rv-copy">Copy</button></div>'
    '</section>')

compare = (
    '<section class="rv-view" id="compare">'
    '<h2>Every piece, its best cut, next to three that ship today</h2>'
    '<div class="rv-strip" data-strip="wall"></div>'
    '<h2>How they differ</h2>' + matrix +
    '<p class="rv-notes">Draw cost is the piece\'s own maths at 1440 × 3116, as a multiple of Mist (already shipping in the '
    'backgrounds branch) on the same machine. The shared paint step is extra and the same for all.</p>'
    '</section>')

now = ('<section class="rv-view" id="Now" data-decision="wall">'
       '<p class="rv-lede">Now · three of the six backgrounds in the generative-backdrops branch, redrawn here as a yardstick.</p>'
       '<div class="art-grid">'
       + "".join(f'<figure class="art-cell">{frame(0, v, key=(v == "A"))}<figcaption><b>{nm}</b><span class="art-meta"></span></figcaption></figure>'
                 for v, nm in (("A", "Mist"), ("B", "Flow"), ("C", "Terraces")))
       + '</div><p class="rv-notes">Same maths as the app, different random numbers: close, not identical.</p></section>')

appendix = (
    '<section class="rv-view" id="appendix">'
    '<details><summary>Design system used</summary><p class="rv-notes">Tokens and the home page components come from '
    '<code>design/_kit/paper.css</code> (the phone apps\' paper system). The sketches read their colours from those tokens at run time: '
    'ground and mark are <code>surface</code> and <code>surface-container-low</code> on light paper, <code>surface-container-low</code> and '
    '<code>tint10</code> on dark; hues are <code>accent</code>, <code>info</code>, <code>warning</code>, <code>error</code>. '
    'Nothing NEW is added to the kit. Proposed for the app, not the kit: a fourth hue (<code>error</code>) and two more hue planes in the painter, '
    'a saturation factor per piece, gamut-safe chroma, and the grain blur.</p></details>'
    '<details><summary>How the sketches are drawn, and what the line under each one means</summary><p class="rv-notes">'
    '<code>design/moss-art/art.js</code> mirrors the app\'s painter: each piece writes a tone t (0 ground, 1 mark) and hue weights; '
    'paint mixes ground to mark in linear light, adds hue with zero luminance, then film grain on t. Each canvas is drawn at the '
    'pixels it occupies on your screen, so grain is not resampled. Under each cut: whether every pixel\'s luminance is inside the '
    'band (allowing one 8-bit step of rounding), the share of pixels where the colour had to be held back at the edge of sRGB, and the '
    'time the draw took in this browser at this size.</p></details>'
    '<details><summary>Where this page bends the review template</summary><p class="rv-notes">A view per piece with its cuts side by side, '
    'not a view per cut: forty-eight tabs would not be a decision tool. Decide takes several ticks per piece. '
    'Compare shows each piece\'s best cut. Labels are stable: 6A stays 6A.</p></details>'
    '<details><summary>Limits</summary><p class="rv-notes">Light paper can only carry pastels: the band sits at 81–88 % luminance, and '
    'sRGB has little colour up there except towards yellow and green. Raising Saturation on light paper mostly raises the “held” share. '
    'Dark paper has room for deep, strongly saturated colour. Saturated colour also looks lighter than its luminance says '
    '(the Helmholtz–Kohlrausch effect): the contrast numbers hold, but judge ×4 by eye, with the text on.</p></details>'
    '<details><summary>For engineering</summary><p class="rv-notes">Research, sources, the mapping of each piece onto the app\'s model and the '
    'cost table: <code>docs/plans/2026-12-06-moss-generative-art-research.md</code>. Timings: <code>node design/moss-art/bench.js</code>. Band check over every cut, mode and setting: <code>node design/moss-art/bandcheck.js</code>. '
    'Rebuild this page: <code>python3 design/moss-art/build.py . ~/.claude/skills/ui-mockups/template.html</code>.</p></details>'
    '</section>')

GALLERY_JS = r"""
<script>
/* art.js, inlined by build.py */
""" + art_js.replace("</script>", "<\\/script>") + r"""
</script>
<script>
(() => {
  const $ = (s, r = document) => [...r.querySelectorAll(s)];
  const today = Math.floor(Date.now() / 86400000);
  const st = { mode: matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light", day: today, sat: 1, soften: 0, text: 1 };
  // A link can carry the settings: moss-art.html?mode=dark&sat=2&soften=6&day=20793&text=0#8
  new URLSearchParams(location.search).forEach((v, k) => { if (k in st) st[k] = k === "mode" ? (v === "dark" ? "dark" : "light") : +v || 0; });

  // Colours come from the kit's tokens, resolved by the browser for each mode.
  const inks = {};
  const ink = mode => {
    if (inks[mode]) return inks[mode];
    const host = document.createElement("div"); host.className = "app " + mode; host.style.cssText = "position:absolute;visibility:hidden;width:0;height:0";
    document.body.append(host);
    const tok = name => { const s = document.createElement("span"); s.style.color = `var(--${name})`; host.append(s); return getComputedStyle(s).color.match(/[\d.]+/g).slice(0, 3).map(Number); };
    const dark = mode === "dark";
    const out = { ground: tok(dark ? "surface-container-low" : "surface"), mark: tok(dark ? "tint10" : "surface-container-low"),
      accent: tok("accent"), info: tok("info"), warning: tok("warning"), error: tok("error"), chroma: dark ? 0.35 : 0.09 };
    host.remove();
    return (inks[mode] = out);
  };

  const size = cv => { const r = cv.getBoundingClientRect(); if (!r.width) return null; const dpr = Math.min(window.devicePixelRatio || 1, 2); const w = Math.max(48, Math.min(1000, Math.round(r.width * dpr))); return [w, Math.round(w * 844 / 390)]; };
  const keyOf = (cv, s) => [cv.dataset.art, cv.dataset.v, s[0], st.mode, st.day, st.sat, st.soften].join("|");
  const queue = new Set(); let busy = false;
  const want = cv => { const s = cv._vis && size(cv); if (!s || cv._key === keyOf(cv, s)) return; queue.add(cv); pump(); };
  const pump = () => {
    if (busy) return; const cv = queue.values().next().value; if (!cv) return;
    queue.delete(cv); busy = true;
    setTimeout(() => { try { draw(cv); } finally { busy = false; pump(); } }, 0);
  };
  function draw(cv) {
    const s = size(cv); if (!s || !cv._vis) return;
    const [w, h] = s, k = ink(st.mode), r = MossArt.render(+cv.dataset.art, cv.dataset.v, w, h, k, st.day, w / 390, { sat: st.sat, soften: st.soften });
    cv.width = w; cv.height = h; cv.getContext("2d").putImageData(new ImageData(r.rgba, w, h), 0, 0); cv._key = keyOf(cv, s);
    const meta = cv.closest(".art-cell")?.querySelector(".art-meta"); if (!meta) return;
    const lo = Math.min(MossArt.lum(k.ground), MossArt.lum(k.mark)), hi = Math.max(MossArt.lum(k.ground), MossArt.lum(k.mark));
    const step = MossArt.lum(k.mark.map(c => Math.min(255, c + 1))) - MossArt.lum(k.mark), ok = r.ymin >= lo - step && r.ymax <= hi + step;
    meta.textContent = (ok ? "in band" : "OUT OF BAND") + (r.held > 0.005 ? ` · ${Math.round(r.held * 100)}% held` : "") + ` · ${r.ms + r.paintMs} ms at ${w}×${h}`;
    meta.classList.toggle("bad", !ok);
  }
  const io = new IntersectionObserver(es => es.forEach(e => { e.target._vis = e.isIntersecting; if (e.isIntersecting) want(e.target); }), { rootMargin: "300px" });
  const all = () => $("canvas.art");
  all().forEach(cv => io.observe(cv));

  const fmt = d => new Date(d * 86400000).toLocaleDateString("en-GB", { weekday: "short", day: "numeric", month: "short", year: "numeric", timeZone: "UTC" });
  const apply = () => {
    $(".rv-frame > .app").forEach(a => { a.classList.remove("light", "dark"); a.classList.add(st.mode); });
    document.body.classList.toggle("notext", !st.text);
    $("#art-ctl [data-set]").forEach(g => $("button", g).forEach(b => b.setAttribute("aria-pressed", String(st[g.dataset.set]) === b.dataset.v)));
    const o = document.getElementById("art-day"); if (o) o.textContent = fmt(st.day);
    all().forEach(want);
  };
  $("#art-ctl [data-set] button").forEach(b => b.onclick = () => { const k = b.parentElement.dataset.set; st[k] = k === "mode" ? b.dataset.v : +b.dataset.v; apply(); });
  $("#art-ctl [data-day]").forEach(b => b.onclick = () => { const d = b.dataset.day; st.day = d === "0" ? today : d === "r" ? 15000 + Math.floor(Math.random() * 9000) : st.day + +d; apply(); });
  const pick = document.getElementById("art-pick");
  if (pick) pick.onclick = () => { """ + "".join(f'document.querySelector(\'input[name="q{n}"][value="{v}"]\').checked = true; ' for n, v in FIRST_BATCH) + r"""$(".rv-q input")[0].dispatchEvent(new Event("change")); };
  let rz; addEventListener("resize", () => { clearTimeout(rz); rz = setTimeout(() => all().forEach(want), 250); });
  addEventListener("hashchange", () => setTimeout(() => all().forEach(want), 50));
  apply();
})();
</script>"""

body = (
    '<body>\n<header class="rv-top"><div class="rv-wrap">'
    '<div class="rv-title"><h1>Moss backgrounds</h1><span>Round 1 · 16 pieces open · design system: design/_kit/paper.css · '
    'research: docs/plans/2026-12-06-moss-generative-art-research.md</span></div>'
    f'<nav class="rv-nav">{nav}</nav>{CTL}</div></header>\n<main class="rv-wrap">\n'
    + decide + compare + now + "".join(view(BY_N[n]) for n in ORDER) + appendix
    + "\n</main>\n" + tpl_script + GALLERY_JS + "\n</body>\n</html>\n")

out = root / "design/moss-art/moss-art.html"
out.write_text(head + body)
print(f"wrote {out} ({len(head + body) // 1024} KB)")
