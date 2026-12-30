import subprocess as sp, time, re, xml.etree.ElementTree as ET
from pathlib import Path

def sh(*args):
    return sp.check_output(["adb","shell",*map(str,args)],timeout=30)
def snap(name):
    time.sleep(2)
    Path("checks/"+name+".png").write_bytes(sp.check_output(["adb","exec-out","screencap","-p"]))
    sh("uiautomator","dump","/data/local/tmp/check.xml")
    xml=sh("cat","/data/local/tmp/check.xml")
    Path("checks/"+name+".xml").write_bytes(xml)
    nodes={}
    for n in ET.fromstring(xml).iter('node'):
        label=n.attrib['text'] or n.attrib['content-desc']
        if label:
            nodes[label]=list(map(int,re.findall('[0-9]+',n.attrib['bounds'])))
    print(name,nodes)
    return nodes
def tap(nodes,label):
    x,y,r,b=nodes[label]
    sh('input','tap',(x+r)//2,(y+b)//2)
nodes=snap('player')
tap(nodes,'裁剪')
nodes=snap('trim')
label=next(k for k in nodes if '裁剪时间轴' in k)
x,y,r,b=nodes[label]
sh('input','swipe',x+11,(y+b)//2,x+(r-x)//3,(y+b)//2,630)
nodes=snap('start')
sh('input','swipe',r-11,(y+b)//2,r-(r-x)//6,(y+b)//2,600)
nodes=snap('end')
tap(nodes,'起点对齐关键帧')
nodes=snap('aligned')
tap(nodes,'预览')
time.sleep(3)
sh('settings','put','system','accelerometer_rotation',0)
sh('settings','put','system','user_rotation',1)
time.sleep(2)
nodes=snap('wide-editor')
tap(nodes,'另存为')
time.sleep(3)
nodes=snap('saved')
assert '裁剪' in nodes
