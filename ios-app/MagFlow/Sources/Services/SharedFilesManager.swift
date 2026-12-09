import Foundation
import Photos
import UIKit

/// Manages files inside the app's shared Documents directory.
/// With `UIFileSharingEnabled = YES` and `LSSupportsOpeningDocumentsInPlace = YES`,
/// every file saved here appears immediately in the iOS Files app:
/// "Файлы -> На моём iPhone -> MagFlow".
final class SharedFilesManager {
    static let shared = SharedFilesManager()
    private let fm = FileManager.default

    var documentsDirectory: URL {
        fm.urls(for: .documentDirectory, in: .userDomainMask)[0]
    }

    func uniqueDestinationURL(for rawFileName: String, subfolder: String? = nil) -> URL {
        let safeName = sanitizeFileName(rawFileName)
        var dir = documentsDirectory
        if let subfolder, !subfolder.isEmpty {
            dir = dir.appendingPathComponent(sanitizeFileName(subfolder), isDirectory: true)
            try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        }

        let base = (safeName as NSString).deletingPathExtension
        let ext = (safeName as NSString).pathExtension
        var candidate = dir.appendingPathComponent(safeName)
        var counter = 1
        while fm.fileExists(atPath: candidate.path) {
            let nextName = ext.isEmpty ? "\(base) (\(counter))" : "\(base) (\(counter)).\(ext)"
            candidate = dir.appendingPathComponent(nextName)
            counter += 1
        }
        return candidate
    }

    func listFiles() -> [SharedFileItem] {
        guard let urls = try? fm.contentsOfDirectory(
            at: documentsDirectory,
            includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey, .isDirectoryKey],
            options: [.skipsHiddenFiles]
        ) else { return [] }

        return urls.compactMap { url in
            let values = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey, .isDirectoryKey])
            let isDir = values?.isDirectory ?? false
            let size: Int64 = isDir ? folderSize(url) : Int64(values?.fileSize ?? 0)
            let mod = values?.contentModificationDate ?? Date()
            return SharedFileItem(
                url: url,
                name: url.lastPathComponent,
                sizeBytes: size,
                modifiedAt: mod,
                isDirectory: isDir
            )
        }
        .sorted { $0.modifiedAt > $1.modifiedAt }
    }

    func totalUsedBytes() -> Int64 {
        listFiles().reduce(0) { $0 + $1.sizeBytes }
    }

    func deleteItem(at url: URL) throws {
        try fm.removeItem(at: url)
    }

    func renameItem(at url: URL, to newName: String) throws -> URL {
        let clean = sanitizeFileName(newName)
        let target = url.deletingLastPathComponent().appendingPathComponent(clean)
        try fm.moveItem(at: url, to: target)
        return target
    }

    /// Opens the shared MagFlow folder directly inside Apple's Files app.
    @MainActor
    func openInAppleFilesApp() {
        let path = documentsDirectory.absoluteString
        let sharedURLString = path.replacingOccurrences(of: "file://", with: "shareddocuments://")
        if let url = URL(string: sharedURLString), UIApplication.shared.canOpenURL(url) {
            UIApplication.shared.open(url)
        }
    }

    /// Saves a downloaded photo or video directly into the iPhone Photos library.
    func saveMediaToPhotos(url: URL) async throws {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited else {
            throw NSError(domain: "MagFlow", code: 1, userInfo: [NSLocalizedDescriptionKey: "Нет доступа к Медиатеке"])
        }
        let ext = url.pathExtension.lowercased()
        let isVideo = ["mp4", "mov", "m4v"].contains(ext)
        try await PHPhotoLibrary.shared().performChanges {
            if isVideo {
                PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: url)
            } else {
                PHAssetChangeRequest.creationRequestForAssetFromImage(atFileURL: url)
            }
        }
    }

    private func folderSize(_ url: URL) -> Int64 {
        guard let enumerator = fm.enumerator(at: url, includingPropertiesForKeys: [.fileSizeKey]) else { return 0 }
        var total: Int64 = 0
        for case let fileURL as URL in enumerator {
            let size = (try? fileURL.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            total += Int64(size)
        }
        return total
    }

    private func sanitizeFileName(_ raw: String) -> String {
        let invalid = CharacterSet(charactersIn: "/\\:?%*|\"<>")
        let parts = raw.components(separatedBy: invalid).filter { !$0.isEmpty }
        let joined = parts.joined(separator: "_")
        return joined.isEmpty ? "download.bin" : joined
    }
}
