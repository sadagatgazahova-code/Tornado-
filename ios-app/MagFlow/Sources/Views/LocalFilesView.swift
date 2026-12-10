import SwiftUI

struct LocalFilesView: View {
    @Environment(TorrentStore.self) private var store
    @State private var previewURL: URL?
    @State private var shareURL: URL?
    @State private var renameTarget: SharedFileItem?
    @State private var renameText = ""

    private var totalBytes: Int64 {
        store.sharedFiles.reduce(0) { $0 + $1.sizeBytes }
    }

    var body: some View {
        NavigationStack {
            List {
                // Storage & Direct Apple Files App shortcut
                Section {
                    HStack {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("Общая папка «Файлы»")
                                .font(.subheadline.weight(.semibold))
                            Text("На моём iPhone → MagFlow • \(Formatters.bytes(totalBytes))")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button {
                            SharedFilesManager.shared.openInAppleFilesApp()
                        } label: {
                            Label("Открыть", systemImage: "folder.badge.arrow.up.right")
                                .font(.caption.weight(.semibold))
                        }
                        .buttonStyle(.borderedProminent)
                        .controlSize(.small)
                    }
                    .padding(.vertical, 4)
                }

                if store.sharedFiles.isEmpty {
                    Section {
                        ContentUnavailableView(
                            "Пока нет файлов",
                            systemImage: "folder",
                            description: Text("Скачанные с сервера файлы автоматически сохраняются здесь и сразу видны в стандартном приложении «Файлы» на iPhone.")
                        )
                    }
                } else {
                    Section("Скачанные файлы (\(store.sharedFiles.count))") {
                        ForEach(store.sharedFiles) { item in
                            Button {
                                if store.isVideoFileName(item.name) {
                                    store.openCinemaForLocalFile(item)
                                } else {
                                    previewURL = item.url
                                }
                            } label: {
                                HStack(spacing: 12) {
                                    Image(systemName: iconName(for: item))
                                        .font(.title3)
                                        .foregroundStyle(.blue)
                                        .frame(width: 28)

                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(item.name)
                                            .font(.subheadline.weight(.medium))
                                            .foregroundStyle(.primary)
                                            .lineLimit(2)
                                        Text("\(Formatters.bytes(item.sizeBytes)) • \(item.modifiedAt.formatted(date: .abbreviated, time: .shortened))")
                                            .font(.caption2)
                                            .foregroundStyle(.secondary)
                                    }

                                    Spacer()
                                }
                            }
                            .contextMenu {
                                Button {
                                    previewURL = item.url
                                } label: {
                                    Label("Просмотр (QuickLook)", systemImage: "eye")
                                }
                                Button {
                                    shareURL = item.url
                                } label: {
                                    Label("Поделиться / AirDrop", systemImage: "square.and.arrow.up")
                                }
                                if item.isMedia {
                                    Button {
                                        saveToPhotos(item.url)
                                    } label: {
                                        Label("Сохранить в Фото", systemImage: "photo.on.rectangle.angled")
                                    }
                                }
                                Button {
                                    renameTarget = item
                                    renameText = item.name
                                } label: {
                                    Label("Переименовать", systemImage: "pencil")
                                }
                                Button(role: .destructive) {
                                    deleteFile(item)
                                } label: {
                                    Label("Удалить", systemImage: "trash")
                                }
                            }
                            .swipeActions(edge: .trailing) {
                                Button(role: .destructive) {
                                    deleteFile(item)
                                } label: {
                                    Label("Удалить", systemImage: "trash")
                                }
                                Button {
                                    shareURL = item.url
                                } label: {
                                    Label("Поделиться", systemImage: "square.and.arrow.up")
                                }
                                .tint(.blue)
                            }
                        }
                    }
                }
            }
            .navigationTitle("Файлы на iPhone")
            .refreshable {
                store.refreshSharedFiles()
            }
            .sheet(item: Binding(
                get: { previewURL.map(IdentifiableURL.init) },
                set: { previewURL = $0?.url }
            )) { wrapper in
                QuickLookPreview(url: wrapper.url)
                    .ignoresSafeArea()
            }
            .sheet(item: Binding(
                get: { shareURL.map(IdentifiableURL.init) },
                set: { shareURL = $0?.url }
            )) { wrapper in
                ShareSheet(items: [wrapper.url])
            }
            .alert("Переименовать файл", isPresented: Binding(
                get: { renameTarget != nil },
                set: { if !$0 { renameTarget = nil } }
            )) {
                TextField("Новое имя", text: $renameText)
                Button("Сохранить") {
                    if let target = renameTarget {
                        _ = try? SharedFilesManager.shared.renameItem(at: target.url, to: renameText)
                        store.refreshSharedFiles()
                    }
                    renameTarget = nil
                }
                Button("Отмена", role: .cancel) { renameTarget = nil }
            }
        }
    }

    private func deleteFile(_ item: SharedFileItem) {
        try? SharedFilesManager.shared.deleteItem(at: item.url)
        store.refreshSharedFiles()
    }

    private func saveToPhotos(_ url: URL) {
        Task {
            do {
                try await SharedFilesManager.shared.saveMediaToPhotos(url: url)
                store.showToast("Сохранено в Медиатеку Фото")
            } catch {
                store.showToast(error.localizedDescription)
            }
        }
    }

    private func iconName(for item: SharedFileItem) -> String {
        if item.isDirectory { return "folder.fill" }
        switch item.url.pathExtension.lowercased() {
        case "mp4", "mov", "mkv", "m4v": return "film.fill"
        case "mp3", "flac", "wav", "m4a": return "music.note"
        case "zip", "rar", "7z", "tar", "gz": return "doc.zipper"
        case "pdf": return "doc.richtext.fill"
        case "jpg", "jpeg", "png", "heic": return "photo.fill"
        default: return "doc.fill"
        }
    }
}

private struct IdentifiableURL: Identifiable {
    let url: URL
    var id: String { url.path }
}
