// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
import CoreGraphics
import CoreText

let descriptors =
    CTFontManagerCreateFontDescriptorsFromURL(
        URL(fileURLWithPath: CommandLine.arguments[1]) as CFURL) as! [CTFontDescriptor]
let font = CTFontCreateWithFontDescriptor(descriptors[0], 16, nil)
var records: [[String: Any]] = []
for scalar in CommandLine.arguments[2].unicodeScalars {
    precondition(scalar.value <= 0xffff)
    var character = UniChar(scalar.value)
    var glyph = CGGlyph()
    precondition(CTFontGetGlyphsForCharacters(font, &character, &glyph, 1))
    let rect = CTFontGetBoundingRectsForGlyphs(font, .horizontal, &glyph, nil, 1).integral
    var advance = CGSize.zero
    CTFontGetAdvancesForGlyphs(font, .horizontal, &glyph, &advance, 1)
    let width = Int(rect.width), height = Int(rect.height)
    let context = CGContext(
        data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width,
        space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue)!
    context.setFillColor(gray: 1, alpha: 1)
    var pos = CGPoint(x: -rect.minX, y: -rect.minY)
    CTFontDrawGlyphs(font, &glyph, &pos, 1, context)
    let data = context.data!.assumingMemoryBound(to: UInt8.self)
    let pixels = Array(UnsafeBufferPointer(start: data, count: width * height)).map { Int($0) }
    records.append([
        "codepoint": Int(scalar.value), "adv_w": Int((advance.width * 16).rounded()),
        "box_w": width, "box_h": height, "ofs_x": Int(rect.minX), "ofs_y": Int(rect.minY),
        "pixels": pixels,
    ])
}
let data = try! JSONSerialization.data(withJSONObject: records, options: [.sortedKeys])
try! data.write(to: URL(fileURLWithPath: CommandLine.arguments[3]))
