import SwiftUI
import UIKit

private struct StreamPlayTarget: Identifiable {
    let id = UUID()
    let url: URL
}

struct TorrentDetailView: View {
    @Environment(TorrentStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    let torrentId: String
    let initialSummary: TorrentSummary

    @State private var detail: TorrentDetail?
    @State private var showDeleteConfirm = false
    @State private var showAddTrackers = false
    @State private var trackerInput = ""
    @State private var activeStreamTarget: StreamPlayTarget?

    private var summary: TorrentSummary {
        store.torrents.first(where: { $0.id == torrentId }) ?? initialSummary
    }

    var body: some View {
        List {
            // Top Zero-Disk Relay Status & Quick Actions Card
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Text(summary.status.titleRu)
                            .font(.caption.weight(.semibold))
                            .padding(.horizontal, 8)
                            .padding(.vertical, 4)
                            .background(.blue.opacity(0.12), in: Capsule())
                            .foregroundStyle(.blue)
                        Spacer()
                        Text("RAM: \(Formatters.bytes(summary.ramCacheUsedBytes))")
                            .font(.caption.monospacedDigit().weight(.semibold))
                            .foregroundStyle(.green)
                    }

                    HStack(spacing: 16) {
                        MetricColumn(title: "Размер", value: Formatters.bytes(summary.totalBytes))
                        MetricColumn(title: "Скорость", value: Formatters.speed(summary.downloadBps))
                        MetricColumn(title: "Потоки", value: "\(summary.activeStreams)")
                        MetricColumn(title: "Пиры", value: "\(summary.activePeers)/\(summary.knownPeers)")
                    }
                }
                .padding(.vertical, 4)

                // Quick Action Row 1: Pause / Download Selected
                HStack(spacing: 10) {
                    Button {
                        Task {
                            await store.togglePause(torrent: summary)
                            await reloadDetail()
                        }
                    } label: {
                        Label(
                            summary.status == .paused ? "Пуск" : "Пауза",
                            systemImage: summary.status == .paused ? "play.fill" : "pause.fill"
                        )
                        .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)

                    Button {
                        if let files = detail?.files, !files.isEmpty {
                            store.downloadSelectedFilesToPhone(torrentId: torrentId, files: files)
                        } else {
                            Task { await store.pullTorrentToPhone(torrentId: torrentId) }
                        }
                    } label: {
                        Label("Выбранные", systemImage: "arrow.down.circle.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.green)
                    .disabled(detail?.files.isEmpty != false)
                }

                // Quick Action Row 2: Streaming ZIP + M3U Playlist
                HStack(spacing: 10) {
                    Button {
                        store.downloadArchiveToPhone(torrentId: torrentId, torrentName: summary.name)
                    } label: {
                        Label("Поток .zip", systemImage: "archivebox")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                    .disabled(detail?.files.isEmpty != false)

                    Button {
                        if let m3u = store.playlistURL(torrentId: torrentId) {
                            UIPasteboard.general.string = m3u.absoluteString
                            store.showToast("Ссылка M3U скопирована (VLC / Infuse)")
                            UIApplication.shared.open(m3u)
                        }
                    } label: {
                        Label("Плейлист M3U", systemImage: "music.note.list")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                    .disabled(detail?.files.isEmpty != false)
                }
            }

            // Piece Map Visualization
            if let detail, !detail.pieceStates.isEmpty {
                Section("Карта частей в RAM (\(detail.verifiedPieces)/\(detail.pieceCount))") {
                    PieceMapCanvas(states: detail.pieceStates)
                        .frame(height: 24)
                        .clipShape(RoundedRectangle(cornerRadius: 6))
                }
            }

            // Files List: Instant Zero-Disk Stream & Direct Download
            if let detail, !detail.files.isEmpty {
                Section("Файлы (\(detail.files.count)) — сразу на iPhone без диска сервера") {
                    ForEach(detail.files) { file in
                        FileTransferRow(
                            torrentId: torrentId,
                            file: file,
                            transfer: store.transfers["\(torrentId):\(file.index)"],
                            onToggleSelect: { toggleFileSelection(fileIndex: file.index) },
                            onDownloadToPhone: { store.downloadFileToPhone(torrentId: torrentId, file: file) },
                            onStreamBuiltIn: {
                                if let url = store.streamURL(torrentId: torrentId, fileIndex: file.index) {
                                    activeStreamTarget = StreamPlayTarget(url: url)
                                }
                            },
                            onOpenInVLC: {
                                openInExternalPlayer(schemePrefix: "vlc-x-callback://x-callback-url/stream?url=", fileIndex: file.index)
                            },
                            onOpenInInfuse: {
                                openInExternalPlayer(schemePrefix: "infuse://x-callback-url/play?url=", fileIndex: file.index)
                            },
                            onCopyLink: {
                                if let url = store.streamURL(torrentId: torrentId, fileIndex: file.index) {
                                    UIPasteboard.general.string = url.absoluteString
                                    store.showToast("Прямая ссылка потока скопирована")
                                }
                            }
                        )
                    }
                }
            }

            // Swarm & RAM Relay Power Controls
            if let detail {
                Section("Управление релеем и роем") {
                    Toggle("Последовательный режим", isOn: Binding(
                        get: { detail.sequential },
                        set: { newVal in
                            Task {
                                if let updated = try? await store.apiClient?.updateTorrentSettings(
                                    id: torrentId,
                                    sequential: newVal,
                                    selectedFiles: nil
                                ) {
                                    self.detail = updated
                                }
                            }
                        }
                    ))

                    Button {
                        Task {
                            await store.reannounce(id: torrentId)
                            await reloadDetail()
                        }
                    } label: {
                        Label("Обновить трекеры и DHT", systemImage: "arrow.triangle.2.circlepath")
                    }

                    Button {
                        showAddTrackers = true
                    } label: {
                        Label("Добавить трекер или пир", systemImage: "plus.circle")
                    }

                    Button {
                        Task {
                            await store.purgeCache(id: torrentId)
                            await reloadDetail()
                        }
                    } label: {
                        Label("Очистить RAM-кэш (\(Formatters.bytes(detail.ramCacheUsedBytes)))", systemImage: "memorychip")
                    }

                    DisclosureGroup("Активные пиры (\(detail.peers.count))") {
                        if detail.peers.isEmpty {
                            Text("Нет подключённых пиров")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        } else {
                            ForEach(detail.peers) { peer in
                                HStack {
                                    VStack(alignment: .leading) {
                                        Text(peer.addr).font(.caption.monospaced())
                                        Text(peer.client).font(.caption2).foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    Text("↓ \(Formatters.bytes(peer.downloadedBytes))")
                                        .font(.caption2.monospacedDigit())
                                        .foregroundStyle(.secondary)
                                }
                            }
                        }
                    }

                    DisclosureGroup("Трекеры (\(detail.trackers.count))") {
                        ForEach(detail.trackers) { tr in
                            VStack(alignment: .leading, spacing: 2) {
                                Text(tr.url).font(.caption).lineLimit(1)
                                Text("\(tr.status) • Пиры: \(tr.peersFound) • Сиды: \(tr.seeders)")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                }

                // Maintenance actions
                Section {
                    Button {
                        UIPasteboard.general.string = detail.magnetUri
                        store.showToast("Magnet-ссылка скопирована")
                    } label: {
                        Label("Скопировать Magnet-ссылку", systemImage: "doc.on.doc")
                    }

                    Button(role: .destructive) {
                        showDeleteConfirm = true
                    } label: {
                        Label("Удалить из релея", systemImage: "trash")
                    }
                }
            }
        }
        .navigationTitle(summary.name)
        .navigationBarTitleDisplayMode(.inline)
        .task {
            while !Task.isCancelled {
                await reloadDetail()
                try? await Task.sleep(nanoseconds: 1_500_000_000)
            }
        }
        .fullScreenCover(item: $activeStreamTarget) { target in
            LiveStreamPlayerSheet(url: target.url)
                .ignoresSafeArea()
        }
        .sheet(isPresented: $showAddTrackers) {
            NavigationStack {
                Form {
                    Section("Трекеры (udp:// / http://) или пиры (IP:PORT)") {
                        TextEditor(text: $trackerInput)
                            .frame(minHeight: 140)
                            .font(.footnote.monospaced())
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                    }
                }
                .navigationTitle("Добавить трекер / пир")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Отмена") { showAddTrackers = false }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Добавить") {
                            let text = trackerInput
                            trackerInput = ""
                            showAddTrackers = false
                            Task {
                                await store.addTrackersOrPeers(id: torrentId, rawText: text)
                                await reloadDetail()
                            }
                        }
                        .disabled(trackerInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            }
        }
        .confirmationDialog("Удалить торрент из релея?", isPresented: $showDeleteConfirm, titleVisibility: .visible) {
            Button("Удалить", role: .destructive) {
                Task {
                    await store.deleteTorrent(id: torrentId, deleteFilesOnServer: false)
                    dismiss()
                }
            }
            Button("Отмена", role: .cancel) {}
        }
    }

    private func openInExternalPlayer(schemePrefix: String, fileIndex: Int) {
        guard let streamURL = store.streamURL(torrentId: torrentId, fileIndex: fileIndex),
              let encoded = streamURL.absoluteString.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
              let deepLink = URL(string: "\(schemePrefix)\(encoded)") else { return }
        UIApplication.shared.open(deepLink) { ok in
            if !ok {
                UIPasteboard.general.string = streamURL.absoluteString
                Task { @MainActor in
                    store.showToast("Плеер не установлен — прямая ссылка скопирована")
                }
            }
        }
    }

    private func reloadDetail() async {
        if let fetched = try? await store.apiClient?.getDetail(id: torrentId) {
            detail = fetched
        }
    }

    private func toggleFileSelection(fileIndex: Int) {
        guard let detail else { return }
        var selected = detail.files.filter(\.selected).map(\.index)
        if selected.contains(fileIndex) {
            selected.removeAll { $0 == fileIndex }
        } else {
            selected.append(fileIndex)
        }
        guard !selected.isEmpty else {
            store.showToast("Должен остаться хотя бы один файл")
            return
        }
        Task {
            if let updated = try? await store.apiClient?.updateTorrentSettings(
                id: torrentId,
                sequential: nil,
                selectedFiles: selected
            ) {
                self.detail = updated
            }
        }
    }
}

private struct FileTransferRow: View {
    let torrentId: String
    let file: TorrentFileInfo
    let transfer: LocalTransfer?
    let onToggleSelect: () -> Void
    let onDownloadToPhone: () -> Void
    let onStreamBuiltIn: () -> Void
    let onOpenInVLC: () -> Void
    let onOpenInInfuse: () -> Void
    let onCopyLink: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                Button(action: onToggleSelect) {
                    Image(systemName: file.selected ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(file.selected ? .blue : .secondary)
                }
                .buttonStyle(.plain)

                VStack(alignment: .leading, spacing: 2) {
                    Text(file.name)
                        .font(.subheadline)
                        .lineLimit(2)
                    Text(Formatters.bytes(file.length))
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.secondary)
                }

                Spacer()

                Button(action: onCopyLink) {
                    Image(systemName: "link")
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
            }

            HStack(spacing: 8) {
                if file.isMedia {
                    Menu {
                        Button("Встроенный плеер (AVPlayer)", systemImage: "play.rectangle.fill") {
                            onStreamBuiltIn()
                        }
                        Button("Открыть в VLC", systemImage: "play.tv") {
                            onOpenInVLC()
                        }
                        Button("Открыть в Infuse", systemImage: "film") {
                            onOpenInInfuse()
                        }
                        Button("Скопировать ссылку потока", systemImage: "doc.on.doc") {
                            onCopyLink()
                        }
                    } label: {
                        Label("Смотреть", systemImage: "play.circle.fill")
                            .font(.caption.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                    .tint(.indigo)
                    .controlSize(.small)
                }

                Spacer()

                if let transfer, transfer.state == .downloading {
                    HStack(spacing: 6) {
                        Text("\(Int(transfer.progress * 100))%")
                            .font(.caption.monospacedDigit().weight(.semibold))
                            .foregroundStyle(.green)
                        Text(Formatters.speed(transfer.speedBps))
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                } else if let transfer, transfer.state == .completed {
                    Label("В Файлах", systemImage: "checkmark.circle.fill")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.green)
                } else {
                    Button(action: onDownloadToPhone) {
                        Label("В Файлы", systemImage: "arrow.down.circle.fill")
                            .font(.caption.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                    .tint(.blue)
                    .controlSize(.small)
                    .disabled(file.length == 0)
                }
            }

            if let transfer, transfer.state == .downloading {
                ProgressView(value: transfer.progress)
                    .tint(.green)
            }
        }
        .padding(.vertical, 2)
    }
}

private struct PieceMapCanvas: View {
    let states: [UInt8]

    var body: some View {
        Canvas { ctx, size in
            let count = max(1, states.count)
            let cols = min(count, 160)
            let cellW = size.width / CGFloat(cols)
            for c in 0..<cols {
                let start = c * count / cols
                let end = max(start + 1, (c + 1) * count / cols)
                let slice = states[start..<min(end, count)]
                let color: Color
                if slice.allSatisfy({ $0 == 2 }) {
                    color = .green
                } else if slice.contains(1) {
                    color = .blue
                } else if slice.allSatisfy({ $0 == 3 }) {
                    color = .gray.opacity(0.18)
                } else {
                    color = .gray.opacity(0.35)
                }
                let rect = CGRect(x: CGFloat(c) * cellW, y: 0, width: max(1, cellW - 0.5), height: size.height)
                ctx.fill(Path(rect), with: .color(color))
            }
        }
    }
}

private struct MetricColumn: View {
    let title: String
    let value: String

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(.caption2).foregroundStyle(.secondary)
            Text(value).font(.caption.weight(.semibold).monospacedDigit())
        }
    }
}
