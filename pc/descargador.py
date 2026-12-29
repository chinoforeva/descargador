"""Descargador de vídeos de YouTube, X/Twitter e Instagram para PC."""
import json
import os
import queue
import subprocess
import sys
import threading
from pathlib import Path
from tkinter import filedialog

import customtkinter as ctk

import motor

CONFIG = Path(os.environ.get("APPDATA", Path.home())) / "Descargador" / "config.json"
CARPETA_DEFECTO = Path.home() / "Downloads" / "Descargador"
NAVEGADORES = ["Sin sesión", "Firefox", "Edge", "Chrome", "Brave", "Opera"]
ACENTO = ("#E0492B", "#FF5A36")
ACENTO_HOVER = ("#B93A21", "#D9472A")


def cargar_config():
    try:
        return json.loads(CONFIG.read_text(encoding="utf-8"))
    except Exception:
        return {}


def guardar_config(datos):
    try:
        CONFIG.parent.mkdir(parents=True, exist_ok=True)
        CONFIG.write_text(json.dumps(datos, ensure_ascii=False, indent=2), encoding="utf-8")
    except Exception:
        pass


class App(ctk.CTk):
    def __init__(self):
        super().__init__()
        ctk.set_appearance_mode("dark")
        self.cfg = cargar_config()
        self.cola = queue.Queue()
        self.motor_listo = threading.Event()
        self.ocupado = False
        self.listas = {}

        self.title("Descargador")
        icono = Path(__file__).with_name("descargador.ico")
        if icono.exists() and os.name == "nt":
            try:
                self.iconbitmap(str(icono))
            except Exception:
                pass
        self.geometry("720x640")
        self.minsize(600, 560)
        self.grid_columnconfigure(0, weight=1)
        self.grid_rowconfigure(6, weight=1)

        titulo = ctk.CTkFont(size=26, weight="bold")
        ctk.CTkLabel(self, text="Descargador", font=titulo).grid(row=0, column=0, padx=24, pady=(22, 0), sticky="w")
        self.btn_app = ctk.CTkButton(self, text="", width=10, fg_color=ACENTO, hover_color=ACENTO_HOVER,
                                     command=self.actualizar_app)
        # se muestra solo cuando hay una versión nueva de la app
        ctk.CTkLabel(self, text="YouTube · TikTok · X · Instagram — pega uno o varios enlaces",
                     text_color=("gray40", "gray65")).grid(row=1, column=0, padx=24, sticky="w")

        # Enlaces
        caja = ctk.CTkFrame(self, fg_color="transparent")
        caja.grid(row=2, column=0, padx=24, pady=(16, 0), sticky="ew")
        caja.grid_columnconfigure(0, weight=1)
        self.txt_urls = ctk.CTkTextbox(caja, height=90, font=ctk.CTkFont(size=14))
        self.txt_urls.grid(row=0, column=0, rowspan=2, sticky="ew")
        ctk.CTkButton(caja, text="Pegar", width=90, command=self.pegar,
                      fg_color=("gray75", "gray25"), hover_color=("gray65", "gray30"),
                      text_color=("black", "white")).grid(row=0, column=1, padx=(10, 0), sticky="n")
        ctk.CTkButton(caja, text="Limpiar", width=90, command=lambda: self.txt_urls.delete("1.0", "end"),
                      fg_color="transparent", border_width=1, text_color=("black", "white")).grid(
            row=1, column=1, padx=(10, 0), pady=(8, 0), sticky="n")

        # Modo
        self.modo = ctk.StringVar(value=motor.MODOS.get(self.cfg.get("modo"), motor.MODOS["max"]))
        ctk.CTkSegmentedButton(self, values=list(motor.MODOS.values()), variable=self.modo,
                               selected_color=ACENTO, selected_hover_color=ACENTO_HOVER,
                               command=lambda _: self.guardar()).grid(row=3, column=0, padx=24, pady=(14, 0), sticky="ew")

        # Carpeta y sesión
        fila = ctk.CTkFrame(self, fg_color="transparent")
        fila.grid(row=4, column=0, padx=24, pady=(12, 0), sticky="ew")
        fila.grid_columnconfigure(1, weight=1)
        ctk.CTkLabel(fila, text="Guardar en").grid(row=0, column=0, padx=(0, 10))
        self.carpeta = ctk.StringVar(value=self.cfg.get("carpeta", str(CARPETA_DEFECTO)))
        ctk.CTkEntry(fila, textvariable=self.carpeta).grid(row=0, column=1, sticky="ew")
        ctk.CTkButton(fila, text="Cambiar", width=80, command=self.elegir_carpeta).grid(row=0, column=2, padx=(8, 0))
        ctk.CTkButton(fila, text="Abrir", width=70, command=self.abrir_carpeta).grid(row=0, column=3, padx=(8, 0))
        ctk.CTkLabel(fila, text="Sesión").grid(row=1, column=0, padx=(0, 10), pady=(10, 0), sticky="w")
        self.navegador = ctk.StringVar(value=self.cfg.get("navegador", NAVEGADORES[0]))
        ctk.CTkOptionMenu(fila, values=NAVEGADORES, variable=self.navegador, width=150,
                          command=lambda _: self.guardar()).grid(row=1, column=1, pady=(10, 0), sticky="w")
        ctk.CTkLabel(fila, text="Úsala solo si Instagram pide iniciar sesión",
                     text_color=("gray40", "gray60")).grid(row=1, column=1, columnspan=3, padx=(160, 0), pady=(10, 0), sticky="w")

        # Botón y progreso
        self.btn = ctk.CTkButton(self, text="Descargar", height=46, font=ctk.CTkFont(size=17, weight="bold"),
                                 fg_color=ACENTO, hover_color=ACENTO_HOVER, command=self.empezar)
        self.btn.grid(row=5, column=0, padx=24, pady=(18, 0), sticky="new")
        prog = ctk.CTkFrame(self, fg_color="transparent")
        prog.grid(row=6, column=0, padx=24, pady=(12, 0), sticky="nsew")
        prog.grid_columnconfigure(0, weight=1)
        prog.grid_rowconfigure(2, weight=1)
        self.barra = ctk.CTkProgressBar(prog, progress_color=ACENTO)
        self.barra.set(0)
        self.barra.grid(row=0, column=0, sticky="ew")
        self.estado = ctk.CTkLabel(prog, text="Preparando el motor…", anchor="w")
        self.estado.grid(row=1, column=0, pady=(6, 6), sticky="ew")
        self.log = ctk.CTkTextbox(prog, font=ctk.CTkFont(family="Consolas", size=12), state="disabled")
        self.log.grid(row=2, column=0, pady=(0, 20), sticky="nsew")

        motor.preparar_path()
        h = motor.herramientas()
        if not h["ffmpeg"]:
            self.escribir("Falta ffmpeg: sin él no se puede unir vídeo y audio en máxima calidad. Ejecuta instalar.bat.")
        if not h["deno"]:
            self.escribir("Falta deno: YouTube puede dar menos calidad o fallar. Ejecuta instalar.bat.")
        threading.Thread(target=self._actualizar, daemon=True).start()
        self.after(100, self._procesar_cola)

    # ---------- utilidades de interfaz ----------
    def escribir(self, texto):
        self.log.configure(state="normal")
        self.log.insert("end", texto + "\n")
        self.log.see("end")
        self.log.configure(state="disabled")

    def guardar(self):
        clave = next((k for k, v in motor.MODOS.items() if v == self.modo.get()), "max")
        guardar_config({"modo": clave, "carpeta": self.carpeta.get(), "navegador": self.navegador.get()})

    def pegar(self):
        try:
            texto = self.clipboard_get()
        except Exception:
            return
        actual = self.txt_urls.get("1.0", "end").strip()
        self.txt_urls.insert("end", ("\n" if actual else "") + texto.strip())

    def elegir_carpeta(self):
        d = filedialog.askdirectory(initialdir=self.carpeta.get() or str(Path.home()))
        if d:
            self.carpeta.set(d)
            self.guardar()

    def abrir_carpeta(self):
        p = Path(self.carpeta.get())
        p.mkdir(parents=True, exist_ok=True)
        if os.name == "nt":
            os.startfile(p)
        else:
            subprocess.Popen(["xdg-open", str(p)])

    # ---------- hilos ----------
    def _actualizar(self):
        self.cola.put(("log", motor.actualizar_motor()))
        self.motor_listo.set()
        self.cola.put(("estado", "Listo. Pega un enlace y pulsa Descargar."))
        nueva = motor.version_publicada()
        if nueva and nueva > motor.version_app():
            self.cola.put(("app_nueva", nueva))

    def actualizar_app(self):
        if self.ocupado:
            self.estado.configure(text="Espera a que termine la descarga para actualizar la app.")
            return
        self.btn_app.configure(state="disabled", text="Actualizando…")

        def trabajo():
            try:
                motor.actualizar_app()
                self.cola.put(("reiniciar", None))
            except Exception as e:
                self.cola.put(("log", f"No se pudo actualizar la app: {e}"))
                self.cola.put(("app_nueva", motor.version_publicada() or 0))

        threading.Thread(target=trabajo, daemon=True).start()

    def empezar(self):
        if self.ocupado:
            return
        urls = motor.extraer_urls(self.txt_urls.get("1.0", "end"))
        if not urls:
            self.estado.configure(text="No veo ningún enlace. Pega uno que empiece por https://")
            return
        self.guardar()
        clave = next((k for k, v in motor.MODOS.items() if v == self.modo.get()), "max")
        # Vídeo dentro de una lista: ¿solo ese o la lista entera?
        from tkinter import messagebox
        listas = {}
        for u in urls:
            if motor.es_lista(u) and not motor.solo_lista(u):
                listas[u] = messagebox.askyesno("Lista de YouTube",
                                                "Este vídeo está dentro de una lista.\n\n¿Descargar la lista entera?\n(«No» baja solo este vídeo)")
            elif motor.solo_lista(u):
                listas[u] = True
        if listas and any(listas.values()) and clave != "audio":
            if messagebox.askyesno("Lista de YouTube", "¿Descargar la lista en MP3?"):
                clave = "audio"
                self.modo.set(motor.MODOS["audio"])
        self.listas = listas
        nav = None if self.navegador.get() == NAVEGADORES[0] else self.navegador.get()
        self.ocupado = True
        self.btn.configure(state="disabled", text="Descargando…")
        threading.Thread(target=self._trabajo, args=(urls, clave, self.carpeta.get(), nav), daemon=True).start()

    def _trabajo(self, urls, modo, carpeta, nav):
        if not self.motor_listo.wait(timeout=90):
            self.cola.put(("log", "El motor tarda en actualizarse; descargo con la versión instalada."))
        ok = 0
        for i, url in enumerate(urls, 1):
            pref = f"[{i}/{len(urls)}] " if len(urls) > 1 else ""
            self.cola.put(("estado", pref + "Analizando enlace…"))
            self.cola.put(("barra", 0))

            def prog(d, pref=pref):
                if d.get("status") == "downloading":
                    total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
                    hecho = d.get("downloaded_bytes") or 0
                    frac = hecho / total if total else 0
                    vel = d.get("speed") or 0
                    eta = d.get("eta")
                    txt = f"{pref}{frac * 100:4.1f} %  ·  {hecho / 1e6:.1f} de {total / 1e6:.1f} MB"
                    if vel:
                        txt += f"  ·  {vel / 1e6:.1f} MB/s"
                    if eta:
                        txt += f"  ·  quedan {int(eta)} s"
                    self.cola.put(("barra", frac))
                    self.cola.put(("estado", txt))
                elif d.get("status") == "finished":
                    self.cola.put(("estado", pref + "Descarga completa, procesando…"))

            try:
                titulo = motor.descargar(url, modo, carpeta, nav, prog, lambda m: self.cola.put(("log", m)),
                                         lista=self.listas.get(url, False))
                ok += 1
                self.cola.put(("log", f"✔ Guardado: {titulo}"))
            except Exception as e:
                msg = str(e).replace("ERROR: ", "")
                self.cola.put(("log", f"✖ Error con {url}\n   {msg}"))
                if "login" in msg.lower() or "cookies" in msg.lower():
                    self.cola.put(("log", "   Consejo: elige tu navegador en «Sesión» (con la cuenta iniciada) y reinténtalo."))
        self.cola.put(("fin", (ok, len(urls))))

    def _procesar_cola(self):
        try:
            while True:
                tipo, dato = self.cola.get_nowait()
                if tipo == "log":
                    self.escribir(dato)
                elif tipo == "estado":
                    self.estado.configure(text=dato)
                elif tipo == "barra":
                    self.barra.set(max(0.0, min(1.0, dato)))
                elif tipo == "app_nueva":
                    self.btn_app.configure(state="normal", text=f"Actualizar app (versión {dato})")
                    self.btn_app.grid(row=0, column=0, padx=24, pady=(22, 0), sticky="e")
                elif tipo == "reiniciar":
                    self.escribir("App actualizada. Reiniciando…")
                    subprocess.Popen([sys.executable, str(Path(__file__).resolve())])
                    self.after(300, self.destroy)
                elif tipo == "fin":
                    ok, total = dato
                    self.ocupado = False
                    self.btn.configure(state="normal", text="Descargar")
                    self.barra.set(1 if ok else 0)
                    self.estado.configure(text=f"Terminado: {ok} de {total} descargados.")
        except queue.Empty:
            pass
        self.after(100, self._procesar_cola)


if __name__ == "__main__":
    App().mainloop()
