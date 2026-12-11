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
# FrequencyWords has no one-letter words: the ones a sentence needs (GlideDecoder.SINGLES)
for t, fr, en in (("a", 13.3, 13.3), ("à", 13.1, 0), ("y", 11.8, 0), ("i", 0, 13.9)):
    if t not in byText:
        w = W(t, fr, en); byText[t] = w; byLen.setdefault(1, []).append(w)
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
    if n >= 4:
        bestScore, sp = splitpass(p, n, d, taps, french, bestScore)
        if sp: best = None; split = sp
    if n < 5: return best.text if best else split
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
    got = newpass(p, n, d, french, best, bestScore)
    return got if got else split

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

# ---- words run together: a bottom-row letter (x c v b n m) tapped for the space, or the space missed ----
S = dict(MIN_FREQ=3.5, SPACE=1.4, SPACE_LOW=2.4, SPACE_MIN=0.3, NOSPACE=2.5, CAP=8.5, BONUS=1.2)
for kv in os.environ.get('SP', '').split(','):
    if '=' in kv: k, v = kv.split('='); S[k] = float(v)
SINGLE = {"a", "y", "i"}
ELISION = {"c", "d", "j", "l", "m", "n", "s", "t", "qu", "jusqu", "lorsqu", "puisqu"}

def splitpass(p, n, d, taps, french, bestScore):
    def word(a, b):
        if b - a < 1: return None
        pl = p[a:b]
        if len(pl) == 1 and (n < 5 or pl not in SINGLE or (pl == 'i' and french > 0.5) or (pl == 'y' and french < 0.3)): return None
        cands = ([byText[pl]] if pl in byText else []) + dressed.get(pl, [])
        if not cands: return None
        w = max(cands, key=lambda x: x.freq(french))
        return w if w.freq(french) >= S['MIN_FREQ'] else None
    def elided(a, b, e):
        # c n est -> c'est: the elision, the letter tapped for the space, the rest of the word
        ws = [x for x in dressed.get(p[a:b] + p[b + 1:e], []) if "'" in x.text]
        if not ws: return None
        w = max(ws, key=lambda x: x.freq(french))
        return w if w.freq(french) >= S['MIN_FREQ'] else None
    def fq(w): return min(w.freq(french), S['CAP'])
    allc = sum(d(i, p[i]) for i in range(n))
    st = dict(best=bestScore, split=None, budget=5000)
    parts = []
    def walk(a, rarest, cost, skipped, spaces):
        for b in range(a + 1, n + 1):
            st['budget'] -= 1
            if st['budget'] < 0: return
            if p[a:b] in ELISION and b < n - 1 and p[b] in 'xcvbnm':
                c = C.get(p[b]); down = min(max((taps[b][1] - c[1]) / SY, 0), 0.5)
                sc = max(S['SPACE_MIN'], S['SPACE'] - S['SPACE_LOW'] * down)
                for e in range(b + 2, n + 1):
                    w = elided(a, b, e)
                    if w: step(a, e, w, rarest, cost + sc, skipped + d(b, p[b]), True, spaces + 1)
            w = word(a, b)
            if not w: continue
            step(a, b, w, rarest, cost, skipped, False, spaces)
    def step(a, b, w, rarest, cost, skipped, el, spaces):
            f = min(rarest, fq(w))
            if b == n:
                if not parts and not el: return
                s = 0.8 * f + (S['BONUS'] if spaces else 0) - (allc - skipped) - cost
                if s > st['best']: st['best'] = s; st['split'] = ' '.join('I' if x == 'i' else x for x in parts + [w.text])
                return
            if len(parts) >= 3: return
            parts.append(w.text)
            c = C.get(p[b])
            if b < n - 1 and p[b] in 'xcvbnm' and c:
                down = min(max((taps[b][1] - c[1]) / SY, 0), 0.5)
                walk(b + 1, f, cost + max(S['SPACE_MIN'], S['SPACE'] - S['SPACE_LOW'] * down), skipped + d(b, p[b]), spaces + 1)
            if n >= 6 and b - a >= 2 and n - b >= 2: walk(b, f, cost + S['NOSPACE'], skipped, spaces)
            parts.pop()
    walk(0, 1e9, 0.0, 0.0, 0)
    return st['best'], st['split']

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
