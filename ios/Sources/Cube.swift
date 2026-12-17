import Foundation

struct Cube {
    enum Invalid: Error { case format }
    let size: Int
    let rgba: Data

    init(_ data: Data) throws {
        guard data.count <= 24 * 1024 * 1024,
              let text = String(data: data, encoding: .utf8) else { throw Invalid.format }
        var n = 0
        var samples = [Float]()
        for line in text.split(whereSeparator: \.isNewline) {
            let fields = line.prefix { $0 != "#" }.split(whereSeparator: \.isWhitespace)
            guard let key = fields.first, key != "TITLE" else { continue }
            if key == "LUT_3D_SIZE" {
                guard n == 0, fields.count == 2, let value = Int(fields[1]),
                      (2...65).contains(value) else { throw Invalid.format }
                n = value
                samples.reserveCapacity(n*n*n*4)
            } else if key == "DOMAIN_MIN" || key == "DOMAIN_MAX" {
                let expected: Float = key == "DOMAIN_MIN" ? 0 : 1
                guard fields.count == 4, fields.dropFirst().allSatisfy({ Float($0) == expected })
                else { throw Invalid.format }
            } else {
                guard fields.count == 3, samples.count < n*n*n*4 else { throw Invalid.format }
                for field in fields {
                    guard let value = Float(field), value.isFinite else { throw Invalid.format }
                    samples.append(min(1, max(0, value)))
                }
                samples.append(1)
            }
        }
        guard n > 0, samples.count == n*n*n*4 else { throw Invalid.format }
        size = n
        rgba = samples.withUnsafeBytes { Data($0) }
    }
}
