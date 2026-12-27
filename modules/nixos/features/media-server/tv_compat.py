"""media-tv-compat: re-encode videos the TV can't play as they are.

Moonfin on the Samsung TV plays H.264 and AV1 files directly; anything else
(YouTube's VP9) went through Jellyfin's live transcode, which errored on the
TV. This re-encodes the main video stream once to H.264 (NVENC, or libx264
without a GPU), keeps audio, subtitles and the embedded thumbnail as they
are, checks the result and only then replaces the file.

  media-tv-compat FILE...                      convert these (no-op when fine)
  media-tv-compat media_downloaded JSON        Pinchflat's lifecycle hook

Never fails the hook: errors are printed and the original stays.
"""

import json
import os
import pathlib
import shutil
import subprocess
import sys

TV_VIDEO = frozenset({"h264", "av1"})
PINCHFLAT_EVENTS = frozenset({"media_downloaded", "media_deleted", "media_pre_download", "app_init"})
# H.264 needs about 1.5x VP9's bitrate for the same picture; bounds keep a
# concert (mostly static) small and a busy one watchable.
FACTOR, MIN_KBPS, MAX_KBPS, DEFAULT_KBPS = 1.5, 1500, 4000, 2500
FFMPEG = os.environ.get("TV_COMPAT_FFMPEG", "ffmpeg")
FFPROBE = os.environ.get("TV_COMPAT_FFPROBE", "ffprobe")
NVENC = os.environ.get("TV_COMPAT_NVENC", "1") == "1"


class ConvertError(Exception):
    pass


def ffprobe(path):
    out = subprocess.run(
        [FFPROBE, "-v", "error", "-show_entries", "stream=index,codec_type,codec_name:stream_disposition=attached_pic:format=bit_rate,duration", "-of", "json", path],
        check=True,
        capture_output=True,
        text=True,
    ).stdout
    return json.loads(out)


def _pic(s):
    return bool((s.get("disposition") or {}).get("attached_pic"))


def plan(probe):
    """None when the file plays on the TV as is (or has no video), else the
    stream layout and target bitrate for the re-encode."""
    ss = probe.get("streams") or []
    video = [s for s in ss if s.get("codec_type") == "video" and not _pic(s)]
    if not video or video[0].get("codec_name") in TV_VIDEO:
        return None
    main = video[0]["index"]
    try:
        kbps = int(int((probe.get("format") or {})["bit_rate"]) * FACTOR / 1000)
        kbps = max(MIN_KBPS, min(MAX_KBPS, kbps))
    except (KeyError, TypeError, ValueError):
        kbps = DEFAULT_KBPS
    return {
        "video": main,
        "copy": [s["index"] for s in ss if s.get("codec_type") in ("audio", "subtitle")],
        "pictures": [s["index"] for s in ss if s.get("codec_type") == "video" and _pic(s)],
        "kbps": kbps,
    }


def command(ffmpeg, src, dst, p, nvenc):
    cmd = [ffmpeg, "-hide_banner", "-loglevel", "error", "-nostdin", "-y"]
    if nvenc:
        cmd += ["-hwaccel", "cuda", "-hwaccel_output_format", "cuda"]
    cmd += ["-i", src]
    for i in [p["video"], *p["copy"], *p["pictures"]]:
        cmd += ["-map", f"0:{i}"]
    cmd += ["-c", "copy"]
    k = p["kbps"]
    if nvenc:
        cmd += ["-c:v:0", "h264_nvenc", "-preset", "p6", "-tune", "hq", "-multipass", "fullres", "-rc", "vbr"]
    else:
        cmd += ["-c:v:0", "libx264", "-preset", "medium", "-pix_fmt:v:0", "yuv420p"]
    cmd += ["-b:v:0", f"{k}k", "-maxrate:v:0", f"{int(k * 1.6)}k", "-bufsize:v:0", f"{k * 3}k", "-profile:v:0", "high"]
    for n in range(len(p["pictures"])):
        cmd += [f"-disposition:v:{n + 1}", "attached_pic"]
    return cmd + ["-movflags", "+faststart", dst]


def convert(path, probe=ffprobe, run=None, ffmpeg=FFMPEG, nvenc=NVENC):
    """Re-encode `path` in place if needed. True when converted, False when
    it already plays on the TV. Raises ConvertError (original kept)."""
    p = plan(probe(path))
    if p is None:
        return False
    src = pathlib.Path(path)
    tmp = src.with_name(f".{src.stem}.tv-compat{src.suffix}")
    run = run or (lambda cmd: subprocess.run(cmd, check=True))
    try:
        run(command(ffmpeg, str(src), str(tmp), p, nvenc))
        before = float((probe(str(src)).get("format") or {}).get("duration") or 0)
        after_probe = probe(str(tmp))
        after = float((after_probe.get("format") or {}).get("duration") or 0)
        if plan(after_probe) is not None or (before and abs(before - after) > 2):
            raise ConvertError(f"{path}: result looks wrong ({after:.0f}s of {before:.0f}s)")
        shutil.copymode(src, tmp)
        os.replace(tmp, src)
    except (subprocess.CalledProcessError, OSError, ValueError) as e:
        raise ConvertError(f"{path}: {e}") from e
    finally:
        tmp.unlink(missing_ok=True)
    return True


def files_from_args(args):
    if args and args[0] in PINCHFLAT_EVENTS:
        if args[0] != "media_downloaded" or len(args) < 2:
            return []
        try:
            f = json.loads(args[1]).get("media_filepath")
        except (ValueError, AttributeError):
            return []
        return [f] if f else []
    return list(args)


def main(argv=None):
    args = sys.argv[1:] if argv is None else argv
    hook = bool(args) and args[0] in PINCHFLAT_EVENTS
    ok = True
    for f in files_from_args(args):
        try:
            print(f"tv-compat: {'converted' if convert(f) else 'already fine'}: {f}", flush=True)
        except ConvertError as e:
            print(f"tv-compat: FAILED, original kept: {e}", file=sys.stderr, flush=True)
            ok = False
    # A hook run never fails Pinchflat's download.
    return 0 if ok or hook else 1


if __name__ == "__main__":
    sys.exit(main())
