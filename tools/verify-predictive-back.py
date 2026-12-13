#!/usr/bin/env python3
"""Exercise a dedicated gesture-navigation Android device and save observed video/UI evidence.

Run after onboarding, with MoPulse on Home and the Settings icon visible.
Does not alter permissions, display settings, navigation mode, or recording state.
The video must still be reviewed for occlusion and optical continuity.
"""
from argparse import ArgumentParser
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

parser = ArgumentParser(description=__doc__)
parser.add_argument("--adb", default="adb")
parser.add_argument("--serial", required=True)
parser.add_argument("--out", required=True, type=Path)
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=True)
adb = [args.adb, "-s", args.serial]
package = "com.moqiu.monex.pulse"


def shell(*cmd):
    return subprocess.check_output(adb + ["shell", *map(str, cmd)], timeout=90).decode(errors="replace").strip()


def expect(label, stage):
    time.sleep(.85)
    shell("uiautomator", "dump", "/data/local/tmp/mopulse-back.xml")
    xml = shell("cat", "/data/local/tmp/mopulse-back.xml")
    (args.out / (stage + ".xml")).write_text(xml)
    nodes = ET.fromstring(xml).iter("node")
    for node in nodes:
        if node.get("package") == package and label in (node.get("text"), node.get("content-desc")):
            x, y, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds")))
            if right > x and bottom > y:
                print(stage, label, flush=True)
                return (x + right) // 2, (y + bottom) // 2
    raise AssertionError(f"{stage}: UI missing {label}")


size = shell("wm", "size")
width, height = map(int, re.findall(r"(\d+)x(\d+)", size)[-1])
print("API", shell("getprop", "ro.build.version.sdk"), size)
if shell("settings", "get", "secure", "navigation_mode") != "2":
    raise SystemExit("This test needs gesture navigation")


def record(name, right, duration, reverse=False):
    path = f"/sdcard/MoPulse-{name}-{time.time_ns()}.mp4"
    recorder = subprocess.Popen(adb + ["shell", "screenrecord", "--time-limit", "6", path])
    try:
        time.sleep(1.3)
        x, y = (width - 2 if right else 1), int(height * .56)
        end = int(width * (.22 if right else .78))
        if reverse:
            # A continuous down / move / reverse / up stream, not two separate swipes.
            commands = [f"input motionevent DOWN {x} {y}"]
            for i in [1, 2, 3, 4, 5, 6, 5, 4, 3, 2, 1, 0]:
                at = round(x + (end - x) * i / 6)
                commands.append(f"input motionevent MOVE {at} {y}")
            commands.append(f"input motionevent UP {x} {y}")
            shell(" && ".join(commands))
        else:
            shell("input", "swipe", x, y, end, y, duration)
    finally:
        if recorder.wait(timeout=45) == 0:
            subprocess.run(adb + ["pull", path, str(args.out / (name + ".mp4"))], check=True)


for name, right, duration in [("left", False, 1200), ("right", True, 1200), ("fast", False, 150)]:
    shell("input", "tap", *expect("设置", name + "-home"))
    expect("主题与外观", name + "-settings")
    if name == "left":
        record("cancel", False, 0, reverse=True)
        expect("主题与外观", "after-cancel")
    record(name, right, duration)
    expect("设置", name + "-returned")
record("system-home", False, 900)
print(shell("dumpsys window | grep mCurrentFocus"))
