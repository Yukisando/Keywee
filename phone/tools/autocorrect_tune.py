"""Offline copy of GlideDecoder.correct()'s long-word pass, to tune it against typos and words that must stay.
Usage: python -I phone/tools/autocorrect_tune.py phone/android/app/src/main/assets/words.txt  (--old: the 2.5 rules)
Keep its numbers in step with GlideDecoder.align()."""
import sys, math, unicodedata

WORDS = sys.argv[1]
ACC = {'à':'a','â':'a','ä':'a','á':'a','é':'e','è':'e','ê':'e','ë':'e','î':'i','ï':'i','í':'i','ì':'i','ô':'o','ö':'o',
       'ó':'o','ò':'o','ù':'u','û':'u','ü':'u','ú':'u','ç':'c','ÿ':'y','ñ':'n','æ':'ae','œ':'oe','ß':'ss'}
def plain(w):
    out = []
    for ch in w.lower():
        if ch in "'’": continue
        if ch in ACC: out.append(ACC[ch]); continue
        if 'a' <= ch <= 'z': out.append(ch); continue
        return ''
    return ''.join(out)

class W:
    __slots__ = ('text', 'plain', 'fr', 'en')
    def __init__(s, t, fr, en): s.text = t; s.plain = plain(t); s.fr = fr; s.en = en
    def freq(s, lam):
        p = (lam * math.exp(s.fr) if s.fr > 0 else 0) + ((1 - lam) * math.exp(s.en) if s.en > 0 else 0)
        return math.log(p) if p > 0 else 0.0

byText, byLen, dressed = {}, {}, {}
for line in open(WORDS, encoding='utf-8'):
    if line.startswith('#'): continue
    p = line.split()
    if len(p) != 3: continue
    w = W(p[0], float(p[1]) / 10, float(p[2]) / 10)
    byText[w.text] = w
    if w.plain:
        byLen.setdefault(len(w.plain), []).append(w)
        if w.plain != w.text: dressed.setdefault(w.plain, []).append(w)

# QWERTZ key centres on the emulator (px), key 107 wide, row 135 tall
ROWS = [("qwertzuiop", 60, 1745), ("asdfghjkl", 114, 1880), ("yxcvbnm", 220, 2015)]
SX, SY = 106.6, 135.0
C = {}
for keys, x0, y in ROWS:
    for i, k in enumerate(keys): C[k] = (x0 + i * SX, y)

def taps_for(s, jitter=None):
    return [C[c] for c in s]

def correct(typed, taps, french, new=True):
    p = plain(typed); n = len(p)
    if n < 2 or len(taps) != n: return None
    two = 2 * 0.5 * 0.5
    def d(t, ch):
        c = C.get(ch)
        if c is None: return 9.0
        dx = (taps[t][0] - c[0]) / SX; dy = (taps[t][1] - c[1]) / SY
        return (dx * dx + dy * dy) / two
    base = -sum(d(i, p[i]) for i in range(n)) + 0.8 * 3
    best = None; bestScore = base + (1.2 if n >= 4 else 2.5)
    split = None
    for w in byLen.get(n, []):
        bonus = 0.8 * w.freq(french); cost = 0
        for i in range(n):
            cost += d(i, w.plain[i])
            if bonus - cost < bestScore: break
        if bonus - cost > bestScore: bestScore = bonus - cost; best = w; split = None
    # (splits omitted here: unchanged)
    if n < 5: return best.text if best else None
    if not new:
        for L, off in ((n - 1, -1), (n + 1, 1)):
            for w in byLen.get(L, []):
                bonus = 0.8 * w.freq(french) - 3
                if bonus < bestScore: continue
                mc = 1e9
                if off == -1:
                    for skip in range(n):
                        cost = 0; j = 0
                        for i in range(n):
                            if i == skip: continue
                            cost += d(i, w.plain[j]); j += 1
                        mc = min(mc, cost)
                else:
                    for gap in range(n + 1):
                        cost = 0; j = 0
                        for i in range(n):
                            if j == gap: j += 1
                            cost += d(i, w.plain[j]); j += 1
                        mc = min(mc, cost)
                if bonus - mc > bestScore: bestScore = bonus - mc; best = w
        return best.text if best else None
    return newpass(p, n, d, french, best, bestScore)

# ---- the new pass: a weighted edit distance against words a few letters longer or shorter ----
import os
P = dict(SUB=0.55, SUB_CAP=2.4, MISS=1.4, MISS_DOUBLE=0.3, EXTRA=1.8, SWAP=0.8, LONG=0.6, CAP=8.5, FIRST=1.0)
for kv in os.environ.get('AC', '').split(','):
    if '=' in kv: k, v = kv.split('='); P[k] = float(v)

def align(w, n, d, pl0=None):
    m = len(w); INF = 1e9
    D = [[INF] * (m + 1) for _ in range(n + 1)]
    D[1][1] = min(P['SUB'] * d(0, w[0]), P['SUB_CAP']) + (P['FIRST'] if w[0] != pl0 else 0)   # the first letter is never dropped or added
    for i in range(1, n + 1):
        for j in range(1, m + 1):
            v = D[i][j]
            if v >= INF: continue
            if i < n and j < m:
                c = v + min(P['SUB'] * d(i, w[j]), P['SUB_CAP'])
                if c < D[i + 1][j + 1]: D[i + 1][j + 1] = c
            if j < m:  # a letter of the word never tapped (cheap when it doubles the one before: atention)
                c = v + (P['MISS_DOUBLE'] if w[j] == w[j - 1] else P['MISS'])
                if c < D[i][j + 1]: D[i][j + 1] = c
            if i < n:  # a tap that belongs to no letter (cheap when it repeats the last one: helllo)
                c = v + (P['MISS_DOUBLE'] if d(i, w[j - 1]) < 0.6 and d(i - 1, w[j - 1]) < 0.6 else P['EXTRA'])
                if c < D[i + 1][j]: D[i + 1][j] = c
            if i + 1 < n and j + 1 < m and w[j] != w[j + 1]:  # two letters swapped: recieve
                c = v + P['SWAP'] + min(P['SUB'] * d(i, w[j + 1]), P['SUB_CAP']) + min(P['SUB'] * d(i + 1, w[j]), P['SUB_CAP'])
                if c < D[i + 2][j + 2]: D[i + 2][j + 2] = c
    return D[n][m]

def newpass(p, n, d, french, best, bestScore):
    bestScore -= P['LONG'] * max(0, n - 5)
    lo = n - 2 if n >= 8 else n - 1
    for L in range(lo, n + 3):
        for w in byLen.get(L, []):
            if w.plain[0] != p[0] and d(0, w.plain[0]) > 2.6: continue
            bonus = 0.8 * min(w.freq(french), P['CAP'])
            if bonus < bestScore: continue
            cost = align(w.plain, n, d, p[0])
            if bonus - cost > bestScore: bestScore = bonus - cost; best = w
    return best.text if best else None

POS = [("atenzik", "attention"), ("comemnt", "comment"), ("beaucoupe", "beaucoup"), ("recieve", "receive"),
       ("pourqoui", "pourquoi"), ("tellment", "tellement"), ("vraimen", "vraiment"), ("maintenat", "maintenant"),
       ("informatiom", "information"), ("accomodation", "accommodation"), ("demian", "demain"), ("manfer", "manger"),
       ("rpondre", "répondre"), ("aplication", "application"), ("probelme", "problème"),
       ("somthing", "something"), ("becuase", "because"), ("diffrent", "different"), ("tommorow", "tomorrow"),
       ("necesary", "necessary"), ("vraiement", "vraiment"), ("travial", "travail"), ("ennuyeu", "ennuyeux"),
       ("quelqun", "quelqu'un"), ("aujourdui", "aujourd'hui"), ("restaurent", "restaurant"), ("atention", "attention"),
       ("bientit", "bientôt"), ("peutetre", "peut-être")]
NEG = ["mdr", "jsp", "tkt", "ptdr", "wsh", "keywee", "cropodile", "exploreum", "valbilon", "lilou", "prismo",
       "yukisando", "coldsnap", "gradle", "kotlin", "ahah", "hihi", "flutter", "firebase", "github", "spinlab",
       "patoune", "winston", "casa", "grapplegroove", "pygmak", "ensseemble", "badalone", "strata", "vidanim",
       "sandlog", "namour", "seba", "parrot", "maya", "lilas", "cupcast", "colismarket", "testflight", "fastlane",
       "jellyfin", "tailscale", "nuc", "valbi", "explo", "dispo", "frr", "bg", "osef", "jpp", "chui", "chuis",
       "wesh", "nathan", "decastro", "francis", "sion", "cpps", "abby", "urssaf", "siret", "qrcode", "localhost"]

def run(new):
    ok = 0
    for typed, want in POS:
        got = correct(typed, taps_for(typed), 0.85, new)
        good = (got == want) or (want is None and got is None)
        ok += good
        print(f"  {'ok ' if good else 'BAD'} {typed:14} -> {got}   (want {want})")
    bad = 0
    for typed in NEG:
        if typed in byText: continue
        got = correct(typed, taps_for(typed), 0.85, new)
        if got: bad += 1; print(f"  MANGLED {typed} -> {got}")
    print(f"{'new' if new else 'old'}: {ok}/{len(POS)} fixed, {bad} intended words mangled")

if __name__ == '__main__':
    run('--old' not in sys.argv)
