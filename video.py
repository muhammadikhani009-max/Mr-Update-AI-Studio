"""Makes a simple music video: picture + sound + moving sound waves."""
import os
import subprocess
import tempfile
import threading

import imageio_ffmpeg

MAX_SECONDS = 60
_busy = threading.Lock()


def make_video(picture: bytes, sound: bytes) -> bytes:
    if not _busy.acquire(blocking=False):
        raise RuntimeError("busy")
    try:
        with tempfile.TemporaryDirectory() as folder:
            pic, snd, out = (os.path.join(folder, n) for n in ("pic", "snd", "out.mp4"))
            with open(pic, "wb") as f:
                f.write(picture)
            with open(snd, "wb") as f:
                f.write(sound)
            graph = (
                "[0:v]scale=480:854:force_original_aspect_ratio=increase,crop=480:854[bg];"
                "[1:a]showwaves=s=480x140:mode=cline:rate=20:colors=white[w];"
                "[bg][w]overlay=0:660:shortest=1,format=yuv420p[v]"
            )
            subprocess.run(
                [imageio_ffmpeg.get_ffmpeg_exe(), "-v", "error", "-y",
                 "-protocol_whitelist", "file", "-loop", "1", "-framerate", "20",
                 "-f", "image2", "-i", pic,
                 "-protocol_whitelist", "file", "-t", str(MAX_SECONDS), "-i", snd,
                 "-filter_complex", graph, "-map", "[v]", "-map", "1:a",
                 "-c:v", "libx264", "-preset", "ultrafast", "-threads", "1",
                 "-c:a", "aac", "-shortest", out],
                check=True, timeout=240,
            )
            with open(out, "rb") as f:
                return f.read()
    finally:
        _busy.release()
