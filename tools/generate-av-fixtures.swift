import AVFoundation
import AudioToolbox
import CoreGraphics
import Foundation

// Self-generated flash/beep markers sharing one time origin. No third-party media.
// Usage: swift generate-av-fixtures.swift NEW_OUTPUT_DIRECTORY
guard CommandLine.arguments.count == 2 else { fatalError("Usage: swift generate-av-fixtures.swift NEW_OUTPUT_DIRECTORY") }
let directory = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
guard !FileManager.default.fileExists(atPath: directory.path) else { fatalError("Use a new output directory") }
try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
let duration = 12
let sampleRate = 48000
let framesPerSecond = 24
let output = directory.appendingPathComponent("av-sync.mp4")
let writer = try AVAssetWriter(outputURL: output, fileType: .mp4)
let video = AVAssetWriterInput(mediaType: .video, outputSettings: [
    AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: 320, AVVideoHeightKey: 180,
    AVVideoCompressionPropertiesKey: [AVVideoAverageBitRateKey: 250000, AVVideoMaxKeyFrameIntervalKey: 24,
        AVVideoAllowFrameReorderingKey: false]])
let attributes: [String: Any] = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32ARGB,
    kCVPixelBufferWidthKey as String: 320, kCVPixelBufferHeightKey as String: 180,
    kCVPixelBufferCGImageCompatibilityKey as String: true, kCVPixelBufferCGBitmapContextCompatibilityKey as String: true]
let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: video, sourcePixelBufferAttributes: attributes)
let audio = AVAssetWriterInput(mediaType: .audio, outputSettings: [AVFormatIDKey: kAudioFormatMPEG4AAC,
    AVSampleRateKey: sampleRate, AVNumberOfChannelsKey: 2, AVEncoderBitRateKey: 96000])
writer.add(video); writer.add(audio)
var asbd = AudioStreamBasicDescription(mSampleRate: Double(sampleRate), mFormatID: kAudioFormatLinearPCM,
    mFormatFlags: kLinearPCMFormatFlagIsSignedInteger | kLinearPCMFormatFlagIsPacked,
    mBytesPerPacket: 4, mFramesPerPacket: 1, mBytesPerFrame: 4, mChannelsPerFrame: 2, mBitsPerChannel: 16, mReserved: 0)
var audioFormat: CMAudioFormatDescription?
guard CMAudioFormatDescriptionCreate(allocator: kCFAllocatorDefault, asbd: &asbd, layoutSize: 0, layout: nil,
    magicCookieSize: 0, magicCookie: nil, extensions: nil, formatDescriptionOut: &audioFormat) == noErr else { fatalError("PCM format failed") }
guard writer.startWriting() else { fatalError("Start failed") }
writer.startSession(atSourceTime: .zero)
var videoFrame = 0
var audioFrame = 0
var lastProgress = Date()
while videoFrame < duration * framesPerSecond || audioFrame < duration * sampleRate {
    var progressed = false
    if videoFrame < duration * framesPerSecond && video.isReadyForMoreMediaData {
        var buffer: CVPixelBuffer?
        guard CVPixelBufferCreate(kCFAllocatorDefault, 320, 180, kCVPixelFormatType_32ARGB,
            attributes as CFDictionary, &buffer) == kCVReturnSuccess else { fatalError("Pixel allocation failed") }
        let pixels = buffer!
        CVPixelBufferLockBaseAddress(pixels, [])
        let context = CGContext(data: CVPixelBufferGetBaseAddress(pixels), width: 320, height: 180, bitsPerComponent: 8,
            bytesPerRow: CVPixelBufferGetBytesPerRow(pixels), space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue)!
        let isMarker = videoFrame % framesPerSecond < 2
        context.setFillColor(isMarker ? CGColor(gray: 1, alpha: 1) : CGColor(red: 0.05, green: 0.1, blue: 0.25, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: 320, height: 180))
        CVPixelBufferUnlockBaseAddress(pixels, [])
        guard adaptor.append(pixels, withPresentationTime: CMTime(value: Int64(videoFrame), timescale: Int32(framesPerSecond))) else {
            fatalError("Video append failed: \(String(describing: writer.error))")
        }
        videoFrame += 1; progressed = true
        if videoFrame == duration * framesPerSecond { video.markAsFinished() }
    }
    if audioFrame < duration * sampleRate && audio.isReadyForMoreMediaData {
        let count = min(1024, duration * sampleRate - audioFrame)
        var samples = [Int16](repeating: 0, count: count * 2)
        for index in 0..<count {
            let position = audioFrame + index
            let marker = position % sampleRate < sampleRate / 12 // same 2/24 second flash window
            let value = marker ? Int16(sin(2 * Double.pi * 880 * Double(position) / Double(sampleRate)) * 2000) : 0
            samples[index * 2] = value; samples[index * 2 + 1] = value
        }
        var block: CMBlockBuffer?
        guard CMBlockBufferCreateWithMemoryBlock(allocator: kCFAllocatorDefault, memoryBlock: nil, blockLength: count * 4,
            blockAllocator: kCFAllocatorDefault, customBlockSource: nil, offsetToData: 0, dataLength: count * 4,
            flags: 0, blockBufferOut: &block) == kCMBlockBufferNoErr else { fatalError("PCM allocation failed") }
        let copied = samples.withUnsafeBytes { CMBlockBufferReplaceDataBytes(with: $0.baseAddress!, blockBuffer: block!, offsetIntoDestination: 0, dataLength: $0.count) }
        guard copied == kCMBlockBufferNoErr else { fatalError("PCM copy failed") }
        var timing = CMSampleTimingInfo(duration: CMTime(value: 1, timescale: Int32(sampleRate)),
            presentationTimeStamp: CMTime(value: Int64(audioFrame), timescale: Int32(sampleRate)), decodeTimeStamp: .invalid)
        var size = 4
        var sample: CMSampleBuffer?
        guard CMSampleBufferCreateReady(allocator: kCFAllocatorDefault, dataBuffer: block, formatDescription: audioFormat,
            sampleCount: count, sampleTimingEntryCount: 1, sampleTimingArray: &timing, sampleSizeEntryCount: 1,
            sampleSizeArray: &size, sampleBufferOut: &sample) == noErr, audio.append(sample!) else {
            fatalError("Audio append failed: \(String(describing: writer.error))")
        }
        audioFrame += count; progressed = true
        if audioFrame == duration * sampleRate { audio.markAsFinished() }
    }
    if progressed { lastProgress = Date() }
    else {
        guard Date().timeIntervalSince(lastProgress) < 10 else { fatalError("Encoder stalled: \(String(describing: writer.error))") }
        try await Task.sleep(nanoseconds: 1_000_000)
    }
}
await writer.finishWriting()
guard writer.status == .completed else { fatalError("Encoding finalize failed") }

// Encode both tracks into fMP4 HLS; AppleHLS automatic segmentation rejects dual-track passthrough.
final class SegmentCollector: NSObject, AVAssetWriterDelegate {
    let directory: URL
    var durations: [Double] = []
    init(_ directory: URL) { self.directory = directory }
    func assetWriter(_ writer: AVAssetWriter, didOutputSegmentData data: Data,
                     segmentType: AVAssetSegmentType, segmentReport: AVAssetSegmentReport?) {
        if segmentType == .initialization { try! data.write(to: directory.appendingPathComponent("av-init.mp4")) }
        else {
            let duration = segmentReport!.trackReports.map { $0.duration.seconds }.max() ?? 0
            // The writer can flush a marker-only terminal fragment. It is not a media segment.
            guard duration.isFinite && duration > 0 else { return }
            try! data.write(to: directory.appendingPathComponent("av-segment-\(durations.count).m4s"))
            durations.append(duration)
        }
    }
}
let asset = AVURLAsset(url: output)
let tracks = try await asset.load(.tracks)
let reader = try AVAssetReader(asset: asset)
let remuxer = AVAssetWriter(contentType: .mpeg4Movie)
let collector = SegmentCollector(directory)
remuxer.outputFileTypeProfile = .mpeg4AppleHLS
remuxer.preferredOutputSegmentInterval = CMTime(seconds: 2, preferredTimescale: 600)
remuxer.initialSegmentStartTime = .zero
remuxer.delegate = collector
var sources: [(AVAssetReaderTrackOutput, AVAssetWriterInput)] = []
for track in tracks {
    let encodeSettings: [String: Any]
    let decodeSettings: [String: Any]
    if track.mediaType == .video {
        encodeSettings = [AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: 320, AVVideoHeightKey: 180,
            AVVideoCompressionPropertiesKey: [AVVideoAverageBitRateKey: 250000, AVVideoMaxKeyFrameIntervalKey: 24, AVVideoAllowFrameReorderingKey: false]]
        decodeSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
    } else {
        encodeSettings = [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: sampleRate, AVNumberOfChannelsKey: 2, AVEncoderBitRateKey: 96000]
        decodeSettings = [AVFormatIDKey: kAudioFormatLinearPCM, AVLinearPCMBitDepthKey: 16, AVLinearPCMIsFloatKey: false, AVLinearPCMIsBigEndianKey: false, AVLinearPCMIsNonInterleaved: false]
    }
    let input = AVAssetWriterInput(mediaType: track.mediaType, outputSettings: encodeSettings)
    let source = AVAssetReaderTrackOutput(track: track, outputSettings: decodeSettings)
    reader.add(source); remuxer.add(input); sources.append((source, input))
}
guard remuxer.startWriting(), reader.startReading() else { fatalError("Cannot start AV remux: \(String(describing: remuxer.error))") }
remuxer.startSession(atSourceTime: .zero)
var finished = Set<Int>()
lastProgress = Date()
while finished.count < sources.count {
    var progressed = false
    for (index, pair) in sources.enumerated() where !finished.contains(index) && pair.1.isReadyForMoreMediaData {
        if let sample = pair.0.copyNextSampleBuffer() {
            guard pair.1.append(sample) else { fatalError("Remux append failed: \(String(describing: remuxer.error))") }
        } else { pair.1.markAsFinished(); finished.insert(index) }
        progressed = true
    }
    if progressed { lastProgress = Date() }
    else {
        guard Date().timeIntervalSince(lastProgress) < 10 else { fatalError("Remux stalled") }
        try await Task.sleep(nanoseconds: 1_000_000)
    }
}
await remuxer.finishWriting()
guard remuxer.status == .completed else { fatalError("Remux finalize failed") }
var playlist = "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:\(Int(ceil(collector.durations.max()!)))\n"
playlist += "#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-MAP:URI=\"av-init.mp4\"\n"
for (index, duration) in collector.durations.enumerated() {
    playlist += String(format: "#EXTINF:%.6f,\nav-segment-%d.m4s\n", locale: Locale(identifier: "en_US_POSIX"), duration, index)
}
playlist += "#EXT-X-ENDLIST\n"
try playlist.write(to: directory.appendingPathComponent("av-sync.m3u8"), atomically: true, encoding: .utf8)
for track in tracks {
    let range = try await track.load(.timeRange)
    let formats = try await track.load(.formatDescriptions)
    print("Track \(track.mediaType.rawValue): start=\(range.start.seconds), duration=\(range.duration.seconds), subtype=\(CMFormatDescriptionGetMediaSubType(formats[0]))")
}
print("Generated \(duration)s H.264 + stereo AAC 48kHz MP4 and \(collector.durations.count) HLS segments")
