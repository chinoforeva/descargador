"""Motor de descarga (sin interfaz). Usa yt-dlp + ffmpeg (+ deno para YouTube)."""
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

MODOS = {
    "max": "Máxima calidad",
    "compat": "Compatible (MP4 H.264)",
    "audio": "Solo audio (MP3)",
}

RAW = "https://raw.githubusercontent.com/chinoforeva/descargador/main/pc/"
ARCHIVOS_APP = ["motor.py", "descargador.py", "descargador.ico", "VERSION"]
CARPETA_APP = Path(__file__).resolve().parent

URL_RE = re.compile(r"https?://[^\s<>\"']+")


def preparar_path():
    """Añade al PATH las carpetas donde winget deja ffmpeg y deno."""
    extra = [Path(__file__).resolve().parent / "bin", Path.home() / ".deno" / "bin"]
    local = os.environ.get("LOCALAPPDATA")
    if local:
        winget = Path(local) / "Microsoft" / "WinGet"
        extra.append(winget / "Links")
        paquetes = winget / "Packages"
        if paquetes.exists():
            extra += list(paquetes.glob("Gyan.FFmpeg*/*/bin"))
            extra += list(paquetes.glob("DenoLand.Deno*"))
    rutas = [str(p) for p in extra if p.exists()]
    os.environ["PATH"] = os.pathsep.join(rutas + [os.environ.get("PATH", "")])


def herramientas():
    return {"ffmpeg": shutil.which("ffmpeg"), "deno": shutil.which("deno")}


def actualizar_motor():
    """Actualiza yt-dlp (las webs cambian a menudo). Devuelve texto de resultado."""
    flags = 0x08000000 if os.name == "nt" else 0  # CREATE_NO_WINDOW
    exe = sys.executable
    if exe.lower().endswith("pythonw.exe"):
        exe = exe[:-11] + "python.exe"
    try:
        r = subprocess.run(
            [exe, "-m", "pip", "install", "-U", "-q", "--disable-pip-version-check", "yt-dlp[default]"],
            capture_output=True, text=True, timeout=180, creationflags=flags,
        )
        return "Motor actualizado" if r.returncode == 0 else "No se pudo actualizar el motor: " + r.stderr[-300:]
    except Exception as e:  # sin internet, etc.
        return f"No se pudo actualizar el motor: {e}"


def extraer_urls(texto):
    vistos, urls = set(), []
    for u in URL_RE.findall(texto or ""):
        u = u.rstrip(").,;]")
        if u not in vistos:
            vistos.add(u)
            urls.append(u)
    return urls


def opciones(modo, carpeta, navegador=None, on_progreso=None, on_log=None, lista=False, url=""):
    class Logger:
        def debug(self, msg):
            if not on_log or msg.startswith("[debug]"):
                return
            if "has already been recorded in the archive" in msg:
                on_log("Ya lo tienes, se omite: " + msg.split("[download]")[-1].split(":")[0].strip())
            elif "[download]" not in msg:
                on_log(msg)

        def info(self, msg):
            self.debug(msg)

        def warning(self, msg):
            if on_log:
                on_log("Aviso: " + msg)

        def error(self, msg):
            if on_log:
                on_log(msg)

    def hook(d):
        if on_progreso:
            on_progreso(d)

    def pp_hook(d):
        if on_log and d.get("status") == "started":
            on_log({"Merger": "Uniendo vídeo y audio…",
                    "FFmpegExtractAudio": "Convirtiendo a MP3…",
                    "FFmpegVideoRemuxer": "Pasando a MP4…",
                    "EmbedThumbnail": "Añadiendo la portada…",
                    "FFmpegMetadata": "Añadiendo los metadatos…"}.get(d.get("postprocessor"), "Procesando…"))

    # Las mismas opciones que se usarían en la línea de comandos de yt-dlp
    args = [
        "--no-mtime", "--windows-filenames", "--concurrent-fragments", "4",
        "--retries", "10", "--fragment-retries", "10",
        # metadatos completos y portada en la máxima calidad dentro del archivo
        "--embed-metadata", "--embed-thumbnail", "--convert-thumbnails", "jpg",
        "--replace-in-metadata", "uploader", " - Topic$", "",
        "--parse-metadata", "%(artist,creator,uploader)s:%(meta_artist)s",
        # lo ya descargado se apunta aquí y no se vuelve a bajar
        "--download-archive", str(Path(carpeta) / ".ya_descargados.txt"),
    ]
    args.append("--yes-playlist" if lista else "--no-playlist")
    # TikTok da a la vez el vídeo con marca de agua y el limpio: nos quedamos con el limpio
    fmt = ("bv*[format_note!*=watermark]+ba/b[format_note!*=watermark]/bv*+ba/b"
           if "tiktok.com" in url.lower() else "bv*+ba/b")
    if lista:  # en listas: álbum = nombre de la lista (si no tiene uno propio) y número de pista
        args += ["--parse-metadata", "%(album,playlist_title)s:%(meta_album)s",
                 "--parse-metadata", "%(playlist_index)s:%(meta_track)s"]
    if modo == "audio":
        args += ["-f", "ba/b", "-x", "--audio-format", "mp3", "--audio-quality", "0",
                 "--ppa", "ThumbnailsConvertor+FFmpeg_o:-c:v mjpeg -qmin 1 -qscale:v 1 "
                          "-vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\""]
    elif modo == "compat":
        args += ["-f", fmt, "-S", "vcodec:h264,res,fps,acodec:aac",
                 "--merge-output-format", "mp4", "--remux-video", "mp4"]
    else:  # máxima calidad, siempre en MP4 (sin volver a comprimir)
        args += ["-f", fmt, "--merge-output-format", "mp4", "--remux-video", "mp4"]
    if navegador:
        args += ["--cookies-from-browser", navegador.lower()]

    import yt_dlp
    o = yt_dlp.parse_options(args).ydl_opts
    o.update({
        "paths": {"home": str(carpeta)},
        "outtmpl": {"default": "%(title).150B.%(ext)s"},
        "noprogress": True,
        "logger": Logger(),
        "progress_hooks": [hook],
        "postprocessor_hooks": [pp_hook],
    })
    return o


def es_lista(url):
    """Enlace de una lista de YouTube (o de un vídeo dentro de una lista)."""
    return ("youtube.com" in url or "youtu.be" in url) and re.search(r"[?&]list=", url) is not None


def solo_lista(url):
    """Enlace que es solo la lista, sin un vídeo concreto."""
    return es_lista(url) and not re.search(r"[?&]v=|youtu\.be/", url)


def descargar(url, modo, carpeta, navegador=None, on_progreso=None, on_log=None, lista=None):
    import yt_dlp  # se importa tarde para usar la versión recién actualizada

    Path(carpeta).mkdir(parents=True, exist_ok=True)
    if lista is None:
        lista = solo_lista(url)
    with yt_dlp.YoutubeDL(opciones(modo, carpeta, navegador, on_progreso, on_log, lista, url)) as ydl:
        info = ydl.extract_info(url, download=True)
        return (info or {}).get("title") or url


# ---------- actualizaciones de la propia app ----------
def version_app():
    try:
        return int((CARPETA_APP / "VERSION").read_text().strip())
    except Exception:
        return 0


def version_publicada():
    """Número de versión publicado en GitHub, o None si no se puede consultar."""
    import urllib.request
    try:
        with urllib.request.urlopen(RAW + "VERSION", timeout=10) as r:
            return int(r.read().decode().strip())
    except Exception:
        return None


def actualizar_app():
    """Descarga todos los archivos y solo los sustituye si han llegado bien."""
    import urllib.request
    nuevos = {}
    for nombre in ARCHIVOS_APP:
        with urllib.request.urlopen(RAW + nombre, timeout=30) as r:
            datos = r.read()
        if not datos:
            raise IOError(f"{nombre} llegó vacío")
        nuevos[nombre] = datos
    for nombre, datos in nuevos.items():
        tmp = CARPETA_APP / (nombre + ".nuevo")
        tmp.write_bytes(datos)
        os.replace(tmp, CARPETA_APP / nombre)
