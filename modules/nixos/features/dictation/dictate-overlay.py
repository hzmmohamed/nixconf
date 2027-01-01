"""dictate-overlay: live feedback for a dictation session (GTK4, layer shell).

A small opaque panel beside the bar (--position). While recording: a dot, the
timer, the last seconds of sound (coloured only where speech was recognised),
the last words recognised (two lines, newest kept; a warning takes their
place), then language and tier, and the key that works now. While waiting:
how far the transcription is. When the session ends: where the text went, with
buttons when something needs the user. Its size stays the same while
recording. It never takes keyboard focus: pointer input passes through until
there are buttons, and a click on one leaves the keyboard in the window, so
`Paste here` pastes there.

Input: one JSON object per line on stdin, from dictate-stream: the session's
state ~15 times a second (view()), or {"ending": {title, body, right, dot,
ms, busy, buttons: [{label, do}], act}}: `ms` closes it after that long (none:
it stays), `do` are the arguments for the command `act` (none: the button
closes the panel), whose output lines are messages again. EOF closes the panel
unless it shows an ending. Look: the palette CSS rendered per mode by the
dictation feature (--css); every colour and size lives there.
"""

import argparse
import collections
import json
import os
import signal
import subprocess
import sys
import threading
import time

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Gdk", "4.0")
try:
    gi.require_version("Gtk4LayerShell", "1.0")
    from gi.repository import Gtk4LayerShell as LayerShell
except (ValueError, ImportError):
    LayerShell = None
from gi.repository import Gdk, GLib, GLibUnix, Gtk, Pango  # noqa: E402

BAR, GAP, HEIGHT = 2, 2, 20  # the waveform, px
LANGUAGES = {"auto": "Mixed", "en": "English", "ar": "Arabic", "fr": "French", "de": "German",
             "es": "Spanish", "it": "Italian", "pt": "Portuguese", "nl": "Dutch", "tr": "Turkish"}


def fmt(t):
    m, s = divmod(int(max(t, 0)), 60)
    return f"{m:02d}:{s:02d}"


def joined(lines):
    out = ""
    for t in lines:
        out += t if not out or t[:1] in ".,;:!?…،؛؟" else " " + t
    return out


def left(eta):
    """`about 20 s left`, or nothing when it is a matter of moments."""
    if eta is None or eta < 5:
        return ""
    if eta < 90:
        return f"about {-(-int(eta) // 10) * 10} s left"
    return f"about {-(-int(eta) // 60)} min left"


def tail_words(text, fits):
    """`text`, or its newest words after a "…", so that fits(it) holds."""
    if not text or fits(text):
        return text
    words = text.split()
    lo, hi = 1, len(words) - 1  # the first word to show
    while lo < hi:
        mid = (lo + hi) // 2
        if fits("…" + " ".join(words[mid:])):
            hi = mid
        else:
            lo = mid + 1
    return "…" + " ".join(words[lo:]) if len(words) > 1 else text


class Wave:
    """The last `n` bars of sound: (level, speech), oldest first. A bar holds
    two levels (~8 bars a second), so that it moves without flickering."""

    def __init__(self, n):
        self.bars = collections.deque([(0.0, False)] * n, maxlen=n)
        self.half = None

    def add(self, level, speech):
        if self.half is None:
            self.half = (level, speech)
        else:
            self.bars.append((max(level, self.half[0]), speech or self.half[1]))
            self.half = None


def view(msg, long_sec):
    """What the panel shows of a running session."""
    recording = msg.get("state", "recording") == "recording"
    done, total = int(msg.get("done", 0)), int(msg.get("total", 0))
    failed, lang = int(msg.get("failed", 0)), msg.get("lang", "")
    v = {"dot": "" if recording else "wait", "progress": done / total if total else 0.0,
         "status": "", "words": joined(msg.get("lines") or []), "more": "", "tone": "",
         "left": " · ".join(x for x in (LANGUAGES.get(lang, lang.upper()), msg.get("tier", "")) if x),
         "left_warn": bool(failed)}
    if not recording:
        v["status"] = ("pasting…" if msg.get("state") == "typing" else
                       left(msg.get("eta")) or (f"{min(done + 1, total)} of {total}" if total else ""))
        v["key"], v["verb"] = msg.get("cancel_key") or "", "cancels"
    elif msg.get("latched"):
        v["key"], v["verb"] = msg.get("stop_key") or "", "stops"
    else:
        v["key"], v["verb"] = "", "Let go to stop"
    if recording and msg.get("warning"):
        v["words"], v["more"], v["tone"] = msg["warning"], msg.get("more") or "", "warn"
        if msg.get("silent") and msg.get("mic_key"):
            v["dot"], v["key"], v["verb"] = "warnd", msg["mic_key"], "next mic"
    elif not v["words"]:
        v["tone"] = "muted"
        v["words"] = "Listening. The words appear at your first pause." if recording else "Transcribing…"
    if failed:
        v["left"] = f"{failed} part{'s are' if failed > 1 else ' is'} missing so far"
    elif recording and msg.get("t", 0) >= long_sec:
        v["left"] = f"{int(long_sec // 60)} min: a good moment to stop"
    return v


def clock(msg, since):
    """The timer: the recording's length, standing still once it has ended."""
    return msg.get("t", 0.0) + (since if msg.get("state", "recording") == "recording" else 0)


def leaves(ending, busy):
    """Whether the panel goes when its session does: unless it shows an ending,
    or a button's command still runs."""
    return not busy and (ending is None or bool(ending.get("busy")))


# "right": beside the bar's dictation icon. The others keep clear of the
# notifications (top right) and the battery warning (top centre), or not.
POSITIONS = {"right": ("RIGHT",), "left": ("LEFT",),
             "top-left": ("TOP", "LEFT"), "top": ("TOP",), "top-right": ("TOP", "RIGHT"),
             "bottom-left": ("BOTTOM", "LEFT"), "bottom": ("BOTTOM",), "bottom-right": ("BOTTOM", "RIGHT")}


class Overlay:
    def __init__(self, app, args):
        self.app, self.args = app, args
        self.msg, self.t_mono = {}, time.monotonic()
        self.ending = None
        self.child = None  # the command of a button
        self.closing = 0  # the timer that closes an ending
        self.minute, self.cue_until = 0, 0.0
        self.shown = None  # the words on screen, before they were cut
        self.wave = Wave(40)

        css = Gtk.CssProvider()
        try:
            css.load_from_path(args.css)
        except GLib.Error as err:
            print(f"dictate-overlay: {err}", file=sys.stderr)
        Gtk.StyleContext.add_provider_for_display(
            Gdk.Display.get_default(), css, Gtk.STYLE_PROVIDER_PRIORITY_USER)

        win = self.win = Gtk.Window(application=app, title="Dictation")
        win.add_css_class("dictation")
        win.set_decorated(False)
        win.set_resizable(False)
        win.set_focusable(False)
        win.set_can_focus(False)
        if LayerShell and LayerShell.is_supported():
            LayerShell.init_for_window(win)
            LayerShell.set_namespace(win, "dictation")
            LayerShell.set_layer(win, LayerShell.Layer.OVERLAY)
            LayerShell.set_keyboard_mode(win, LayerShell.KeyboardMode.NONE)
            for edge in (getattr(LayerShell.Edge, e) for e in POSITIONS[args.position]):
                LayerShell.set_anchor(win, edge, True)
                LayerShell.set_margin(win, edge, args.margin)

        root = self.box(Gtk.Orientation.VERTICAL, "panel")
        root.set_size_request(args.width, -1)
        win.set_child(root)

        head = self.box(Gtk.Orientation.HORIZONTAL, "head")
        self.dot = self.label("dot", "●")
        self.timer = self.label("timer", "00:00")
        self.title = self.label("title", grow=True)
        self.waves = Gtk.Overlay(hexpand=True, halign=Gtk.Align.END, valign=Gtk.Align.CENTER)
        for n, speech in enumerate((False, True)):
            area = Gtk.DrawingArea(content_width=40 * (BAR + GAP) - GAP, content_height=HEIGHT)
            area.add_css_class("speech" if speech else "sound")
            area.set_draw_func(self.draw_wave, speech)
            (self.waves.add_overlay if n else self.waves.set_child)(area)
        self.meter = Gtk.LevelBar(min_value=0, max_value=1, value=0, hexpand=True, valign=Gtk.Align.CENTER)
        for name in ("low", "high", "full"):
            self.meter.remove_offset_value(name)
        self.status = self.label("meta")
        for w in (self.dot, self.timer, self.title, self.waves, self.meter, self.status):
            head.append(w)

        self.text = self.box(Gtk.Orientation.VERTICAL, "text")
        self.words = self.label("words", grow=True, lines=3)
        self.more = self.label("more", grow=True)
        self.text.append(self.words)
        self.text.append(self.more)

        self.foot = self.box(Gtk.Orientation.HORIZONTAL, "foot")
        self.left = self.label("meta", grow=True)
        self.key = self.label("key")
        self.verb = self.label("meta")
        for w in (self.left, self.key, self.verb):
            self.foot.append(w)
        self.buttons = self.box(Gtk.Orientation.HORIZONTAL, "buttons")
        for w in (head, self.text, self.foot, self.buttons):
            root.append(w)

        # Two lines of words in any script, with or without a key below: the
        # panel keeps its size.
        self.key.set_text("X")
        self.more.set_visible(False)
        for part, probe in ((self.text, "Xg\nأ\u064cي"), (self.foot, "")):
            self.words.set_text(probe)
            part.set_size_request(-1, part.measure(Gtk.Orientation.VERTICAL, -1)[0])
        self.words.set_text("")
        win.connect("realize", lambda _: self.take_clicks(False))
        self.update({})
        win.present()
        GLib.timeout_add(250, self.tick)

    def box(self, orientation, cls):
        b = Gtk.Box(orientation=orientation)
        b.add_css_class(cls)
        return b

    def label(self, cls, text="", grow=False, lines=1):
        lab = Gtk.Label(label=text, xalign=0, hexpand=grow, ellipsize=Pango.EllipsizeMode.END)
        if grow:
            lab.set_max_width_chars(1)  # the panel's width decides, not the text
        else:
            lab.set_ellipsize(Pango.EllipsizeMode.NONE)
        if lines > 1:
            lab.set_wrap(True)
            lab.set_wrap_mode(Pango.WrapMode.WORD_CHAR)
            lab.set_lines(lines)
            lab.set_size_request(self.args.width // 2, -1)
        lab.add_css_class(cls)
        return lab

    def draw_wave(self, area, cr, _w, h, speech):
        c = area.get_color()
        cr.set_source_rgba(c.red, c.green, c.blue, c.alpha)
        for n, (level, said) in enumerate(self.wave.bars):
            if said == speech:
                tall = 3 + round(level * (h - 4))
                cr.rectangle(n * (BAR + GAP), (h - tall) / 2, BAR, tall)
        cr.fill()

    def take_clicks(self, on):
        """Pointer input passes through (an empty region) unless there are buttons."""
        surface = self.win.get_surface()
        if surface:
            import cairo
            surface.set_input_region(cairo.Region(cairo.RectangleInt(0, 0, 4096, 4096)) if on else cairo.Region())

    def fits(self, text):
        layout = self.words.create_pango_layout(text)
        layout.set_wrap(Pango.WrapMode.WORD_CHAR)
        layout.set_width((self.text.get_width() or self.args.width - 32) * Pango.SCALE)
        return layout.get_line_count() <= 2

    def say(self, text):
        self.words.set_text(text)
        self.words.set_xalign(1 if Pango.find_base_dir(text, -1) == Pango.Direction.RTL else 0)

    @staticmethod
    def style(widget, **classes):
        for cls, on in classes.items():
            (widget.add_css_class if on else widget.remove_css_class)(cls)

    def update(self, msg):
        if "ending" in msg:
            self.show_ending(msg["ending"])
        elif self.ending is None:
            self.show_session(msg)
        return False

    def show_session(self, msg):
        self.msg, self.t_mono = msg, time.monotonic()
        recording = msg.get("state", "recording") == "recording"
        v = view(msg, self.args.long_session_sec)
        if recording:
            self.wave.add(float(msg.get("level", 0)), bool(msg.get("speech")))
            self.waves.get_child().queue_draw()
            self.waves.get_last_child().queue_draw()
        self.meter.set_value(v["progress"])
        self.status.set_text(v["status"])
        if (v["words"], v["tone"]) != self.shown:
            self.shown = (v["words"], v["tone"])
            self.say(tail_words(v["words"], self.fits))
        self.more.set_text(v["more"])
        self.left.set_text(v["left"])
        self.key.set_text(v["key"])
        self.verb.set_text(v["verb"])
        for w, on in ((self.title, False), (self.waves, recording), (self.meter, not recording),
                      (self.status, bool(v["status"])), (self.more, bool(v["more"])),
                      (self.key, bool(v["key"])), (self.buttons, False)):
            w.set_visible(on)
        self.style(self.dot, wait=v["dot"] == "wait", warnd=v["dot"] == "warnd")
        self.style(self.timer, finishing=not recording)
        self.style(self.words, warn=v["tone"] == "warn", muted=v["tone"] == "muted")
        self.style(self.left, warn=v["left_warn"])
        self.tick()

    def show_ending(self, e):
        self.ending = e
        if self.closing:
            GLib.source_remove(self.closing)
        self.closing = GLib.timeout_add(e["ms"], self.close) if e.get("ms") else 0
        self.title.set_text(e.get("title", ""))
        self.status.set_text(e.get("right") or "")
        self.say(e.get("body") or "")
        for w, on in ((self.timer, False), (self.waves, False), (self.meter, False), (self.more, False),
                      (self.foot, False), (self.title, True), (self.status, bool(e.get("right"))),
                      (self.words, True), (self.buttons, bool(e.get("buttons")))):
            w.set_visible(on)
        for cls in ("done", "warnd", "wait"):
            self.style(self.dot, **{cls: e.get("dot") == cls})
        self.style(self.dot, dim=False)
        self.style(self.words, warn=False, muted=True)
        while self.buttons.get_first_child():
            self.buttons.remove(self.buttons.get_first_child())
        for n, b in enumerate(e.get("buttons") or []):
            button = Gtk.Button(label=b["label"], hexpand=True, focusable=False, can_focus=False)
            self.style(button, main=n == 0)
            button.connect("clicked", self.pressed, b.get("do"))
            self.buttons.append(button)
        self.take_clicks(bool(e.get("buttons")))

    def pressed(self, _button, do):
        if not do:
            self.close()
            return
        argv = self.ending["act"] + do
        self.show_ending({"title": "One moment…", "dot": "wait", "busy": True})
        threading.Thread(target=self.run, args=(argv,), daemon=True).start()

    def run(self, argv):
        """A button's command: what it prints is shown like stdin's messages."""
        env = {k: v for k, v in os.environ.items() if k != "LD_PRELOAD"}  # ours, not its
        told = False
        try:
            self.child = subprocess.Popen(argv, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, env=env)
            for line in self.child.stdout:
                try:
                    msg = json.loads(line)
                except ValueError:
                    continue
                told = told or not msg.get("ending", {}).get("busy")
                GLib.idle_add(self.update, msg)
            self.child.wait()
        except OSError as err:
            print(f"dictate-overlay: {err}", file=sys.stderr)
        self.child = None
        if not told:
            GLib.idle_add(self.update, {"ending": {
                "title": "That didn't work", "body": "The recording is safe: open “Dictation” in the launcher.",
                "dot": "warnd", "buttons": [{"label": "Close"}]}})

    def close(self, *_):
        self.closing = 0
        if self.child:
            self.child.terminate()
        self.app.quit()
        return False

    def session_over(self):
        if leaves(self.ending, self.child is not None):
            self.close()
        return False

    def tick(self):
        now = time.monotonic()
        waiting = self.msg.get("state", "recording") != "recording" if self.ending is None else bool(self.ending.get("busy"))
        # Waiting: the dot breathes, so a slow step doesn't look frozen.
        self.style(self.dot, dim=waiting and int(now) % 2 == 1)
        if self.ending is None:
            t = clock(self.msg, now - self.t_mono)
            self.timer.set_text(fmt(t))
            if int(t // 60) > self.minute:
                self.minute, self.cue_until = int(t // 60), now + 2.0
            self.style(self.timer, minute=now < self.cue_until, long=t >= self.args.long_session_sec)
        return True


def main():
    ap = argparse.ArgumentParser(prog="dictate-overlay")
    ap.add_argument("--css", default="")
    ap.add_argument("--width", type=int, default=300)
    ap.add_argument("--margin", type=int, default=8)
    ap.add_argument("--position", choices=sorted(POSITIONS), default="right")
    ap.add_argument("--long-session-sec", type=float, default=600)
    args = ap.parse_args()

    app = Gtk.Application(application_id=None)

    def reader(ov):
        for line in sys.stdin.buffer:
            try:
                msg = json.loads(line)
            except ValueError:
                continue
            GLib.idle_add(ov.update, msg)
        GLib.idle_add(ov.session_over)

    def activate(app):
        if Gdk.Display.get_default() is None:
            sys.exit("dictate-overlay: no display")
        app.hold()
        ov = Overlay(app, args)
        GLibUnix.signal_add(GLib.PRIORITY_DEFAULT, signal.SIGTERM, ov.close)
        threading.Thread(target=reader, args=(ov,), daemon=True).start()

    app.connect("activate", activate)
    app.run([])
    os._exit(0)  # the reader may still wait for stdin: Python would abort on it


if __name__ == "__main__":
    main()
