import SwiftUI

struct ServerSettingsView: View {
    @Environment(TorrentStore.self) private var store

    @State private var showAddServer = false
    @State private var editName = ""
    @State private var editURL = "http://192.168.1.100:8080"
    @State private var editToken = ""
    @State private var editingProfileID: UUID?

    var body: some View {
        @Bindable var bindableStore = store

        NavigationStack {
            Form {
                // Live Server Health Card
                Section("Статус Rust-сервера") {
                    if let health = store.health, store.isConnected {
                        HStack {
                            Label("Подключено (v\(health.version))", systemImage: "checkmark.circle.fill")
                                .foregroundStyle(.green)
                                .font(.subheadline.weight(.semibold))
                            Spacer()
                            Text("Аптайм \(Formatters.uptime(health.uptimeSecs))")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        LabeledContent("Узлов DHT (BEP 5)", value: "\(health.dhtNodes)")
                        LabeledContent("Активных торрентов", value: "\(health.activeTorrents)")
                        if health.freeDiskBytes > 0 {
                            LabeledContent("Свободно на диске", value: Formatters.bytes(health.freeDiskBytes))
                        }
                        LabeledContent("Папка сервера", value: health.downloadDir)
                    } else {
                        VStack(alignment: .leading, spacing: 6) {
                            Label("Сервер недоступен", systemImage: "exclamationmark.triangle.fill")
                                .foregroundStyle(.orange)
                            if let err = store.connectionError {
                                Text(err)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Button("Проверить подключение") {
                                store.connectAndStartWebSocket()
                            }
                            .font(.subheadline)
                        }
                    }
                }

                // Server Profiles
                Section("Профили серверов") {
                    ForEach(store.profiles) { profile in
                        HStack {
                            Button {
                                store.selectProfile(profile)
                            } label: {
                                HStack {
                                    Image(systemName: store.activeProfileID == profile.id ? "checkmark.circle.fill" : "circle")
                                        .foregroundStyle(store.activeProfileID == profile.id ? .blue : .secondary)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(profile.name)
                                            .font(.subheadline.weight(.medium))
                                            .foregroundStyle(.primary)
                                        Text(profile.baseURL)
                                            .font(.caption.monospaced())
                                            .foregroundStyle(.secondary)
                                    }
                                }
                            }
                            .buttonStyle(.plain)

                            Spacer()

                            Button {
                                editingProfileID = profile.id
                                editName = profile.name
                                editURL = profile.baseURL
                                editToken = KeychainService.loadToken(for: profile.id)
                                showAddServer = true
                            } label: {
                                Image(systemName: "slider.horizontal.3")
                                    .foregroundStyle(.secondary)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .onDelete { offsets in
                        for idx in offsets {
                            if store.profiles.count > 1 {
                                store.deleteProfile(store.profiles[idx])
                            }
                        }
                    }

                    Button {
                        editingProfileID = nil
                        editName = "VPS сервер"
                        editURL = "http://"
                        editToken = ""
                        showAddServer = true
                    } label: {
                        Label("Добавить сервер", systemImage: "plus.circle")
                    }
                }

                // iPhone Direct Transfer Preferences
                Section("Передача на iPhone") {
                    Toggle(isOn: $bindableStore.autoDownloadToPhone) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Авто-передача в «Файлы»")
                            Text("Как только сервер докачает торрент, iPhone сам скачает файл в общую папку")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Toggle(isOn: $bindableStore.turboParallelTransfer) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Турбо-загрузка (4 потока HTTP Range)")
                            Text("Параллельное скачивание фрагментов с сервера на максимальной скорости")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Toggle("Разрешить сотовую связь (LTE/5G)", isOn: $bindableStore.allowCellularTransfer)
                }

                // Remote Rust Engine Settings
                if let settings = store.serverSettings {
                    Section("Движок BitTorrent на сервере") {
                        Toggle("Последовательная загрузка по умолчанию", isOn: Binding(
                            get: { settings.sequentialDefault },
                            set: { val in
                                var copy = settings
                                copy.sequentialDefault = val
                                Task { await store.saveServerSettings(copy) }
                            }
                        ))

                        Toggle("Mainline DHT (BEP 5)", isOn: Binding(
                            get: { settings.dhtEnabled },
                            set: { val in
                                var copy = settings
                                copy.dhtEnabled = val
                                Task { await store.saveServerSettings(copy) }
                            }
                        ))

                        Stepper(
                            "Макс. пиров на торрент: \(settings.maxPeersPerTorrent)",
                            value: Binding(
                                get: { settings.maxPeersPerTorrent },
                                set: { val in
                                    var copy = settings
                                    copy.maxPeersPerTorrent = val
                                    Task { await store.saveServerSettings(copy) }
                                }
                            ),
                            in: 10...200,
                            step: 10
                        )
                    }
                }
            }
            .navigationTitle("Сервер")
            .refreshable {
                await store.refreshAll()
            }
            .sheet(isPresented: $showAddServer) {
                NavigationStack {
                    Form {
                        Section("Параметры подключения") {
                            TextField("Название (напр. Домашний NAS)", text: $editName)
                            TextField("URL (http://ip:8080 или https://...)", text: $editURL)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .keyboardType(.URL)
                                .font(.footnote.monospaced())
                            SecureField("Bearer API-токен (если включён)", text: $editToken)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                        }
                    }
                    .navigationTitle(editingProfileID == nil ? "Новый сервер" : "Настройка сервера")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Отмена") { showAddServer = false }
                        }
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Сохранить") {
                                let profile = ServerProfile(
                                    id: editingProfileID ?? UUID(),
                                    name: editName.isEmpty ? "Rust-сервер" : editName,
                                    baseURL: editURL.trimmingCharacters(in: .whitespacesAndNewlines)
                                )
                                store.upsertProfile(profile, token: editToken)
                                showAddServer = false
                            }
                            .disabled(editURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        }
                    }
                }
            }
        }
    }
}
