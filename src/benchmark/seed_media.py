"""Puts 10,000 photos and 500 videos (NFR-002) in DCIM/IrohacoBench of one emulator. Needs Pillow, numpy, ffmpeg and adb.

usage: python src/benchmark/seed_media.py emulator-5554
To remove them: adb -s emulator-5554 shell "rm -r /sdcard/DCIM/IrohacoBench", then rescan.
"""
import datetime, os, random, subprocess, sys, tempfile

import numpy as np
from PIL import Image

PHOTOS, VIDEOS, SIZE = 10_000, 500, (1600, 1200)


def main(serial):
    if not serial.startswith("emulator-"):
        sys.exit("only for an emulator: it fills the gallery")
    rng, start = np.random.default_rng(1), datetime.datetime(2021, 1, 1)
    with tempfile.TemporaryDirectory() as tmp:
        out = os.path.join(tmp, "IrohacoBench")
        os.mkdir(out)
        for i in range(PHOTOS):
            image = Image.fromarray(rng.integers(0, 256, (6, 8, 3), dtype=np.uint8)).resize(SIZE, Image.Resampling.BICUBIC)
            exif = Image.Exif()
            # DateTimeOriginal, and its offset: without one, MediaStore ignores a date far from the file time.
            exif[0x8769] = {0x9003: (start + datetime.timedelta(minutes=i * 260)).strftime("%Y:%m:%d %H:%M:%S"), 0x9011: "+00:00"}
            image.save(os.path.join(out, f"photo{i:05}.jpg"), quality=85, exif=exif)
        for i in range(VIDEOS):
            path = os.path.join(out, f"video{i:03}.mp4")
            subprocess.run(
                ["ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i", f"testsrc2=s=640x360:d=3,hue=h={random.Random(i).randrange(360)}",
                 "-pix_fmt", "yuv420p", "-preset", "ultrafast",
                 "-metadata", f"creation_time={(start + datetime.timedelta(hours=i * 86)).isoformat()}Z", path],
                check=True,
            )
        adb = ["adb", "-s", serial]
        subprocess.run([*adb, "push", out, "/sdcard/DCIM/"], check=True, stdout=subprocess.DEVNULL)
        subprocess.run([*adb, "shell", "content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary"], check=True)


if __name__ == "__main__":
    main(sys.argv[1])
