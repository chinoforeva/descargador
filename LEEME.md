# Descargador: YouTube, TikTok, X/Twitter e Instagram

Dos apps que hacen lo mismo: pegas el enlace y descargan el vídeo en la máxima calidad que ofrezca la web. Las dos usan **yt-dlp**, el motor de código abierto que mejor funciona para esto, y lo actualizan solas cada vez que se abren (las webs cambian a menudo y así no se rompe).

Modos de descarga:

| Modo | Qué hace |
|---|---|
| **Máxima calidad** | La mejor imagen y el mejor sonido disponibles (4K/8K, 60 fps, HDR si existe). Siempre en MP4: si la web da otro formato (webm, mkv…), se convierte solo sin perder calidad |
| **Compatible (MP4 H.264)** | MP4 que se abre en cualquier sitio (Premiere, WhatsApp, TV). En YouTube suele llegar hasta 1080p |
| **Solo audio (MP3)** | Extrae el audio a la máxima calidad |

---

## PC (Windows) — carpeta `pc`

1. Haz doble clic en **`instalar.bat`**. Instala Python, ffmpeg (une vídeo y audio) y deno (lo necesita YouTube) mediante winget, y el motor de descarga. Solo hace falta la primera vez.
2. Se crea un acceso directo **Descargador** en el escritorio. También puedes abrir `Abrir descargador.bat`.
3. Pega uno o varios enlaces (uno por línea), elige el modo y pulsa **Descargar**. Por defecto se guarda en `Descargas\Descargador`.

**Sesión:** déjala en «Sin sesión». Si Instagram pide iniciar sesión (cuentas privadas o algunos reels), elige el navegador donde tengas la cuenta abierta. Firefox es el que mejor funciona; con Chrome a veces falla porque cifra sus cookies.

---

## Android — carpeta `android`

La app descarga por sí sola en el móvil, sin el PC: lleva dentro Python, yt-dlp y ffmpeg.

- Pega el enlace y pulsa **Descargar**, o, desde YouTube, X o Instagram, pulsa **Compartir → Descargador** y la descarga empieza sola.
- Sigue descargando en segundo plano, con una notificación de progreso que permite cancelar. Si mandas varios enlaces, se ponen en cola.
- Los vídeos aparecen en la galería, en la carpeta **Movies/Descargador**, y los MP3 en **Music/Descargador**.

### Conseguir el APK (elige una forma)

**A) Desde GitHub (recomendado)**
Ya está subido a https://github.com/chinoforeva/descargador. Cada cambio compila un APK nuevo y lo publica en **Releases**: https://github.com/chinoforeva/descargador/releases. Ábrelo desde el móvil con tu cuenta iniciada y descarga `Descargador-arm64.apk`.

Para montarlo desde cero en otro repositorio:
1. Crea una cuenta en github.com, si no tienes, y luego un repositorio nuevo (privado vale).
2. En el repositorio: *Add file → Upload files* y arrastra las carpetas `android` y `pc`, y este archivo.
3. Pestaña **Actions** → *set up a workflow yourself* → borra lo que aparece, pega el contenido de `.github/workflows/compilar-apk.yml` y pulsa *Commit changes*.
4. Se compila solo en unos 5–10 minutos. Al terminar, entra en la ejecución de **Actions** y descarga **Descargador-APK**.
5. Dentro del zip, usa `app-arm64-v8a-debug.apk`, que vale para casi todos los móviles actuales. Si no se instala, usa `app-universal-debug.apk`.

**B) Con Android Studio**
Abre la carpeta `android` → espera a que sincronice → *Build → Build App Bundle(s)/APK(s) → Build APK(s)*.

Para instalarlo, pásalo al móvil y ábrelo. Android te pedirá permitir «instalar apps de origen desconocido».

---

## Cosas a tener en cuenta

- **YouTube en el móvil:** YouTube ahora exige un motor JavaScript que en Android no se puede incluir fácilmente. Normalmente descarga bien, pero a veces ofrece menos calidades. Si un vídeo de YouTube falla o sale en menos calidad, descárgalo con la app del PC.
- **Instagram en el móvil:** las publicaciones públicas funcionan; lo privado o restringido no, porque la app no inicia sesión.
- **Uso:** descarga solo contenido tuyo, libre o para uso personal. Las condiciones de YouTube no permiten descargar fuera de su app.
