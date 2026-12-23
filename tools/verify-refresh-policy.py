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
        adb = apk.read("adb-rate.sh").decode()
        script = apk.read("refresh-rate-policy.sh").decode()
else:
    adb = (Path(__file__).resolve().parents[1] / "app/src/main/resources/adb-rate.sh").read_text()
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
    if key == os.environ.get('READ_FAIL'): sys.exit(2)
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

peak = "system:peak_refresh_rate"
low = "system:min_refresh_rate"
with tempfile.TemporaryDirectory() as base:
    folder = Path(base)
    state = folder / "database.json"
    binder = folder / "binder"
    for name, code in {
        "service": '#!/bin/sh\necho "$*" >> "$BINDER"\n[ "$FROZEN" = yes ] || echo "$5" > "$BINDER.mode"\n',
        "settings": settings,
        "dumpsys": """#!/bin/sh
case "$*" in
*package*) [ "$GRANT" = yes ] && echo 'android.permission.WRITE_SECURE_SETTINGS: granted=true' ;;
*SurfaceFlinger*)
    if [ -f "$BINDER.mode" ]; then
        echo "$MO_TEST_DUMP" | sed "s/^activeMode=//;s/^{id=$(cat "$BINDER.mode"),/activeMode=&/"
    else echo "$MO_TEST_DUMP"; fi ;;
esac
""",
        "id": '#!/bin/sh\necho "$MO_TEST_UID"\n',
        "am": '#!/bin/sh\necho "${MO_TEST_USER:-0}"\n',
    }.items():
        file = folder / name
        file.write_text(code)
        file.chmod(0o700)

    def run(uid, *args, fail=False, field='vsyncRate', **changes):
        body = script if uid == '0' else adb
        dump = 'activeMode={id=3, resolution=1080x2400, ' + field + '=90.00 Hz}'
        dump += '\n{id=5, resolution=1080x2400, ' + field + '=120.00 Hz}'
        dump += '\n{id=8, resolution=1080x2400, ' + field + '=60.00 Hz}'
        env = dict(os.environ, MO_TEST_UID=uid, MO_TEST_SETTINGS=str(state), MO_TEST_DUMP=dump,
                   BINDER=str(binder), GRANT="yes")
        env.update(changes)
        result = subprocess.run(['/bin/sh', '-c', body.replace("PATH=/system/bin", "PATH=" + base + ":/usr/bin:/bin"),
                                 'test', *args], env=env, capture_output=True, text=True, timeout=15)
        assert bool(result.returncode) == fail, (args, result)
        return result.stdout.strip()

    initial = {peak: "90"}
    state.write_text(json.dumps(initial))
    for key in ('vsyncRate', 'refreshRate'):
        assert run('0','0','read',field=key).endswith('active|3|1080x2400|90.00')
        assert run('2000','read',field=key) == 'policy|null|90\nactive|3|1080x2400|90.00'
    before = ('null', '90', 'null', 'null', 'null', '3@1080x2400@90.00')
    target = ('120',) * 5 + ('5@1080x2400@120.00',)
    for changes in [dict(MO_TEST_UID='2000'), dict(MO_TEST_USER='10'),
                    dict(READ_FAIL='secure:min_refresh_rate'), dict(MO_TEST_DUMP=''),
                    dict(MO_TEST_DENY='secure:peak_refresh_rate'), dict(MO_TEST_DENY='system:user_refresh_rate')]:
        run('0','0','apply', *before, *target, fail=True, **changes)
        assert json.loads(state.read_text()) == initial and not binder.exists()
    run('0','0','apply', *before, *target, fail=True, FROZEN='yes')
    assert json.loads(state.read_text()) == initial
    binder.unlink()
    assert run('0','0','apply', *before, *target) == 'verified'
    assert len(json.loads(state.read_text())) == 5
    assert binder.read_text().strip() == 'call SurfaceFlinger 1035 i32 5'
    assert run('0','0','read').endswith('active|5|1080x2400|120.00')
    run('0','0','restore', *target, *before, fail=True, MO_TEST_DENY='secure:min_refresh_rate')
    remaining = ('null', '90', *target[2:])
    assert run('0','0','restore', *remaining, *before) == 'verified'
    assert json.loads(state.read_text()) == initial
    assert binder.read_text().endswith('call SurfaceFlinger 1035 i32 3\n')
    assert run('0','0','apply', *before, *target) == 'verified'
    changed = json.loads(state.read_text()) | {'secure:min_refresh_rate':'75'}
    state.write_text(json.dumps(changed))
    run('0','0','restore', *target, *before, fail=True)
    assert json.loads(state.read_text()) == changed
    def external(values): return (*values[:2], '75', *values[3:])
    assert run('0','0','restore', *external(target), *external(before)) == 'verified'
    assert json.loads(state.read_text()) == initial | {'secure:min_refresh_rate':'75'}
    state.write_text(json.dumps(initial))
    binder.unlink()
    (folder / 'binder.mode').unlink()
    custom = ('default', '0', '-1', '90.5', 'null', before[-1])
    keys = [low, peak, 'secure:min_refresh_rate', 'secure:peak_refresh_rate', 'system:user_refresh_rate']
    baseline = dict(zip(keys[:4], custom[:4]))
    state.write_text(json.dumps(baseline))
    sixty = ('60.0',) * 5 + ('8@1080x2400@60.00',)
    for op, src, dst in [('apply', custom, target), ('apply', target, sixty), ('restore', sixty, custom)]:
        assert run('0', '0', op, *src, *dst) == 'verified'
    assert json.loads(state.read_text()) == baseline
    assert binder.read_text().splitlines() == ['call SurfaceFlinger 1035 i32 ' + i for i in ['5','8','3']]
    binder.unlink()
    (folder / 'binder.mode').unlink()
    state.write_text(json.dumps(initial))
    print('Root five-field lock, physical mode selection and restore passed.')
    update = ('write', 'null', '90', '120', '120')
    for options in [dict(GRANT='no'), dict(MO_TEST_USER='10'), dict(MO_TEST_UID='0'),
                    dict(MO_TEST_DENY=low), dict(MO_TEST_DENY=peak)]:
        run('2000', *update, fail=True, **options)
        assert json.loads(state.read_text()) == initial
    run('2000','write','null','60','120','120',fail=True)
    assert json.loads(state.read_text()) == initial
    run('2000',*update,fail=True,MO_TEST_OVERRIDE=peak)
    assert json.loads(state.read_text()) == {peak:'75'}
    state.write_text(json.dumps(initial))
    assert run('2000',*update) == 'verified'
    assert json.loads(state.read_text()) == {peak:'120', low:'120'}
    assert run('2000','write','120','120','null','90') == 'verified'
    assert json.loads(state.read_text()) == initial
    assert not binder.exists()
    print('ADB UID, user, permission, stale receipt, denied writes, readback and restore passed.')
