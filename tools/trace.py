# Traces cursor.png into a simplified polygon (512x512 space) used by the Rust core.
import sys, json
import numpy as np, cv2
from PIL import Image

img = Image.open(sys.argv[1]).convert("RGBA")
a = np.array(img)
# dark pixels on white/transparent background
alpha = a[..., 3].astype(float) / 255.0
lum = a[..., :3].mean(axis=2) / 255.0
mask = ((1.0 - lum) * alpha > 0.5).astype(np.uint8) * 255
cs, _ = cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
c = max(cs, key=cv2.contourArea)
eps = float(sys.argv[2]) if len(sys.argv) > 2 else 0.6
ap = cv2.approxPolyDP(c, eps, True)[:, 0, :]
pts = [(int(x), int(y)) for x, y in ap]
# hotspot: contour point closest to the top-left corner along the arrow axis
hs = min(c[:, 0, :], key=lambda p: p[0] + p[1])
print(json.dumps({"w": img.width, "h": img.height, "n": len(pts), "hot": [int(hs[0]), int(hs[1])], "pts": pts}))
