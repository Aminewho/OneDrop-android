"""
Test only (BenchActivity, run=video): can yt-dlp get an Instagram reel or a YouTube video on the
phone, with no account and no ffmpeg? The formats are picked as the feature will (README: "Next:
practising Instagram and YouTube videos"): the best up to 720p on the short side, a file with
both video and sound if it's as good, else the video alone and the sound alone, each kept as its
own file (yt-dlp would join them with ffmpeg, which the app doesn't have).
"""

import json
import os
import time

import yt_dlp

_COMMON = {
    "quiet": True,
    "no_warnings": True,
    "source_address": "0.0.0.0",
    "socket_timeout": 15,
}

MAX_SHORT_SIDE = 720
# Ties broken in this order: the codecs every Android phone decodes in hardware first.
_CODEC_RANK = {"avc1": 3, "h264": 3, "vp9": 2, "vp09": 2, "av01": 1}


def _has_video(f):
    return f.get("vcodec") not in (None, "none")


def _has_audio(f):
    # Instagram and YouTube both say "none" for a stream without sound; unknown (None) counts as sound.
    return f.get("acodec") != "none"


def _short_side(f):
    sides = [s for s in (f.get("width"), f.get("height")) if s]
    return min(sides) if sides else 0


def _codec_rank(f):
    codec = (f.get("vcodec") or "").split(".")[0].lower()
    return _CODEC_RANK.get(codec, 0)


def _video_key(f):
    # A plain file before one in pieces (HLS, m3u8): on YouTube the pieces come from another client,
    # refused more often (503), and are many requests instead of one.
    direct = f.get("protocol") in ("https", "http")
    return (_short_side(f), direct, _codec_rank(f), f.get("tbr") or 0)


def _describe(f):
    return {
        "id": f.get("format_id"),
        "ext": f.get("ext"),
        "vcodec": f.get("vcodec"),
        "acodec": f.get("acodec"),
        "width": f.get("width"),
        "height": f.get("height"),
        "tbr": f.get("tbr"),
        "abr": f.get("abr"),
    }


def _choose(formats):
    """The formats to download: one file with both if it's as good, else the video and the sound."""
    video = [f for f in formats if _has_video(f)]
    both = [f for f in video if _has_audio(f)]
    video_only = [f for f in video if not _has_audio(f)]
    audio_only = [f for f in formats if not _has_video(f) and _has_audio(f)]
    fits = lambda fs: [f for f in fs if 0 < _short_side(f) <= MAX_SHORT_SIDE] or [f for f in fs if _short_side(f) == 0]
    best_both = max(fits(both), key=_video_key, default=None)
    best_video = max(fits(video_only), key=_video_key, default=None)
    best_audio = max(audio_only, key=lambda f: (f.get("abr") or f.get("tbr") or 0), default=None)
    seen = {
        "both_sides": sorted({_short_side(f) for f in both}),
        "video_only_sides": sorted({_short_side(f) for f in video_only}),
        "audio_only": len(audio_only),
    }
    if best_both and (not best_video or not best_audio or _short_side(best_both) >= _short_side(best_video)):
        return [best_both], seen
    if best_video and best_audio:
        return [best_video, best_audio], seen
    return [], seen


def probe(url, out_dir, verify=True):
    result = {"url": url}
    t0 = time.time()

    def select(ctx):
        # Called by yt-dlp between reading the page and downloading, in the same session: YouTube
        # refuses its file addresses (403) to a later session, and reading twice costs time.
        chosen, seen = _choose(ctx["formats"])
        result.update(seen, info_s=round(time.time() - t0, 2), chosen=[_describe(f) for f in chosen])
        if not chosen:
            raise yt_dlp.utils.DownloadError("no usable format")
        yield from chosen

    try:
        opts = dict(
            _COMMON,
            format=select,
            outtmpl=os.path.join(out_dir, "%(id)s.%(format_id)s.%(ext)s"),
            nopart=True,
            restrictfilenames=True,
        )
        if not verify:
            opts["nocheckcertificate"] = True
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(url, download=True)
        if info.get("_type") == "playlist":  # a search ("ytsearch1:...") or a post of several videos
            info = next(e for e in info.get("entries") or [] if e)
        description = (info.get("description") or "").strip()
        result.update({
            "extractor": info.get("extractor_key"),
            "id": info.get("id"),
            "title": info.get("title"),
            "uploader": info.get("channel") or info.get("uploader"),
            "uploader_id": info.get("uploader_id"),
            "caption": description.splitlines()[0][:80] if description else None,
            "duration": info.get("duration"),
            "thumbnail": bool(info.get("thumbnail")),
            "download_s": round(time.time() - t0 - result.get("info_s", 0), 2),
        })
        prefix = f"{info.get('id')}."
        result["files"] = sorted(os.path.join(out_dir, n) for n in os.listdir(out_dir) if n.startswith(prefix))
        result["ok"] = len(result["files"]) == len(result.get("chosen", []))
        if not result["ok"]:
            result["error"] = f"{len(result['files'])} file(s) for {len(result.get('chosen', []))} format(s)"
    except Exception as e:  # noqa: BLE001 (a test: every failure is a result)
        result["ok"] = False
        result["error"] = str(e)[:300]
    result["total_s"] = round(time.time() - t0, 2)
    return json.dumps(result)
