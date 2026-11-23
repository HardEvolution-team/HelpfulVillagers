"""RCON helpers for HelpfulVillagers dev-server tests (run/server, rcon 25588 / hvtest)."""
import re, socket, struct, time

class Rcon:
    def __init__(self, host='127.0.0.1', port=25588, pw='hvtest'):
        self.s = socket.create_connection((host, port), timeout=120)
        self._send(1, 3, pw); self._read()
    def _send(self, i, t, b):
        d = struct.pack('<ii', i, t) + b.encode() + b'\0\0'
        self.s.send(struct.pack('<i', len(d)) + d)
    def _read(self):
        n = struct.unpack('<i', self._recv(4))[0]
        return self._recv(n)[8:-2].decode(errors='replace')
    def _recv(self, n):
        d = b''
        while len(d) < n: d += self.s.recv(n - len(d))
        return d
    def __call__(self, cmd):
        self._send(2, 2, cmd); return self._read()

def villagers(r):
    """[(id, profession, x, y, z)] of all loaded helpful villagers."""
    out = []
    for m in re.finditer(r'#(\d+) (\w+) @BlockPos\{x=(-?\d+), y=(-?\d+), z=(-?\d+)\}', r('hvdebug')):
        out.append((int(m[1]), m[2], int(m[3]), int(m[4]), int(m[5])))
    return out

def find(r, prof, near=None):
    vs = [v for v in villagers(r) if v[1] == prof]
    if near: vs.sort(key=lambda v: (v[2]-near[0])**2 + (v[4]-near[2])**2)
    return vs[0][0] if vs else None

def state(r, vid):
    """dict from /hvdebug state: pos, prof, hp, top, depth, ..., status, move."""
    line = r('hvdebug state %d' % vid)
    if line.startswith('no villager'): return None
    head, _, rest = line.partition(' | ')
    status, _, move = rest.partition(' || ')
    d = dict(kv.split('=', 1) for kv in head.split() if '=' in kv)
    d['status'] = status; d['move'] = move
    d['xyz'] = tuple(int(c) for c in d['pos'].split(','))
    return d

def keepalive(r):
    r('hvdebug keepalive')
