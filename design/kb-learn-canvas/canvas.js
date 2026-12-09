// The canvas engine for the mockups: every .cvx reads its settings from data-* and behaves accordingly.
//   data-zoom   now | canvas (1A) | map (1B) | stops (1C)
//   data-map    none | corner (2A) | dock (2B) | edges (2C)
//   data-lod    geo | three (3A) | labels (3B) | cards (3C)
//   data-motion now | gentle (4A) | still (4B) | follow (4C)
//   data-cam    fit | "scale,x,y" (the world point at the middle)
// Camera: centre (x, y) in world px and scale s; screen = (world - centre) * s + viewport / 2.
(() => {
  const $ = (s, r = document) => [...r.querySelectorAll(s)];
  const tpl = document.getElementById("cvx-world");
  const OS_RM = matchMedia("(prefers-reduced-motion: reduce)");
  const CAM_MS = 320, FOLLOW_IDLE = 10000, STEP_MS = 1600;
  const REPLAY = ["idea", "flow", "time", "cmp", "fig", "ckks"];
  const TUTOR = {
    idea: "Adding or multiplying ciphertexts adds or multiplies what is inside; that comes first.",
    flow: "Here is who holds the key: you encrypt, the server computes, you decrypt.",
    time: "This took a while to become practical; a quick timeline.",
    cmp: "ReLU compares x with zero, and comparing is not + or ×. Side by side:",
    fig: "So we swap in a polynomial that is close where the inputs stay.",
    ckks: "Which scheme? For neural networks, CKKS: it works on approximate numbers.",
  };
  const LEVEL = {
    three: s => (s < 0.4 ? "far" : s < 0.85 ? "mid" : "near"),
    cards: s => (s < 0.6 ? "far" : "near"),
    labels: () => "near",
    geo: () => "near",
  };

  function setup(root) {
    if (root.dataset.ready) return;
    root.dataset.ready = "1";
    const cfg = root.dataset, zoomMode = cfg.zoom, mapMode = cfg.map, lod = cfg.lod, motion = cfg.motion;
    const app = root.closest(".app") || root.parentElement;
    const world = root.querySelector(".world");
    if (!world.firstElementChild) world.append(tpl.content.cloneNode(true));
    const W = +world.dataset.w, H = +world.dataset.h;
    const [MIN, MAX] = zoomMode === "now" ? [0.2, 1.5] : [0.1, 3];
    const clampS = s => Math.min(MAX, Math.max(MIN, s));
    const live = root.querySelector(".sr"), edges = root.querySelector(".edges"), trail = root.querySelector(".trail");
    const rcap = root.querySelector(".rcap"), keysPanel = root.querySelector(".keys"), zmenu = app.querySelector(".zmenu");
    const mm = root.querySelector(".mmap"), mmsvg = mm?.querySelector("svg");
    const pct = app.querySelector(".db.pct") || app.querySelector(".pctnow");
    const reduced = () => OS_RM.matches || root.classList.contains("rm");

    let vw = 0, vh = 0, measured = false, rgs = [], pcs = [];
    const cam = { x: W / 2, y: H / 2, s: 1 };
    let lastUser = -1e9, everPanned = false, stop = 0, anim = null, sel = null, signs = [], arrivalSign = null;
    let replay = null;

    function measure() {
      rgs = $(".rg", world).map(el => ({ el, id: el.dataset.rg, parent: el.dataset.parent, title: el.dataset.title,
        x: el.offsetLeft, y: el.offsetTop, w: el.offsetWidth, h: el.offsetHeight, hue: [...el.classList].find(c => c.startsWith("h-")) }));
      pcs = $(".pc", world).map(el => ({ el, id: el.dataset.pc, rg: el.dataset.rg, x: parseFloat(el.style.left), y: parseFloat(el.style.top),
        w: el.offsetWidth || +el.style.width.replace("px", ""), h: el.offsetHeight || +el.style.minHeight.replace("px", "") }));
      if (mmsvg) drawMap();
    }
    const rg = id => rgs.find(r => r.id === id);
    const pc = id => pcs.find(p => p.id === id);
    const all = () => ({ x: 0, y: 0, w: W, h: H });

    // ---------- the camera ----------
    function fitCam(r, margin = 32, maxS = 1.25) {
      const s = clampS(Math.min(maxS, (vw - 2 * margin) / r.w, (vh - 2 * margin) / r.h));
      return { x: r.x + r.w / 2, y: r.y + r.h / 2, s };
    }
    function viewRect(c = cam) { return { x: c.x - vw / 2 / c.s, y: c.y - vh / 2 / c.s, w: vw / c.s, h: vh / c.s }; }
    function inView(r, c = cam, pad = 0) {
      const v = viewRect(c);
      return r.x >= v.x - pad && r.y >= v.y - pad && r.x + r.w <= v.x + v.w + pad && r.y + r.h <= v.y + v.h + pad;
    }
    function apply() {
      if (!vw) return;
      const tx = vw / 2 - cam.x * cam.s, ty = vh / 2 - cam.y * cam.s;
      world.style.transform = `translate(${tx}px,${ty}px) scale(${cam.s})`;
      world.style.setProperty("--inv", (1 / cam.s).toFixed(4));
      world.style.setProperty("--inv1", Math.max(1, 1 / cam.s).toFixed(4));
      const level = LEVEL[lod](cam.s);
      if (root.dataset.level !== level) root.dataset.level = level;
      if (lod === "labels") root.toggleAttribute("data-small", cam.s < 0.85);
      if (pct) pct.firstChild.nodeValue = Math.round(cam.s * 100) + "%";
      if (zoomMode === "stops") $(".dock [data-stop]", root).forEach(b => b.classList.toggle("on", +b.dataset.stop === stop));
      overlays();
    }
    function set(c) { cam.x = c.x; cam.y = c.y; cam.s = clampS(c.s); apply(); }
    function cancel() { if (anim) { cancelAnimationFrame(anim.raf); anim.done?.(); anim = null; } }

    // One critically damped spring per axis (centre x, y and log scale); input interrupts it.
    function glide(to, { fly = false } = {}) {
      return new Promise(done => {
        cancel();
        to = { ...to, s: clampS(to.s) };
        if (!vw || reduced()) { set(to); done(); return; }
        if (motion === "now") {  // today: a 210 ms CSS ease on the transform
          world.style.transition = "transform var(--motion-slow)";
          set(to);
          setTimeout(() => { world.style.transition = ""; done(); }, 230);
          return;
        }
        const legs = [to];
        if (fly) {
          const a = viewRect(), b = viewRect(to);
          const x0 = Math.min(a.x, b.x), y0 = Math.min(a.y, b.y), x1 = Math.max(a.x + a.w, b.x + b.w), y1 = Math.max(a.y + a.h, b.y + b.h);
          const both = fitCam({ x: x0, y: y0, w: x1 - x0, h: y1 - y0 }, 0, 3);
          if (both.s < Math.min(cam.s, to.s) * 0.8) legs.unshift({ ...both, s: Math.max(both.s, Math.min(cam.s, to.s) * 0.45) });
        }
        // Closed form of a critically damped spring, so the glide keeps time whatever the frame rate:
        // x(t) = T + (d + c t) e^(-w t), d = x0 - T, c = v0 + w d.
        const w = 4.74 / (CAM_MS / 1000);
        const axes = ["x", "y", "l"];
        let leg = 0, target = legs[0];
        const tv = () => ({ x: target.x, y: target.y, l: Math.log(target.s) });
        let seg = { t0: performance.now(), T: tv(), d: {}, c: {} };
        const st0 = { x: cam.x, y: cam.y, l: Math.log(cam.s) };
        for (const k of axes) { seg.d[k] = st0[k] - seg.T[k]; seg.c[k] = w * seg.d[k]; }
        const at = (k, t) => seg.T[k] + (seg.d[k] + seg.c[k] * t) * Math.exp(-w * t);
        const vel = (k, t) => (seg.c[k] - w * (seg.d[k] + seg.c[k] * t)) * Math.exp(-w * t);
        anim = { done };
        const tick = () => {
          const t = (performance.now() - seg.t0) / 1000;
          cam.x = at("x", t); cam.y = at("y", t); cam.s = Math.exp(at("l", t)); apply();
          const p = Math.exp(-w * t) * (1 + w * t);  // share of the way still to go
          if (leg < legs.length - 1 && p < 0.35) {
            const T = tv(); leg++; target = legs[leg]; const T2 = tv();
            const now = performance.now(), cur = {}, v = {};
            for (const k of axes) { cur[k] = at(k, t); v[k] = vel(k, t); }
            seg = { t0: now, T: T2, d: {}, c: {} };
            for (const k of axes) { seg.d[k] = cur[k] - T2[k]; seg.c[k] = v[k] + w * seg.d[k]; }
            void T;
          } else if (leg === legs.length - 1 && t > 7 / w) { set(target); anim = null; done(); return; }
          anim.raf = requestAnimationFrame(tick);
        };
        anim.raf = requestAnimationFrame(tick);
      });
    }

    function userMoved() {
      cancel(); lastUser = performance.now(); everPanned = true;
      root.classList.add("moving");
      clearTimeout(root._mv); root._mv = setTimeout(() => root.classList.remove("moving"), 1200);
    }
    function pan(dx, dy) { userMoved(); set({ x: cam.x - dx / cam.s, y: cam.y - dy / cam.s, s: cam.s }); }
    function zoomAt(px, py, f, animate = false) {
      const s1 = clampS(cam.s * f);
      const wx = cam.x + (px - vw / 2) / cam.s, wy = cam.y + (py - vh / 2) / cam.s;
      const to = { x: wx - (px - vw / 2) / s1, y: wy - (py - vh / 2) / s1, s: s1 };
      if (animate) return glide(to);
      userMoved(); set(to);
    }
    function announce(t) { if (live) { live.textContent = ""; setTimeout(() => (live.textContent = t), 30); } }

    // Where the middle of the view is: the deepest area that holds it.
    function areaAt(x, y) {
      const hits = rgs.filter(r => x >= r.x && x <= r.x + r.w && y >= r.y && y <= r.y + r.h);
      return hits.find(r => r.parent) || hits[0] || null;
    }
    function nearestArea(x, y) {
      return areaAt(x, y) || rgs.filter(r => !r.parent).sort((a, b) =>
        Math.hypot(a.x + a.w / 2 - x, a.y + a.h / 2 - y) - Math.hypot(b.x + b.w / 2 - x, b.y + b.h / 2 - y))[0];
    }
    function pieceAt(x, y) {
      return pcs.find(p => !p.el.classList.contains("pending") && x >= p.x && x <= p.x + p.w && y >= p.y && y <= p.y + p.h) ||
        pcs.filter(p => !p.el.classList.contains("pending")).sort((a, b) =>
          Math.hypot(a.x + a.w / 2 - x, a.y + a.h / 2 - y) - Math.hypot(b.x + b.w / 2 - x, b.y + b.h / 2 - y))[0];
    }

    // ---------- zoom stops (1C) ----------
    function goStop(n, px = vw / 2, py = vh / 2) {
      n = Math.max(0, Math.min(2, n));
      const wx = cam.x + (px - vw / 2) / cam.s, wy = cam.y + (py - vh / 2) / cam.s;
      let to;
      if (n === 0) to = fitCam(all(), 24, 3);
      else if (n === 1) { const r = nearestArea(wx, wy); const top = r.parent ? rg(r.parent) : r; to = fitCam(stop === 1 && top !== r ? r : top); }
      else { const p = pieceAt(wx, wy); to = fitCam(p, 48, 1.25); sel?.classList.remove("sel"); }
      stop = n;
      lastUser = performance.now();
      return glide(to, { fly: true });
    }

    // ---------- input: pointer, wheel, pinch, keys ----------
    const local = e => {
      const b = root.getBoundingClientRect(), k = root.offsetWidth / b.width;
      return [(e.clientX - b.left) * k, (e.clientY - b.top) * k];
    };
    const ptrs = new Map();
    let pinch0 = null, space = false, downOnPiece = null, moved = 0;
    const overlay = t => t.closest(".dock, .mmap, .trail, .ech, .rcap, .keys, .zmenu");
    root.addEventListener("pointerdown", e => {
      if (overlay(e.target) || e.button > 0) return;
      const p = e.target.closest(".pc");
      if (p && !space && ptrs.size === 0) { downOnPiece = p; moved = 0; }
      try { root.setPointerCapture(e.pointerId); } catch {}
      ptrs.set(e.pointerId, local(e));
      if (ptrs.size === 2) {
        const [a, b] = [...ptrs.values()];
        pinch0 = { d: Math.hypot(a[0] - b[0], a[1] - b[1]), m: [(a[0] + b[0]) / 2, (a[1] + b[1]) / 2], s: cam.s };
      }
      if (!downOnPiece || space) root.classList.add("panning");
    });
    root.addEventListener("pointermove", e => {
      if (!ptrs.has(e.pointerId)) return;
      const prev = ptrs.get(e.pointerId), cur = local(e);
      ptrs.set(e.pointerId, cur);
      if (ptrs.size === 1) {
        moved += Math.abs(cur[0] - prev[0]) + Math.abs(cur[1] - prev[1]);
        if (downOnPiece && !space && moved < 6) return;
        root.classList.add("panning");
        pan(cur[0] - prev[0], cur[1] - prev[1]);
      } else if (ptrs.size === 2 && pinch0) {
        const [a, b] = [...ptrs.values()];
        const d = Math.hypot(a[0] - b[0], a[1] - b[1]), m = [(a[0] + b[0]) / 2, (a[1] + b[1]) / 2];
        if (zoomMode === "stops") return;
        pan(m[0] - pinch0.m[0], m[1] - pinch0.m[1]);
        zoomAt(m[0], m[1], (pinch0.s * d / pinch0.d) / cam.s);
        pinch0.m = m;
      }
    });
    const up = e => {
      if (!ptrs.has(e.pointerId)) return;
      if (ptrs.size === 2 && pinch0 && zoomMode === "stops") {
        const [a, b] = [...ptrs.values()], r = Math.hypot(a[0] - b[0], a[1] - b[1]) / pinch0.d;
        if (r > 1.25) goStop(stop + 1, ...pinch0.m); else if (r < 0.8) goStop(stop - 1, ...pinch0.m);
      }
      ptrs.delete(e.pointerId);
      if (ptrs.size < 2) pinch0 = null;
      if (ptrs.size === 0) {
        root.classList.remove("panning");
        if (downOnPiece && moved < 6) select(downOnPiece);
        else if (!downOnPiece && moved < 6 && e.type === "pointerup") select(null);
        downOnPiece = null;
      }
    };
    root.addEventListener("pointerup", up);
    root.addEventListener("pointercancel", up);
    function select(p) {
      sel?.classList.remove("sel");
      sel = p; p?.classList.add("sel");
    }

    let wheelAcc = 0, wheelLock = 0;
    root.addEventListener("wheel", e => {
      if (zoomMode === "now") return; // today: the page scrolls, and a pinch zooms the whole page
      if (overlay(e.target) && !e.target.closest(".mmap")) return;
      e.preventDefault();
      const k = e.deltaMode === 1 ? 16 : e.deltaMode === 2 ? vh : 1;
      let dx = e.deltaX * k, dy = e.deltaY * k;
      const [px, py] = local(e);
      if (zoomMode === "stops") {
        const now = performance.now();
        if (now < wheelLock) return;
        wheelAcc += e.ctrlKey ? dy * 4 : dy;
        if (Math.abs(wheelAcc) > 60) { goStop(stop + (wheelAcc < 0 ? 1 : -1), px, py); wheelAcc = 0; wheelLock = now + 450; }
        return;
      }
      const zooms = zoomMode === "canvas" ? e.ctrlKey || e.metaKey : !e.shiftKey;
      if (zooms) {
        // a mouse notch (large, whole steps) zooms one 20% step; a trackpad pinch or smooth wheel follows its deltas
        if (Math.abs(dy) >= 50 && Number.isInteger(dy)) zoomAt(px, py, dy < 0 ? 1.2 : 1 / 1.2);
        else zoomAt(px, py, Math.exp(-dy * (e.ctrlKey ? 0.01 : 0.004)));
      } else {
        if (e.shiftKey && !dx) { dx = dy; dy = 0; }
        pan(-dx, -dy);
      }
      announceZoomSoon();
    }, { passive: false });
    // Safari's trackpad pinch
    let g0 = 1;
    root.addEventListener("gesturestart", e => { if (zoomMode !== "now") { e.preventDefault(); g0 = e.scale; } });
    root.addEventListener("gesturechange", e => {
      if (zoomMode === "now" || zoomMode === "stops") return;
      e.preventDefault(); const [px, py] = local(e); zoomAt(px, py, e.scale / g0); g0 = e.scale;
    });
    let zt = 0;
    function announceZoomSoon() { clearTimeout(zt); zt = setTimeout(() => announce(`Zoom ${Math.round(cam.s * 100)}%`), 500); }

    function step(f) {
      if (zoomMode === "stops") return goStop(stop + (f > 1 ? 1 : -1));
      lastUser = performance.now();
      const to = { x: cam.x, y: cam.y, s: clampS(cam.s * f) };
      glide(to).then(() => announce(`Zoom ${Math.round(cam.s * 100)}%`));
    }
    function fitAll() { stop = 0; lastUser = performance.now(); return glide(fitCam(all(), 24, zoomMode === "now" ? 1.5 : 3)); }
    function fitSel() {
      lastUser = performance.now();
      if (sel) return glide(fitCam(pc(sel.dataset.pc), 48, 1.25), { fly: true });
      const r = nearestArea(cam.x, cam.y);
      return glide(fitCam(r), { fly: true });
    }

    root.addEventListener("keydown", e => {
      if (zoomMode === "now") return;
      if (e.target.closest(".dock, .mmap, .trail, .zmenu") && e.key !== "Escape") return;
      if (e.key === " ") { space = true; root.classList.add("panning"); e.preventDefault(); return; }
      const big = e.shiftKey ? 320 : 80;
      const moves = { ArrowLeft: [big, 0], ArrowRight: [-big, 0], ArrowUp: [0, big], ArrowDown: [0, -big] };
      if (moves[e.key]) {
        e.preventDefault(); lastUser = performance.now(); everPanned = true;
        const [dx, dy] = moves[e.key];
        glide({ x: cam.x - dx / cam.s, y: cam.y - dy / cam.s, s: cam.s });
        return;
      }
      const k = e.key;
      if (k === "+" || k === "=") step(1.25);
      else if (k === "-" || k === "_") step(1 / 1.25);
      else if (k === "0" && zoomMode !== "stops") { lastUser = performance.now(); glide({ ...cam, s: 1 }); }
      else if (k === "1") fitAll();
      else if (k === "2") fitSel();
      else if (k === "m" || k === "M") toggleMap();
      else if (k === "?") toggleKeys();
      else if (k === "Enter" && zoomMode === "stops") goStop(stop + 1);
      else if (k === "Escape") {
        if (keysPanel && !keysPanel.hidden) toggleKeys(false);
        else if (zmenu && !zmenu.hidden) zmenu.hidden = true;
        else if (zoomMode === "stops") goStop(stop - 1);
        else select(null);
      } else return;
      e.preventDefault();
    });
    root.addEventListener("keyup", e => { if (e.key === " ") { space = false; root.classList.remove("panning"); } });
    // Tab into a piece: the view brings it in.
    world.addEventListener("focusin", e => {
      const p = e.target.closest(".pc");
      if (!p || zoomMode === "now") return;
      const r = pc(p.dataset.pc);
      if (r && !inView(r)) glide({ x: r.x + r.w / 2, y: r.y + r.h / 2, s: Math.max(cam.s, 0.85) }, { fly: true });
    });
    world.addEventListener("dblclick", e => {
      if (zoomMode === "now") return;
      const p = local(e), wx = cam.x + (p[0] - vw / 2) / cam.s, wy = cam.y + (p[1] - vh / 2) / cam.s;
      if (zoomMode === "stops") { goStop(e.target.closest(".pc") ? 2 : 1, ...p); return; }
      const piece = e.target.closest(".pc");
      lastUser = performance.now();
      glide(piece ? fitCam(pc(piece.dataset.pc), 48, 1.25) : fitCam(nearestArea(wx, wy)), { fly: true });
    });

    // ---------- the dock, menus, outline, trail ----------
    function toggleMap(force) {
      if (!mm) return;
      if (mapMode === "dock") {
        const on = force ?? !mm.classList.contains("pinned");
        mm.classList.toggle("pinned", on);
        app.querySelectorAll('[data-act="map"]').forEach(b => b.setAttribute("aria-pressed", on));
        return;
      }
      const on = force ?? mm.classList.contains("off");
      mm.classList.toggle("off", !on);
      app.querySelectorAll('.dock [data-act="map"]').forEach(b => b.setAttribute("aria-pressed", on));
    }
    function toggleKeys(force) {
      if (!keysPanel) return;
      keysPanel.hidden = !(force ?? keysPanel.hidden);
      app.querySelector('[data-act="keys"]')?.setAttribute("aria-pressed", !keysPanel.hidden);
    }
    app.addEventListener("click", e => {
      const a = e.target.closest("[data-act]");
      const g = e.target.closest("[data-goto]");
      if (g) { goto(g.dataset.goto); return; }
      if (!a || a.closest(".cvx") !== root && !a.closest(".bar, .p-top")) return;
      const act = a.dataset.act;
      if (act !== "menu" && zmenu) zmenu.hidden = true;
      if (act === "in") step(1.25);
      else if (act === "out") step(1 / 1.25);
      else if (act === "fit" || act === "fitall") fitAll();
      else if (act === "fitsel") fitSel();
      else if (act === "z50" || act === "z100" || act === "z200") { lastUser = performance.now(); glide({ ...cam, s: +act.slice(1) / 100 }); }
      else if (act === "menu") { zmenu.hidden = !zmenu.hidden; if (!zmenu.hidden) zmenu.querySelector(".mi")?.focus(); }
      else if (act === "map") toggleMap();
      else if (act === "keys") toggleKeys();
      else if (act === "stop") goStop(+a.dataset.stop);
      else if (act === "replay") startReplay();
      else if (act === "stopreplay") endReplay();
      else if (act === "trail") goto(a.dataset.id);
    });
    app.addEventListener("keydown", e => {
      const g = e.target.closest("[data-goto]");
      if (g && (e.key === "Enter" || e.key === " ")) { e.preventDefault(); goto(g.dataset.goto); }
      // the dock is one toolbar: arrows move between its buttons (kit Toolbar)
      const d = e.target.closest(".dock");
      if (d && (e.key === "ArrowLeft" || e.key === "ArrowRight")) {
        const bs = $("button", d), n = bs.indexOf(e.target);
        bs[(n + (e.key === "ArrowRight" ? 1 : bs.length - 1)) % bs.length]?.focus(); e.preventDefault();
      }
      const m = e.target.closest(".zmenu");
      if (m && (e.key === "ArrowDown" || e.key === "ArrowUp")) {
        const is = $(".mi", m), n = is.indexOf(e.target);
        is[(n + (e.key === "ArrowDown" ? 1 : is.length - 1)) % is.length]?.focus(); e.preventDefault();
      }
      if (m && (e.key === "Enter" || e.key === " ")) { e.preventDefault(); e.target.click(); }
    });
    if (zoomMode !== "stops") $(".dock button", root).forEach((b, n) => b.tabIndex = n === 0 ? 0 : -1);

    function goto(id) {
      lastUser = performance.now();
      if (id === "all") { stop = 0; return glide(fitCam(all(), 24, 3), { fly: true }); }
      const r = rg(id); if (!r) return;
      stop = 1;
      announce(`Going to: ${r.title}`);
      const to = motion === "now" ? { x: r.x + r.w / 2, y: r.y + r.h / 2, s: cam.s } : fitCam(r);
      const go = motion === "still" ? (set(to), Promise.resolve()) : glide(to, { fly: true });
      go.then(() => {
        if (motion === "now") return;
        r.el.classList.remove("flash"); void r.el.offsetWidth; r.el.classList.add("flash");
      });
    }

    // ---------- the map ----------
    const NS = "http://www.w3.org/2000/svg";
    let vpEl, dimEl, pingEl;
    function drawMap() {
      mmsvg.replaceChildren();
      const add = (tag, at, cls) => { const n = document.createElementNS(NS, tag); for (const k in at) n.setAttribute(k, at[k]); if (cls) n.setAttribute("class", cls); mmsvg.append(n); return n; };
      for (const r of rgs) {
        const n = add("rect", { x: r.x, y: r.y, width: r.w, height: r.h, rx: 10 }, `mm-rg ${r.hue || ""}${r.el.classList.contains("open") ? " open" : ""}`);
        const t = document.createElementNS(NS, "title"); t.textContent = r.title; n.append(t);  // hover names the question
      }
      for (const p of pcs) if (!p.el.classList.contains("pending")) add("rect", { x: p.x + 6, y: p.y + 6, width: p.w - 12, height: p.h - 12, rx: 6 }, `mm-pc${p.el.dataset.s === "2" ? " now" : ""}`);
      dimEl = add("path", {}, "mm-dim");
      vpEl = add("rect", { rx: 6 }, "mm-vp");
      pingEl = add("circle", { r: 120, cx: 0, cy: 0 }, "mm-ping");
    }
    function updateMap() {
      if (!vpEl) return;
      const v = viewRect();
      vpEl.setAttribute("x", v.x); vpEl.setAttribute("y", v.y); vpEl.setAttribute("width", v.w); vpEl.setAttribute("height", v.h);
      dimEl.setAttribute("d", `M-4000 -4000H${W + 4000}V${H + 4000}H-4000Z M${v.x} ${v.y}h${v.w}v${v.h}h${-v.w}Z`);
    }
    function ping(r) {
      if (!pingEl) return;
      pingEl.setAttribute("cx", r.x + r.w / 2); pingEl.setAttribute("cy", r.y + r.h / 2);
      pingEl.classList.remove("on"); void pingEl.getBoundingClientRect(); pingEl.classList.add("on");
    }
    if (mmsvg) {
      let mdrag = false;
      const at = e => { const b = mmsvg.getBoundingClientRect(); return { x: (e.clientX - b.left) / b.width * W, y: (e.clientY - b.top) / b.height * H }; };
      mmsvg.addEventListener("pointerdown", e => { e.stopPropagation(); mdrag = false; mmsvg._down = at(e); try { mmsvg.setPointerCapture(e.pointerId); } catch {} });
      mmsvg.addEventListener("pointermove", e => {
        if (!mmsvg._down) return;
        const p = at(e);
        if (!mdrag && Math.hypot(p.x - mmsvg._down.x, p.y - mmsvg._down.y) < 12) return;
        mdrag = true; userMoved(); set({ x: p.x, y: p.y, s: cam.s });
      });
      mmsvg.addEventListener("pointerup", e => {
        const p = at(e);
        if (!mdrag) { lastUser = performance.now(); glide({ x: p.x, y: p.y, s: cam.s }); }
        mmsvg._down = null;
      });
    }

    // ---------- trail and signposts ----------
    let lastTrail = "";
    function updateTrail() {
      if (!trail) return;
      const v = viewRect();
      const whole = v.w >= W * 0.8 && v.h >= H * 0.8;
      const r = whole ? null : areaAt(cam.x, cam.y);
      const chain = [];
      for (let n = r; n; n = n.parent ? rg(n.parent) : null) chain.unshift(n);
      const key = chain.map(c => c.id).join(">") + (whole ? "*" : "");
      if (key === lastTrail) return;
      lastTrail = key;
      const b = (id, t, hue) => `<button type="button" data-act="trail" data-id="${id}"${hue ? ` class="${hue}"` : ""}>${hue ? '<i class="hd"></i>' : ""}<span>${t}</span></button>`;
      // on the phone the top bar already names the inquiry: the trail starts at its first question
      const phone = !!root.closest(".ph");
      const head = phone && chain.length ? "" : b("all", whole ? "How do encrypted models run? · whole inquiry" : "How do encrypted models run?");
      trail.innerHTML = head + chain.map((c, n) => (n || head ? '<span class="sep" aria-hidden="true">›</span>' : "") + b(c.id, c.title, c.hue)).join("");
    }
    function edgePos(r) {
      const dx = (r.x + r.w / 2 - cam.x) * cam.s, dy = (r.y + r.h / 2 - cam.y) * cam.s;
      const mx = vw / 2 - 130, my = vh / 2 - 26;
      const t = Math.min(mx / Math.abs(dx || 1e-6), my / Math.abs(dy || 1e-6));
      // clear of the trail on top and the dock and map at the bottom
      return { x: vw / 2 + dx * t, y: Math.max(56, Math.min(vh - 80, vh / 2 + dy * t)), a: Math.atan2(dy, dx) * 180 / Math.PI };
    }
    function updateEdges() {
      if (!edges) return;
      const want = [];
      if (mapMode === "edges") for (const r of rgs) if (!r.parent && !intersects(r, 0.4)) want.push({ id: r.id, title: r.title, hue: r.hue, r });
      if (arrivalSign) {
        const r = pc(arrivalSign);
        if (r && !intersects(r, 0.6)) want.push({ id: arrivalSign, title: "New piece · " + (rg(r.rg)?.title || ""), hue: rg(r.rg)?.hue, r, isNew: true });
        else arrivalSign = null;
      }
      const placed = [];
      edges.replaceChildren(...want.map(w => {
        const pos = edgePos(w.r);
        for (const q of placed) if (Math.abs(q.x - pos.x) < 200 && Math.abs(q.y - pos.y) < 32) pos.y += pos.y > vh / 2 ? -34 : 34;
        placed.push(pos);
        const b = document.createElement("button");
        b.type = "button"; b.className = `ech${w.isNew ? " new" : ""} ${w.hue || ""}`;
        b.style.left = Math.max(16, Math.min(vw - 16, pos.x)) + "px"; b.style.top = pos.y + "px";
        b.innerHTML = `<span class="t">${w.title}</span><i class="i i-arrow" style="--a:${pos.a.toFixed(0)}deg"></i>`;
        b.onclick = () => {
          lastUser = performance.now();
          if (w.isNew) { arrivalSign = null; glide({ x: w.r.x + w.r.w / 2, y: w.r.y + w.r.h / 2, s: Math.max(cam.s, 0.85) }, { fly: true }); }
          else goto(w.id);
        };
        return b;
      }));
      // keep each chip inside the canvas, whatever its width
      edges.querySelectorAll(".ech").forEach(b => {
        const half = b.offsetWidth / 2, x = parseFloat(b.style.left);
        b.style.left = Math.max(12 + half, Math.min(vw - 12 - half, x)) + "px";
      });
    }
    function intersects(r, frac = 0.25) {
      const v = viewRect();
      const ix = Math.max(0, Math.min(r.x + r.w, v.x + v.w) - Math.max(r.x, v.x));
      const iy = Math.max(0, Math.min(r.y + r.h, v.y + v.h) - Math.max(r.y, v.y));
      return ix * iy > r.w * r.h * frac;
    }
    let ov = 0;
    function overlays() {
      if (ov) return;
      ov = requestAnimationFrame(() => { ov = 0; updateMap(); updateTrail(); updateEdges(); });
    }

    // ---------- arrivals, focus, replay (the demo buttons) ----------
    async function arrive(busy) {
      const p = pc("skewk"); if (!p || !p.el.classList.contains("pending")) { reset(); await new Promise(r => setTimeout(r, 60)); return arrive(busy); }
      if (busy) { await glide(fitCam(rg("noise")), { fly: true }); lastUser = performance.now(); everPanned = true; await new Promise(r => setTimeout(r, 500)); }
      const idle = performance.now() - lastUser > FOLLOW_IDLE;
      const follow = motion === "follow" || (motion === "gentle" && idle) || (motion === "now" && !everPanned);
      const r = rg("skew");
      if (follow && !inView(p, cam, 0)) {
        if (motion === "now") await glide({ x: p.x + p.w / 2, y: p.y + p.h / 2, s: cam.s });
        else await glide({ x: r.x + r.w / 2, y: r.y + r.h / 2, s: motion === "follow" ? 1 : Math.max(cam.s, 0.85) }, { fly: true });
      }
      p.el.classList.remove("pending");
      if (motion === "now") p.el.classList.add("arriving"); else { p.el.classList.remove("in"); void p.el.offsetWidth; p.el.classList.add("in"); }
      r.el.classList.remove("open"); r.el.querySelector(".lbl")?.remove();
      r.el.querySelector(".m").textContent = "part of · 1 piece";
      measure(); apply();
      if (motion !== "now") ping(p);
      if (!inView(p, cam, 40) && motion !== "now") arrivalSign = "skewk";
      announce(`New piece in: ${r.title}`);
      overlays();
    }
    function startReplay() {
      endReplay(true);
      const ids = REPLAY.slice();
      ids.forEach(id => pc(id)?.el.classList.add("ghost"));
      replay = { n: -1, ids, playing: true };
      rcap.hidden = false;
      next();
    }
    function caption() {
      const n = replay.n, id = replay.ids[n];
      rcap.innerHTML = `<div class="row"><span class="stag now">${n + 1} of ${replay.ids.length}</span><span class="med">Monday 7 Dec, 18:${String(10 + n * 4).padStart(2, "0")}</span>` +
        `<span class="grow"></span><button type="button" class="btn sm" data-act="stopreplay">Stop</button></div>` +
        `<p class="muted" dir="auto">Tutor: “${TUTOR[id]}”</p>`;
    }
    async function next() {
      if (!replay) return;
      replay.n++;
      if (replay.n >= replay.ids.length) { setTimeout(() => endReplay(), 1200); return; }
      const id = replay.ids[replay.n], p = pc(id);
      caption();
      if (motion !== "now" && motion !== "still" && p) {
        if (motion === "follow") await glide(fitCam(p, 48, 1), { fly: true });
        else if (!inView(p, cam, 0)) await glide({ x: p.x + p.w / 2, y: p.y + p.h / 2, s: Math.max(cam.s, Math.min(0.85, cam.s * 1.6)) }, { fly: true });
      } else if (motion === "still" && p && !inView(p, cam, 0)) arrivalSign = id;
      if (!replay) return;
      p.el.classList.remove("ghost", "in"); void p.el.offsetWidth;
      if (motion !== "now") p.el.classList.add("in");
      overlays();
      replay.t = setTimeout(next, STEP_MS);
    }
    function endReplay(quiet) {
      if (!replay) { if (rcap) rcap.hidden = true; return; }
      clearTimeout(replay.t);
      replay.ids.forEach(id => pc(id)?.el.classList.remove("ghost"));
      replay = null; rcap.hidden = true; arrivalSign = null; overlays();
      if (!quiet) announce("Replay ended");
    }
    function reset() {
      endReplay(true); cancel(); select(null);
      const p = pc("skewk"), r = rg("skew");
      if (p) { p.el.classList.add("pending"); p.el.classList.remove("in", "arriving"); }
      if (r) {
        r.el.classList.add("open"); r.el.querySelector(".m").textContent = "asked today";
        if (!r.el.querySelector(".lbl")) r.el.insertAdjacentHTML("beforeend", '<p class="lbl" style="position:absolute;left:14px;bottom:14px;right:14px">No pieces yet. The tutor places them here when it explains this.</p>');
      }
      arrivalSign = null; stop = 0; lastUser = -1e9; everPanned = false;
      measure(); initCam();
    }
    root._demo = act => {
      if (act === "arrive") arrive(false);
      else if (act === "busy") arrive(true);
      else if (act === "focus") goto("lat");
      else if (act === "replay") startReplay();
      else if (act === "reset") reset();
      else if (act === "rm") root.classList.toggle("rm");
      return root.classList.contains("rm");
    };

    function initCam() {
      const c = cfg.cam;
      if (!c || c === "fit") { set(fitCam(all(), 24, zoomMode === "now" ? 1.5 : 3)); stop = 0; }
      else { const [s, x, y] = c.split(",").map(Number); set({ x, y, s }); stop = s >= 1 ? 2 : 1; }
    }
    const ro = new ResizeObserver(() => {
      const w = root.clientWidth, h = root.clientHeight;
      if (!w || !h) return;
      const first = !measured;
      vw = w; vh = h;
      if (first) { measured = true; measure(); initCam(); } else apply();
    });
    ro.observe(root);
  }

  const run = () => $(".cvx").forEach(setup);
  run();
  // the review page's demo buttons drive the canvas in the same state
  document.addEventListener("click", e => {
    const b = e.target.closest("[data-demo]"); if (!b) return;
    const v = b.closest(".rv-view"), cv = (v?.querySelector(".rv-state.on .cvx") || v?.querySelector(".cvx"));
    const on = cv?._demo?.(b.dataset.demo);
    if (b.dataset.demo === "rm") b.setAttribute("aria-pressed", on ? "true" : "false");
  });
})();
