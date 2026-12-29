import sys
from collections import Counter
from PIL import Image
im = Image.open(sys.argv[1]).convert("RGB")
w, h = im.size
crop = im.crop((0, int(h*0.25), w, int(h*0.80)))
colors = Counter(crop.getdata())
bg, bg_n = colors.most_common(1)[0]
non_bg = 1 - bg_n / (crop.size[0] * crop.size[1])
print(f"size={im.size} unique={len(colors)} bg={bg} non_bg={non_bg:.3%}")
assert len(colors) > 50 and non_bg > 0.003, "calendar area looks blank"
