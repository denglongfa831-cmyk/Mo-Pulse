#!/usr/bin/env python3
"""Exercise the packaged policy script with isolated Android service stand-ins."""

from argparse import ArgumentParser
from pathlib import Path
import json
import os
import subprocess
import tempfile
from zipfile import ZipFile

parser = ArgumentParser(description=__doc__)
parser.add_argument("--apk", type=Path)
args = parser.parse_args()
if args.apk:
    with ZipFile(args.apk) as apk:
        script = apk.read("refresh-rate-policy.sh").decode()
else:
    script = (Path(__file__).resolve().parents[1] / "app/src/main/resources/refresh-rate-policy.sh").read_text()

settings = """#!/usr/bin/env python3
import json, os, sys
from pathlib import Path

assert sys.argv[1:3] == ['--user', os.environ.get('MO_TEST_CALLER','0')]
if sys.argv[3] == 'list':
    if sys.argv[4] == 'secure': print('app_refresh_rate=other.app:60,com.test.launcher:120')
    sys.exit(0)
op, namespace, name, *values = sys.argv[3:]
state = Path(os.environ['MO_TEST_SETTINGS'])
data = json.loads(state.read_text())
key = namespace + ':' + name
if op == 'get':
    print(data.get(key, 'null'))
    sys.exit(0)
if key == os.environ.get('MO_TEST_DENY'):
    sys.exit(2)
if op == 'delete':
    data.pop(key, None)
elif op == 'put' and len(values) == 1:
    data[key] = values[0]
    if key == os.environ.get('MO_TEST_OVERRIDE'):
        data['system:peak_refresh_rate'] = '75'
else:
    sys.exit(2)
state.write_text(json.dumps(data))
"""

display = """#!/usr/bin/env python3
import json, os, sys
from pathlib import Path

if sys.argv[1] == 'package':
    print('com.test.launcher/.Home')
    sys.exit(0)
assert sys.argv[1] == 'display'
op, *args = sys.argv[2:]
available = os.environ.get('MO_TEST_PREFERENCE') == 'yes'
if op == 'help':
    print('  set-user-preferred-display-mode WIDTH HEIGHT REFRESH-RATE DISPLAY_ID' +
          (' (optional) STORE_MODE (optional)' if available else ' (optional)'))
    print('    A description mentioning STORE_MODE is not an argument declaration.')
    if available:
        print('  reset-user-preferred-display-mode DISPLAY_ID (optional)')
    print('  get-user-preferred-display-mode DISPLAY_ID (optional)')
    sys.exit(0)

assert available
state = Path(os.environ['MO_TEST_SETTINGS'])
data = json.loads(state.read_text())
current = 'display:preferred_mode'
if op == 'get-user-preferred-display-mode':
    assert args == ['0']
    print('User preferred display mode: ' + os.environ.get('MO_TEST_INVALID_MODE',
          data.get(current, 'null').replace('x', ' ').replace('@', ' ')))
    sys.exit(0)
if op == 'set-user-preferred-display-mode':
    w, h, hz, display_id, store = args
    assert display_id == '0' and store == 'false'
    data[current] = f'{w}x{h}@{float(hz)}'
elif op == 'reset-user-preferred-display-mode':
    assert args == ['0']
    if 'stored_mode' in data:
        data[current] = data['stored_mode']
    else:
        data.pop(current, None)
else:
    sys.exit(3)
state.write_text(json.dumps(data))
"""

peak = "system:peak_refresh_rate"
low = "system:min_refresh_rate"
mode = "secure:refresh_rate_mode"
preferred = "display:preferred_mode"
with tempfile.TemporaryDirectory() as base:
    folder = Path(base)
    state = folder / "database.json"
    for name, code in {
        "getprop": '#!/bin/sh\necho 37\n',
        "service": '#!/bin/sh\nprintf "%s\\n" "$*"\n',
        "settings": settings,
        "cmd": display,
        "dumpsys": '#!/bin/sh\n[ "$*" = "-t 10 SurfaceFlinger" ] && printf "%s\\n" "$MO_TEST_DUMP"\n',
        "id": '#!/bin/sh\nprintf "%s\\n" "${MO_TEST_UID:-0}"\n',
        "am": '#!/bin/sh\n[ "$1" = get-current-user ] && printf "%s\\n" "${MO_TEST_USER:-0}"\n',
    }.items():
        file = folder / name
        file.write_text(code)
        file.chmod(0o700)
    assert "PATH=/system/bin\n" in script
    isolated = script.replace("PATH=/system/bin\n", 'PATH="$MO_TEST_PATH:/usr/bin:/bin"\n', 1)

    def call(*arguments, **overrides):
        env = dict(os.environ, MO_TEST_PATH=base, MO_TEST_SETTINGS=str(state), **overrides)
        return subprocess.run(["sh", "-c", isolated, "test-display", env.get("MO_TEST_CALLER","0"), *arguments],
                              env=env, capture_output=True, text=True, timeout=16)

    def store(**values):
        state.write_text(json.dumps(values))

    def read():
        return json.loads(state.read_text())

    store(**{peak: "90", mode: "0"})
    first = call("read", peak, low, mode)
    assert first.returncode == 0 and first.stdout.splitlines() == [f"{peak}|90", f"{low}|null", f"{mode}|0"]
    for options in ({"MO_TEST_UID": "2000"}, {"MO_TEST_USER": "10"}):
        assert call("apply", f"{peak}|90|120", **options).returncode != 0
    assert call("apply", f"{peak}|90|NaN").returncode != 0
    assert call("apply", "global:unrelated|0|1").returncode != 0
    assert call("apply", f"{peak}|89|119.88").returncode != 0
    assert read() == {peak: "90", mode: "0"}
    print("Root and user admission, key/value validation and compare-before-write verified")

    applied = call("apply", f"{peak}|90.0|119.88", f"{low}|null|119.88", f"{mode}|0|3")
    assert applied.returncode == 0 and applied.stdout.strip() == "applied", applied
    assert read() == {peak: "119.88", low: "119.88", mode: "3"}
    restored = call("apply", f"{low}|119.88|null", f"{peak}|119.88|90", f"{mode}|3|0")
    assert restored.returncode == 0 and read() == {peak: "90", mode: "0"}
    print("Exact fractional policy write, readback and restoration of absent keys verified")

    attempted = call("apply", f"{peak}|90|120", f"{low}|null|120", MO_TEST_DENY=low)
    assert attempted.returncode != 0
    assert read() == {peak: "90", mode: "0"}, read()
    overridden = call("apply", f"{peak}|90|120", f"{mode}|0|3", MO_TEST_OVERRIDE=mode)
    assert overridden.returncode != 0
    assert read() == {peak: "75", mode: "0"}, read()
    print("Partial failure and preservation of an external policy override verified")

    assert call("read", preferred).stdout.strip() == f"{preferred}|unsupported"
    assert call("apply", f"{preferred}|none|1440x3168@60").returncode != 0
    stock = {peak: "120", "stored_mode": "1440x3168@120", preferred: "1440x3168@120"}
    store(**stock)

    def with_display(*arguments, **overrides):
        return call(*arguments, MO_TEST_PREFERENCE="yes", **overrides)

    assert with_display("read", preferred).stdout.strip() == f"{preferred}|1440x3168@120"
    assert with_display("read", preferred, MO_TEST_INVALID_MODE="1440 3168 60\nextra").stdout.strip() == f"{preferred}|unsupported"
    for bad in ("1440x3168@60;whoami", "1440x3168@0", "-1x-1@-1", "99999x3168@60", "1440x3168@60e0"):
        assert with_display("apply", f"{preferred}|1440x3168@120|{bad}").returncode != 0
    assert with_display("apply", f"{preferred}|1440x3168@90|1440x3168@60").returncode != 0
    assert with_display("apply", f"{preferred}|1440x2376@120|1440x3168@60").returncode != 0
    assert read() == stock
    result = with_display("apply", f"{preferred}|1440x3168@120.0|1440x3168@59.94")
    assert result.returncode == 0 and read() == (stock | {preferred: "1440x3168@59.94"}), result
    result = with_display("apply", f"{preferred}|1440x3168@59.94|1440x3168@120")
    assert result.returncode == 0 and read() == (stock | {preferred: "1440x3168@120.0"}), result
    print("Named display command availability, fractional precision, and ownership validation verified")

    store(**{peak: "120"})
    result = with_display("apply", f"{preferred}|none|1440x3168@60", f"{peak}|120|60", MO_TEST_DENY=peak)
    assert result.returncode != 0 and read() == {peak: "120"}, result
    result = with_display("apply", f"{preferred}|none|1440x3168@60")
    assert result.returncode == 0 and read()[preferred] == "1440x3168@60.0", result
    result = with_display("apply", f"{preferred}|1440x3168@60|none")
    assert result.returncode == 0 and read() == {peak: "120"}, result
    print("Nonpersistent display preference recovery after partial failure and explicit reset verified")

    for dump, result in (
        ("  debugDisplayModeSetByBackdoor=true", "on"),
        ("  debugDisplayModeSetByBackdoor: false", "off"),
        ("(mode override by backdoor: yes)", "on"),
        ("(mode override by backdoor: no)", "off"),
        ("otherdebugDisplayModeSetByBackdoor=true", "unknown"),
        ("", "unknown"),
    ):
        assert call("probe", MO_TEST_DUMP=dump).stdout.strip() == result
    assert read() == {peak: "120"}
    print("Read-only debug override probe verified")

    owner10 = dict(MO_TEST_USER="10", MO_TEST_CALLER="10")
    for hz in ("60", "90", "120", "119.88"):
        store(**{peak:"120"})
        attempt = call("apply", f"{peak}|120|{hz}", f"{low}|null|{hz}", **owner10)
        assert attempt.returncode == 0 and read() == {peak:hz,low:hz}, attempt
        assert call("apply",f"{low}|{hz}|null",f"{peak}|{hz}|120",**owner10).returncode == 0
        assert read() == {peak:"120"}
    assert call("apply","secure:oplus_customize_screen_refresh_rate|null|4").returncode != 0
    assert call("apply","global:user_preferred_refresh_rate|null|90",**owner10).returncode != 0
    assert read() == {peak:"120"}
    print("Secondary Android user, 60/90/120/119.88 pair restoration, vendor enum and global write rejection verified")
    test_dump = "Pacesetter Display 3\nactiveMode={id=4, vsyncRate=119.88 Hz}\ndisplayManagerPolicy="
    assert call("active",MO_TEST_DUMP=test_dump).stdout.strip() == "119.88"
    assert call("active",MO_TEST_DUMP="other activeMode= vsyncRate=90 Hz").stdout.strip() == ""
    print("SurfaceFlinger sample and ambiguous output rejection verified")

    assert call("launcher").stdout.strip() == "120"
    pair = ["system:user_refresh_rate", low, "secure:min_refresh_rate", peak, "secure:peak_refresh_rate"]
    baseline = {low:"120",peak:"120"}
    store(**baseline)
    lock = [f"{k}|{baseline.get(k,'null')}|60" for k in pair]
    assert call("apply", *lock, MO_TEST_DENY=pair[-1]).returncode != 0
    assert read() == baseline
    assert call("apply", *lock).returncode == 0
    assert read() == dict.fromkeys(pair,"60")
    assert call("apply",*[f"{k}|60|{baseline.get(k,'null')}" for k in reversed(pair)]).returncode == 0
    assert read() == baseline
    print("Launcher mapping, dual namespace lock, last-write failure rollback, absent-key restoration verified")

    sf = """Pacesetter Display 453
    activeMode={id=83, hwcId=8, resolution=1440x3168, vsyncRate=120.00 Hz, group=1}
    displayModes=
        {id=14, hwcId=6, resolution=1440x3168, vsyncRate=60.00 Hz, group=1}
        {id=83, hwcId=8, resolution=1440x3168, vsyncRate=120.00 Hz, group=1}
        {id=6, hwcId=10, resolution=1080x2376, vsyncRate=90.00 Hz, group=1}
    displayManagerPolicy="""
    rows = call("modes",MO_TEST_DUMP=sf)
    assert "M 453 14 1440x3168 60.00 1" in rows.stdout, rows
    for token, number in [("453:14:1440x3168:60.00:1",14),("453:83:1440x3168:120.00:1",83)]:
        r = call("physical",token,MO_TEST_DUMP=sf)
        assert r.stdout.strip()==f"call SurfaceFlinger 1035 i32 {number}", r
    for token in ("60","453:60:1440x3168:60.00:1","453:6:1080x2376:90.00:1","454:14:1440x3168:60.00:1"):
        assert call("physical",token,MO_TEST_DUMP=sf).returncode != 0
    print("Physical ID 14 for 60 Hz, original 83 for 120 Hz, stale display and wrong dimensions rejected")
