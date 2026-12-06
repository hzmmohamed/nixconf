# Moss wallpapers: research (2026-12-06)

Question: Moss paints flat paper (`windowBackground = paper_surface`). What
"minimalist, suitable", openly licensed wallpapers could sit behind it without
breaking the paper rules (opaque, no blur, no scrim, one ink)?

Note: the launcher spec lists wallpapers under **non-goals**
(`docs/superpowers/specs/2026-12-06-moss-launcher-design.md`); shipping any of
this amends it.

## 0. The constraint that decides everything

Contrast of Moss's text roles on the paper tones (WCAG, computed from
`design/_kit/paper.css`):

| Text role | Light: `surface` → `container-low` → `tint10` | Dark: `container-low` → `surface` → `tint10` → `tint16` |
|---|---|---|
| `fg` | 7.1 → 6.6 → 6.1 | 12.1 → 11.3 → 8.9 → 7.6 |
| teal ink | 5.0 → 4.7 → **4.4** | 11.8 → 11.0 → 8.7 → 7.4 |
| warning (hint) | 4.9 → 4.6 → **4.3** | 9.9 → 9.3 → 7.3 → 6.2 |
| `fg-faint` | 3.5 → 3.3 → 3.0 | 6.2 → 5.8 → 4.6 → **3.9** |

So a background keeps the 4.5:1 contract only if every pixel stays within
**`#eff1f5`–`#e6e9ef` in light** (about 3 % lightness) and
**`#181825`–`#303042` in dark**. No untreated photograph fits. Either the
image is generated inside that band, or it is tone-mapped into it: printed
faintly on the paper, still opaque. That replaces the forbidden scrim.

## 1. Sources

| Source | Licence | Attribution | API | Fit as a quiet background |
|---|---|---|---|---|
| [Wikimedia Commons](https://commons.wikimedia.org/wiki/Commons:Reusing_content_outside_Wikimedia) / [Picture of the Day feed](https://api.wikimedia.org/wiki/Feed_API/Reference/Featured_content) | per file: PD, CC0, CC BY, CC BY-SA | required for BY/BY-SA (author, licence, link, "modified") | yes, no key; licence in the response (the vicinae extension already uses it) | POTD is usually a detailed, saturated photo: only after tone-mapping. PD art categories are better |
| [NASA Image Library](https://images.nasa.gov/docs/images.nasa.gov_api_docs.pdf) | [mostly PD](https://www.nasa.gov/nasa-brand-center/images-and-media/); no endorsement, no logo | courtesy credit | yes, no key | very good for dark mode (black sky, one object) |
| [NASA APOD](https://api.nasa.gov/) | **mixed**: many days are copyrighted (the vicinae extension flags them) | per image | yes, key (`DEMO_KEY` rate-limited) | not for a bundled or republished set |
| [Rijksmuseum](https://www.rijksmuseum.nl/en/research/conduct-research/data) | CC0 for PD works | none (credit is polite) | yes | excellent: Japanese prints, cyanotypes, portrait formats |
| [The Met Open Access](https://metmuseum.github.io/) | CC0 (`isPublicDomain`) | none | yes, no key | excellent: ink painting, drawings |
| [Art Institute of Chicago](https://api.artic.edu/docs/) | CC0 (`is_public_domain`) | none | yes, no key, IIIF sizes | excellent |
| [Smithsonian Open Access](https://www.si.edu/openaccess) | CC0 | none | yes, api.data.gov key | good, uneven; needs curation |
| [Openverse](https://api.openverse.org/v1/) | aggregator; filter `cc0,pdm,by,by-sa` | per item | yes, anonymous | search only; quality varies |
| [Unsplash](https://unsplash.com/license) | **not Creative Commons**: its own licence, no compiling into a similar service | not required | key; API terms demand hotlinking and credit | photos fit, licence does not meet "openly licensed" |
| [Pexels](https://www.pexels.com/license/) | own licence, **not CC** | not required | key | same |

## 2. Curated picks

Existence, licence and pixel size were checked through the Commons API today.
Fit is judged from the works as known, **not viewed in this session**: look at
each on the phone before bundling.

| # | Work | Licence | Why it fits |
|---|---|---|---|
| 1 | [Hasegawa Tōhaku, *Pine Trees* (right screen)](https://commons.wikimedia.org/wiki/File:Hasegawa_Tohaku_-_Pine_Trees_(Sh%C5%8Drin-zu_by%C5%8Dbu)_-_right_hand_screen.jpg), c. 1595 | PD | ink on paper, mostly empty mist; crop any panel to portrait |
| 2 | [Sesshū, *Haboku-Sansui*](https://commons.wikimedia.org/wiki/File:Sesshu_-_Haboku-Sansui.jpg), 1495 | PD | splashed ink, tall format, large blank areas where text sits |
| 3 | [Ohara Koson, *Heron at full moon*](https://commons.wikimedia.org/wiki/File:Reiger_bij_volle_maan,_RP-P-1999-462.jpg) | CC0 (Rijksmuseum) | portrait print, flat tones, one figure |
| 4 | [Ohara Koson, *Geese in flight*](https://commons.wikimedia.org/wiki/File:Ganzen_in_vlucht,_RP-P-1999-483.jpg) | CC0 (Rijksmuseum) | same; few marks on a plain ground |
| 5 | [Anna Atkins, *Ptilota plumosa*](https://commons.wikimedia.org/wiki/File:Ptilota_plumosa,_RP-F-2016-133-256.jpg), cyanotype | CC0 (Rijksmuseum) | one plant silhouette on blue, near the teal ink; literally sea moss |
| 6 | [C. D. Friedrich, *Monk by the Sea*](https://commons.wikimedia.org/wiki/File:Friedrich,_Caspar_David_-_M%C3%B6nch_am_Meer_-_Alte_Nationalgalerie_in_Berlin.jpg) | PD | three bands, almost no detail |
| 7 | [Whistler, *Nocturne: Blue and Silver, Chelsea*](https://commons.wikimedia.org/wiki/File:James_Abbott_McNeill_Whistler_-_Nocturne-_Blue_and_Silver_-_Chelsea_-_Google_Art_Project.jpg) | PD | dark blue-grey, low contrast: dark mode |
| 8 | [Hammershøi, *Dust Motes Dancing in the Sunbeams*](https://commons.wikimedia.org/wiki/File:Hammersh%C3%B8i_Dust_motes_dancing.jpg) | PD | grey interior, soft geometry, portrait |
| 9 | [Malevich, *White on White*](https://commons.wikimedia.org/wiki/File:White_on_White_(Malevich,_1918).png) | PD | the limit case: one tilted square, light mode |
| 10 | [Cassini, *In Saturn's Shadow* (PIA08329)](https://commons.wikimedia.org/wiki/File:PIA08329_-_In_Saturn%27s_Shadow.tif) | PD (NASA/JPL/SSI) | thin rings on black: dark mode |
| 11 | [Apollo 8, *Earthrise* (AS08-14-2383)](https://commons.wikimedia.org/wiki/File:NASA_Earthrise_AS08-14-2383_Apollo_8_1968-12-24.jpg) | PD (NASA / Bill Anders) | black upper two thirds, horizon at the bottom |
| 12 | [USGS Benton quadrangle, 1890](https://commons.wikimedia.org/wiki/File:AR_Benton_260437_1890_125000_geo.tif) | PD (USGS) | real contour lines; crop a hill, drop the labels |

Every one is PD or CC0, so a bundled set needs no credit screen (a credits
list is still good manners).

## 3. Procedural wallpapers from the palette

Drawn with Compose `Canvas` from palette tokens, seeded (by date or a fixed
number) so they are stable between frames:

- **Paper grain:** fine noise between `surface` and `tint5`.
- **Contours:** topographic lines of a noise field in `hairline-soft`, 1 px.
- **Bands:** two or three flat tonal steps (`surface`, `container-low`), hard edges, no gradient blur.
- **One ink line:** a single teal contour or horizon; the only chroma.

| | Procedural | Photos / art |
|---|---|---|
| Legibility | built inside the band of §0: contract holds by construction | needs tone-mapping; busy areas still distract under hints |
| Light/dark | free, follows the palette | one asset works only if stored as luminance and tinted (§5) |
| APK size | 0 | ~50–150 KB each as greyscale WebP |
| Network, licence | none | none if bundled PD/CC0; daily feed needs both |
| Character | the app's own; can feel generic if overdone | a real object with history |
| Risk | the ink line competes with the caret: "ink marks where input goes" | none on rules once tone-mapped |

## 4. Android mechanics

| Option | Works how | Verdict |
|---|---|---|
| **A. Draw it in Compose behind the content** | bitmap or Canvas in `HomeActivity`; window stays opaque | **choose this.** No permission, exact control of tone, same in light/dark |
| B. `WallpaperManager.setBitmap` | [`SET_WALLPAPER`](https://developer.android.com/reference/android/Manifest.permission#SET_WALLPAPER), a normal permission | changes the lock screen and other launchers too, and Moss still cannot *see* it without C |
| C. Transparent window, [`windowShowWallpaper`](https://developer.android.com/reference/android/R.attr#windowShowWallpaper) | system wallpaper shows through | what stock launchers do, but text then sits on an arbitrary image: needs a scrim (forbidden) or hoping. [Reading it back](https://developer.android.com/reference/android/app/WallpaperManager#getDrawable()) to tone-map needs `MANAGE_EXTERNAL_STORAGE` on Android 13+ |

- **HyperOS:** there is a [report of a third-party launcher showing black instead of the wallpaper on HyperOS 2](https://niagaralauncher.featurebase.app/p/wallpaper-and-theme-not-loading-up) (no fix in the thread); MIUI's own wallpaper and theme services are another moving part. Option A avoids all of it.
- **Play Protect:** the [sideload block](https://developers.google.com/android/play-protect/warning-dev-guidance) targets `RECEIVE_SMS`, `READ_SMS`, notification listener and accessibility. `SET_WALLPAPER` is not on it. **Avoid `MANAGE_EXTERNAL_STORAGE`** and broad media permissions: unnecessary and conspicuous. Option A adds no permission; a user-picked image comes through the system photo picker, also permissionless.
- **Legibility without a scrim:** tone-map on import. Reduce the image to luminance, compress it into the band of §0, store that. The result is an opaque, faint print in paper tones. Optionally run the same check as the desktop's wallpaper guard (`modules/nixos/extra/theme-palette.py`): reject an image whose mapped tones break 4.5:1 under the hint column.

## 5. Recommendation

- **Default stays flat paper.** It is the only background that is certainly right; wallpaper is opt-in.
- **Draw in Compose (A).** No `SET_WALLPAPER`, no transparent window, no new permission.
- **Ship two procedural styles first:** *Grain* and *Contours*, in palette tokens, fixed seed. No ink line: the ink belongs to the caret.
- **Then a small bundled set, 4–6 of the picks** (suggested: 1, 2, 3, 5 for light; 7, 10 for dark), each cropped to portrait and stored as a greyscale WebP.
- **One asset, two modes:** tint the luminance map at draw time between two palette tones (light `surface`↔`container-low`, dark `container-low`↔`tint10`). Opaque, follows dark mode, no second file.
- **Optional "picture of the day", off by default:** the Wikimedia feed the desktop already uses, fetched when home is shown, at most once a day (no background work, HTTPS, `INTERNET` is already declared); skip days whose licence is not PD/CC0/BY/BY-SA; same tone-mapping.
- **Credit where owed:** for BY/BY-SA days show "title, author, licence, modified" in settings and on long-press of the empty page; never on the home page itself.
- **"Own image"** through the photo picker, same tone-mapping, as the escape hatch.
- **Settings:** `Background: paper | grain | contours | picture | picture of the day | own image`, plus `Strength: faint | fainter`. Nothing else.
- **Not recommended:** system wallpaper through the window, Unsplash/Pexels, APOD as a source, any full-contrast photo.
