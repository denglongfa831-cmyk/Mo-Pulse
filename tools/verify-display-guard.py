#!/usr/bin/env python3
"""Exercise the packaged display watchdog against isolated WindowManager fixtures."""
import os
from pathlib import Path
import shlex
import signal
import subprocess
import sys
import tempfile
import time
import uuid
import zipfile

shizuku = "--shizuku" in sys.argv
adb = "--adb" in sys.argv
if len(sys.argv) > 1 and not adb and not shizuku:
    with zipfile.ZipFile(sys.argv[1]) as bundle:
        original = bundle.read('display-guard.sh').decode('utf-8')
else:
    original = (Path(__file__).resolve().parents[1] / "app/src/main/resources/display-guard.sh").read_text()
uid = "2000" if adb else "0"
if adb or shizuku:
    owner = ("ShizukuShell" if adb else "ShizukuRoot") if shizuku else "Wireless"
    original = f"MP_ADB=1; export MP_ADB\nMP_OWNER={owner}; MP_UID={uid}\n" + original

with tempfile.TemporaryDirectory(prefix='mopulse-display-') as sandbox:
    root = Path(sandbox)
    command = root / 'bin'
    command.mkdir()
    state = root / 'txn' / 'current'
    panel = root / 'fixture'
    panel.mkdir()
    (panel / 'size').write_text('960x1760')
    (panel / 'density').write_text('360')
    (panel / 'user').write_text('0')
    (panel / 'uid').write_text(uid)
    (panel / 'boot').write_text('isolated-boot-1')
    fake = """#!PYTHONSHEBANG
import os
from pathlib import Path
import sys

name = Path(sys.argv[0]).name
args = sys.argv[1:]
base = Path(os.environ['PULSE_PANEL_FIXTURE'])
if name == 'wm':
    kind = args[0]
    assert kind in ('size', 'density')
    assert args[-2:] == ['-d', '0']
    if len(args) == 4:
        new = args[1]
        if (base / 'deny').is_file() and (base / 'deny').read_text() == kind + ':' + new:
            sys.exit(2)
        (base / kind).write_text(new)
    print('Physical size: 1080x1920' if kind == 'size' else 'Physical density: 420')
    if (base / 'ambiguous').exists(): print('Unknown override: 885')
    value = (base / kind).read_text()
    if value != 'reset':
        print(('Override size: ' if kind == 'size' else 'Override density: ') + value)
elif name == 'am':
    assert args == ['get-current-user']
    print((base / 'user').read_text())
elif name == 'id':
    assert args == ['-u']
    print((base / 'uid').read_text())
elif name == 'stat':
    path = Path(args[-1]).resolve()
    assert path.is_relative_to(base.parent)
    print((base / 'uid').read_text() + ':' + oct(path.stat().st_mode & 0o777)[2:])
elif name == 'settings':
    raise AssertionError('display transaction must not touch refresh-rate settings')
"""
    for tool in ('wm', 'am', 'id', 'stat', 'settings'):
        (command / tool).write_text(fake.replace('PYTHONSHEBANG', sys.executable))
        (command / tool).chmod(0o700)
    guard = root / 'display-guard.sh'
    patched = original.replace('PATH=/system/bin', 'PATH=' + shlex.quote(str(command)) + ':/usr/bin:/bin')
    patched = patched.replace('/system/bin/sh', '/bin/sh')
    patched = patched.replace('/data/system/monex-pulse-display', str(state.parent))
    patched = patched.replace('/proc/sys/kernel/random/boot_id', str(panel / 'boot'))
    patched = patched.replace('/data/local/tmp/mopulse-display-shell', str(state.parent))
    guard.write_text(patched)
    env = os.environ | {'PULSE_PANEL_FIXTURE': str(panel)}

    def exec_guard(operation, token='', *args, error=False):
        result = subprocess.run(['/bin/sh', str(guard), operation, token, *args],
                                env=env, capture_output=True, text=True, timeout=10)
        assert bool(result.returncode) == error, (operation, result.stdout, result.stderr)
        return result.stdout

    def await_state(token, expected, wait_for=10):
        deadline = time.monotonic() + wait_for
        while time.monotonic() < deadline:
            status = exec_guard('status', token).splitlines()[0].split('|')[0]
            if status == expected:
                return
            assert status not in ('aborted','failed','restored','committed'), (status, expected)
            time.sleep(.15)
        raise AssertionError((status, expected))

    def begin(size, dpi):
        token = uuid.uuid4().hex
        exec_guard('prepare', token, size, dpi, '-', '-', patched)
        await_state(token, 'ready')
        exec_guard('apply', token)
        return token

    def panel_values():
        return ((panel / 'size').read_text(), (panel / 'density').read_text())

    def stop_worker():
        pid = int((state / 'worker-id').read_text().split()[0])
        assert str(state / 'worker.sh').encode() in Path(f'/proc/{pid}/cmdline').read_bytes()
        os.kill(pid, signal.SIGKILL)

    assert exec_guard('inspect').strip() == 'ready'
    exec_guard('prepare', uuid.uuid4().hex, '720x1280', '-', '120', '120', patched, error=True)
    original_values = panel_values()

    if adb or shizuku:
        (panel / 'ambiguous').touch()
        t = uuid.uuid4().hex
        exec_guard('prepare', t, '720x1280', '-', '-', '-', patched)
        await_state(t, 'aborted')
        exec_guard('apply', t, error=True)
        assert panel_values() == original_values
        exec_guard('clear', t)
        (panel / 'ambiguous').unlink()
        print('Unrecognized Shell snapshots block changes.', flush=True)

    t = begin('720x1280', '-')
    await_state(t, 'pending')
    assert panel_values() == ('720x1280', original_values[1])
    exec_guard('revert', t)
    await_state(t, 'restored')
    assert panel_values() == original_values
    exec_guard('clear', t)
    print('Resolution-only transaction leaves DPI untouched and reverts explicitly.', flush=True)

    t = begin('-', '320')
    await_state(t, 'pending')
    started = time.monotonic()
    assert panel_values() == (original_values[0], '320')
    await_state(t, 'restored', 22)
    elapsed = time.monotonic() - started
    assert 14.2 <= elapsed < 20, elapsed
    assert panel_values() == original_values
    exec_guard('clear', t)
    print(f'DPI-only operation restores independently after {elapsed:.2f}s without controller activity.', flush=True)

    t = begin('800x1440', '330')
    await_state(t, 'pending')
    assert panel_values() == ('800x1440', '330')
    exec_guard('keep', t)
    await_state(t, 'committed')
    assert panel_values() == ('800x1440', '330')
    exec_guard('clear', t)
    print('Confirmed combined change persists.', flush=True)

    t = begin('840x1500', '375')
    await_state(t, 'pending')
    stop_worker()
    (panel / 'boot').write_text('isolated-boot-2')
    (panel / 'uid').write_text('0' if adb else '2000')
    exec_guard('recover', t, error=True)
    assert panel_values() == ('840x1500', '375')
    (panel / 'uid').write_text(uid)
    exec_guard('recover', t)
    await_state(t, 'restored')
    assert panel_values() == ('800x1440', '330')
    exec_guard('clear', t)
    print('Worker death, boot identity change, and controller permission loss preserve recoverable state.', flush=True)

    (panel / 'deny').write_text('density:310')
    t = begin('720x1280', '310')
    await_state(t, 'restored')
    assert panel_values() == ('800x1440', '330')
    exec_guard('clear', t)
    print('Partial WindowManager write rolls the already applied size back.', flush=True)

    (panel / 'deny').unlink()
    t = begin('720x1280', '310')
    await_state(t, 'pending')
    (panel / 'size').write_text('750x1500')
    exec_guard('revert', t)
    await_state(t, 'restored')
    assert panel_values() == ('750x1500', '330')
    exec_guard('clear', t)
    (panel / 'density').write_text('reset')
    t = begin('-', '305')
    await_state(t, 'pending')
    if shizuku:
        guard.write_text(patched.replace('MP_OWNER=' + owner, 'MP_OWNER=Other'))
        exec_guard('status', t, error=True)
        guard.write_text(patched)
    exec_guard('revert', t)
    await_state(t, 'restored')
    assert panel_values() == ('750x1500', 'reset')
    exec_guard('clear', t)
    print('Independent override/reset, ownership and external changes passed.', flush=True)

    t = begin('720x1280', '310')
    await_state(t, 'pending')
    stop_worker()
    (state / 'owner').unlink()
    (state / 'worker.sh').write_text('exit 1')
    (panel / 'density').write_text('376')
    exec_guard('recover', t, patched)
    await_state(t, 'restored')
    assert panel_values() == ('750x1500', '376')
    exec_guard('clear', t)
    print('Legacy snapshot recovered without overwriting an external change.', flush=True)
