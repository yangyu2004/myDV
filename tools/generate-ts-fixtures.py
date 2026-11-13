#!/usr/bin/env python3
"""Remux the project's synthetic AAC/H.264 MP4 into MPEG-TS HLS; never overwrite assets."""
import argparse
from pathlib import Path
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    args = parser.parse_args()
    source = args.source.resolve(strict=True)
    destination = args.destination.resolve()
    destination.mkdir(parents=True, exist_ok=False)
    subprocess.run([
        args.ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-n",
        "-i", str(source), "-map", "0:v:0", "-map", "0:a:0", "-c", "copy",
        "-map_metadata", "-1", "-bsf:v", "h264_mp4toannexb",
        "-f", "hls", "-hls_segment_type", "mpegts", "-hls_time", "2",
        "-hls_playlist_type", "vod", "-hls_flags", "independent_segments",
        "-hls_segment_filename", "ts-segment-%d.ts", "ts-sync.m3u8",
    ], cwd=destination, check=True)
    print(f"Generated MPEG-TS HLS in {destination}")


if __name__ == "__main__":
    main()
