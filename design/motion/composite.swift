// Decode the same transparency that AVPlayer sees. A generic HEVC decoder
// can silently return only the base layer, discarding the auxiliary alpha.
import Accelerate
import AVFoundation
import ImageIO

struct InvalidMedia: Error, CustomStringConvertible {
    let description: String
    init(_ message: String) { description = message }
}

struct Studio {
    let width: Int
    let height: Int
    let floor: [UInt32]

    init(width: Int, height: Int, color: UInt32) {
        self.width = width
        self.height = height
        floor = Array(repeating: 0xff000000 | color, count: width * height)
    }

    // Validate the matte before blending. The model must be solid, and the
    // studio around it must be transparent even when its displayed color matches.
    func write(_ bytes: UnsafeMutableRawPointer, stride: Int) throws {
        var clear = 0, solid = 0
        for y in Swift.stride(from: 0, to: height, by: 8) {
            let row = bytes.advanced(by: y * stride).assumingMemoryBound(to: UInt8.self)
            for x in Swift.stride(from: 0, to: width, by: 8) {
                let a = row[x * 4 + 3]
                if a <= 4 { clear += 1 }
                if a >= 245 { solid += 1 }
            }
        }
        let samples = width * height / 64
        guard clear > samples / 4, solid > samples / 200 else {
            throw InvalidMedia("Invalid transparency (\(clear) clear, \(solid) solid)")
        }
        var input = vImage_Buffer(data: bytes, height: UInt(height), width: UInt(width), rowBytes: stride)
        let data = UnsafeMutableRawPointer.allocate(byteCount: width * height * 4, alignment: 64)
        defer { data.deallocate() }
        var output = vImage_Buffer(data: data, height: UInt(height), width: UInt(width), rowBytes: width * 4)
        let status = floor.withUnsafeBytes { plane -> vImage_Error in
            var background = vImage_Buffer(
                data: UnsafeMutableRawPointer(mutating: plane.baseAddress),
                height: UInt(height), width: UInt(width), rowBytes: width * 4)
            return vImagePremultipliedAlphaBlend_BGRA8888(&input, &background, &output, vImage_Flags(kvImageDoNotTile))
        }
        guard status == kvImageNoError else { throw InvalidMedia("Failed to composite") }
        try FileHandle.standardOutput.write(contentsOf:
            Data(bytesNoCopy: output.data, count: output.rowBytes * height, deallocator: .none))
    }

    func still(_ url: URL) throws {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
            let image = CGImageSourceCreateImageAtIndex(source, 0, nil),
            image.width == width, image.height == height,
            let context = CGContext(
                data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                space: CGColorSpace(name: CGColorSpace.sRGB)!,
                bitmapInfo: CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue),
            let bytes = context.data
        else { throw InvalidMedia("Expected a 360 × 300 PNG cover") }
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        try withExtendedLifetime(context) { try write(bytes, stride: width * 4) }
    }

    @available(macOS 26, *)
    func movie(_ url: URL, fps: Int32) async throws {
        let asset = AVURLAsset(url: url)
        let tracks = try await asset.load(.tracks)
        guard tracks.count == 1, let track = tracks.first, track.mediaType == .video,
            try await track.load(.mediaCharacteristics).contains(.containsAlphaChannel),
            try await track.load(.naturalSize) == CGSize(width: width, height: height),
            try await track.load(.minFrameDuration) == CMTime(value: 1, timescale: fps)
        else { throw InvalidMedia("Expected silent 960 × 800 HEVC with alpha at \(fps) fps") }
        let duration = try await asset.load(.duration)
        let reader = try AVAssetReader(asset: asset)
        let video = AVAssetReaderTrackOutput(track: track, outputSettings: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA
        ])
        let provider = reader.outputProvider(for: video)
        try reader.start()
        var count: Int64 = 0
        while let sample = try await provider.next() {
            guard sample.presentationTimeStamp == CMTime(value: count, timescale: fps) else {
                throw InvalidMedia("Mistimed frame \(count)")
            }
            try sample.withUnsafeSampleBuffer { raw in
                guard let buffer = raw.imageBuffer,
                    CVPixelBufferLockBaseAddress(buffer, .readOnly) == kCVReturnSuccess
                else { throw InvalidMedia("Missing frame \(count)") }
                defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
                guard CVPixelBufferGetWidth(buffer) == width, CVPixelBufferGetHeight(buffer) == height,
                    let bytes = CVPixelBufferGetBaseAddress(buffer)
                else { throw InvalidMedia("Invalid frame \(count)") }
                try write(bytes, stride: CVPixelBufferGetBytesPerRow(buffer))
            }
            count += 1
        }
        guard reader.status == .completed, count > 0, CMTime(value: count, timescale: fps) == duration else {
            throw reader.error ?? InvalidMedia("Incomplete movie, \(count) frames")
        }
    }
}

@main
struct Composite {
    static func main() async {
        let args = CommandLine.arguments
        do {
            guard args.count == 4, let color = UInt32(args[2], radix: 16), color <= 0xffffff,
                let fps = Int32(args[3]), [30, 60].contains(fps)
            else { throw InvalidMedia("usage: composite <file> <RRGGBB> <fps>") }
            let url = URL(fileURLWithPath: args[1])
            if url.pathExtension == "png" {
                try Studio(width: 360, height: 300, color: color).still(url)
            } else if #available(macOS 26, *) {
                try await Studio(width: 960, height: 800, color: color).movie(url, fps: fps)
            } else {
                throw InvalidMedia("Movie export requires macOS 26 or later")
            }
        } catch {
            FileHandle.standardError.write(Data("\(args.dropFirst().first ?? "") \(error)\n".utf8))
            exit(1)
        }
    }
}
