import sys
from PIL import Image


def diff_fraction(a, b):
    ia = Image.open(a).convert('RGB')
    ib = Image.open(b).convert('RGB')
    if ia.size != ib.size:
        raise SystemExit(f'size mismatch {a} {ia.size} vs {b} {ib.size}')
    w, h = ia.size
    pa, pb = ia.load(), ib.load()
    changed = 0
    total = 0
    for y in range(int(h * 0.15), int(h * 0.9), 4):
        for x in range(0, w, 4):
            total += 1
            if sum(abs(pa[x, y][i] - pb[x, y][i]) for i in range(3)) > 60:
                changed += 1
    return changed / total


rest, mid, after = sys.argv[1], sys.argv[2], sys.argv[3]
# Sparse modes (compact/long) are mostly empty background, so a real page
# change moves far fewer pixels; callers may pass a lower threshold.
threshold = float(sys.argv[4]) if len(sys.argv) > 4 else 0.02
mid_diff = diff_fraction(rest, mid)
after_diff = diff_fraction(rest, after)
print(f'mid-swipe diff vs rest: {mid_diff:.3f}')
print(f'after-swipe diff vs rest: {after_diff:.3f}')
if mid_diff < threshold:
    raise SystemExit('mid-swipe screenshot barely differs from rest: adjacent page not entering during drag')
if after_diff < threshold:
    raise SystemExit('after-swipe screenshot barely differs from rest: swipe did not change page')
print('calendar swipe guard passed')
