"""Exercise the Android schema SQL on host SQLite, with historic readings and CSV unions."""
import re
import sqlite3
from pathlib import Path

root = Path(__file__).resolve().parents[1] / 'app/src/main/java/com/moqiu/monex/pulse/monitor'
source = (root/'CaptureRecorder.kt').read_text()
report = (root/'CaptureReport.kt').read_text()
export = (root/'CaptureExport.kt').read_text()
masks = dict(re.findall(r'const val (MASK_\w+) = (\d+)', (root/'CaptureFiltering.kt').read_text()))


def sql(block):
    for match in re.finditer(r'"""([\s\S]*?)"""|"([^"\n]+)"', block):
        query = (match[1] or match[2]).strip()
        if query.startswith(('CREATE ', 'ALTER ', 'UPDATE ')):
            yield re.sub(r'\$(MASK_\w+)', lambda m: masks[m[1]], query)


def body(fn):
    return source.split('fun ' + fn + '(', 1)[1].split('\n    }', 1)[0]


steps = {
    2: list(sql(source.split('val captureMigration = listOf(')[1].split('\n)')[0])),
    3: list(sql(report.split('val reportMigration = listOf(')[1].split('\n)')[0])),
    4: list(sql(body('samplingSchema'))),
    5: list(sql(body('isolationSchema'))),
    6: list(sql(body('hardwareSchema'))),
}
assert all(steps.values())
assert 'if (oldVersion < 6) hardwareSchema(db)' in body('onUpgrade')
for version in range(1, 6):
    db = sqlite3.connect(':memory:')
    db.execute('PRAGMA foreign_keys=ON')
    for query in sql(body('onCreate')):
        db.execute(query)
    if version == 1:
        for query in steps[2]:
            if query.startswith('ALTER'):
                db.execute(query.split(' ADD COLUMN')[0] + ' DROP COLUMN ' + query.split()[5])
    for step in range(3, version+1):
        for query in steps[step]:
            db.execute(query)
    db.execute("INSERT INTO captures(id,created_at,started_elapsed,package_name,state,seconds) VALUES ('a',12345,5,'com.test','finished',60)")
    db.execute("INSERT INTO readings(capture,elapsed,fps,frame_gap,watts,temperature,stutters) VALUES ('a',6000000,60,0,4,35,0)")
    db.execute("INSERT INTO intervals(capture,elapsed,ordinal,span) VALUES ('a',6000000,0,16.6)")
    if version >= 3:
        db.execute("UPDATE captures SET title='保留',notes='测试',favorite=1")
    for step in range(version+1, 7):
        for query in steps[step]:
            db.execute(query)
    assert db.execute('SELECT fps,watts,temperature FROM capture_stats').fetchone() == (60,4,35)
    assert db.execute('SELECT hardware FROM readings').fetchone() == (None,)
    assert db.execute('SELECT target_fps FROM captures').fetchone() == (None,)
    if version >= 3:
        assert db.execute('SELECT title,notes,favorite FROM captures').fetchone() == ('保留','测试',1)
    db.execute("UPDATE readings SET hardware='{}'")
    query = export.split('db.rawQuery("""')[1].split('"""')[0].replace('${fpsColumn(false)}','CASE WHEN masked=0 THEN fps ELSE adjusted_fps END')
    rows = db.execute(query, ('a','a','a')).fetchall()
    assert len(rows) == 2 and rows[0][-1] == '{}' and rows[1][3] == 16.6
    assert db.execute('PRAGMA integrity_check').fetchone() == ('ok',)
    assert not db.execute('PRAGMA foreign_key_check').fetchall()
    db.execute("DELETE FROM captures")
    assert not db.execute('SELECT * FROM readings').fetchall()
    assert not db.execute('SELECT * FROM intervals').fetchall()
    db.close()
    print(f'v{version} -> v6, CSV and cascade OK')
