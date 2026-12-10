import SwiftUI
import UIKit

private let sampleMovieQueries = ["Интерстеллар", "Дюна", "Матрица", "Оппенгеймер"]

struct TrackerSearchView: View {
    @Environment(TorrentStore.self) private var store

    @State private var query = ""
    @State private var qualityFilter = "Все"
    @State private var sortMode = "Сиды"
    @State private var showJsonImportSheet = false
    @State private var showSourcesSheet = false
    @State private var showErrorsAlert = false

    private var enabledCount: Int {
        store.trackerSources.filter(\.enabled).count
    }

    private var failedStatuses: [TrackerSourceStatus] {
        store.searchSourceStatuses.filter { $0.error != nil }
    }

    private var okStatuses: [TrackerSourceStatus] {
        store.searchSourceStatuses.filter { $0.error == nil && $0.count > 0 }
    }

    private var filteredResults: [TrackerSearchResult] {
        let base: [TrackerSearchResult]
        switch qualityFilter {
        case "4K":
            base = store.searchResults.filter { $0.badges.contains("4K") || $0.badges.contains("8K") || $0.title.localizedCaseInsensitiveContains("2160") }
        case "1440p":
            base = store.searchResults.filter { $0.badges.contains("1440p") || $0.title.localizedCaseInsensitiveContains("1440") }
        case "1080p":
            base = store.searchResults.filter { $0.badges.contains("1080p") || $0.title.localizedCaseInsensitiveContains("1080") }
        case "720p":
            base = store.searchResults.filter { $0.badges.contains("720p") || $0.title.localizedCaseInsensitiveContains("720") }
        case "480p":
            base = store.searchResults.filter { $0.badges.contains("480p") || $0.badges.contains("360p") || $0.title.localizedCaseInsensitiveContains("480") || $0.title.localizedCaseInsensitiveContains("DVDRip") }
        case "HDR":
            base = store.searchResults.filter { $0.badges.contains("HDR") || $0.badges.contains("DV") }
        case "HEVC":
            base = store.searchResults.filter { $0.badges.contains("HEVC") || $0.badges.contains("AV1") || $0.title.localizedCaseInsensitiveContains("HEVC") || $0.title.localizedCaseInsensitiveContains("x265") }
        default:
            base = store.searchResults
        }

        switch sortMode {
        case "Размер ↓":
            return base.sorted { $0.sizeBytes > $1.sizeBytes }
        case "Размер ↑":
            return base.sorted { ($0.sizeBytes == 0 ? UInt64.max : $0.sizeBytes) < ($1.sizeBytes == 0 ? UInt64.max : $1.sizeBytes) }
        default:
            return base.sorted { $0.seeders > $1.seeders }
        }
    }

    private func triggerSearch(_ text: String) {
        let clean = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        query = clean
        Task { await store.searchTrackers(query: clean) }
    }

    var body: some View {
        NavigationStack {
            List {
                // Search Bar & Single-Row Quality + Sort Controls
                Section {
                    HStack(spacing: 8) {
                        Image(systemName: "magnifyingglass")
                            .foregroundStyle(.secondary)
                        TextField("Фильм, сериал или аниме...", text: $query)
                            .submitLabel(.search)
                            .onSubmit { triggerSearch(query) }
                        if !query.isEmpty {
                            Button {
                                query = ""
                            } label: {
                                Image(systemName: "xmark.circle.fill")
                                    .foregroundStyle(.secondary)
                            }
                            .buttonStyle(.plain)
                        }
                        Button {
                            triggerSearch(query)
                        } label: {
                            Text("Найти")
                                .font(.caption.weight(.bold))
                                .lineLimit(1)
                        }
                        .buttonStyle(.borderedProminent)
                        .controlSize(.small)
                        .disabled(query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || store.isSearchingTrackers)
                    }

                    HStack(spacing: 8) {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(["Все", "4K", "1440p", "1080p", "720p", "480p", "HDR", "HEVC"], id: \.self) { tag in
                                    Button {
                                        qualityFilter = tag
                                    } label: {
                                        Text(tag)
                                            .font(.caption.weight(.semibold))
                                            .lineLimit(1)
                                            .padding(.horizontal, 10)
                                            .padding(.vertical, 6)
                                            .background(
                                                qualityFilter == tag ? Color.blue : Color.secondary.opacity(0.14),
                                                in: RoundedRectangle(cornerRadius: 9)
                                            )
                                            .foregroundStyle(qualityFilter == tag ? .white : .primary)
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }

                        Menu {
                            ForEach(["Сиды", "Размер ↓", "Размер ↑"], id: \.self) { mode in
                                Button {
                                    sortMode = mode
                                } label: {
                                    if sortMode == mode {
                                        Label(mode, systemImage: "checkmark")
                                    } else {
                                        Text(mode)
                                    }
                                }
                            }
                        } label: {
                            HStack(spacing: 3) {
                                Text(sortMode)
                                    .font(.caption.weight(.semibold))
                                    .lineLimit(1)
                                Image(systemName: "chevron.down")
                                    .font(.caption2.weight(.semibold))
                            }
                            .padding(.horizontal, 9)
                            .padding(.vertical, 6)
                            .background(Color.secondary.opacity(0.16), in: RoundedRectangle(cornerRadius: 9))
                            .foregroundStyle(.primary)
                        }
                    }
                    .padding(.vertical, 2)
                }

                // Quiet Compact Summary (no red error pill wall)
                if !store.searchSourceStatuses.isEmpty && !store.isSearchingTrackers {
                    Section {
                        HStack(spacing: 8) {
                            let names = okStatuses.map(\.sourceName).joined(separator: ", ")
                            Text(names.isEmpty ? "Найдено \(filteredResults.count)" : "Найдено \(filteredResults.count) • \(names)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                            Spacer()
                            if !failedStatuses.isEmpty {
                                Button {
                                    showErrorsAlert = true
                                } label: {
                                    Label("\(failedStatuses.count) недост.", systemImage: "info.circle")
                                        .font(.caption2.weight(.medium))
                                        .foregroundStyle(.orange)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }

                // Instant Cinema Preparing Banner
                if let prep = store.preparingInstantWatchTitle {
                    Section {
                        HStack(spacing: 12) {
                            ProgressView()
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Запускаем кинотеатр...")
                                    .font(.subheadline.weight(.bold))
                                Text(prep)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                            }
                        }
                        .padding(.vertical, 4)
                    }
                }

                if store.isSearchingTrackers {
                    Section {
                        HStack {
                            Spacer()
                            VStack(spacing: 10) {
                                ProgressView()
                                Text("Ищем по трекерам (\(enabledCount))...")
                                    .font(.subheadline)
                                    .foregroundStyle(.secondary)
                            }
                            .padding(.vertical, 28)
                            Spacer()
                        }
                    }
                } else if filteredResults.isEmpty {
                    Section {
                        VStack(spacing: 14) {
                            Image(systemName: "film.stack")
                                .font(.system(size: 36))
                                .foregroundStyle(.blue)

                            Text(store.lastSearchQuery.isEmpty ? "Поиск кино по трекерам" : "Ничего не найдено по «\(store.lastSearchQuery)»")
                                .font(.headline)
                                .multilineTextAlignment(.center)

                            Text("RuTracker, Rutor, NNM-Club, Kinozal и свои JSON — запускайте видео сразу в плеере без скачивания на сервер.")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .multilineTextAlignment(.center)

                            // 2x2 Quick Sample Searches
                            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 8) {
                                ForEach(sampleMovieQueries, id: \.self) { sample in
                                    Button {
                                        triggerSearch(sample)
                                    } label: {
                                        Label(sample, systemImage: "magnifyingglass")
                                            .font(.caption.weight(.medium))
                                            .lineLimit(1)
                                            .frame(maxWidth: .infinity)
                                            .padding(.vertical, 7)
                                            .background(Color.secondary.opacity(0.14), in: RoundedRectangle(cornerRadius: 9))
                                    }
                                    .buttonStyle(.plain)
                                }
                            }

                            HStack(spacing: 10) {
                                Button {
                                    showJsonImportSheet = true
                                } label: {
                                    Label("Вставить JSON", systemImage: "curlybraces")
                                        .font(.subheadline.weight(.semibold))
                                        .lineLimit(1)
                                        .frame(maxWidth: .infinity)
                                }
                                .buttonStyle(.borderedProminent)

                                Button {
                                    showSourcesSheet = true
                                } label: {
                                    Text("Трекеры (\(enabledCount))")
                                        .font(.subheadline.weight(.semibold))
                                        .lineLimit(1)
                                        .frame(maxWidth: .infinity)
                                }
                                .buttonStyle(.bordered)
                            }
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                    }
                } else {
                    Section("Результаты (\(filteredResults.count))") {
                        ForEach(filteredResults) { item in
                            TrackerResultRow(
                                item: item,
                                onWatchNow: {
                                    Task { await store.instantWatchFromTracker(item) }
                                },
                                onAddOnly: {
                                    Task {
                                        try? await store.addMagnet(uri: item.magnetUri, sequential: true, autoPullToPhone: false)
                                    }
                                }
                            )
                        }
                    }
                }
            }
            .navigationTitle("Кино и Трекеры")
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    HStack(spacing: 10) {
                        Button {
                            showJsonImportSheet = true
                        } label: {
                            Label("JSON", systemImage: "curlybraces")
                                .font(.caption.weight(.bold))
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)

                        Button {
                            showSourcesSheet = true
                        } label: {
                            Image(systemName: "slider.horizontal.3")
                        }
                    }
                }
            }
            .alert("Недоступные трекеры", isPresented: $showErrorsAlert) {
                Button("Настроить") { showSourcesSheet = true }
                Button("Закрыть", role: .cancel) {}
            } message: {
                Text(failedStatuses.map { "\($0.sourceName): \($0.error ?? "ошибка")" }.joined(separator: "\n"))
            }
            .sheet(isPresented: $showJsonImportSheet) {
                JsonTrackerImportSheet()
            }
            .sheet(isPresented: $showSourcesSheet) {
                ManageTrackerSourcesSheet()
            }
        }
    }
}

private struct TrackerResultRow: View {
    let item: TrackerSearchResult
    let onWatchNow: () -> Void
    let onAddOnly: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    Text(item.trackerName)
                        .font(.caption2.weight(.bold))
                        .lineLimit(1)
                        .padding(.horizontal, 7)
                        .padding(.vertical, 3)
                        .background(Color.blue.opacity(0.15), in: RoundedRectangle(cornerRadius: 6))
                        .foregroundStyle(.blue)

                    ForEach(item.badges.prefix(4), id: \.self) { badge in
                        let col: Color = (badge == "4K" || badge == "DV" || badge == "HDR")
                            ? .orange
                            : (badge == "1080p" || badge == "HEVC" ? .purple : .secondary)
                        Text(badge)
                            .font(.caption2.weight(.semibold))
                            .lineLimit(1)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(col.opacity(0.15), in: RoundedRectangle(cornerRadius: 6))
                            .foregroundStyle(col)
                    }
                }
            }

            Text(item.title)
                .font(.subheadline.weight(.semibold))
                .lineLimit(3)

            HStack {
                Text(item.formattedSize)
                    .font(.caption.monospacedDigit().weight(.semibold))
                Spacer()
                HStack(spacing: 10) {
                    Label("\(item.seeders)", systemImage: "arrow.up")
                        .font(.caption.monospacedDigit().weight(.bold))
                        .foregroundStyle(.green)
                    if item.leechers > 0 {
                        Text("Пиры: \(item.leechers)")
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                }
            }

            HStack(spacing: 8) {
                Button(action: onWatchNow) {
                    Label("Смотреть", systemImage: "play.fill")
                        .font(.caption.weight(.semibold))
                        .lineLimit(1)
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)

                Button(action: onAddOnly) {
                    Label("В релей", systemImage: "arrow.down.circle")
                        .font(.caption.weight(.semibold))
                        .lineLimit(1)
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }
        }
        .padding(.vertical, 4)
    }
}

private struct JsonTrackerImportSheet: View {
    @Environment(TorrentStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    @State private var rawInput = ""
    @State private var replaceExisting = false
    @State private var errorMessage: String?
    @State private var isLoadingURL = false

    private var trimmedInput: String {
        rawInput.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var isRemoteURL: Bool {
        trimmedInput.hasPrefix("http://") || trimmedInput.hasPrefix("https://")
    }

    private var liveParsedPreview: [TrackerSource]? {
        guard !trimmedInput.isEmpty, !isRemoteURL else { return nil }
        return try? TrackerJsonParser.parseFlexibleJSON(trimmedInput)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("Готовые шаблоны (нажми чтобы подставить)") {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(TrackerPresets.templates) { tpl in
                                Button(tpl.title) {
                                    rawInput = tpl.json
                                    errorMessage = nil
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            }
                        }
                        .padding(.vertical, 2)
                    }
                }

                Section("JSON трекеров или ссылка https://.../trackers.json") {
                    TextEditor(text: $rawInput)
                        .frame(minHeight: 165)
                        .font(.caption.monospaced())
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()

                    if isRemoteURL {
                        Label("Будет загружен удалённый JSON по ссылке", systemImage: "checkmark.circle.fill")
                            .font(.caption)
                            .foregroundStyle(.blue)
                    } else if let preview = liveParsedPreview, !preview.isEmpty {
                        let names = preview.prefix(3).map(\.name).joined(separator: ", ")
                        Label("Распознано трекеров: \(preview.count) (\(names))", systemImage: "checkmark.circle.fill")
                            .font(.caption)
                            .foregroundStyle(.green)
                    }

                    HStack {
                        Button {
                            if let clip = UIPasteboard.general.string {
                                rawInput = clip
                                errorMessage = nil
                            }
                        } label: {
                            Label("Вставить", systemImage: "doc.on.clipboard")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)

                        Button("Текущий JSON") {
                            rawInput = TrackerPresets.exportJSON(store.trackerSources)
                            errorMessage = nil
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }
                }

                Section {
                    Toggle("Заменить текущий список", isOn: $replaceExisting)
                }

                if let err = errorMessage {
                    Section {
                        Text(err)
                            .font(.caption)
                            .foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("Вставить JSON")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Закрыть") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if isLoadingURL {
                        ProgressView()
                    } else {
                        Button("Применить") {
                            applyInput()
                        }
                        .disabled(trimmedInput.isEmpty)
                    }
                }
            }
        }
    }

    private func applyInput() {
        if isRemoteURL {
            isLoadingURL = true
            Task {
                let err = await store.importTrackersFromURL(trimmedInput, replaceExisting: replaceExisting)
                isLoadingURL = false
                if let err {
                    errorMessage = err
                } else {
                    dismiss()
                }
            }
        } else {
            if let err = store.importTrackersFromJSON(trimmedInput, replaceExisting: replaceExisting) {
                errorMessage = err
            } else {
                dismiss()
            }
        }
    }
}

private struct ManageTrackerSourcesSheet: View {
    @Environment(TorrentStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                ForEach(store.trackerSources) { src in
                    HStack {
                        VStack(alignment: .leading, spacing: 3) {
                            HStack(spacing: 6) {
                                Text(src.name).font(.subheadline.weight(.semibold))
                                Text(src.badge)
                                    .font(.caption2.weight(.bold))
                                    .padding(.horizontal, 5)
                                    .padding(.vertical, 1)
                                    .background(.blue.opacity(0.14), in: RoundedRectangle(cornerRadius: 4))
                                    .foregroundStyle(.blue)
                            }
                            Text("\(src.kind.displayName) • \(src.url)")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                        Spacer()
                        Toggle("", isOn: Binding(
                            get: { src.enabled },
                            set: { store.toggleTrackerSource(id: src.id, enabled: $0) }
                        ))
                        .labelsHidden()
                    }
                }
                .onDelete { offsets in
                    for idx in offsets {
                        let id = store.trackerSources[idx].id
                        store.deleteTrackerSource(id: id)
                    }
                }
            }
            .navigationTitle("Трекеры (\(store.trackerSources.count))")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Готово") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Button("Скопировать весь JSON", systemImage: "doc.on.doc") {
                            UIPasteboard.general.string = TrackerPresets.exportJSON(store.trackerSources)
                            store.showToast("JSON трекеров скопирован")
                        }
                        Button("Сбросить по умолчанию", systemImage: "arrow.counterclockwise") {
                            store.resetDefaultTrackers()
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                }
            }
        }
    }
}
