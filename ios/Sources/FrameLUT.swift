import SwiftUI
import PhotosUI
import Photos
import CoreImage
import UniformTypeIdentifiers

@main
struct FrameLUTApp: App {
    var body: some Scene {
        WindowGroup { Editor().preferredColorScheme(.dark).tint(.orange) }
    }
}

struct Look: Identifiable {
    let id: URL
    var name: String { id.deletingPathExtension().lastPathComponent }
    var strength: Double {
        guard id.deletingLastPathComponent().lastPathComponent == "Looks",
              let prefix = name.split(separator: "成").first else { return 1 }
        return (Double(String(prefix.reversed().prefix(while: { $0.isNumber }).reversed())) ?? 10) / 10
    }

    static var library: [Look] {
        [Bundle.main.bundleURL.appendingPathComponent("Looks"), URL.documentsDirectory].flatMap { folder in
            let urls = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
            return urls.filter { $0.pathExtension.lowercased() == "cube" }
                .sorted { $0.lastPathComponent < $1.lastPathComponent }.map { Look(id: $0) }
        }
    }

    static func install(_ url: URL) throws -> Look {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        guard url.pathExtension.lowercased() == "cube",
              let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              size <= 24 * 1024 * 1024 else { throw Cube.Invalid.format }
        let data = try Data(contentsOf: url)
        _ = try Cube(data)
        let dest = URL.documentsDirectory.appendingPathComponent(url.lastPathComponent)
        try data.write(to: dest, options: .atomic)
        return Look(id: dest)
    }
}

enum Render {
    static let context = CIContext(options: [.workingColorSpace: CGColorSpace(name: CGColorSpace.sRGB)!])

    static func decode(_ data: Data) throws -> UIImage {
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: 2560]
        guard let src = CGImageSourceCreateWithData(data as CFData, nil),
              let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, options as CFDictionary)
        else { throw Cube.Invalid.format }
        return UIImage(cgImage: cg)
    }

    static func grade(_ photo: UIImage, _ look: Look) throws -> UIImage {
        let cube = try Cube(Data(contentsOf: look.id))
        guard let input = CIImage(image: photo) else { throw Cube.Invalid.format }
        let output = input.applyingFilter("CIColorCube", parameters: [
            "inputCubeDimension": cube.size, "inputCubeData": cube.rgba])
        guard let cg = context.createCGImage(output, from: input.extent) else { throw Cube.Invalid.format }
        return UIImage(cgImage: cg)
    }

    static func save(_ photo: UIImage, _ graded: UIImage?, _ amount: Double) async throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let data = UIGraphicsImageRenderer(size: photo.size, format: format)
            .jpegData(withCompressionQuality: 0.95) { _ in
                photo.draw(at: .zero)
                graded?.draw(at: .zero, blendMode: .normal, alpha: CGFloat(amount))
            }
        guard await PHPhotoLibrary.requestAuthorization(for: .addOnly) == .authorized
        else { throw CocoaError(.fileWriteNoPermission) }
        try await PHPhotoLibrary.shared().performChanges {
            PHAssetCreationRequest.forAsset().addResource(with: .photo, data: data, options: nil)
        }
    }
}

struct Editor: View {
    @State private var picker: PhotosPickerItem?
    @State private var photo: UIImage?
    @State private var graded: UIImage?
    @State private var looks = Look.library
    @State private var selected: Look?
    @State private var amount = 1.0
    @State private var importing = false
    @State private var busy = false
    @State private var notice = ""
    @GestureState private var comparing = false

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true
        Task { @MainActor in
            defer { busy = false }
            do { try await action() }
            catch { notice = error is Cube.Invalid ? "无法读取照片或色表。请使用标准 0–1 范围的 2–65 阶 .cube 文件。" : error.localizedDescription }
        }
    }

    private func choose(_ look: Look?) {
        guard let look, let photo else { selected = nil; graded = nil; return }
        run {
            graded = try await Task.detached { try Render.grade(photo, look) }.value
            selected = look
            amount = look.strength
        }
    }

    var body: some View {
        VStack(spacing: 12) {
            HStack {
                Text("FrameLUT").font(.headline)
                Spacer()
                PhotosPicker(selection: $picker, matching: .images) { Label("照片", systemImage: "photo") }
                Button("保存") {
                    if let photo { run { try await Render.save(photo, graded, amount); notice = "已保存 JPEG 副本" } }
                }.disabled(photo == nil)
            }
            ZStack {
                Color.black
                if let photo {
                    Image(uiImage: photo).resizable().scaledToFit()
                    if let graded {
                        Image(uiImage: graded).resizable().scaledToFit().opacity(comparing ? 0 : amount)
                    }
                } else {
                    ContentUnavailableView("打开照片试色", systemImage: "camera.filters",
                        description: Text("轻点上方「照片」选择一张照片"))
                }
                if busy { ProgressView().padding().background(.regularMaterial, in: Capsule()) }
            }.contentShape(Rectangle()).gesture(DragGesture(minimumDistance: 0)
                .updating($comparing) { _, state, _ in state = true })
            HStack {
                Text(comparing ? "原图" : "按住看原图").font(.caption)
                Spacer()
                Button("导入 LUT") { importing = true }
                Button { choose(looks.filter { $0.id != selected?.id }.randomElement()) }
                    label: { Image(systemName: "shuffle") }.disabled(photo == nil).accessibilityLabel("随机 LUT")
            }
            HStack {
                Slider(value: $amount).disabled(selected == nil)
                Text(selected == nil ? "原图" : amount.formatted(.percent.precision(.fractionLength(0))))
                    .monospacedDigit()
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack {
                    Button("原图") { choose(nil) }.tint(selected == nil ? .orange : .gray)
                    ForEach(looks) { look in
                        Button(look.name) { choose(look) }.tint(selected?.id == look.id ? .orange : .gray)
                    }
                }.buttonStyle(.borderedProminent)
            }.disabled(photo == nil)
        }
        .padding().disabled(busy)
        .onChange(of: picker) { _, item in
            guard let item else { return }
            run {
                defer { picker = nil }
                guard let data = try await item.loadTransferable(type: Data.self) else { throw Cube.Invalid.format }
                photo = try await Task.detached { try Render.decode(data) }.value
                selected = nil
                graded = nil
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
            guard case let .success(url) = result else { return }
            run {
                let look = try await Task.detached { try Look.install(url) }.value
                looks = Look.library
                if selected?.id == look.id { selected = nil; graded = nil }
                notice = "已导入 " + look.name
            }
        }
        .alert("FrameLUT", isPresented: Binding(get: { !notice.isEmpty }, set: { if !$0 { notice = "" } })) {
            Button("好") { notice = "" }
        } message: { Text(notice) }
    }
}
