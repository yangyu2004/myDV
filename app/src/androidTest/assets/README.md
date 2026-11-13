playback-fixture.mp4 is a generated 12-second 320x180 H.264 silent video at 24 fps.
It contains a moving yellow square over a blue background, with no third-party/user media.
Generated with tools/generate-playback-fixture.swift using macOS AVFoundation.
Regenerate to a new output path, then replace the fixture; AVAssetWriter never overwrites files.

danmaku-long-fixture.mp4 is the same synthetic scene extended to 130 seconds, allowing
real decoding and seeks across the 60-second and 120-second danmaku request boundaries.
Generate with an optional duration in seconds (1...180, default 12):

    swift tools/generate-playback-fixture.swift /tmp/mydv-new-long-fixture.mp4 130

streams/ contains additional generated, account-free media:
- video.m3u8, init.mp4 and segment-*.m4s: HLS VOD with fragmented MP4 H.264 segments.
- video.flv: the same H.264 samples remuxed into FLV; no audio track.
- tone.wav: four seconds of quiet 440 Hz, mono 16-bit PCM at 16 kHz.

Generate with macOS AVFoundation (no ffmpeg or third-party media needed):

    swift tools/generate-stream-fixtures.swift app/src/androidTest/assets/playback-fixture.mp4 /tmp/mydv-new-stream-fixtures

The destination must not already exist. The generator derives segment durations from
AVAssetWriter reports and skips marker-only buffers when writing FLV. Its FLV writer
is only a fixture remuxer for this known H.264 input, not a general media converter.
StreamPlaybackAndroidTest serves these assets over loopback HTTP, including a live
playlist that slides one segment on each refresh. Generated media contains no cookies,
user identifiers, external URLs, licensed video/audio, or private content.

AAC/audio-video fixtures (generated 2026-11-11):
- streams/av-sync.mp4: 12 seconds, H.264 320x180 at 24 fps + AAC stereo 48 kHz.
- streams/av-sync.m3u8, av-init.mp4, av-segment-*.m4s: the same generated scene encoded as muxed fMP4 HLS.
- First two frames of each second flash white. An 880 Hz quiet stereo tone is present during the same 2/24-second window; the remaining samples are silent. Both source tracks start at zero and have 12-second duration.
- The HLS encoder may emit an audio-only terminal fragment. The generator uses the maximum positive track duration and omits only zero-duration marker-only fragments; summed HLS duration can include AAC padding.

Regenerate using macOS AVFoundation into a new directory (never overwrite existing fixtures):

    swift -module-cache-path /tmp/mydv-swift-modules tools/generate-av-fixtures.swift /tmp/mydv-new-av-fixtures

The local AAC encoder may require execution outside a filesystem sandbox. No FFmpeg installation or third-party media is required. The HLS generation encodes both tracks because AVAssetWriter automatic AppleHLS segmentation rejects simultaneous passthrough of audio and video.

StreamPlaybackAndroidTest checks both decoder formats/counters, pause/seek, 2x speed, normal completion, and video-frame PTS against the playback clock. HLS is preloaded before the test server shuts down, then first played offline. This verifies software timing on the emulator, not physical speaker/display latency.

`streams/ts-sync.m3u8` and `ts-segment-0.ts` through `ts-segment-5.ts`
remux the existing 12-second AAC/H.264 `av-sync.mp4` into MPEG-TS HLS.
No encoding, third-party media, or user content is introduced. Each segment is
2 seconds, containing H.264 Annex B video and AAC 48 kHz stereo audio. Generate
with a working FFmpeg installation (only needed to regenerate test assets):

```sh
python3 tools/generate-ts-fixtures.py app/src/androidTest/assets/streams/av-sync.mp4 /tmp/mydv-new-ts-fixtures
```

The destination must not exist. The script uses stream copy and refuses to
overwrite files. FFmpeg 8.1.2 generated the committed fixtures; FFmpeg is not an
Android application dependency. Segment packet lengths and 0x47 sync bytes were
checked, and Media3 decodes both tracks after preload/cache reopen with the
fixture HTTP server stopped.
