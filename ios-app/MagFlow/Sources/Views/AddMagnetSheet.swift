import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct AddMagnetSheet: View {
    @Environment(TorrentStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    @State private var magnetURI: String
    @State private var sequential: Bool = true
    @State private var autoPullToPhone: Bool = false
    @State private var showFileImporter = false
    @State private var isSubmitting = false
    @State private var errorMessage: String?

    init(initialMagnet: String = "") {
        _magnetURI = State(initialValue: initialMagnet)
    }

    private var parsedPreviewName: String? {
        guard let comps = URLComponents(string: magnetURI.trimmingCharacters(in: .whitespacesAndNewlines)),
              let dn = comps.queryItems?.first(where: { $0.name.lowercased() == "dn" })?.value,
              !dn.isEmpty else { return nil }
        return dn.replacingOccurrences(of: "+", with: " ")
    }

    private var isValidMagnet: Bool {
        magnetURI.trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
            .hasPrefix("magnet:?xt=urn:btih:")
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("magnet:?xt=urn:btih:...", text: $magnetURI, axis: .vertical)
                        .lineLimit(3...6)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .font(.footnote.monospaced())

                    HStack {
                        Button {
                            if let clip = UIPasteboard.general.string {
                                magnetURI = clip.trimmingCharacters(in: .whitespacesAndNewlines)
                            }
                        } label: {
                            Label("Вставить из буфера", systemImage: "doc.on.clipboard")
                        }
                        Spacer()
                        Button {
                            showFileImporter = true
                        } label: {
                            Label("Файл .torrent", systemImage: "doc.badge.plus")
                        }
                    }
                    .font(.subheadline)
                } header: {
                    Text("Magnet-ссылка или .torrent")
                } footer: {
                    if let name = parsedPreviewName {
                        Label("Имя: \(name)", systemImage: "checkmark.seal.fill")
                            .foregroundStyle(.green)
                    } else {
                        Text("Режим Zero-Disk: сервер получает только метаданные в RAM (0 Б на диске) и сразу отдаёт файлы или видеопоток напрямую на iPhone.")
                    }
                }

                Section("Параметры релея") {
                    Toggle(isOn: $autoPullToPhone) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Сразу скачать в «Файлы» iPhone")
                            Text("Автоматически начать прямую загрузку после получения метаданных")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Toggle(isOn: $sequential) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Последовательный режим")
                            Text("Оптимально для онлайн-просмотра видео и быстрой перемотки")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                }

                if let errorMessage {
                    Section {
                        Text(errorMessage)
                            .font(.footnote)
                            .foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("Новая загрузка")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Отмена") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button {
                        submitMagnet()
                    } label: {
                        if isSubmitting {
                            ProgressView()
                        } else {
                            Text("Скачать").fontWeight(.semibold)
                        }
                    }
                    .disabled(!isValidMagnet || isSubmitting)
                }
            }
            .fileImporter(
                isPresented: $showFileImporter,
                allowedContentTypes: [UTType(filenameExtension: "torrent") ?? .data],
                allowsMultipleSelection: false
            ) { result in
                if case .success(let urls) = result, let url = urls.first {
                    submitTorrentFile(url)
                }
            }
        }
    }

    private func submitMagnet() {
        isSubmitting = true
        errorMessage = nil
        Task {
            do {
                try await store.addMagnet(
                    uri: magnetURI.trimmingCharacters(in: .whitespacesAndNewlines),
                    sequential: sequential,
                    autoPullToPhone: autoPullToPhone
                )
                dismiss()
            } catch {
                errorMessage = error.localizedDescription
            }
            isSubmitting = false
        }
    }

    private func submitTorrentFile(_ url: URL) {
        isSubmitting = true
        errorMessage = nil
        Task {
            do {
                try await store.addTorrentFile(
                    url: url,
                    sequential: sequential,
                    autoPullToPhone: autoPullToPhone
                )
                dismiss()
            } catch {
                errorMessage = error.localizedDescription
            }
            isSubmitting = false
        }
    }
}
