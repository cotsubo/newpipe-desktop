#!/usr/bin/python3
"""NewPipe Desktop for Linux.

A GTK window holding a WebKitGTK view of the app. The app's engine (NewPipe Extractor, the
library and a local server) runs as a Java program that this window starts and stops.
"""
import glob
import json
import os
import shutil
import signal
import subprocess
import sys
import threading

import gi

gi.require_version("Gdk", "3.0")
gi.require_version("Gtk", "3.0")
gi.require_version("WebKit2", "4.1")
from gi.repository import Gtk  # noqa: E402  (first, so everything below is the GTK 3 family)
from gi.repository import Gdk, Gio, GLib, WebKit2  # noqa: E402

APP_ID = "io.github.npdesktop.NewPipe"
VERSION = "1.9.2"
SHARE = os.environ.get("NPD_SHARE") or os.path.dirname(os.path.realpath(__file__))
JAR = os.environ.get("NPD_JAR") or os.path.join(SHARE, "newpipe-desktop.jar")
DATA = os.environ.get("NPD_DATA") or os.path.join(
    os.environ.get("XDG_DATA_HOME") or os.path.expanduser("~/.local/share"), "newpipe-desktop")
CONFIG = os.path.join(os.environ.get("XDG_CONFIG_HOME") or os.path.expanduser("~/.config"), "newpipe-desktop")
WINDOW_STATE = os.path.join(CONFIG, "window.json")

PAGE_STYLE = """
<style>
  html,body{margin:0;height:100%;background:#000;color:#eee;font-family:Roboto,Cantarell,system-ui,sans-serif}
  .c{height:100%;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:18px;text-align:center;padding:24px;box-sizing:border-box}
  .s{width:44px;height:44px;border-radius:50%;border:4px solid #333;border-top-color:#e53935;animation:r .9s linear infinite}
  @keyframes r{to{transform:rotate(360deg)}}
  code{background:#1b1b1b;padding:2px 6px;border-radius:4px}
  p{max-width:560px;line-height:1.5;color:#bbb}
</style>"""
LOADING_PAGE = PAGE_STYLE + '<div class="c"><div class="s"></div><div>Starting NewPipe…</div></div>'


def error_page(title, text):
    esc = GLib.markup_escape_text
    return PAGE_STYLE + '<div class="c"><h2>{}</h2><p>{}</p></div>'.format(esc(title), text)


def find_java():
    candidates = [os.environ.get("NPD_JAVA"), "/usr/lib/jvm/default-java/bin/java"]
    candidates += sorted(glob.glob("/usr/lib/jvm/*/bin/java"), reverse=True)
    candidates.append(shutil.which("java"))
    for c in candidates:
        if c and os.path.isfile(c) and os.access(c, os.X_OK):
            return c
    return None


def apply_decoder_choice():
    """Settings → Hardware video decoding off: keep GStreamer away from the graphics chip."""
    try:
        with open(os.path.join(DATA, "settings.json")) as f:
            if json.load(f).get("hardwareDecoding", True):
                return
    except (OSError, ValueError):
        return
    off = ",".join(name + ":NONE" for name in (
        "vah264dec", "vah265dec", "vavp8dec", "vavp9dec", "vaav1dec",
        "vaapih264dec", "vaapih265dec", "vaapivp9dec", "vaapiav1dec", "nvh264dec", "nvvp9dec", "nvav1dec"))
    old = os.environ.get("GST_PLUGIN_FEATURE_RANK")
    os.environ["GST_PLUGIN_FEATURE_RANK"] = off + ("," + old if old else "")


def load_state():
    try:
        with open(WINDOW_STATE) as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def save_state(state):
    try:
        os.makedirs(CONFIG, exist_ok=True)
        tmp = WINDOW_STATE + ".tmp"
        with open(tmp, "w") as f:
            json.dump(state, f)
        os.replace(tmp, WINDOW_STATE)
    except OSError:
        pass


class NewPipeApp(Gtk.Application):
    def __init__(self, application_id=APP_ID, flags=Gio.ApplicationFlags.HANDLES_OPEN):
        super().__init__(application_id=application_id, flags=flags)
        self.window = None
        self.view = None
        self.backend = None
        self.base = None          # http://127.0.0.1:PORT/TOKEN/
        self.origin = None        # http://127.0.0.1:PORT
        self.pending_links = []
        self.state = load_state()
        self.quitting = False

    # ------------------------------------------------------------ lifecycle

    def do_startup(self):
        Gtk.Application.do_startup(self)
        GLib.set_application_name("NewPipe")
        for name, keys, handler in (
            ("quit", ["<Primary>q"], lambda *a: self.quit_app()),
            ("reload", ["<Primary>r", "F5"], lambda *a: self.view and self.view.reload()),
            ("fullscreen", ["F11"], lambda *a: self.toggle_fullscreen()),
            ("zoom-in", ["<Primary>plus", "<Primary>equal"], lambda *a: self.zoom(0.1)),
            ("zoom-out", ["<Primary>minus"], lambda *a: self.zoom(-0.1)),
            ("zoom-reset", ["<Primary>0"], lambda *a: self.zoom(None)),
        ):
            action = Gio.SimpleAction.new(name, None)
            action.connect("activate", handler)
            self.add_action(action)
            self.set_accels_for_action("app." + name, keys)
        GLib.unix_signal_add(GLib.PRIORITY_DEFAULT, signal.SIGTERM, self.quit_app)
        GLib.unix_signal_add(GLib.PRIORITY_DEFAULT, signal.SIGINT, self.quit_app)

    def do_activate(self):
        if self.window:
            self.window.present()
            return
        apply_decoder_choice()
        self.build_window()
        self.start_backend()

    def do_open(self, files, n_files, hint):
        for f in files:
            uri = f.get_uri()
            if uri.startswith(("http://", "https://")):
                self.pending_links.append(uri)
        self.activate()
        self.flush_links()

    def do_shutdown(self):
        self.stop_backend()
        Gtk.Application.do_shutdown(self)

    def quit_app(self, *args):
        if self.quitting:
            return GLib.SOURCE_REMOVE
        self.quitting = True
        self.remember_window()
        if self.view:
            # let the page save the playing position first
            self.view.evaluate_javascript("try{saveProgress()}catch(e){}", -1, None, None, None, None, None)
        GLib.timeout_add(250, self._finish_quit)
        return GLib.SOURCE_REMOVE

    def _finish_quit(self):
        self.stop_backend()
        self.quit()
        return GLib.SOURCE_REMOVE

    # ------------------------------------------------------------ window

    def make_window(self):
        """The top-level window (tests replace this with an off-screen one)."""
        win = Gtk.ApplicationWindow(application=self, title="NewPipe")
        win.set_icon_name(APP_ID)
        w, h = self.state.get("width", 1400), self.state.get("height", 900)
        win.set_default_size(max(640, w), max(420, h))
        if self.state.get("maximized"):
            win.maximize()
        return win

    def build_window(self):
        self.window = self.make_window()
        os.makedirs(DATA, exist_ok=True)
        manager = WebKit2.WebsiteDataManager(
            base_data_directory=os.path.join(DATA, "webkit", "data"),
            base_cache_directory=os.path.join(DATA, "webkit", "cache"))
        context = WebKit2.WebContext(website_data_manager=manager)
        context.set_cache_model(WebKit2.CacheModel.WEB_BROWSER)
        self.view = WebKit2.WebView(web_context=context)
        s = self.view.get_settings()
        s.set_enable_developer_extras(bool(os.environ.get("NPD_DEVTOOLS")))
        s.set_enable_mediasource(True)
        s.set_enable_media(True)
        s.set_enable_media_capabilities(True)
        s.set_media_playback_requires_user_gesture(False)
        s.set_enable_fullscreen(True)
        s.set_enable_webaudio(True)
        s.set_javascript_can_access_clipboard(True)
        s.set_enable_back_forward_navigation_gestures(True)
        s.set_user_agent_with_application_details("NewPipeDesktop", VERSION)
        self.enable_media_session(s)
        self.view.set_zoom_level(float(self.state.get("zoom", 1.0)))
        self.view.connect("decide-policy", self.on_policy)
        self.view.connect("create", self.on_create)
        self.view.connect("context-menu", self.on_context_menu)
        self.view.connect("web-process-terminated", self.on_web_crash)
        self.view.connect("notify::title", self.on_title)
        self.view.load_html(LOADING_PAGE, "about:blank")
        self.window.add(self.view)
        self.window.connect("delete-event", self.on_delete)
        self.window.connect("window-state-event", self.on_window_state)
        self.window.show_all()

    @staticmethod
    def enable_media_session(settings):
        """Turn on the page's media controls (play/pause and next keys, desktop media widget)."""
        try:
            features = WebKit2.Settings.get_all_features()
            for i in range(features.get_length()):
                feature = features.get(i)
                if feature.get_identifier() in ("MediaSessionEnabled", "MediaSessionPlaylistEnabled"):
                    settings.set_feature_enabled(feature, True)
        except (AttributeError, TypeError):
            pass

    def on_title(self, view, _pspec):
        title = view.get_title() or "NewPipe"
        self.window.set_title(title if title.endswith("NewPipe") else title + " — NewPipe")

    def on_window_state(self, win, event):
        self.state["maximized"] = bool(event.new_window_state & Gdk.WindowState.MAXIMIZED)
        self.state["fullscreen"] = bool(event.new_window_state & Gdk.WindowState.FULLSCREEN)
        return False

    def remember_window(self):
        if not self.window or not isinstance(self.window, Gtk.ApplicationWindow):
            return
        if not self.state.get("maximized") and not self.state.get("fullscreen"):
            w, h = self.window.get_size()
            self.state["width"], self.state["height"] = w, h
        if self.view:
            self.state["zoom"] = round(self.view.get_zoom_level(), 2)
        save_state(self.state)

    def on_delete(self, *args):
        self.quit_app()
        return True

    def toggle_fullscreen(self):
        if self.state.get("fullscreen"):
            self.window.unfullscreen()
        else:
            self.window.fullscreen()

    def zoom(self, delta):
        if not self.view:
            return
        level = 1.0 if delta is None else min(3.0, max(0.5, self.view.get_zoom_level() + delta))
        self.view.set_zoom_level(level)

    # ------------------------------------------------------------ links and navigation

    def open_outside(self, uri):
        try:
            Gtk.show_uri_on_window(self.window, uri, Gdk.CURRENT_TIME)
        except GLib.Error:
            subprocess.Popen(["xdg-open", uri], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def on_policy(self, view, decision, decision_type):
        if decision_type in (WebKit2.PolicyDecisionType.NAVIGATION_ACTION,
                             WebKit2.PolicyDecisionType.NEW_WINDOW_ACTION):
            uri = decision.get_navigation_action().get_request().get_uri() or ""
            if uri.startswith("about:") or (self.origin and uri.startswith(self.origin + "/")):
                if decision_type == WebKit2.PolicyDecisionType.NEW_WINDOW_ACTION:
                    decision.ignore()
                    return True
                return False
            decision.ignore()
            if uri.startswith(("http://", "https://", "mailto:")):
                self.open_outside(uri)
            return True
        if decision_type == WebKit2.PolicyDecisionType.RESPONSE:
            if not decision.is_mime_type_supported():
                decision.ignore()
                return True
        return False

    def on_create(self, view, action):
        uri = action.get_request().get_uri()
        if uri and uri.startswith(("http://", "https://")) and not (self.origin and uri.startswith(self.origin)):
            self.open_outside(uri)
        return None

    def on_context_menu(self, view, menu, event, hit):
        keep = {
            WebKit2.ContextMenuAction.COPY, WebKit2.ContextMenuAction.CUT, WebKit2.ContextMenuAction.PASTE,
            WebKit2.ContextMenuAction.SELECT_ALL, WebKit2.ContextMenuAction.COPY_LINK_TO_CLIPBOARD,
            WebKit2.ContextMenuAction.COPY_IMAGE_URL_TO_CLIPBOARD, WebKit2.ContextMenuAction.INSPECT_ELEMENT,
            WebKit2.ContextMenuAction.DELETE, WebKit2.ContextMenuAction.INPUT_METHODS,
            WebKit2.ContextMenuAction.UNICODE, WebKit2.ContextMenuAction.SPELLING_GUESS,
            WebKit2.ContextMenuAction.IGNORE_SPELLING, WebKit2.ContextMenuAction.LEARN_SPELLING,
        }
        for item in list(menu.get_items()):
            if item.get_stock_action() not in keep:
                menu.remove(item)
        return menu.get_n_items() == 0

    def on_web_crash(self, view, reason):
        if self.base:
            GLib.timeout_add(500, lambda: (self.view.load_uri(self.base), False)[1])

    def flush_links(self):
        if not self.base or not self.view:
            return
        while self.pending_links:
            link = self.pending_links.pop(0)
            self.view.evaluate_javascript("submitSearch({})".format(json.dumps(link)), -1, None, None, None, None, None)

    # ------------------------------------------------------------ engine

    def start_backend(self):
        java = find_java()
        if not java:
            self.view.load_html(error_page("Java is missing",
                                           "NewPipe needs a Java runtime. Install it with "
                                           "<code>sudo apt install default-jre-headless</code> and open NewPipe again."),
                                "about:blank")
            return
        if not os.path.isfile(JAR):
            self.view.load_html(error_page("NewPipe is incomplete", "The engine file is missing: " + JAR), "about:blank")
            return
        os.makedirs(DATA, exist_ok=True)
        args = [java, "-Xss2m", "-Xmx768m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1",
                "-Dfile.encoding=UTF-8", "-jar", JAR, "--data-dir", DATA]
        if os.environ.get("NPD_DEV_WEB"):
            args += ["--dev-web", os.environ["NPD_DEV_WEB"]]
        if os.environ.get("NPD_PORT"):
            args += ["--port", os.environ["NPD_PORT"]]
        log = open(os.path.join(DATA, "engine.log"), "a", buffering=1)
        log.write("\n--- starting {}\n".format(GLib.DateTime.new_now_local().format("%F %T")))
        self.backend = subprocess.Popen(args, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log,
                                        text=True, bufsize=1, start_new_session=True)
        threading.Thread(target=self._read_backend, args=(self.backend,), daemon=True).start()

    def _read_backend(self, proc):
        for line in proc.stdout:
            if line.startswith("NPD_READY "):
                GLib.idle_add(self.on_ready, line.split(" ", 1)[1].strip())
        code = proc.wait()
        GLib.idle_add(self.on_backend_exit, proc, code)

    def on_ready(self, url):
        self.base = url
        self.origin = url.split("/", 3)[0] + "//" + url.split("/", 3)[2]
        self.view.load_uri(url)
        GLib.timeout_add(1500, lambda: (self.flush_links(), False)[1])
        return False

    def on_backend_exit(self, proc, code):
        if self.quitting or proc is not self.backend:
            return False
        self.base = None
        self.view.load_html(error_page("NewPipe’s engine stopped",
                                       "It exited with code {}. Details are in <code>{}</code>. "
                                       "Press Ctrl+Q and open NewPipe again.".format(
                                           code, GLib.markup_escape_text(os.path.join(DATA, "engine.log")))),
                            "about:blank")
        return False

    def stop_backend(self):
        proc, self.backend = self.backend, None
        if not proc or proc.poll() is not None:
            return
        try:
            proc.stdin.close()          # the engine stops when its input closes
            proc.wait(timeout=4)
        except (OSError, subprocess.TimeoutExpired):
            proc.terminate()
            try:
                proc.wait(timeout=3)
            except subprocess.TimeoutExpired:
                proc.kill()


def main():
    GLib.set_prgname(APP_ID)
    app = NewPipeApp()
    return app.run(sys.argv)


if __name__ == "__main__":
    sys.exit(main())
