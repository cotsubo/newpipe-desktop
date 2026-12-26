// Makes the pictures and the sound of the made-up film that pieces.py cuts into pieces: three
// seconds (72 pictures, 23.976 a second) in each size, with the size written on them, and one
// frame of a quiet tone that can be repeated for ever. Needed only to change them. On a Mac:
//
//   swift android/home-test/make-pieces.swift android/home-test/pieces
import AVFoundation
import CoreText
import VideoToolbox

let out = URL(fileURLWithPath: CommandLine.arguments[1])
try FileManager.default.createDirectory(at: out, withIntermediateDirectories: true)
let start = Data([0, 0, 0, 1])

func picture(_ w: Int, _ h: Int, _ i: Int) -> CVPixelBuffer {
    var made: CVPixelBuffer?
    CVPixelBufferCreate(nil, w, h, kCVPixelFormatType_32BGRA,
                        [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &made)
    let p = made!
    CVPixelBufferLockBaseAddress(p, [])
    let c = CGContext(data: CVPixelBufferGetBaseAddress(p), width: w, height: h, bitsPerComponent: 8,
                      bytesPerRow: CVPixelBufferGetBytesPerRow(p), space: CGColorSpaceCreateDeviceRGB(),
                      bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue)!
    c.setFillColor(CGColor(red: 0.09, green: 0.13, blue: 0.22, alpha: 1))
    c.fill(CGRect(x: 0, y: 0, width: w, height: h))
    // (the bar goes across once in three seconds: a piece that is missing or shown twice shows)
    c.setFillColor(CGColor(red: 0.9, green: 0.75, blue: 0.3, alpha: 1))
    c.fill(CGRect(x: w * i / 72, y: h / 6, width: max(2, w / 72), height: h / 6))
    let text = NSAttributedString(string: "\(h)p", attributes: [
        NSAttributedString.Key(kCTFontAttributeName as String): CTFontCreateWithName("Helvetica-Bold" as CFString, CGFloat(h) / 4, nil),
        NSAttributedString.Key(kCTForegroundColorAttributeName as String): CGColor(red: 1, green: 1, blue: 1, alpha: 1)])
    c.textPosition = CGPoint(x: Double(w) * 0.3, y: Double(h) * 0.5)
    CTLineDraw(CTLineCreateWithAttributedString(text), c)
    CVPixelBufferUnlockBaseAddress(p, [])
    return p
}

/// The settings of a film (SPS), with what VideoToolbox leaves out of them: that no picture has to wait for
/// a later one. A decoder that isn't told holds back as many as the film's level allows, up to 16 of the
/// smallest size, and Android's own one never gives a picture again when a film gets smaller then: it takes
/// no more of them than it held back before. What a server makes with x264 or VAAPI says it.
func withLimits(_ settings: Data) -> Data {
    var raw = [UInt8](), zeros = 0
    for byte in settings {               // without the bytes that keep 0 0 1 out of it
        if zeros == 2 && byte == 3 { zeros = 0; continue }
        zeros = byte == 0 ? zeros + 1 : 0
        raw.append(byte)
    }
    var bits = raw.flatMap { byte in (0..<8).map { byte >> (7 - $0) & 1 } }
    bits.removeSubrange(bits.lastIndex(of: 1)!...)       // the 1 that ends it
    precondition(bits.removeLast() == 0, "it says more already")
    // more follows; nothing on shape, edges, colours, their place, time, two kinds of rate, or fields; but on
    // limits: none for vectors (1, 0, 0, 15, 15), 0 pictures out of order, 1 to be kept. And the end
    bits += [1, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1] + [0, 0, 0, 0, 1, 0, 0, 0, 0] + [0, 0, 0, 0, 1, 0, 0, 0, 0] + [1, 0, 1, 0, 1]
    while bits.count % 8 != 0 { bits.append(0) }
    var out = Data()
    zeros = 0
    for i in stride(from: 0, to: bits.count, by: 8) {
        let byte = bits[i..<i + 8].reduce(0) { $0 << 1 | $1 }
        if zeros == 2 && byte < 4 { out.append(3); zeros = 0 }
        zeros = byte == 0 ? zeros + 1 : 0
        out.append(byte)
    }
    return out
}

/// H.264 as in a TS file: every picture begins with a delimiter, the first with the settings.
func encode(_ w: Int, _ h: Int) -> Data {
    var session: VTCompressionSession?
    VTCompressionSessionCreate(allocator: nil, width: Int32(w), height: Int32(h), codecType: kCMVideoCodecType_H264,
                               encoderSpecification: nil, imageBufferAttributes: nil, compressedDataAllocator: nil,
                               outputCallback: nil, refcon: nil, compressionSessionOut: &session)
    let s = session!
    for (k, v) in [(kVTCompressionPropertyKey_ProfileLevel, kVTProfileLevel_H264_High_AutoLevel as CFTypeRef),
                   (kVTCompressionPropertyKey_AllowFrameReordering, kCFBooleanFalse),
                   (kVTCompressionPropertyKey_MaxKeyFrameInterval, 72 as CFNumber),
                   (kVTCompressionPropertyKey_AverageBitRate, (100_000 + w * 100) as CFNumber),
                   (kVTCompressionPropertyKey_ExpectedFrameRate, 24 as CFNumber)] {
        VTSessionSetProperty(s, key: k, value: v)
    }
    var data = Data()
    for i in 0..<72 {
        VTCompressionSessionEncodeFrame(s, imageBuffer: picture(w, h, i), presentationTimeStamp: CMTime(value: Int64(i) * 1001, timescale: 24000),
                                        duration: CMTime(value: 1001, timescale: 24000), frameProperties: nil, infoFlagsOut: nil) { _, _, sample in
            let sample = sample!
            data += start + [9, 0xf0]
            if i == 0 {
                let format = CMSampleBufferGetFormatDescription(sample)!
                for n in 0..<2 {
                    var p: UnsafePointer<UInt8>?, size = 0
                    CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, parameterSetIndex: n, parameterSetPointerOut: &p,
                                                                       parameterSetSizeOut: &size, parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil)
                    let settings = Data(bytes: p!, count: size)
                    data += start + (n == 0 ? withLimits(settings) : settings)
                }
            }
            let block = CMSampleBufferGetDataBuffer(sample)!
            var bytes = Data(count: CMBlockBufferGetDataLength(block))
            bytes.withUnsafeMutableBytes { _ = CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: $0.count, destination: $0.baseAddress!) }
            var at = 0
            while at < bytes.count {
                let size = bytes[at..<at + 4].reduce(0) { $0 << 8 | Int($1) }
                data += start + bytes[(at + 4)..<(at + 4 + size)]
                at += 4 + size
            }
        }
        VTCompressionSessionCompleteFrames(s, untilPresentationTimeStamp: .invalid)
    }
    return data
}

/// One frame of AAC (1,024 samples), from the middle of a tone that fits it eight times.
func tone() throws -> Data {
    let pcm = AVAudioFormat(standardFormatWithSampleRate: 48000, channels: 2)!
    let aac = AVAudioFormat(settings: [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 48000, AVNumberOfChannelsKey: 2])!
    let from = AVAudioPCMBuffer(pcmFormat: pcm, frameCapacity: 1024 * 40)!
    from.frameLength = from.frameCapacity
    for i in 0..<Int(from.frameLength) {
        for channel in 0..<2 { from.floatChannelData![channel][i] = Float(sin(Double(i) * 2 * .pi * 8 / 1024) * 0.03) }
    }
    let to = AVAudioCompressedBuffer(format: aac, packetCapacity: 30, maximumPacketSize: 2048)
    let converter = AVAudioConverter(from: pcm, to: aac)!
    var given = false, problem: NSError?
    converter.convert(to: to, error: &problem) { _, status in
        status.pointee = given ? .endOfStream : .haveData
        given = true
        return from
    }
    if let problem { throw problem }
    let packet = to.packetDescriptions![20]
    let size = Int(packet.mDataByteSize) + 7
    // (ADTS: AAC-LC, 48 kHz, stereo)
    return Data([0xff, 0xf1, 0x4c, UInt8(0x80 | size >> 11), UInt8(size >> 3 & 0xff), UInt8((size & 7) << 5 | 0x1f), 0xfc])
        + Data(bytes: to.data + Int(packet.mStartOffset), count: size - 7)
}

for (w, h) in [(1920, 1080), (1280, 720), (854, 480), (640, 360), (426, 240), (256, 144)] {
    try encode(w, h).write(to: out.appendingPathComponent("\(w).h264"))
}
try tone().write(to: out.appendingPathComponent("tone.aac"))
