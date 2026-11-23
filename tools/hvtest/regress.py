"""HelpfulVillagers regression run against the dev server (gradlew runServer, rcon 25588).

    python regress.py [scenario ...]      (default: all)

Scenarios build what they need next to the village of the loaded test world, run the villagers with
`/hvdebug watched on` (as if a player were near: no teleport shortcuts) and check the outcome.
Every bug that comes back gets a scenario here, so an old fix cannot break unnoticed again.
Exit code = number of failed scenarios.
"""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from hv import Rcon, villagers, find, state, keepalive

r = Rcon()
RESTING = ('store', 'rest', 'hall', 'night', 'sleep', '-')

def run_for(seconds, step=5, cb=None):
    end = time.time() + seconds
    while time.time() < end:
        keepalive(r)
        if cb and cb(): return True
        time.sleep(step)
    return False

def cmd(c):
    return r('hvdebug run ' + c)

# --- scenarios -------------------------------------------------------------------------------------

def miner_cliff():
    """Shaft mouth on top of a cliff the miner cannot climb: it must give the shaft up (was: stood forever)."""
    vid = find(r, 'miner')
    if vid is None: return 'no miner'
    r('hvdebug minesite %d 0 0 0' % vid)  # off the old shaft first (no climbing back to it)
    r('hvdebug tp %d 0 -100' % vid); time.sleep(2)
    st = state(r, vid); x, y, z = st['xyz']
    # a 3x3 stone column 7 high right next to it, mouth on top
    bx, bz = x + 3, z
    gy = y - 1
    cmd('fill %d %d %d %d %d %d stone' % (bx - 1, gy, bz - 1, bx + 1, gy + 7, bz + 1))
    r('hvdebug minesite %d %d %d %d' % (vid, bx, gy + 7, bz))
    top0 = '%d,%d,%d' % (bx, gy + 7, bz)
    ok = run_for(150, cb=lambda: (state(r, vid) or {}).get('top') != top0)
    cmd('fill %d %d %d %d %d %d air' % (bx - 1, gy, bz - 1, bx + 1, gy + 7, bz + 1))
    return None if ok else 'still on unreachable shaft: ' + state(r, vid)['status']

def soak(seconds=600, frozen_after=90):
    """Every loaded working villager keeps doing something: no one stands on the same block with the same
    status for `frozen_after` seconds (unless resting/storing at home)."""
    seen = {}
    bad = {}
    def tick():
        now = time.time()
        for vid, prof, *_ in villagers(r):
            st = state(r, vid)
            if st is None: continue
            key = (st['xyz'], st['status'].split(' stuck=')[0][:60])
            first = seen.get(vid)
            if first is None or first[0] != key:
                seen[vid] = (key, now); continue
            idle = any(st['status'].startswith(w) for w in RESTING)
            if not idle and now - first[1] > frozen_after:
                bad[vid] = '%s frozen %ds at %s: %s' % (prof, now - first[1], st['pos'], st['status'][:100])
        return False
    run_for(seconds, step=6, cb=tick)
    return '; '.join(bad.values()) or None

SCENARIOS = {'miner_cliff': miner_cliff, 'soak': soak}

if __name__ == '__main__':
    r('hvdebug watched on')
    names = sys.argv[1:] or list(SCENARIOS)
    failed = 0
    for n in names:
        t = time.time()
        try:
            res = SCENARIOS[n]()
        except Exception as e:
            res = 'error: %r' % e
        print('%-12s %s (%ds)%s' % (n, 'PASS' if res is None else 'FAIL', time.time() - t, '' if res is None else '  ' + res), flush=True)
        failed += res is not None
    sys.exit(failed)
