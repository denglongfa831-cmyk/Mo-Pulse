"""Run the fixed Android batch on simulated read-only Linux nodes and dumpsys output."""
import os
import subprocess
import tempfile
from pathlib import Path

src = Path(__file__).resolve().parents[1] / 'app/src/main/java/com/moqiu/monex/pulse/permissions/HardwareRead.kt'
script = src.read_text().split('"""')[1].replace("${'$'}", '$')
with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    def node(name, value):
        path = root/name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(str(value)+'\n')
        return path

    node('id', '#!/bin/sh\necho "$TEST_UID"').chmod(0o755)
    node('dumpsys', '''#!/bin/sh
test "$*" = '-t 1 meminfo com.game' || exit 1
echo '  TOTAL PSS:    2048  TOTAL RSS: 8500'
echo '  TOTAL PSS:    1024  TOTAL RSS: 4200'
''').chmod(0o755)
    node('proc/stat','cpu 1 2 3 4 5 6 7 8 9 0\ncpu0 1 2 3 4 5 6 7 8 9 0\nintr 200')
    node('sys/devices/system/cpu/online','0,2-4')
    node('sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq', 2400000)
    for name, value in [('gpuclk',500000000),('max_gpuclk',1100000000),('gpu_model','test GPU'),('gpu_busy_percentage','18%')]:
        node('sys/class/kgsl/kgsl-3d0/'+name,value)
    for i, (sensor,value) in enumerate([('battery',31800),('cpu0-0-usr',51000),('gpu-usr',45600),('skin',34500)]):
        node(f'sys/class/thermal/thermal_zone{i}/type',sensor)
        node(f'sys/class/thermal/thermal_zone{i}/temp',value)
    script = script.replace('/proc/',tmp+'/proc/').replace('/sys/',tmp+'/sys/')
    def run(uid, expected, flags):
        return subprocess.run(['/bin/sh','-c',script,'pulse',str(expected),flags,'com.game'],
            env={**os.environ,'TEST_UID':str(uid),'PATH':tmp+':/bin:/usr/bin'}, capture_output=True, text=True, timeout=5)
    assert run(2000,0,'cfglto').returncode == 42
    for uid in [0,2000]:
        data = run(uid,uid,'cfglto')
        assert data.returncode == 0, data
        lines = data.stdout.splitlines()
        assert lines[0] == 'uid='+str(uid)
        for expected in ['cpu0=2400000','online=0,2-4','gpu=500000000','pss=3072','model=test GPU']:
            assert expected in lines, data
        assert '31800' not in data.stdout and '34500' not in data.stdout
        for field in ['tc=51000','tg=45600','busy=18%']:
            assert (field in lines) == (uid==0), data
        assert 'intr' not in data.stdout
    assert 'busy' not in run(0,0,'c').stdout
    (root/'sys/class/kgsl/kgsl-3d0').rename(root/'sys/class/kgsl/absent')
    node('sys/class/devfreq/1234.mali/cur_freq', 456000000)
    node('sys/class/devfreq/1234.mali/max_freq', 890000000)
    node('sys/class/devfreq/1234.memory/cur_freq', 950000000)
    for uid in [0,2000]:
        data = run(uid,uid,'g')
        assert data.stdout.splitlines() == ['uid='+str(uid),'gpu=456000000','max=890000000','pss=3072'],data
    print('Hardware batch fixtures passed for both UIDs and a disconnected identity.')
