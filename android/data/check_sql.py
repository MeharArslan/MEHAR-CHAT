"""Runs the DAO's own queries on SQLite with 200,000 messages and fails if any scans the message table or uses a temp sort."""
import re, sqlite3, sys, time, random
src = open('src/main/kotlin/com/mehar/chat/data/Database.kt').read()
q = {name: sql for sql, name in re.findall(r'@Query\("((?:[^"\\]|\\.)*)"\)\s*(?:suspend )?fun (\w+)', src.split('interface MessageDao')[1].split('@Dao')[0])}
chats = re.search(r'@Query\("([^"]*archived = :archived[^"]*)"', src).group(1)
db = sqlite3.connect('/tmp/perf.db' if len(sys.argv) > 1 else ':memory:')
db.executescript('''
create table chats(id text primary key not null, peerId text, name text, lastText text, lastAt int, pinnedAt int, archived int, hidden int default 0);
create index c1 on chats(archived,lastAt);
create table messages(row integer primary key autoincrement not null, id text not null, chatId text not null, senderId text, mine int, seq int, sortKey int not null, at int, state int, text text not null, replyTo text, files text, reactions text, edited int, deleted int, forwarded int, unreadable int);
create unique index m1 on messages(id); create index m2 on messages(chatId,sortKey);
create virtual table messages_fts using fts4(text, content=`messages`, tokenize=unicode61);
create trigger t1 after insert on messages begin insert into messages_fts(docid,text) values(new.rowid,new.text); end;''')
W = 'salam kal office mein milte hain order ready hai carton packing report bhej do theek shukriya'.split(); random.seed(1)
db.executemany('insert into chats(id,peerId,name,lastText,lastAt,pinnedAt,archived) values(?,?,?,?,?,?,?)', [(f'c{i}', f'p{i}', f'Name {i}', 'x', i, i if i < 3 else None, int(i % 20 == 0)) for i in range(200)])
n = 0
for c in range(200):
    size = 50_000 if c == 0 else 754
    db.executemany('insert into messages(id,chatId,senderId,mine,seq,sortKey,at,state,text,files,reactions,edited,deleted,forwarded,unreadable) values(?,?,?,?,?,?,?,4,?,"","",0,0,0,0)',
        [(f'c{c}-{s}', f'c{c}', 'u', s % 2, s, s, s, ' '.join(random.choices(W, k=8))) for s in range(1, size + 1)]); n += size
db.commit(); print(f'{n:,} messages')
bad = False
for name, sql, a in [('chat list', chats, dict(archived=0)), ('newest page', q['from'], dict(chat='c0', key=2**62, n=80)), ('page near the start', q['older'], dict(chat='c0', key=200, n=40)), ('newer page', q['newer'], dict(chat='c0', key=100, n=40)),
                     ('one message', q['get'], dict(id='c0-777')), ('search', q['search'], dict(query='"pack*" "report*"', n=100)), ('search, rare', q['search'], dict(query='"zzz*"', n=100))]:
    plan = ' | '.join(r[3] for r in db.execute('explain query plan ' + sql, a)); t = []
    for _ in range(20): s = time.perf_counter(); rows = db.execute(sql, a).fetchall(); t.append((time.perf_counter() - s) * 1000)
    slow = bool(re.search(r'SCAN (m|messages)\b(?! VIRTUAL)', plan)) or ('TEMP B-TREE' in plan and name != 'chat list' and 'search' not in name); bad |= slow
    print(f'{name:20} {len(rows):4} rows  {sorted(t)[10]:7.2f} ms  {"BAD " if slow else ""}{plan}')
sys.exit(bad)
