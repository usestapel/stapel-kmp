#!/usr/bin/env python3
"""Contrast-tolerant comparison of two directory trees of PNG screenshots. Reference only.

A pixel counts when its largest per-channel delta exceeds
    --delta + --contrast * C
where C is the local contrast (channel range over the 3x3 neighbourhood), the smaller of the two
images. The defaults (delta 0, contrast 0.65) forgive antialiasing noise on glyph and shape edges
between machines, while flat areas, and anything drawn or erased over one, stay exact. A screen is
a hit when its size changes or more than --max-pixels pixels count; added and removed files are
hits too. Directories named `build`, `.git` and `.gradle` are not searched.

Limit: a small colour change confined to thin strokes (no flat interior) can stay under the
contrast allowance.

Exit code: 0 no hits, 1 hits, 2 bad usage. Requires Pillow and NumPy.
"""
import argparse
import os
import sys
from pathlib import Path

try:
    import numpy as np
    from PIL import Image
except ImportError as error:
    print(f"screenshots_tolerant_diff: {error}; install Pillow and NumPy (pip install pillow numpy)", file=sys.stderr)
    sys.exit(2)

SKIPPED_DIRS = {"build", ".git", ".gradle"}


def load(path):
    return np.asarray(Image.open(path).convert("RGBA"), dtype=np.int16)


def local_contrast(a):
    """Largest channel range in each pixel's 3x3 neighbourhood."""
    h, w = a.shape[:2]
    padded = np.pad(a, ((1, 1), (1, 1), (0, 0)), mode="edge")
    low, high = a.copy(), a.copy()
    for dy in range(3):
        for dx in range(3):
            window = padded[dy:dy + h, dx:dx + w]
            np.minimum(low, window, out=low)
            np.maximum(high, window, out=high)
    return (high - low).max(axis=2)


def compare(left, right, delta, contrast):
    """(counted pixels, largest delta), or None when the sizes differ."""
    a, b = load(left), load(right)
    if a.shape != b.shape:
        return None
    raw = np.abs(a - b).max(axis=2)
    over = raw > delta
    if contrast and over.any():
        over = raw > delta + contrast * np.minimum(local_contrast(a), local_contrast(b))
    return int(over.sum()), int(raw.max())


def tree(root, snapshots_only):
    root = Path(root)
    if not root.is_dir():
        print(f"screenshots_tolerant_diff: not a directory: {root}", file=sys.stderr)
        sys.exit(2)
    found = {}
    for directory, subdirs, files in os.walk(root):
        subdirs[:] = [d for d in subdirs if d not in SKIPPED_DIRS]
        if snapshots_only and os.path.basename(directory) != "snapshots":
            continue
        for name in files:
            if name.endswith(".png"):
                path = Path(directory, name)
                found[path.relative_to(root).as_posix()] = path
    return found


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("expected")
    parser.add_argument("actual")
    parser.add_argument("--delta", type=int, default=0, help="per-channel delta allowed everywhere (default 0)")
    parser.add_argument("--contrast", type=float, default=0.65,
                        help="extra allowance per unit of local contrast (default 0.65)")
    parser.add_argument("--max-pixels", type=int, default=0, help="counted pixels a screen may have (default 0)")
    parser.add_argument("--snapshots-only", action="store_true", help="only PNGs directly in a `snapshots` directory")
    args = parser.parse_args()

    expected = tree(args.expected, args.snapshots_only)
    actual = tree(args.actual, args.snapshots_only)
    if not expected and not actual:
        print("screenshots_tolerant_diff: no PNG found on either side", file=sys.stderr)
        return 2
    removed = sorted(expected.keys() - actual.keys())
    added = sorted(actual.keys() - expected.keys())
    common = sorted(expected.keys() & actual.keys())
    for label, names in (("ADDED", added), ("REMOVED", removed)):
        for name in names:
            print(f"{label} {name}")
    changed = 0
    for name in common:
        result = compare(expected[name], actual[name], args.delta, args.contrast)
        if result is None:
            detail = "size differs"
        elif result[0] > args.max_pixels:
            detail = f"pixels={result[0]} max_delta={result[1]}"
        else:
            continue
        changed += 1
        print(f"CHANGED {name}: {detail}")
    print(f"compared={len(common)} unchanged={len(common) - changed} changed={changed} "
          f"added={len(added)} removed={len(removed)}")
    return 1 if changed or added or removed else 0


if __name__ == "__main__":
    sys.exit(main())
