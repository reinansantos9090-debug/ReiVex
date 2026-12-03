"""Drive the installed ReiVex APK through Android's rendered, public UI."""

import argparse
import contextlib
import re
import subprocess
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
    "inicio": ("Visão geral",),
    "downloads": ("Downloads", "Buscar pelo nome do arquivo", "Adicionar download", "Nenhum download"),
    "navegador": ("ReiVex", "Favoritos", "Recentes", "Pesquisar ou digitar endereço", "Pesquisar ou inserir URL"),
    "projetos": ("Novo projeto", "Pesquisar projetos", "Buscar projetos", "Nenhum projeto"),
    "ferramentas": ("Ferramentas",),
    "github": ("Conectar conta", "Repositório (dono/nome)", "Repositórios públicos", "Conexão indisponível"),
    "atividades": ("Buscar atividade", "Acompanhar GitHub", "Nenhuma atividade"),
    "atualizacoes": ("Adicionar origem", "Verificar agora", "Origens monitoradas", "Nenhuma origem"),
    "configuracoes": ("Armazenamento", "Privacidade e segurança", "Sobre o ReiVex"),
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
    return tuple(normalized(node.get(attr, "")) for attr in ("text", "content-desc"))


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


def tap(label, *, bottom_bar=False):
    root, _ = wait_for_window(lambda window: clickable_centers(window, label), f"action {label!r}")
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


def return_to_home(*, from_tool=False):
    back()
    root, _ = wait_for_window(
        lambda tree: active_component() == HOME and
        (has_marker(tree, MARKERS["inicio"]) or (from_tool and has_marker(tree, MARKERS["ferramentas"]))),
        "Android Back to Início or Ferramentas",
    )
    if from_tool and not has_marker(root, MARKERS["inicio"]):
        back()
        wait_screen("inicio", HOME)


@contextlib.contextmanager
def record_motion(folder):
    """Best-effort recording; no recording is not evidence of motion."""
    shell("rm", "-f", MOTION_VIDEO)
    with (folder / "screenrecord.log").open("wb") as log:
        process = subprocess.Popen(
            ["adb", "shell", "screenrecord", "--time-limit", "18", MOTION_VIDEO],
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
                adb("pull", MOTION_VIDEO, str(folder / "transicoes.mp4"), check=False)
            if not (folder / "transicoes.mp4").is_file():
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
        shell("wm", "size", "reset")
        shell("wm", "density", "reset")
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
    ):
        tap(label, bottom_bar=True)
        capture_screen(folder, number, route, activity)
        return_to_home()

    with record_motion(folder):
        tap("Projetos", bottom_bar=True)
        capture_screen(folder, 4, "projetos", HOME)
        return_to_home()
        tap("Mais", bottom_bar=True)
        capture_screen(folder, 9, "ferramentas", HOME)

    for number, label, route in (
        (5, "GitHub", "github"),
        (6, "Atividades", "atividades"),
        (7, "Atualizações", "atualizacoes"),
        (8, "Configurações", "configuracoes"),
    ):
        tap(label)
        capture_screen(folder, number, route, HOME)
        return_to_home(from_tool=True)
        if number < 8:
            tap("Mais", bottom_bar=True)
            wait_screen("ferramentas", HOME)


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
