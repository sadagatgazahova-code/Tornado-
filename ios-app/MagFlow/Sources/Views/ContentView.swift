import SwiftUI

struct ContentView: View {
    @Environment(TorrentStore.self) private var store
    @Environment(\.scenePhase) private var scenePhase
    @State private var selectedTab = 0

    var body: some View {
        @Bindable var bindableStore = store

        ZStack(alignment: .bottom) {
            TabView(selection: $selectedTab) {
                DownloadsView()
                    .tabItem {
                        Label("Загрузки", systemImage: "arrow.down.circle.fill")
                    }
                    .tag(0)

                TrackerSearchView()
                    .tabItem {
                        Label("Каталог", systemImage: "film.stack.fill")
                    }
                    .tag(1)

                LocalFilesView()
                    .tabItem {
                        Label("Файлы", systemImage: "folder.fill")
                    }
                    .badge(store.sharedFiles.count)
                    .tag(2)

                ServerSettingsView()
                    .tabItem {
                        Label("Сервер", systemImage: "server.rack")
                    }
                    .tag(3)
            }

            if let toast = store.toastMessage {
                Text(toast)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(.black.opacity(0.85), in: Capsule())
                    .shadow(radius: 8, y: 4)
                    .padding(.bottom, 64)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.spring(duration: 0.25), value: store.toastMessage)
        .sheet(isPresented: $bindableStore.showAddMagnetSheet) {
            AddMagnetSheet(initialMagnet: store.pendingMagnetForSheet)
        }
        .fullScreenCover(item: $bindableStore.activeCinemaRequest) { request in
            let activeTorrentId = request.playlist.indices.contains(request.startIndex)
                ? request.playlist[request.startIndex].torrentId
                : request.playlist.first?.torrentId
            let liveTorrent = activeTorrentId.flatMap { tid in store.torrents.first(where: { $0.id == tid }) }
            CinemaPlayerView(
                request: request,
                liveTorrent: liveTorrent,
                isSwitchingQuality: store.preparingInstantWatchTitle != nil,
                loadSavedPosition: { id in store.loadPlaybackPosition(mediaId: id) },
                savePosition: { id, secs in store.savePlaybackPosition(mediaId: id, seconds: secs) },
                onSwitchQuality: { variant, secs in
                    Task { await store.switchQualityVariant(variant, resumeSeconds: secs) }
                },
                onReannounce: { tid in
                    Task { await store.reannounce(id: tid) }
                },
                onClose: { store.activeCinemaRequest = nil }
            )
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                store.checkClipboardForMagnet()
                store.refreshSharedFiles()
                Task { await store.refreshAll() }
            }
        }
    }
}
