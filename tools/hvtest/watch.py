"""python watch.py <profession> [seconds] [interval] -- prints the state line of the first villager of a profession."""
import sys, time, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from hv import Rcon, find, state, keepalive
r = Rcon(); prof = sys.argv[1].lower(); dur = float(sys.argv[2]) if len(sys.argv) > 2 else 120
step = float(sys.argv[3]) if len(sys.argv) > 3 else 8
r('hvdebug watched on'); end = time.time() + dur; last = None; same = 0
while time.time() < end:
    keepalive(r); vid = find(r, prof)
    st = state(r, vid) if vid else None
    if st is None: print('no', prof); time.sleep(step); continue
    same = same + 1 if st['xyz'] == last else 0; last = st['xyz']
    print(('FROZEN%d ' % same if same >= 3 else '') + 'pos=%s %s | %s || %s' % (st['pos'], ' '.join('%s=%s' % (k, st[k]) for k in ('top','depth','tunnel','under') if k in st), st['status'][:120], st['move'][:160]), flush=True)
    time.sleep(step)
