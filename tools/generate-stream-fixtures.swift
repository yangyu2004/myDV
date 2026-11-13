import AVFoundation
import Foundation

// Repackages our synthetic video without external media or a system ffmpeg installation.
// Usage: swift generate-stream-fixtures.swift playback-fixture.mp4 NEW_OUTPUT_DIRECTORY
let inputUrl = URL(fileURLWithPath: CommandLine.arguments[1])
let outputDirectory = URL(fileURLWithPath: CommandLine.arguments[2], isDirectory: true)
guard !FileManager.default.fileExists(atPath: outputDirectory.path) else {
    fatalError("Use a new output directory; existing fixtures are never overwritten")
}
try FileManager.default.createDirectory(at: outputDirectory, withIntermediateDirectories: true)

final class SegmentCollector: NSObject, AVAssetWriterDelegate {
    let directory: URL
    var durations: [Double] = []
    init(directory: URL) { self.directory = directory }
    func assetWriter(_ writer: AVAssetWriter, didOutputSegmentData data: Data,
                     segmentType: AVAssetSegmentType, segmentReport: AVAssetSegmentReport?) {
        if segmentType == .initialization {
            try! data.write(to: directory.appendingPathComponent("init.mp4"))
        } else {
            let duration = segmentReport!.trackReports.first { $0.mediaType == .video }!.duration.seconds
            try! data.write(to: directory.appendingPathComponent("segment-\(durations.count).m4s"))
            durations.append(duration)
        }
    }
}

let asset = AVURLAsset(url: inputUrl)
let track = try await asset.loadTracks(withMediaType: .video).first!
let format = try await track.load(.formatDescriptions).first!
let reader = try AVAssetReader(asset: asset)
let readerOutput = AVAssetReaderTrackOutput(track: track, outputSettings: nil)
reader.add(readerOutput)
let collector = SegmentCollector(directory: outputDirectory)
let writer = AVAssetWriter(contentType: .mpeg4Movie)
writer.outputFileTypeProfile = .mpeg4AppleHLS
writer.preferredOutputSegmentInterval = CMTime(seconds: 2, preferredTimescale: 600)
writer.initialSegmentStartTime = .zero
writer.delegate = collector
let writerInput = AVAssetWriterInput(mediaType: .video, outputSettings: nil, sourceFormatHint: format)
writer.add(writerInput)
guard writer.startWriting(), reader.startReading() else { fatalError("Cannot start remux") }
writer.startSession(atSourceTime: .zero)

func bigEndian(_ number: Int, bytes: Int) -> Data {
    Data((0..<bytes).reversed().map { UInt8(truncatingIfNeeded: number >> ($0 * 8)) })
}
func littleEndian(_ number: Int, bytes: Int) -> Data {
    Data((0..<bytes).map { UInt8(truncatingIfNeeded: number >> ($0 * 8)) })
}
// FLV video-only header, DataOffset=9, PreviousTagSize0=0.
var flv = Data([0x46, 0x4c, 0x56, 1, 1, 0, 0, 0, 9, 0, 0, 0, 0])
func appendVideoTag(_ payload: Data, timestamp: Int) {
    flv.append(9)
    flv.append(bigEndian(payload.count, bytes: 3))
    flv.append(bigEndian(timestamp, bytes: 3))
    flv.append(UInt8(truncatingIfNeeded: timestamp >> 24))
    flv.append(contentsOf: [0, 0, 0])
    flv.append(payload)
    flv.append(bigEndian(11 + payload.count, bytes: 4))
}
let atoms = CMFormatDescriptionGetExtension(format,
    extensionKey: kCMFormatDescriptionExtension_SampleDescriptionExtensionAtoms) as! [String: Any]
let avcConfiguration = atoms["avcC"] as! Data
appendVideoTag(Data([0x17, 0, 0, 0, 0]) + avcConfiguration, timestamp: 0)
var timestampOrigin: Double?
var sampleCount = 0
while let sample = readerOutput.copyNextSampleBuffer() {
    let deadline = Date().addingTimeInterval(5)
    while !writerInput.isReadyForMoreMediaData && Date() < deadline { try await Task.sleep(nanoseconds: 1_000_000) }
    guard writerInput.isReadyForMoreMediaData, writerInput.append(sample) else {
        fatalError("Remux failed: \(String(describing: writer.error))")
    }
    // AVAssetReader can emit marker-only buffers; forward to AVAssetWriter but omit from FLV.
    if CMSampleBufferGetNumSamples(sample) == 0 { continue }
    let presentationTime = CMSampleBufferGetPresentationTimeStamp(sample).seconds
    let decodeTime = CMSampleBufferGetDecodeTimeStamp(sample)
    let decodeSeconds = decodeTime.isValid ? decodeTime.seconds : presentationTime
    if timestampOrigin == nil { timestampOrigin = decodeSeconds }
    let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[String: Any]]
    let isKeyFrame = attachments?.first?[kCMSampleAttachmentKey_NotSync as String] as? Bool != true
    let block = CMSampleBufferGetDataBuffer(sample)!
    var bytes = Data(count: CMBlockBufferGetDataLength(block))
    let status = bytes.withUnsafeMutableBytes {
        CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: $0.count, destination: $0.baseAddress!)
    }
    guard status == noErr else { fatalError("Cannot read video sample") }
    let compositionOffset = Int(((presentationTime - decodeSeconds) * 1000).rounded())
    let payload = Data([isKeyFrame ? 0x17 : 0x27, 1]) + bigEndian(compositionOffset, bytes: 3) + bytes
    appendVideoTag(payload, timestamp: Int(((decodeSeconds - timestampOrigin!) * 1000).rounded()))
    sampleCount += 1
}
guard reader.status == .completed else { fatalError("Cannot finish reading source") }
writerInput.markAsFinished()
let completion = DispatchSemaphore(value: 0)
writer.finishWriting { completion.signal() }
guard completion.wait(timeout: .now() + 20) == .success, writer.status == .completed,
      collector.durations.count > 1 else { fatalError("Cannot finalize HLS") }
try flv.write(to: outputDirectory.appendingPathComponent("video.flv"))
var playlist = "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:\(Int(ceil(collector.durations.max()!)))\n"
playlist += "#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-MAP:URI=\"init.mp4\"\n"
for (index, duration) in collector.durations.enumerated() {
    playlist += String(format: "#EXTINF:%.6f,\nsegment-%d.m4s\n", locale: Locale(identifier: "en_US_POSIX"), duration, index)
}
playlist += "#EXT-X-ENDLIST\n"
try playlist.write(to: outputDirectory.appendingPathComponent("video.m3u8"), atomically: true, encoding: .utf8)

// A quiet 440 Hz mono PCM signal tests the actual AudioTrack sink independently of video.
let sampleRate = 16000
let audioSamples = sampleRate * 4
var pcm = Data()
for index in 0..<audioSamples {
    let value = Int(sin(2 * Double.pi * 440 * Double(index) / Double(sampleRate)) * 1000)
    pcm.append(littleEndian(value, bytes: 2))
}
var wav = Data("RIFF".utf8) + littleEndian(36 + pcm.count, bytes: 4) + Data("WAVEfmt ".utf8)
wav += littleEndian(16, bytes: 4) + littleEndian(1, bytes: 2) + littleEndian(1, bytes: 2)
wav += littleEndian(sampleRate, bytes: 4) + littleEndian(sampleRate * 2, bytes: 4)
wav += littleEndian(2, bytes: 2) + littleEndian(16, bytes: 2)
wav += Data("data".utf8) + littleEndian(pcm.count, bytes: 4) + pcm
try wav.write(to: outputDirectory.appendingPathComponent("tone.wav"))
print("Generated \(sampleCount) H.264 samples as FLV and \(collector.durations.count) HLS segments; 4-second PCM audio")
