// Host-side encoder for encode.py. The app plays the resulting movies directly.
import AVFoundation
import CoreGraphics
import CoreVideo
import Foundation
import ImageIO
import VideoToolbox

struct EncodingFailure: Error, CustomStringConvertible {
    let description: String
    init(_ message: String) { description = message }
}

@main
struct AlphaEncoder {
    static func main() async {
        let args = CommandLine.arguments
        do {
            guard args.count == 6, let fps = Int32(args[4]), fps == 30 || fps == 60,
                  let count = Int(args[5]), count > 0 else {
                throw EncodingFailure("Usage: encode-alpha <frames> <scene-angle> <output.mov> <30|60> <source-pose-count>")
            }
            guard #available(macOS 26, *) else {
                throw EncodingFailure("The motion encoder needs macOS 26 or later.")
            }
            let encoder = AlphaEncoder(folder: URL(fileURLWithPath: args[1]), key: args[2], fps: fps)
            try await encoder.write(to: URL(fileURLWithPath: args[3]), poseCount: count)
        } catch {
            let message = "encode-alpha: \(args.dropFirst(2).first ?? "") \(error)\n"
            FileHandle.standardError.write(Data(message.utf8))
            exit(1)
        }
    }

    let folder: URL
    let key: String
    let fps: Int32

    private func image(_ index: Int) throws -> CGImage {
        let path = folder.appendingPathComponent(key + String(format: "-%03d.png", index))
        guard let source = CGImageSourceCreateWithURL(path as CFURL, nil),
              let image = CGImageSourceCreateImageAtIndex(source, 0, nil),
              CGImageSourceGetStatusAtIndex(source, 0) == .statusComplete else {
            throw EncodingFailure("Cannot decode \(path.path)")
        }
        guard [.first, .last, .premultipliedFirst, .premultipliedLast].contains(image.alphaInfo) else {
            throw EncodingFailure("Missing alpha channel in \(path.path)")
        }
        return image
    }

    @available(macOS 26, *)
    private func frame(_ index: Int, pool: CVMutablePixelBuffer.Pool) throws -> CVReadOnlyPixelBuffer {
        let image = try image(index)
        var buffer = try pool.makeMutablePixelBuffer()
        try buffer.accessUnsafeMutableRawPlaneBytes { planes in
            guard let plane = planes.first, let address = plane.bytes.baseAddress,
                  plane.properties.size.width == image.width, plane.properties.size.height == image.height else {
                throw EncodingFailure("Unexpected buffer dimensions at pose \(index)")
            }
            // Drawing straight RGBA into little-endian premultiplied ARGB gives
            // VideoToolbox BGRA with the matte applied exactly once.
            let info = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
            guard let space = CGColorSpace(name: CGColorSpace.sRGB),
                  let context = CGContext(data: address, width: image.width, height: image.height,
                                          bitsPerComponent: 8, bytesPerRow: plane.properties.bytesPerRow,
                                          space: space, bitmapInfo: info) else {
                throw EncodingFailure("Cannot draw pose \(index)")
            }
            context.setBlendMode(.copy)
            context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
        }
        return CVReadOnlyPixelBuffer(buffer)
    }

    @available(macOS 26, *)
    private func write(to url: URL, poseCount: Int) async throws {
        let first = try image(0)
        let writer = try AVAssetWriter(outputURL: url, fileType: .mov)
        let compression: [String: Any] = [
            AVVideoAverageBitRateKey: fps == 60 ? 900_000 : 575_000,
            AVVideoExpectedSourceFrameRateKey: Int(fps),
            AVVideoMaxKeyFrameIntervalKey: Int(fps),
            // B frames can move one-second seek points earlier by two frames.
            AVVideoAllowFrameReorderingKey: false,
            kVTCompressionPropertyKey_TargetQualityForAlpha as String: 0.72,
            kVTCompressionPropertyKey_AlphaChannelMode as String: kVTAlphaChannelMode_PremultipliedAlpha,
        ]
        let settings: [String: Any] = [
            AVVideoCodecKey: AVVideoCodecType.hevcWithAlpha,
            AVVideoWidthKey: first.width,
            AVVideoHeightKey: first.height,
            AVVideoColorPropertiesKey: [
                AVVideoColorPrimariesKey: AVVideoColorPrimaries_ITU_R_709_2,
                AVVideoTransferFunctionKey: AVVideoTransferFunction_ITU_R_709_2,
                AVVideoYCbCrMatrixKey: AVVideoYCbCrMatrix_ITU_R_709_2,
            ],
            AVVideoCompressionPropertiesKey: compression,
        ]
        guard writer.canApply(outputSettings: settings, forMediaType: .video) else {
            throw EncodingFailure("HEVC with alpha is unavailable for \(url.path)")
        }
        let input = AVAssetWriterInput(mediaType: .video, outputSettings: settings)
        input.mediaTimeScale = 600
        guard writer.canAdd(input) else { throw EncodingFailure("Cannot add video track to \(url.path)") }
        var attributes = CVPixelBufferCreationAttributes(
            pixelFormatType: CVPixelFormatType(rawValue: kCVPixelFormatType_32BGRA),
            size: CVImageSize(width: first.width, height: first.height)
        )
        attributes.backing = .ioSurface
        let receiver = writer.inputPixelBufferReceiver(for: input, pixelBufferAttributes: attributes)
        try writer.start()
        defer { if writer.status == .writing { writer.cancelWriting() } }
        writer.startSession(atSourceTime: .zero)
        guard let pool = receiver.pixelBufferPool else { throw EncodingFailure("Missing pixel buffer pool") }

        // Symmetric scenes have one sweep. Phased scenes already include their return.
        let poses = Array(0..<poseCount)
        let order = poseCount == 55
            ? Array(repeating: 0, count: 5) + poses + Array(repeating: 54, count: 5) + poses.reversed()
            : poses
        for (number, pose) in order.enumerated() {
            let pixelBuffer = try autoreleasepool { try frame(pose, pool: pool) }
            try await receiver.append(pixelBuffer, with: CMTime(value: Int64(number), timescale: fps))
        }
        writer.endSession(atSourceTime: CMTime(value: Int64(order.count), timescale: fps))
        receiver.finish()
        await writer.finishWriting()
        guard writer.status == .completed else {
            throw writer.error ?? EncodingFailure("Cannot finish \(url.path)")
        }
    }
}
