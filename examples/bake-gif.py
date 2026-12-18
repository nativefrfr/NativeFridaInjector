#!/usr/bin/env python3
"""Bake a GIF into yui-dance.js as embedded base64 PNG frames (uses ffmpeg to decode).

usage: python3 examples/bake-gif.py your.gif [--size 128] [--fps 10] [--max-frames 48]
       [--script examples/yui-dance.js]

Writes the frames between the "FRAMES START/END" markers in the script, in place.
"""
import argparse, base64, os, re, shutil, subprocess, sys, tempfile

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("gif")
    ap.add_argument("--size", type=int, default=128, help="longest side in px (default 128)")
    ap.add_argument("--fps", type=int, default=10)
    ap.add_argument("--max-frames", type=int, default=48)
    ap.add_argument("--script", default=os.path.join(os.path.dirname(__file__), "yui-dance.js"))
    a = ap.parse_args()

    if not shutil.which("ffmpeg"):
        sys.exit("ffmpeg not found on PATH")
    if not os.path.isfile(a.gif):
        sys.exit(f"no such file: {a.gif}")

    with tempfile.TemporaryDirectory() as d:
        # Decode to PNG frames, scaled so the longest side == size (keeps aspect, even dims).
        vf = f"fps={a.fps},scale='if(gt(iw,ih),{a.size},-2)':'if(gt(iw,ih),-2,{a.size})':flags=lanczos"
        subprocess.run(
            ["ffmpeg", "-y", "-i", a.gif, "-vf", vf, "-frames:v", str(a.max_frames),
             os.path.join(d, "f_%04d.png")],
            check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
        pngs = sorted(f for f in os.listdir(d) if f.endswith(".png"))
        if not pngs:
            sys.exit("ffmpeg produced no frames (is it a valid GIF?)")
        frames = [base64.b64encode(open(os.path.join(d, p), "rb").read()).decode() for p in pngs]

    body = f"const FPS = {a.fps};\nconst FRAMES = [\n" + ",\n".join(f'    "{f}"' for f in frames) + "\n];"
    src = open(a.script, encoding="utf-8").read()
    new, n = re.subn(
        r"// === FRAMES START.*?// === FRAMES END ===",
        "// === FRAMES START (replaced by bake-gif.py) ===\n" + body + "\n// === FRAMES END ===",
        src, count=1, flags=re.S,
    )
    if n != 1:
        sys.exit("couldn't find the FRAMES markers in the script")
    open(a.script, "w", encoding="utf-8").write(new)
    kb = len(new.encode()) // 1024
    print(f"baked {len(frames)} frames @ {a.fps}fps into {a.script} ({kb} KB)")

if __name__ == "__main__":
    main()
