import subprocess as sp,sys,time,re,xml.etree.ElementTree as ET,pathlib,traceback
pkg='com.moqiu.monex.pulse'
def adb(*args):
    return sp.check_output(['adb',*args],timeout=20)
def sh(*args):
    return adb('shell',*args).decode(errors='replace').strip()
def snap(name):
    time.sleep(1.5)
    pathlib.Path('checks/'+name+'.png').write_bytes(adb('exec-out','screencap','-p'))
    print(name, [l.strip() for l in sh('dumpsys','window','windows').splitlines() if 'mCurrentFocus' in l][:1])
def tree():
    for i in range(3):
        try:
            sh('uiautomator','dump','/data/local/tmp/p.xml')
            root=ET.fromstring(adb('exec-out','cat','/data/local/tmp/p.xml'))
            rows=[]
            for n in root.iter('node'):
                for attr in ('text','content-desc'):
                    text=n.get(attr)
                    if text: rows.append((text,list(map(int,re.findall(r'-?\d+',n.get('bounds'))))))
            print('UI', [s[:50] for s,b in rows][:55])
            return rows
        except Exception: time.sleep(1)
    return []
def tap(*labels,scroll=False,optional=False):
    for i in range(14 if scroll or not optional else 2):
        rows=tree()
        if any("isn't responding" in t for t,b in rows):
            for t,(l,y,r,z) in rows:
                if t=='Wait':
                    sh('input','tap',str((l+r)//2),str((y+z)//2))
                    time.sleep(6)
            continue
        for text,b in rows:
            if text.lower() in [l.lower() for l in labels] and b[3]>b[1]:
                print('TAP',text,b)
                sh('input','tap',str((b[0]+b[2])//2),str((b[1]+b[3])//2))
                time.sleep(1.3)
                return True
        if scroll:
            sh('input','swipe','38','1050','38','300','450')
            time.sleep(1)
            snap('scroll'+str(i))
    if not optional: raise Exception('Missing '+str(labels))
    return False
def launch():
    print(sh('am','start','-W','-n',pkg+'/.MainActivity'))
    time.sleep(2)
def back(): sh('input','keyevent','4');time.sleep(1)
def tile(kind):
    component=pkg+'/.tiles.'+kind+'TileService'
    sh('cmd','statusbar','add-tile',component)
    time.sleep(1)
    sh('cmd','statusbar','expand-settings')
    time.sleep(2)
    sh('cmd','statusbar','click-tile',component)
    time.sleep(2)
def home(): sh('input','keyevent','3');time.sleep(1)
def launchgame(game):
    sh('monkey','-p',game,'-c','android.intent.category.LAUNCHER','1')
    time.sleep(5)
for perm in ['POST_NOTIFICATIONS','RECORD_AUDIO']:
    sh('pm','grant',pkg,'android.permission.'+perm)
sh('appops','set',pkg,'GET_USAGE_STATS','allow')
launch()
time.sleep(2)
snap('welcome')
tap('开始使用',scroll=True)
time.sleep(5)
snap('home')
tap('游戏配置')
snap('profiles')
tap('添加游戏')
time.sleep(3)
snap('add')
rows=tree()
for t,b in rows:
    if t.startswith("com.") and b[3]>b[1]:
        sh('input','tap',str((b[0]+b[2])//2),str((b[1]+b[3])//2))
        time.sleep(3)
        snap("profile")
        tap('节能')
        for attempt in range(3):
            tap('保存配置',scroll=True)
            time.sleep(3)
            rows=tree()
            if '已配置 1' in {t for t,b in rows}: break
        snap('configured')
        assert '已配置 1' in {t for t,b in rows}
        assert '节能' in {t for t,b in rows}
        break
else:
    raise Exception('no available app')
sh('am','force-stop',pkg)
