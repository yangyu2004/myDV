import AVFoundation
import CoreGraphics
import Foundation

let output = URL(fileURLWithPath: CommandLine.arguments[1])
let durationSeconds = CommandLine.arguments.count > 2 ? Int(CommandLine.arguments[2]) ?? 0 : 12
guard (1...180).contains(durationSeconds) else { fatalError("Duration must be 1...180 seconds") }
let writer = try AVAssetWriter(outputURL: output, fileType: .mp4)
let settings: [String: Any] = [AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: 320, AVVideoHeightKey: 180,
    AVVideoCompressionPropertiesKey: [AVVideoAverageBitRateKey: 250000, AVVideoMaxKeyFrameIntervalKey: 24]]
let input = AVAssetWriterInput(mediaType: .video, outputSettings: settings)
let attributes: [String: Any] = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32ARGB,
    kCVPixelBufferWidthKey as String: 320, kCVPixelBufferHeightKey as String: 180,
    kCVPixelBufferCGImageCompatibilityKey as String: true, kCVPixelBufferCGBitmapContextCompatibilityKey as String: true]
let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: attributes)
writer.add(input)
guard writer.startWriting() else { fatalError("Cannot start synthetic encoder: \(String(describing: writer.error))") }
writer.startSession(atSourceTime: .zero)
for frame in 0..<(durationSeconds * 24) {
    let deadline = Date().addingTimeInterval(5)
    while !input.isReadyForMoreMediaData && Date() < deadline { Thread.sleep(forTimeInterval: 0.001) }
    guard input.isReadyForMoreMediaData else { fatalError("Encoder timed out") }
    var buffer: CVPixelBuffer?
    CVPixelBufferCreate(kCFAllocatorDefault, 320, 180, kCVPixelFormatType_32ARGB, attributes as CFDictionary, &buffer)
    let pixels = buffer!
    CVPixelBufferLockBaseAddress(pixels, [])
    let context = CGContext(data: CVPixelBufferGetBaseAddress(pixels), width: 320, height: 180, bitsPerComponent: 8,
        bytesPerRow: CVPixelBufferGetBytesPerRow(pixels), space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue)!
    context.setFillColor(CGColor(red: 0.05, green: 0.1, blue: 0.25, alpha: 1))
    context.fill(CGRect(x: 0, y: 0, width: 320, height: 180))
    context.setFillColor(CGColor(red: 1, green: 0.7, blue: 0.1, alpha: 1))
    context.fill(CGRect(x: frame % 260, y: 60, width: 60, height: 60))
    CVPixelBufferUnlockBaseAddress(pixels, [])
    guard adaptor.append(pixels, withPresentationTime: CMTime(value: Int64(frame), timescale: 24)) else { fatalError("Append failed") }
}
input.markAsFinished()
let completion = DispatchSemaphore(value: 0)
writer.finishWriting { completion.signal() }
guard completion.wait(timeout: .now() + 20) == .success && writer.status == .completed else { fatalError("Finalize failed: \(String(describing: writer.error))") }
print("Generated \(durationSeconds)-second H.264 synthetic fixture")
