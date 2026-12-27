#!/usr/bin/env python3
"""Drive the Android app on a dedicated acceptance device and retain its crash logs."""

from argparse import ArgumentParser
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.moqiu.monex.pulse"
ACTIVITY = PACKAGE + "/.MainActivity"
TABS = ("首页", "显示", "录制", "监测", "记录")


class Device:
    def __init__(self, adb, serial):
        self.command = [adb, "-s", serial]

    def call(self, *args, timeout=35):
        return subprocess.check_output(self.command + list(args), timeout=timeout)

    def shell(self, *args, timeout=35):
        return self.call("shell", *map(str, args), timeout=timeout).decode(errors="replace").strip()

    def layout(self):
        result = self.shell("uiautomator", "dump", "/data/local/tmp/mopulse-ui.xml", timeout=90)
        if "hierchary dumped" not in result and "hierarchy dumped" not in result:
            raise RuntimeError(result)
        return ET.fromstring(self.call("exec-out", "cat", "/data/local/tmp/mopulse-ui.xml"))

    def node(self, label, *, switch=False, tab=False):
        layout = self.layout()
        candidates = []
        for node in layout.iter("node"):
            if node.get("package") != PACKAGE or label not in (node.get("text"), node.get("content-desc")):
                continue
            if switch and node.get("checkable") != "true":
                continue
            x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.attrib["bounds"]))
            if x1 < x2 and y1 < y2:
                candidates.append((((x1 + x2) // 2, (y1 + y2) // 2), node))
        if candidates:
            return max(candidates, key=lambda item: item[0][1]) if tab else candidates[0]
        raise LookupError(label)

    def tap(self, point):
        self.shell("input", "tap", *point)

    def click(self, label):
        self.tap(self.node(label)[0])

    def find_settings_row(self, label, *, switch=False):
        bounds = self.layout().find("node").attrib["bounds"]
        left, top, right, bottom = map(int, re.findall(r"-?\d+", bounds))
        x, height = (left + right) // 2, bottom - top
        for _ in range(6):
            try:
                return self.node(label, switch=switch)
            except LookupError:
                self.shell("input", "swipe", x, top + height * 4 // 5, x, top + height // 3, 280)
        raise LookupError(label)

    def launch(self, *, cold=False):
        if cold:
            self.shell("am", "force-stop", PACKAGE)
        result = self.shell("am", "start", "-W", "-n", ACTIVITY, timeout=90)
        if "Status: ok" not in result:
            raise RuntimeError(result)
        self.assert_foreground()

    def assert_foreground(self):
        windows = self.shell("dumpsys", "window", "windows")
        if not any(PACKAGE in line and "mCurrentFocus" in line for line in windows.splitlines()):
            raise AssertionError("MoPulse lost window focus")
        if not self.shell("pidof", PACKAGE):
            raise AssertionError("MoPulse process exited")

    def screenshot(self, file):
        png = self.call("exec-out", "screencap", "-p", timeout=45)
        if not png.startswith(b"\x89PNG\r\n\x1a\n"):
            raise RuntimeError("Screen capture failed")
        file.write_bytes(png)


def run(device, output, quick):
    device.launch(cold=True)
    try:
        device.click("开始使用")
    except LookupError:
        pass  # The dedicated test device can already have completed onboarding.
    device.node("MoPulse")
    device.screenshot(output / "home.png")

    for index in range(1 if quick else 20):
        device.launch(cold=True)
        device.node("首页")
        print(f"cold_start {index + 1}", flush=True)

    tab_points = [device.node(label, tab=True)[0] for label in TABS]
    for index in range(len(TABS) if quick else 200):
        target = (index + 1) % len(TABS)
        device.tap(tab_points[target])
        device.assert_foreground()
        selected = device.node(TABS[target], tab=True)[1].get("selected")
        if selected != "true":
            raise AssertionError(f"Tab {TABS[target]} did not become selected")
        print(f"tab_switch {index + 1}", flush=True)

    if not quick:
        burst = tab_points[1:] + tab_points[:1]
        device.shell(" ; ".join(f"input tap {x} {y}" for x, y in burst * 4), timeout=90)
        device.assert_foreground()
        if device.node("首页", tab=True)[1].get("selected") != "true":
            raise AssertionError("Home did not remain selected after fast navigation")
        print("rapid_navigation", len(burst) * 4, flush=True)

    current = 0
    for index in range(2 if quick else 100):
        target = len(TABS) - 1 - current
        device.shell("input", "touchscreen", "draganddrop", *tab_points[current], *tab_points[target], 420)
        device.assert_foreground()
        if device.node(TABS[target], tab=True)[1].get("selected") != "true":
            raise AssertionError(f"Drag did not select {TABS[target]}")
        current = target
        print(f"nav_drag {index + 1}", flush=True)

    device.tap(tab_points[0])
    device.click("设置")
    for theme, screenshot in (("深色", "settings-dark.png"), ("浅色", "settings-light.png")):
        device.click("主题与外观")
        device.click(theme)
        device.click("完成")
        device.assert_foreground()
        device.screenshot(output / screenshot)
        print("theme", theme, flush=True)
    for index in range(1 if quick else 100):
        device.click("主题与外观")
        device.node("完成")
        device.click("完成")
        device.node("主题与外观")
        print(f"appearance_sheet {index + 1}", flush=True)

    try:
        point, node = device.find_settings_row("液态玻璃效果", switch=True)
    except LookupError:
        print("glass_switch unavailable on this Android renderer", flush=True)
    else:
        before = node.get("checked")
        device.tap(point)
        if device.node("液态玻璃效果", switch=True)[1].get("checked") == before:
            raise AssertionError("Glass switch did not change state")
        device.tap(point)
        print("glass_switch off/on", flush=True)
    device.tap(device.find_settings_row("关于MoPulse")[0])
    device.node("开源致谢")
    device.screenshot(output / "about.png")
    device.shell("input", "keyevent", "KEYCODE_BACK")
    device.shell("input", "keyevent", "KEYCODE_BACK")

    for index in range(2 if quick else 50):
        device.shell("input", "keyevent", "KEYCODE_HOME")
        device.launch()
        device.node("首页")
        print(f"background_foreground {index + 1}", flush=True)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True, help="Dedicated Android acceptance device")
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--quick", action="store_true", help="Run only a short smoke test")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    device = Device(args.adb, args.serial)
    print("Android API", device.shell("getprop", "ro.build.version.sdk"),
          "ABI", device.shell("getprop", "ro.product.cpu.abi"), flush=True)
    if device.shell("getprop", "sys.boot_completed") != "1":
        raise RuntimeError("Android did not finish booting")
    if not device.shell("cmd", "package", "path", "android").startswith("package:"):
        raise RuntimeError("Android Package Manager unavailable")
    with (args.out / "android.log").open("wb") as log:
        logger = subprocess.Popen(device.command + ["logcat", "-b", "crash", "-b", "events", "-T", "1"], stdout=log)
        try:
            result = device.call("install", "-r", "--no-streaming", str(args.apk), timeout=120)
            print(result.decode(errors="replace").strip(), flush=True)
            device.shell("input", "keyevent", "KEYCODE_WAKEUP")
            device.shell("wm", "dismiss-keyguard")
            run(device, args.out, args.quick)
            time.sleep(1)
        finally:
            logger.terminate()
            logger.wait(timeout=10)
    package = re.escape(PACKAGE)
    relevant = rf"Process: {package}[,:]|am_(?:crash|anr).*{package}|>>> {package} <<<"
    if re.search(relevant, (args.out / "android.log").read_text(errors="replace")):
        raise AssertionError("Android reported an app crash or ANR")
    print("Completed the requested UI run", flush=True)


if __name__ == "__main__":
    main()
