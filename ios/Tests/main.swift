import Foundation

let files = try FileManager.default.contentsOfDirectory(at: URL(fileURLWithPath: "Looks"), includingPropertiesForKeys: nil).filter { $0.pathExtension == "cube" }
precondition(files.count == 10)
for file in files {
    let cube = try Cube(Data(contentsOf: file))
    precondition(cube.size == 33 && cube.rgba.count == 33*33*33*16)
}
let rows = "LUT_3D_SIZE 2\n" + String(repeating: "1 0 0 # red\n", count: 8)
let red = try Cube(Data(rows.utf8))
precondition(red.rgba.withUnsafeBytes { Array($0.bindMemory(to: Float.self).prefix(4)) } == [1,0,0,1])
for bad in ["", "LUT_3D_SIZE 66", String(rows.dropLast(13)), rows+"1 0 0", "DOMAIN_MAX 2 2 2\n"+rows, rows.replacingOccurrences(of: "1 ", with: "nan ")] {
    precondition((try? Cube(Data(bad.utf8))) == nil)
}
print("All ten looks and parser checks passed")
