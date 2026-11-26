"""Мост Kotlin <-> yt-dlp (Chaquopy). yt-dlp запускается прямо в процессе приложения.

Версия yt-dlp: ставится pip-ом при сборке (см. app/build.gradle.kts), а кнопка «Обновить yt-dlp»
скачивает свежую master-сборку (zipapp) в filesDir/ytdlp/yt-dlp.zip и подключает её поверх встроенной.

Скорость: JS-рантайма на Android нет, поэтому yt-dlp сам выбирает клиент без JS (visionos) —
никаких запусков quickjs/node на каждое видео.
"""
import glob
import importlib
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.request
import zipfile

_cfg = {"files": None, "cache": None, "ffmpeg": None, "ld": None}
_yt = None
_lock = threading.RLock()
_cancel = {}
_procs = {}
_VERSION_RE = re.compile(r"__version__\s*=\s*['\"]([^'\"]+)['\"]")
MAX_TRACK_SECONDS = 12 * 60


class Cancelled(Exception):
    pass


class _Collect:
    """Логгер yt-dlp: молчит, но запоминает предупреждения/ошибки — они попадают в сообщение об ошибке."""
    def __init__(self):
        self.lines = []

    def debug(self, msg): pass
    def info(self, msg): pass

    def warning(self, msg):
        self.lines.append(str(msg))

    def error(self, msg):
        self.lines.append(str(msg))

    def tail(self, n=3):
        return " | ".join(l.replace("\n", " ")[:160] for l in self.lines[-n:])


def _last_line(e):
    lines = [l for l in str(e).splitlines() if l.strip()]
    return (lines[-1] if lines else type(e).__name__)[:220]


def configure(files_dir, cache_dir, ffmpeg_bin, ld_path):
    _cfg.update(files=files_dir, cache=cache_dir, ffmpeg=ffmpeg_bin, ld=ld_path)
    os.makedirs(cache_dir, exist_ok=True)


# ----------------------------------------------------------------------------- загрузка yt-dlp

def _override_path():
    return os.path.join(_cfg["files"], "ytdlp", "yt-dlp.zip")


def _zip_version(path):
    try:
        with zipfile.ZipFile(path) as z:
            return _VERSION_RE.search(z.read("yt_dlp/version.py").decode()).group(1)
    except Exception:
        return None


def _vkey(v):
    return tuple(int(x) for x in re.findall(r"\d+", v or "0"))[:4]


def _purge(path=None):
    for name in [m for m in sys.modules if m == "yt_dlp" or m.startswith("yt_dlp.") or m.startswith("yt_dlp_ejs")]:
        del sys.modules[name]
    if path:
        sys.path_importer_cache.pop(path, None)
    importlib.invalidate_caches()


def load():
    """Возвращает модуль yt_dlp: встроенный или скачанный (что новее)."""
    global _yt
    with _lock:
        if _yt is not None:
            return _yt
        ov = _override_path()
        bundled_ver = None
        try:
            import yt_dlp as bundled
            from yt_dlp.version import __version__ as bundled_ver
            _yt = bundled
        except ImportError:
            _yt = None
        ov_ver = _zip_version(ov) if os.path.exists(ov) else None
        if ov_ver and (_yt is None or _vkey(ov_ver) > _vkey(bundled_ver)):
            _purge(ov)
            sys.path.insert(0, ov)
            try:
                import yt_dlp as newer
                _yt = newer
            except Exception:
                sys.path.remove(ov)
                _purge(ov)
                import yt_dlp as fallback
                _yt = fallback
        if _yt is None:
            raise RuntimeError("yt-dlp не найден")
        return _yt


def version():
    from_mod = load()
    return from_mod.version.__version__


def update(channel="master", proxy=None):
    """Скачивает свежий yt-dlp (zipapp) и подключает его. Возвращает версию."""
    global _yt
    repo = {"stable": "yt-dlp", "nightly": "yt-dlp-nightly-builds", "master": "yt-dlp-master-builds"}[channel]
    url = "https://github.com/yt-dlp/%s/releases/latest/download/yt-dlp" % repo
    dest = _override_path()
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    tmp = dest + ".part"
    req = urllib.request.Request(url, headers={"User-Agent": "OfflineTube"})
    opener = urllib.request.build_opener()
    if proxy and proxy.lower().startswith("http"):
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({"http": proxy, "https": proxy}))
    with opener.open(req, timeout=60) as r, open(tmp, "wb") as f:
        shutil.copyfileobj(r, f)
    if not _zip_version(tmp):
        os.remove(tmp)
        raise RuntimeError("Скачанный файл не похож на yt-dlp")
    with _lock:
        os.replace(tmp, dest)
        sys.path[:] = [p for p in sys.path if p != dest]
        _yt = None
        _purge(dest)
        load()
    return version()


# ----------------------------------------------------------------------------- вспомогательное

def _base_opts(cookies=None, proxy=None):
    o = {
        "quiet": True,
        "no_warnings": True,
        "noprogress": True,
        "logger": _Collect(),
        "socket_timeout": 20,
        "retries": 5,
        "extractor_retries": 3,
        "fragment_retries": 5,
        "cachedir": _cfg["cache"],
    }
    if cookies:
        o["cookiefile"] = cookies
    if proxy:
        o["proxy"] = proxy
    return o


def extract_flat(url, cookies=None, proxy=None):
    """Список элементов плейлиста/ленты без запросов по каждому видео. Возвращает JSON."""
    yt = load()
    opts = _base_opts(cookies, proxy)
    opts.update(extract_flat="in_playlist", skip_download=True)
    entries = []
    with yt.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(url, download=False)
        for e in (info.get("entries") or []):
            if not e:
                continue
            entries.append({k: e.get(k) for k in ("id", "title", "url", "channel", "uploader", "duration")})
        head = {"title": info.get("title"), "uploader": info.get("uploader") or info.get("channel")}
    head["entries"] = entries
    return json.dumps(head)


def cancel(task_id):
    ev = _cancel.get(task_id)
    if ev is not None:
        ev.set()
    p = _procs.get(task_id)
    if p is not None:
        try:
            p.kill()
        except Exception:
            pass


def ffmpeg_check():
    """Пустая строка, если ffmpeg запускается; иначе текст ошибки."""
    try:
        r = subprocess.run([_cfg["ffmpeg"], "-version"], env=_ff_env(), stdin=subprocess.DEVNULL,
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=30)
        if r.returncode == 0:
            return ""
        return r.stdout.decode("utf-8", "replace").strip()[-300:]
    except Exception as e:
        return str(e)


def _run_ffmpeg(args, task_id, timeout):
    env = dict(os.environ)
    old = env.get("LD_LIBRARY_PATH")
    env["LD_LIBRARY_PATH"] = _cfg["ld"] + (":" + old if old else "")
    p = subprocess.Popen([_cfg["ffmpeg"], "-hide_banner", "-nostdin", "-y"] + args,
                         stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=env)
    _procs[task_id] = p
    try:
        out, _ = p.communicate(timeout=timeout)
    except subprocess.TimeoutExpired:
        p.kill()
        p.communicate()
        raise RuntimeError("ffmpeg: таймаут")
    finally:
        _procs.pop(task_id, None)
    if _cancel.get(task_id) is not None and _cancel[task_id].is_set():
        raise Cancelled()
    if p.returncode != 0:
        raise RuntimeError("ffmpeg: " + out.decode("utf-8", "replace")[-300:])


# ----------------------------------------------------------------------------- скачивание

def download(video_id, out_dir, title, artist, embed_cover, task_id, progress, cookies=None, qjs=None, proxy=None):
    """Скачивает аудио и конвертирует в out_dir/<video_id>.mp3. progress — java DoubleConsumer (0..100).

    cookies=None  → быстрый путь: клиент без авторизации и без JS (visionos).
    cookies=path  → с авторизацией (закрытые/возрастные видео). Клиентам с cookies нужен JS-рантайм: qjs=путь к libqjs.so.
    """
    yt = load()
    ev = threading.Event()
    _cancel[task_id] = ev
    tmp = os.path.join(out_dir, ".tmp-" + video_id)
    shutil.rmtree(tmp, ignore_errors=True)
    os.makedirs(tmp)
    started = time.time()

    def hook(d):
        if ev.is_set():
            raise Cancelled()
        if time.time() - started > MAX_TRACK_SECONDS:
            raise Cancelled()
        if d.get("status") == "downloading" and progress is not None:
            total = d.get("total_bytes") or d.get("total_bytes_estimate")
            if total:
                progress.accept(float(d.get("downloaded_bytes") or 0) * 90.0 / total)

    base = _base_opts(cookies, proxy)
    if cookies and qjs:
        base["js_runtimes"] = {"quickjs": {"path": qjs}}
        base["remote_components"] = ["ejs:github"]
    base.update({
        "format": "bestaudio[ext=m4a]/bestaudio/best",
        "outtmpl": os.path.join(tmp, "%(id)s.%(ext)s"),
        "noplaylist": True,
        "writethumbnail": bool(embed_cover),
        "concurrent_fragment_downloads": 4,
        "progress_hooks": [hook],
    })
    # Без cookies пробуем по очереди клиенты, которым не нужны ни JS, ни PO-токен.
    # С cookies — клиенты по умолчанию (нужен JS-рантайм qjs).
    if cookies:
        attempts = [("cookies", {})]
    else:
        # ios_producer: без JS и PO-токена, быстрый (~2 c). visionos — запасной (на «грязных» IP упирается в проверку на бота)
        attempts = [
            ("ios_producer", {"extractor_args": {"youtube": {"player_client": ["ios_producer"]}}}),
            ("visionos", {"extractor_args": {"youtube": {"player_client": ["visionos"]}}, "extractor_retries": 1}),
            ("авто", {"extractor_retries": 1}),
        ]
    try:
        errors = []
        info = None
        for label, extra in attempts:
            coll = _Collect()
            o = dict(base)
            o.update(extra)
            o["logger"] = coll
            try:
                with yt.YoutubeDL(o) as ydl:
                    info = ydl.extract_info("https://www.youtube.com/watch?v=" + video_id, download=True)
                break
            except BaseException as e:
                if ev.is_set() or isinstance(e, Cancelled):
                    raise Cancelled()
                errors.append("[%s] %s%s" % (label, _last_line(e), (" {" + coll.tail() + "}") if coll.lines else ""))
                shutil.rmtree(tmp, ignore_errors=True)
                os.makedirs(tmp, exist_ok=True)
        if info is None:
            raise RuntimeError(" || ".join(errors))
        if ev.is_set():
            raise Cancelled()
        audio = info["requested_downloads"][0]["filepath"]

        cover = None
        if embed_cover:
            for p in glob.glob(os.path.join(tmp, video_id + ".*")):
                if p != audio and p.lower().rsplit(".", 1)[-1] in ("jpg", "jpeg", "png", "webp"):
                    sq = os.path.join(tmp, "cover.jpg")
                    try:
                        _run_ffmpeg(["-i", p, "-vf", "crop='min(iw,ih)':'min(iw,ih)',scale=500:500",
                                     "-frames:v", "1", "-q:v", "3", sq], task_id, 60)
                        cover = sq
                    except Cancelled:
                        raise
                    except Exception:
                        cover = None
                    break

        out_tmp = os.path.join(tmp, video_id + ".mp3")
        args = ["-i", audio]
        if cover:
            args += ["-i", cover, "-map", "0:a:0", "-map", "1:v:0", "-c:v", "copy",
                     "-metadata:s:v", "title=Cover", "-metadata:s:v", "comment=Cover (front)"]
        else:
            args += ["-map", "0:a:0", "-vn"]
        args += ["-map_metadata", "-1", "-c:a", "libmp3lame", "-q:a", "2", "-id3v2_version", "3"]
        if title:
            args += ["-metadata", "title=" + title]
        if artist:
            args += ["-metadata", "artist=" + artist]
        args.append(out_tmp)
        _run_ffmpeg(args, task_id, 240)

        final = os.path.join(out_dir, video_id + ".mp3")
        os.replace(out_tmp, final)
        if progress is not None:
            progress.accept(100.0)
        return final
    finally:
        _cancel.pop(task_id, None)
        shutil.rmtree(tmp, ignore_errors=True)


# ----------------------------------------------------------------------------- диагностика

def _ff_env():
    env = dict(os.environ)
    old = env.get("LD_LIBRARY_PATH")
    env["LD_LIBRARY_PATH"] = _cfg["ld"] + (":" + old if old else "")
    return env


def diagnose(video_id, cookies=None, qjs=None, proxy=None):
    """Проверка окружения и извлечения форматов. Возвращает текстовый отчёт."""
    out = []
    yt = load()
    out.append("yt-dlp: " + yt.version.__version__)
    out.append("python: " + sys.version.split()[0])

    # недостающие библиотеки ffmpeg (разбор ELF)
    miss = _missing_libs()
    out.append("ffmpeg: не хватает библиотек: " + (", ".join(miss) if miss else "нет"))
    # ffmpeg
    try:
        r = subprocess.run([_cfg["ffmpeg"], "-hide_banner", "-encoders"], env=_ff_env(), stdin=subprocess.DEVNULL,
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=30)
        text = r.stdout.decode("utf-8", "replace")
        if r.returncode == 0:
            out.append("ffmpeg: OK, libmp3lame: " + ("есть" if "libmp3lame" in text else "НЕТ"))
        else:
            out.append("ffmpeg: ОШИБКА rc=%d: %s" % (r.returncode, text.strip()[-300:]))
    except Exception as e:
        out.append("ffmpeg: не запустился: %s" % e)
    out.append("ffmpeg путь: %s (%s)" % (_cfg["ffmpeg"], "есть" if os.path.exists(_cfg["ffmpeg"]) else "НЕТ ФАЙЛА"))

    # qjs
    if qjs and os.path.exists(qjs):
        try:
            r = subprocess.run([qjs, "--help"], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                               stderr=subprocess.STDOUT, timeout=20)
            first = r.stdout.decode("utf-8", "replace").strip().splitlines()
            out.append("libqjs.so: rc=%d %s" % (r.returncode, first[0] if first else ""))
        except Exception as e:
            out.append("libqjs.so: не запустился: %s" % e)
    else:
        out.append("libqjs.so: НЕТ (запасной путь с cookies работать не будет)")
    out.append("cookies: " + ("есть" if cookies else "нет"))

    # извлечение форматов разными способами
    out.append("proxy: " + (_mask(proxy) if proxy else "нет"))
    cases = [("без cookies, ios_producer", None, {"extractor_args": {"youtube": {"player_client": ["ios_producer"]}}}),
             ("без cookies, visionos", None, {"extractor_args": {"youtube": {"player_client": ["visionos"]}}, "extractor_retries": 1})]
    if cookies:
        extra = {}
        if qjs:
            extra = {"js_runtimes": {"quickjs": {"path": qjs}}, "remote_components": ["ejs:github"]}
        cases.append(("с cookies" + (" + quickjs" if qjs else " (без JS)"), cookies, extra))
    if proxy:
        cases.append(("без cookies, через прокси", None, {"proxy": proxy}))
    for label, ck, extra in cases:
        coll = _Collect()
        o = _base_opts(ck)
        o.update(skip_download=True, ignore_no_formats_error=True, logger=coll)
        o.update(extra)
        t0 = time.time()
        try:
            with yt.YoutubeDL(o) as ydl:
                info = ydl.extract_info("https://www.youtube.com/watch?v=" + video_id, download=False)
            fmts = info.get("formats") or []
            audio = [f for f in fmts if f.get("vcodec") in (None, "none") and f.get("acodec") not in (None, "none")]
            kinds = sorted({"%s/%s" % (f.get("ext"), f.get("protocol")) for f in audio})[:5]
            out.append("[%s] %.1f c: форматов %d, аудио %d %s" % (label, time.time() - t0, len(fmts), len(audio), kinds))
        except Exception as e:
            out.append("[%s] %.1f c: ОШИБКА %s" % (label, time.time() - t0, _last_line(e)))
        if coll.lines:
            out.append("    предупреждения: " + coll.tail(4))
    return "\n".join(out)


def _mask(proxy):
    m = re.match(r"^([a-z0-9]+://)(?:[^@/]*@)?(.*)$", proxy or "", re.I)
    return (m.group(1) + ("***@" if "@" in proxy else "") + m.group(2)) if m else "?"


def _elf_needed(path):
    import struct
    d = open(path, "rb").read()
    if d[:4] != b"\x7fELF" or d[4] != 2:
        return []
    phoff = struct.unpack_from("<Q", d, 0x20)[0]
    phentsize, phnum = struct.unpack_from("<HH", d, 0x36)
    loads, dyn = [], None
    for i in range(phnum):
        o = phoff + i * phentsize
        ptype, _, poff, pva, _, pfsz, _, _ = struct.unpack_from("<IIQQQQQQ", d, o)
        if ptype == 1:
            loads.append((pva, poff, pfsz))
        elif ptype == 2:
            dyn = (poff, pfsz)
    if not dyn:
        return []

    def v2o(v):
        for va, off, sz in loads:
            if va <= v < va + sz:
                return off + v - va
        return 0

    ents, strtab = [], 0
    for i in range(dyn[1] // 16):
        tag, val = struct.unpack_from("<qQ", d, dyn[0] + i * 16)
        if tag == 0:
            break
        ents.append((tag, val))
        if tag == 5:
            strtab = v2o(val)
    res = []
    for tag, val in ents:
        if tag == 1:
            e = d.index(b"\0", strtab + val)
            res.append(d[strtab + val:e].decode())
    return res


def _missing_libs():
    dirs = [p for p in (_cfg["ld"] or "").split(":") if p]
    have = set()
    for d in dirs:
        if os.path.isdir(d):
            have.update(os.listdir(d))
    sysdirs = ["/system/lib64", "/system/lib", "/apex/com.android.runtime/lib64/bionic",
               "/apex/com.android.runtime/lib/bionic", "/vendor/lib64"]
    files = [_cfg["ffmpeg"]]
    for d in dirs:
        if os.path.isdir(d):
            files += [os.path.join(d, f) for f in os.listdir(d) if ".so" in f]
    missing = set()
    for f in files:
        try:
            for n in _elf_needed(f):
                if n in have or any(os.path.exists(os.path.join(sd, n)) for sd in sysdirs):
                    continue
                missing.add(n)
        except Exception:
            pass
    return sorted(missing)
