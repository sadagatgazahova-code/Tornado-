import SwiftUI

struct DownloadsView: View {
    @Environment(TorrentStore.self) private var store
    @State private var searchText = ""
    @State private var filter: FilterOption = .all

    enum FilterOption: String, CaseIterable, Identifiable {
        case all = "Все"
        case active = "Активные"
        case ready = "Готовые"
        var id: String { rawValue }
    }

    private var filteredTorrents: [TorrentSummary] {
        store.torrents.filter { t in
            let matchesSearch = searchText.isEmpty || t.name.localizedCaseInsensitiveContains(searchText)
            let matchesFilter: Bool = switch filter {
            case .all: true
            case .active: t.status == .downloading || t.status == .fetchingMetadata || t.status == .checking
            case .ready: t.isReadyForPhone
            }
            return matchesSearch && matchesFilter
        }
    }

    var body: some View {
        NavigationStack {
            List {
                // Clipboard auto-detect quick-add banner
                if let clipMagnet = store.detectedClipboardMagnet {
                    Section {
                        HStack(spacing: 12) {
                            Image(systemName: "link.badge.plus")
                                .font(.title2)
                                .foregroundStyle(.blue)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Найдена Magnet-ссылка в буфере")
                                    .font(.subheadline.weight(.semibold))
                                Text(clipMagnet)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                            }
                            Spacer()
                            Button("Вставить") {
                                store.pendingMagnetForSheet = clipMagnet
                                store.showAddMagnetSheet = true
                            }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.small)
                        }
                        .padding(.vertical, 4)
                    }
                }

                // Live Server & Active iPhone Transfer summary strip
                Section {
                    HStack(spacing: 16) {
                        HStack(spacing: 6) {
                            Circle()
                                .fill(store.isConnected ? Color.green : Color.orange)
                                .frame(width: 8, height: 8)
                            Text(store.isConnected ? (store.activeProfile?.name ?? "Подключено") : "Нет связи с сервером")
                                .font(.caption.weight(.medium))
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        Label(Formatters.speed(store.totalServerDownloadBps), systemImage: "arrow.down")
                            .font(.caption.monospacedDigit().weight(.semibold))
                            .foregroundStyle(.blue)
                        Label(Formatters.speed(store.totalServerUploadBps), systemImage: "arrow.up")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                }

                // Active iPhone direct transfers
                if !store.activePhoneTransfers.isEmpty {
                    Section("Передача напрямую на iPhone (в Файлы)") {
                        ForEach(store.activePhoneTransfers) { transfer in
                            VStack(alignment: .leading, spacing: 6) {
                                HStack {
                                    Text(transfer.fileName)
                                        .font(.subheadline.weight(.medium))
                                        .lineLimit(1)
                                    Spacer()
                                    Button(role: .destructive) {
                                        store.cancelPhoneTransfer(id: transfer.id)
                                    } label: {
                                        Image(systemName: "xmark.circle.fill")
                                            .foregroundStyle(.secondary)
                                    }
                                    .buttonStyle(.plain)
                                }
                                ProgressView(value: transfer.progress)
                                    .tint(.green)
                                HStack {
                                    Text("\(Formatters.bytes(transfer.receivedBytes)) / \(Formatters.bytes(transfer.totalBytes))")
                                    Spacer()
                                    Text(Formatters.speed(transfer.speedBps))
                                        .fontWeight(.semibold)
                                        .foregroundStyle(.green)
                                }
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(.secondary)
                            }
                            .padding(.vertical, 2)
                        }
                    }
                }

                // Filter segmented control + Torrents
                Section {
                    Picker("Фильтр", selection: $filter) {
                        ForEach(FilterOption.allCases) { opt in
                            Text(opt.rawValue).tag(opt)
                        }
                    }
                    .pickerStyle(.segmented)
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets(top: 0, leading: 0, bottom: 4, trailing: 0))

                    if filteredTorrents.isEmpty {
                        ContentUnavailableView(
                            store.torrents.isEmpty ? "Нет загрузок" : "Ничего не найдено",
                            systemImage: "arrow.down.doc",
                            description: Text("Нажмите «+», чтобы вставить Magnet-ссылку — сервер быстро скачает файлы и передаст их в «Файлы» на iPhone.")
                        )
                        .listRowBackground(Color.clear)
                    } else {
                        ForEach(filteredTorrents) { torrent in
                            NavigationLink(destination: TorrentDetailView(torrentId: torrent.id, initialSummary: torrent)) {
                                TorrentRowCard(torrent: torrent)
                            }
                            .swipeActions(edge: .leading, allowsFullSwipe: true) {
                                Button {
                                    Task { await store.togglePause(torrent: torrent) }
                                } label: {
                                    Label(
                                        torrent.status == .paused ? "Возобновить" : "Пауза",
                                        systemImage: torrent.status == .paused ? "play.fill" : "pause.fill"
                                    )
                                }
                                .tint(torrent.status == .paused ? .green : .orange)
                            }
                            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                Button(role: .destructive) {
                                    Task { await store.deleteTorrent(id: torrent.id, deleteFilesOnServer: true) }
                                } label: {
                                    Label("Удалить", systemImage: "trash")
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle("Загрузки")
            .searchable(text: $searchText, prompt: "Поиск торрентов")
            .refreshable {
                await store.refreshAll()
            }
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        store.pendingMagnetForSheet = ""
                        store.showAddMagnetSheet = true
                    } label: {
                        Image(systemName: "plus.circle.fill")
                            .font(.title3)
                    }
                    .accessibilityLabel("Добавить Magnet или торрент")
                }
            }
        }
    }
}

private struct TorrentRowCard: View {
    @Environment(TorrentStore.self) private var store
    let torrent: TorrentSummary

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(torrent.name)
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(2)
                    Text(torrent.status.titleRu)
                        .font(.caption)
                        .foregroundStyle(statusColor)
                }
                Spacer()
                if torrent.isReadyForPhone {
                    Button {
                        Task { await store.pullTorrentToPhone(torrentId: torrent.id) }
                    } label: {
                        Label("На iPhone", systemImage: "iphone.and.arrow.forward")
                            .font(.caption.weight(.semibold))
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.green)
                    .controlSize(.mini)
                }
            }

            ProgressView(value: torrent.progress)
                .tint(statusColor)

            HStack(spacing: 12) {
                Text("\(Int(torrent.progress * 100))%")
                    .fontWeight(.semibold)
                if torrent.totalBytes > 0 {
                    Text("\(Formatters.bytes(torrent.downloadedBytes)) / \(Formatters.bytes(torrent.totalBytes))")
                }
                Spacer()
                if torrent.downloadBps > 0 {
                    Text(Formatters.speed(torrent.downloadBps))
                        .foregroundStyle(.blue)
                        .fontWeight(.medium)
                    Text("• \(Formatters.eta(torrent.etaSecs))")
                } else {
                    Text("Пиры: \(torrent.activePeers)")
                }
            }
            .font(.caption2.monospacedDigit())
            .foregroundStyle(.secondary)
        }
        .padding(.vertical, 4)
    }

    private var statusColor: Color {
        switch torrent.status {
        case .seeding: return .green
        case .downloading: return .blue
        case .fetchingMetadata, .checking: return .indigo
        case .paused: return .orange
        case .error: return .red
        }
    }
}
