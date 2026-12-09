import SwiftUI
import UIKit

struct TorrentDetailView: View {
    @Environment(TorrentStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    let torrentId: String
    let initialSummary: TorrentSummary

    @State private var detail: TorrentDetail?
    @State private var showDeleteConfirm = false

    private var summary: TorrentSummary {
        store.torrents.first(where: { $0.id == torrentId }) ?? initialSummary
    }

    var body: some View {
        List {
            // Top Status & Progress Card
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
                        Text("\(Int(summary.progress * 100))%")
                            .font(.headline.monospacedDigit())
                    }

                    ProgressView(value: summary.progress)
                        .tint(summary.isReadyForPhone ? .green : .blue)

                    HStack(spacing: 16) {
                        MetricColumn(title: "Скачано", value: Formatters.bytes(summary.downloadedBytes))
                        MetricColumn(title: "Размер", value: Formatters.bytes(summary.totalBytes))
                        MetricColumn(title: "Скорость", value: Formatters.speed(summary.downloadBps))
                        MetricColumn(title: "Осталось", value: Formatters.eta(summary.etaSecs))
                    }
                }
                .padding(.vertical, 4)

                // Quick action buttons
                HStack(spacing: 10) {
                    Button {
                        Task {
                            await store.togglePause(torrent: summary)
                            await reloadDetail()
                        }
                    } label: {
                        Label(
                            summary.status == .paused ? "Продолжить" : "Пауза",
                            systemImage: summary.status == .paused ? "play.fill" : "pause.fill"
                        )
                        .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)

                    Button {
                        store.downloadArchiveToPhone(torrentId: torrentId, torrentName: summary.name)
                    } label: {
                        Label("Всё (.zip)", systemImage: "arrow.down.to.line")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.green)
                    .disabled(detail?.files.contains(where: { $0.readyForIphone }) != true)
                }
            }

            // Piece Map Visualization
            if let detail, !detail.pieceStates.isEmpty {
                Section("Карта частей (\(detail.verifiedPieces)/\(detail.pieceCount))") {
                    PieceMapCanvas(states: detail.pieceStates)
                        .frame(height: 28)
                        .clipShape(RoundedRectangle(cornerRadius: 6))
                }
            }

            // Files List with selective download & direct transfer to iPhone Files
            if let detail, !detail.files.isEmpty {
                Section("Файлы (\(detail.files.count))") {
                    ForEach(detail.files) { file in
                        FileTransferRow(
                            torrentId: torrentId,
                            file: file,
                            transfer: store.transfers["\(torrentId):\(file.index)"],
                            onToggleSelect: { toggleFileSelection(fileIndex: file.index) },
                            onDownloadToPhone: { store.downloadFileToPhone(torrentId: torrentId, file: file) }
                        )
                    }
                }
            }

            // Peers & Trackers Info
            if let detail {
                Section("Сеть (DHT / Трекеры / Пиры)") {
                    Toggle("Последовательная загрузка", isOn: Binding(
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

                    Button {
                        Task {
                            try? await store.apiClient?.recheck(id: torrentId)
                            store.showToast("Запущена проверка хэша")
                            await reloadDetail()
                        }
                    } label: {
                        Label("Перепроверить SHA-1 хэш", systemImage: "checkmark.shield")
                    }

                    Button(role: .destructive) {
                        showDeleteConfirm = true
                    } label: {
                        Label("Удалить с сервера", systemImage: "trash")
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
        .confirmationDialog("Удалить торрент?", isPresented: $showDeleteConfirm, titleVisibility: .visible) {
            Button("Удалить и стереть файлы на сервере", role: .destructive) {
                Task {
                    await store.deleteTorrent(id: torrentId, deleteFilesOnServer: true)
                    dismiss()
                }
            }
            Button("Удалить только из списка") {
                Task {
                    await store.deleteTorrent(id: torrentId, deleteFilesOnServer: false)
                    dismiss()
                }
            }
            Button("Отмена", role: .cancel) {}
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

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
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
                    Text("\(Formatters.bytes(file.length)) • \(Int(file.progress * 100))% на сервере")
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.secondary)
                }

                Spacer()

                if let transfer, transfer.state == .downloading {
                    VStack(alignment: .trailing, spacing: 2) {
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
                    .disabled(!file.readyForIphone)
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
