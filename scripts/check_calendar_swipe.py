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
def preview_strip_diff(mid_path, target_path, exposed_side):
    """Best pixel match between the strip a mid-drag preview exposes and
    the same strip of the page it becomes. A blank or wrong preview cannot
    match the destination page at any seam position."""
    ia = Image.open(mid_path).convert('RGB')
    ib = Image.open(target_path).convert('RGB')
    if ia.size != ib.size:
        raise SystemExit(f'size mismatch {mid_path} {ia.size} vs {target_path} {ib.size}')
    w, h = ia.size
    pa, pb = ia.load(), ib.load()
    best, best_seam = 1.0, None
    seams = range(58, 88, 2) if exposed_side == 'right' else range(12, 42, 2)
    for seam_pct in seams:
        seam = seam_pct / 100
        if exposed_side == 'right':
            mid_x0, width, target_x0 = int(w * (seam + 0.03)), int(w * (0.97 - seam)), int(w * 0.03)
        else:
            width = int(w * (seam - 0.04))
            mid_x0, target_x0 = int(w * 0.01), w - int(w * 0.01) - width
        if width <= 0:
            continue
        changed = total = 0
        for y in range(int(h * 0.15), int(h * 0.9), 4):
            for dx in range(0, width, 4):
                total += 1
                if sum(abs(pa[mid_x0 + dx, y][i] - pb[target_x0 + dx, y][i]) for i in range(3)) > 60:
                    changed += 1
        frac = changed / total
        if frac < best:
            best, best_seam = frac, seam
    return best, best_seam

# Optional exact-preview proof: mid-swipe-back, back, and 'rtl' when the
# layout is right-to-left (previews then enter from the opposite sides).
if len(sys.argv) > 6:
    mid_back, back = sys.argv[5], sys.argv[6]
    rtl = len(sys.argv) > 7 and sys.argv[7] == 'rtl'
    next_diff, next_seam = preview_strip_diff(mid, after, 'left' if rtl else 'right')
    prev_diff, prev_seam = preview_strip_diff(mid_back, back, 'right' if rtl else 'left')
    print(f'next preview strip diff vs destination page: {next_diff:.3f} at seam {next_seam}')
    print(f'previous preview strip diff vs destination page: {prev_diff:.3f} at seam {prev_seam}')
    if next_diff > 0.06:
        raise SystemExit('next-page preview mid-drag does not match the destination page')
    if prev_diff > 0.06:
        raise SystemExit('previous-page preview mid-drag does not match the destination page')
print('calendar swipe guard passed')
