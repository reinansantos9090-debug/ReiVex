"""Drive the installed ReiVex APK through Android's rendered, public UI."""

import argparse
import contextlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import re
import subprocess
import threading
import time
import unicodedata
from pathlib import Path
from xml.etree import ElementTree as ET


PACKAGE = "com.reivex.browser"
HOME = f"{PACKAGE}/.dashboard.ReiVexHomeActivity"
DOWNLOADS = f"{PACKAGE}/.downloads.DownloadsActivity"
BROWSER = f"{PACKAGE}/.downloads.DownloadBrowserActivity"
SCREEN = "/data/local/tmp/reivex-smoke-window.xml"
MOTION_VIDEO = "/sdcard/reivex-smoke-motion.mp4"
MOTION_SCALES = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")

# Match distinctive visible controls, not top-level labels that may also occur
# on Dashboard shortcuts or in Ferramentas.
MARKERS = {
    "inicio": ("Central de downloads", "Visão geral da fila"),
    "downloads": ("Downloads", "Buscar pelo nome do arquivo", "Adicionar download", "Nenhum download"),
    "navegador": ("ReiVex", "Favoritos", "Recentes", "Pesquisar ou digitar endereço", "Pesquisar ou inserir URL"),
    "ferramentas": (
        "Ferramentas", "Cada tarefa abre em sua própria tela",
        "Adicione vários links de uma vez", "Confira a resposta",
        "Consulte o histórico de downloads e navegação", "Conexões, rede, armazenamento e privacidade",
    ),
    "arquivos": ("Downloads concluídos", "Nenhum arquivo concluído"),
    "fila": ("Central da fila",),
    "agendados": ("Downloads agendados", "Próximos horários"),
    "integridade": ("Integridade", "Verificar integridade", "Verificar arquivo"),
    "link": ("Checar link", "Diagnóstico do link", "Verificar link"),
    "lote": ("Downloads em lote", "Abrir TXT", "Revisar lote"),
    "atividades": ("Buscar atividade", "Nenhuma atividade"),
    "configuracoes": ("Configurações", "Fila e transferências", "Pasta padrão"),
    "rede": ("Somente redes sem medição", "Limite global de velocidade"),
}


def adb(*args, timeout=18, check=True, capture=True):
    result = subprocess.run(["adb", *args], capture_output=capture, timeout=timeout, check=False)
    if check and result.returncode:
        error = (result.stderr or b"").decode(errors="replace").strip()
        raise RuntimeError(f"adb {' '.join(args)}: exit {result.returncode}: {error}")
    return result.stdout or b""


def shell(*args, **kwargs):
    return adb("shell", *args, **kwargs).decode(errors="replace").strip()


def normalized(value):
    return " ".join(unicodedata.normalize("NFC", value).casefold().split())


def labels(node):
    raw = (node.get(attr, "") for attr in ("text", "content-desc"))
    values = set()
    for value in raw:
        values.add(normalized(value))
        # Android may expose a Compose ListItem's headline and supporting text
        # as a merged accessibility label. The actionable name is its headline.
        values.add(normalized(re.split(r",\s+|\n", value, maxsplit=1)[0]))
    return values


def belongs_to_app(node):
    return node.get("package") == PACKAGE


def has_marker(root, markers):
    targets = [normalized(value) for value in markers]
    return any(
        any(text == target or text.startswith(target + " ") or text.startswith(target + ":")
            for text in labels(node) for target in targets)
        for node in root.iter("node") if belongs_to_app(node)
    )


def active_component():
    listing = shell("dumpsys", "activity", "activities")
    for line in listing.splitlines():
        if not re.search(r"\b(?:mResumedActivity|topResumedActivity|ResumedActivity)\b", line):
            continue
        match = re.search(r"([\w.]+)/(\.?[\w.]+)", line)
        if match:
            owner, component = match.groups()
            return owner + "/" + component.removeprefix(owner)
    return ""


def dump_window():
    # Do not accidentally parse the previous frame if the dump fails.
    shell("rm", "-f", SCREEN)
    shell("uiautomator", "dump", SCREEN, timeout=15)
    xml = adb("exec-out", "cat", SCREEN)
    return ET.fromstring(xml), xml


def wait_for_window(predicate, description, timeout=35):
    until = time.monotonic() + timeout
    last_labels, last_error = [], ""
    while time.monotonic() < until:
        try:
            root, source = dump_window()
            if predicate(root):
                return root, source
            last_labels = sorted({label for node in root.iter("node") if belongs_to_app(node)
                                  for label in labels(node) if label})
        except (ET.ParseError, RuntimeError, subprocess.TimeoutExpired) as exc:
            last_error = str(exc)
        time.sleep(0.5)
    raise RuntimeError(f"{description} not found; activity={active_component()}; "
                       f"visible labels={last_labels[:40]}; dump error={last_error}")


def clickable_centers(root, label):
    expected = normalized(label)
    parents = {child: parent for parent in root.iter() for child in parent}
    targets = set()
    for node in root.iter("node"):
        if not belongs_to_app(node) or expected not in labels(node):
            continue
        while node.get("clickable") != "true" and node in parents:
            node = parents[node]
        if not belongs_to_app(node) or node.get("clickable") != "true" or node.get("enabled") != "true":
            continue
        match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
        if not match:
            continue
        x1, y1, x2, y2 = map(int, match.groups())
        if x2 > x1 and y2 > y1:
            targets.add(((x1 + x2) // 2, (y1 + y2) // 2))
    return targets


def scroll_visible_list(root, *, toward_end):
    candidates = []
    for node in root.iter("node"):
        if not belongs_to_app(node) or node.get("scrollable") != "true":
            continue
        match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
        if not match:
            continue
        left, top, right, bottom = map(int, match.groups())
        if right > left and bottom - top >= 80:
            candidates.append((left, top, right, bottom))
    if not candidates:
        return False
    left, top, right, bottom = max(candidates, key=lambda box: (box[2] - box[0]) * (box[3] - box[1]))
    x = (left + right) // 2
    margin = (bottom - top) // 5
    start, end = (bottom - margin, top + margin) if toward_end else (top + margin, bottom - margin)
    shell("input", "swipe", str(x), str(start), str(x), str(end), "430")
    return True


def tap(label, *, bottom_bar=False, within_list=False):
    find = lambda window: clickable_centers(window, label)
    if within_list:
        # A Compact/Large text profile fits fewer entries. Scroll the actual list;
        # do not assume every action is visible or use device-specific coordinates.
        for toward_end in (True, True, True, False, False, False):
            root, _ = dump_window()
            if find(root) or not scroll_visible_list(root, toward_end=toward_end):
                break
    root, _ = wait_for_window(find, f"action {label!r}")
    coords = clickable_centers(root, label)
    if len(coords) != 1 and not bottom_bar:
        raise RuntimeError(f"Ambiguous real UI action {label!r}: {len(coords)} matches")
    # Navigation destinations may also be Dashboard shortcuts. The bar is
    # always below those; use the live accessibility bounds rather than fixed pixels.
    x, y = max(coords, key=lambda point: point[1])
    shell("input", "tap", str(x), str(y))


def wait_screen(key, activity):
    return wait_for_window(
        lambda window: active_component() == activity and has_marker(window, MARKERS[key]),
        f"screen {key!r} in {activity}",
    )


def capture_screen(folder, number, key, activity):
    _, xml = wait_screen(key, activity)
    filename = folder / f"{number:02d}-{key}"
    screenshot = adb("exec-out", "screencap", "-p", timeout=20)
    if not screenshot.startswith(b"\x89PNG\r\n\x1a\n"):
        raise RuntimeError(f"No PNG received for {key}")
    filename.with_suffix(".png").write_bytes(screenshot)
    filename.with_suffix(".xml").write_bytes(xml)
    print(f"{folder.name}: {key} validated ({activity})", flush=True)


def back():
    shell("input", "keyevent", "KEYCODE_BACK")


def return_to_home():
    back()
    wait_screen("inicio", HOME)

@contextlib.contextmanager
def record_motion(folder, name="transicoes"):
    """Best-effort recording; no recording is not evidence of motion."""
    shell("rm", "-f", MOTION_VIDEO)
    with (folder / f"{name}.log").open("wb") as log:
        process = subprocess.Popen(
            ["adb", "shell", "screenrecord", "--time-limit", "18", "--bit-rate", "2500000", MOTION_VIDEO],
            stdout=log, stderr=subprocess.STDOUT,
        )
        try:
            yield
        finally:
            try:
                process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                process.terminate()
                process.wait(timeout=5)
            if process.returncode == 0:
                adb("pull", MOTION_VIDEO, str(folder / f"{name}.mp4"), check=False)
            if not (folder / f"{name}.mp4").is_file():
                print(f"{folder.name}: screenrecord unsupported; screenshots only.", flush=True)


def profile(out, name, *, small, reduced):
    folder = out / name
    folder.mkdir(parents=True, exist_ok=True)
    for setting in MOTION_SCALES:
        shell("settings", "put", "global", setting, "0" if reduced else "1")
        expected = 0.0 if reduced else 1.0
        if float(shell("settings", "get", "global", setting)) != expected:
            raise RuntimeError(f"Could not configure Android's {setting}")
    if small:
        shell("wm", "size", "720x1600")
        shell("wm", "density", "360")
    else:
        shell("wm", "size", "884x1920")
        shell("wm", "density", "360")
    shell("settings", "put", "system", "font_scale", "1.3" if small else "1.0")
    (folder / "profile.txt").write_text(
        "\n".join([shell("wm", "size"), shell("wm", "density"),
                    "font_scale=" + shell("settings", "get", "system", "font_scale"),
                    *(f"{name}={shell('settings', 'get', 'global', name)}" for name in MOTION_SCALES)]) + "\n",
        encoding="utf-8",
    )
    shell("am", "force-stop", PACKAGE)
    shell("am", "start", "-W", "-n", HOME)
    capture_screen(folder, 1, "inicio", HOME)
    for number, label, route, activity in (
        (2, "Downloads", "downloads", DOWNLOADS),
        (3, "Navegador", "navegador", BROWSER),
        (4, "Arquivos", "arquivos", DOWNLOADS),
    ):
        motion = record_motion(folder, "transicoes-navegador") if route == "navegador" else contextlib.nullcontext()
        with motion:
            tap(label, bottom_bar=True)
            capture_screen(folder, number, route, activity)
            return_to_home()

    with record_motion(folder):
        tap("Fila", bottom_bar=True)
        capture_screen(folder, 5, "fila", HOME)
        return_to_home()
        tap("Mais", bottom_bar=True)
        capture_screen(folder, 6, "ferramentas", HOME)

    def verify_no_retired_entries():
        root, _ = dump_window()
        if any(clickable_centers(root, name) for name in ("Projetos", "GitHub", "Recursos anteriores")):
            raise RuntimeError("A retired workspace entry is still interactive")

    verify_no_retired_entries()
    for number, label, route in (
        (7, "Importar links", "lote"),
        (8, "Integridade", "integridade"),
        (9, "Checar link", "link"),
        (10, "Atividades", "atividades"),
        (11, "Configurações", "configuracoes"),
        (12, "Agendados", "agendados"),
    ):
        tap(label, within_list=True)
        capture_screen(folder, number, route, HOME)
        if route == "configuracoes":
            verify_no_retired_entries()
            with record_motion(folder, "transicoes-configuracoes"):
                tap("Rede e limites")
                capture_screen(folder, 13, "rede", HOME)
                back()
                wait_screen("configuracoes", HOME)
        back()
        wait_screen("ferramentas", HOME)
    return_to_home()



def browser_file_picker(out):
    """Assert that a real WebView can list and review a file without requesting it."""
    html = b"""<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<title>ReiVex capture fixture</title>
<h1>ReiVex capture fixture</h1>
<p><a href="/reivex-fixture.zip?sig=a%2Bb">Arquivo de teste</a></p>
<p><a href="/nao-e-download.html?name=fake.zip">Navegacao de teste</a></p>"""
    paths = []

    class FixtureHandler(BaseHTTPRequestHandler):
        def serve(self, body):
            paths.append(self.path)
            if self.path != "/":
                self.send_error(404)
                return
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(html)))
            self.end_headers()
            if body:
                self.wfile.write(html)

        def do_GET(self):
            self.serve(True)

        def do_HEAD(self):
            self.serve(False)

    with ThreadingHTTPServer(("127.0.0.1", 0), FixtureHandler) as server:
        port = server.server_port
        port_spec = f"tcp:{port}"
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            adb("reverse", port_spec, port_spec)
            shell("am", "start", "-W", "-n", BROWSER, "-a", "android.intent.action.VIEW",
                  "-d", f"http://127.0.0.1:{port}/")
            wait_for_window(lambda root: has_marker(root, ("ReiVex capture fixture",)),
                            "fixture page in the browser")
            tap("Encontrar arquivos na página")
            _, picker = wait_for_window(
                lambda root: has_marker(root, ("Downloads detectados",)) and
                has_marker(root, ("Arquivo • Link de arquivo",)),
                "direct ZIP in the detected files picker",
            )
            if b"reivex-fixture.zip" not in picker or b"nao-e-download.html" in picker:
                raise RuntimeError("Unexpected detected files in the browser picker")
            (out / "capture-picker.xml").write_bytes(picker)
            tap("Arquivo • Link de arquivo")
            _, editor = wait_for_window(
                lambda root: has_marker(root, ("Nome do arquivo",)),
                "download review editor",
            )
            if b"reivex-fixture.zip" not in editor or b"sig=a%2Bb" not in editor:
                raise RuntimeError("Editor lost the filename or changed the signed URL")
            if "/" not in paths or any(path.startswith(("/reivex-fixture.zip", "/nao-e-download.html"))
                                       for path in paths):
                raise RuntimeError("Listing or reviewing a candidate requested a file or navigation link")
            (out / "capture-review.xml").write_bytes(editor)
            print("WebView direct-file capture: list and signed review validated without download", flush=True)
        finally:
            adb("reverse", "--remove", port_spec, check=False)
            server.shutdown()
            thread.join(timeout=5)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    args.out.mkdir(exist_ok=True, parents=True)
    (args.out / "device.txt").write_text(
        "\n".join(shell("getprop", prop) for prop in (
            "ro.build.fingerprint", "ro.build.version.sdk", "ro.product.cpu.abilist",
        )) + "\n",
        encoding="utf-8",
    )

    try:
        profile(args.out, "normal", small=False, reduced=False)
        browser_file_picker(args.out)
        profile(args.out, "320dp-font130-motion-off", small=True, reduced=True)
    except Exception:
        # Diagnostics are useful even if only the first few screens worked.
        with contextlib.suppress(Exception):
            _, xml = dump_window()
            (args.out / "failed-window.xml").write_bytes(xml)
        with contextlib.suppress(Exception):
            (args.out / "failed-screen.png").write_bytes(adb("exec-out", "screencap", "-p"))
        raise

    crash = shell("logcat", "-b", "crash", "-d")
    if re.search(r"Process:\s*" + re.escape(PACKAGE) + r"(?:[:,\s]|$)", crash):
        raise RuntimeError("App crash detected in Android's crash log")


if __name__ == "__main__":
    main()
