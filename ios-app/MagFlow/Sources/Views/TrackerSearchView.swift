import SwiftUI
import UIKit

struct TrackerSearchView: View {
    @Environment(TorrentStore.self) private var store

    @State private var query = ""
    @State private var qualityFilter = "Все"
    @State private var sortMode = "Сиды"
    @State private var showJsonImportSheet = false
    @State private var showSourcesSheet = false

    private var enabledCount: Int {
        store.trackerSources.filter(\.enabled).count
    }

    private var filteredResults: [TrackerSearchResult] {
        let base: [TrackerSearchResult]
        switch qualityFilter {
        case "4K":
            base = store.searchResults.filter { $0.badges.contains("4K") || $0.title.localizedCaseInsensitiveContains("2160") }
        case "1080p":
            base = store.searchResults.filter { $0.badges.contains("1080p") || $0.title.localizedCaseInsensitiveContains("1080") }
        case "HDR":
            base = store.searchResults.filter { $0.badges.contains("HDR") || $0.badges.contains("DV") }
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

    var body: some View {
        NavigationStack {
            List {
                // Search Bar & Filters
                Section {
                    HStack(spacing: 8) {
                        Image(systemName: "magnifyingglass")
                            .foregroundStyle(.secondary)
                        TextField("Фильм, сериал или аниме...", text: $query)
                            .submitLabel(.search)
                            .onSubmit {
                                Task { await store.searchTrackers(query: query) }
                            }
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
                            Task { await store.searchTrackers(query: query) }
                        } label: {
                            Text("Найти")
                                .font(.caption.weight(.bold))
                        }
                        .buttonStyle(.borderedProminent)
                        .controlSize(.small)
                        .disabled(query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || store.isSearchingTrackers)
                    }

                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(["Все", "4K", "1080p", "HDR"], id: \.self) { tag in
                                Button {
                                    qualityFilter = tag
                                } label: {
                                    Text(tag)
                                        .font(.caption.weight(.semibold))
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 5)
                                        .background(
                                            qualityFilter == tag ? Color.blue : Color.secondary.opacity(0.14),
                                            in: Capsule()
                                        )
                                        .foregroundStyle(qualityFilter == tag ? .white : .primary)
                                }
                                .buttonStyle(.plain)
                            }

                            Divider().frame(height: 18)

                            ForEach(["Сиды", "Размер ↓", "Размер ↑"], id: \.self) { mode in
                                Button {
                                    sortMode = mode
                                } label: {
                                    Text(mode)
                                        .font(.caption.weight(.semibold))
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 5)
                                        .background(
                                            sortMode == mode ? Color.indigo : Color.secondary.opacity(0.14),
                                            in: Capsule()
                                        )
                                        .foregroundStyle(sortMode == mode ? .white : .primary)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(.vertical, 2)
                    }
                }

                // Per-Tracker Statuses
                if !store.searchSourceStatuses.isEmpty {
                    Section {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(store.searchSourceStatuses) { st in
                                    let isErr = st.error != nil
                                    Text(isErr ? "\(st.sourceName): ошибка" : "\(st.sourceName): \(st.count)")
                                        .font(.caption2.weight(.semibold))
                                        .padding(.horizontal, 8)
                                        .padding(.vertical, 4)
                                        .background(
                                            isErr ? Color.red.opacity(0.15) : Color.blue.opacity(0.12),
                                            in: Capsule()
                                        )
                                        .foregroundStyle(isErr ? .red : .blue)
                                }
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
                        VStack(spacing: 12) {
                            Image(systemName: "film.stack")
                                .font(.system(size: 38))
                                .foregroundStyle(.blue)
                            Text(store.lastSearchQuery.isEmpty ? "RuTracker, Rutor, NNM-Club и свои JSON" : "Ничего не найдено")
                                .font(.headline)
                                .multilineTextAlignment(.center)
                            Text("Введи название фильма или вставь готовый JSON трекеров (JacRed, Jackett, Prowlarr, RuTracker/Rutor) — и сразу смотри кино без скачивания на сервер.")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .multilineTextAlignment(.center)
                            HStack(spacing: 10) {
                                Button {
                                    showJsonImportSheet = true
                                } label: {
                                    Label("Вставить JSON", systemImage: "curlybraces")
                                }
                                .buttonStyle(.borderedProminent)

                                Button {
                                    showSourcesSheet = true
                                } label: {
                                    Text("Трекеры (\(enabledCount))")
                                }
                                .buttonStyle(.bordered)
                            }
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 18)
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
            Text(item.title)
                .font(.subheadline.weight(.semibold))
                .lineLimit(3)

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    Text(item.trackerName)
                        .font(.caption2.weight(.bold))
                        .padding(.horizontal, 7)
                        .padding(.vertical, 3)
                        .background(Color.blue.opacity(0.15), in: RoundedRectangle(cornerRadius: 6))
                        .foregroundStyle(.blue)

                    ForEach(item.badges, id: \.self) { badge in
                        let col: Color = (badge == "4K" || badge == "DV" || badge == "HDR")
                            ? .orange
                            : (badge == "1080p" || badge == "HEVC" ? .purple : .secondary)
                        Text(badge)
                            .font(.caption2.weight(.semibold))
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(col.opacity(0.15), in: RoundedRectangle(cornerRadius: 6))
                            .foregroundStyle(col)
                    }
                }
            }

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
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)

                Button(action: onAddOnly) {
                    Label("В релей", systemImage: "arrow.down.circle")
                        .font(.caption.weight(.semibold))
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
                        .frame(minHeight: 170)
                        .font(.caption.monospaced())
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()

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
                        .disabled(rawInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            }
        }
    }

    private func applyInput() {
        let trimmed = rawInput.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.hasPrefix("http://") || trimmed.hasPrefix("https://") {
            isLoadingURL = true
            Task {
                let err = await store.importTrackersFromURL(trimmed, replaceExisting: replaceExisting)
                isLoadingURL = false
                if let err {
                    errorMessage = err
                } else {
                    dismiss()
                }
            }
        } else {
            if let err = store.importTrackersFromJSON(trimmed, replaceExisting: replaceExisting) {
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
