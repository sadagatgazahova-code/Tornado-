import AVFoundation
import AVKit
import SwiftUI
import UIKit

private let ytRed = Color(red: 1.0, green: 0.0, blue: 0.2)

// MARK: - Native AVPlayerLayer Surface

private final class PlayerLayerHostView: UIView {
    override static var layerClass: AnyClass { AVPlayerLayer.self }

    var playerLayer: AVPlayerLayer {
        layer as! AVPlayerLayer
    }
}

private struct CinemaVideoSurface: UIViewRepresentable {
    let player: AVPlayer
    let videoGravity: AVLayerVideoGravity

    func makeUIView(context: Context) -> PlayerLayerHostView {
        let view = PlayerLayerHostView()
        view.backgroundColor = .black
        view.playerLayer.player = player
        view.playerLayer.videoGravity = videoGravity
        return view
    }

    func updateUIView(_ uiView: PlayerLayerHostView, context: Context) {
        uiView.playerLayer.player = player
        uiView.playerLayer.videoGravity = videoGravity
    }
}

private struct AirPlayRouteButton: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let picker = AVRoutePickerView()
        picker.tintColor = .white
        picker.activeTintColor = UIColor(red: 1.0, green: 0.0, blue: 0.2, alpha: 1)
        picker.prioritizesVideoDevices = true
        return picker
    }

    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {}
}

private enum SettingsSheetPage: Hashable {
    case main
    case quality
    case speed
    case tracks
    case sleepTimer
}

// MARK: - YouTube-Grade Cinema Video Player View

struct CinemaPlayerView: View {
    let request: CinemaPlaybackRequest
    let liveTorrent: TorrentSummary?
    let isSwitchingQuality: Bool
    let loadSavedPosition: (String) -> Double
    let savePosition: (String, Double) -> Void
    let onSwitchQuality: (CinemaQualityVariant, Double) -> Void
    let onReannounce: (String) -> Void
    let onClose: () -> Void

    @State private var currentIndex: Int
    @State private var player = AVPlayer()
    @State private var isPlaying = true
    @State private var isBuffering = true
    @State private var bufferingSeconds = 0
    @State private var errorText: String?

    @State private var currentTime: Double = 0
    @State private var bufferedTime: Double = 0
    @State private var duration: Double = 0
    @State private var isScrubbing = false
    @State private var scrubTime: Double = 0

    @State private var controlsVisible = true
    @State private var isLocked = false
    @State private var aspectModeIndex = 0 // 0=fit, 1=fill, 2=stretch
    @State private var playbackRate: Float = 1.0
    @State private var isHold2xActive = false
    @State private var isLoopEnabled = false
    @State private var showRemaining = false
    @State private var showStatsForNerds = false
    @State private var maxResolutionHeight = 0 // 0=Auto, 2160, 1440, 1080, 720, 480, 360
    @State private var sleepTimerMode = 0 // 0=off, -1=end, >0=seconds remaining

    // Cumulative YouTube double-tap seek
    @State private var seekAccumSeconds = 0
    @State private var seekIsForward = true
    @State private var seekClearTask: Task<Void, Never>?

    @State private var brightnessHUD: Double?
    @State private var dragStartBrightness: Double = 0.5

    @State private var showSettingsSheet = false
    @State private var settingsPage: SettingsSheetPage = .main
    @State private var showEpisodesSheet = false

    @State private var audioGroup: AVMediaSelectionGroup?
    @State private var subtitleGroup: AVMediaSelectionGroup?
    @State private var selectedAudioOption: AVMediaSelectionOption?
    @State private var selectedSubtitleOption: AVMediaSelectionOption?
    @State private var videoSizeText = "—"
    @State private var videoFpsText = ""

    @State private var timeObserver: Any?
    @State private var endObserver: Any?
    @State private var hideTask: Task<Void, Never>?
    @State private var tickCount = 0

    private var currentItem: CinemaPlaylistItem {
        request.playlist[min(max(0, currentIndex), max(0, request.playlist.count - 1))]
    }

    private var activeVariant: CinemaQualityVariant? {
        request.qualityVariants.first(where: { $0.id == request.activeQualityId })
    }

    private var activeQualityBadge: String {
        if maxResolutionHeight > 0 { return "\(maxResolutionHeight)p" }
        if let v = activeVariant {
            return v.qualityLabel.components(separatedBy: " ").first ?? "Авто"
        }
        return "Авто"
    }

    private var fasterVariant: CinemaQualityVariant? {
        let currentSize = activeVariant?.sizeBytes ?? currentItem.sizeBytes
        let candidates = request.qualityVariants.filter { $0.id != request.activeQualityId }
        if let lighter = candidates
            .filter({ $0.sizeBytes > 0 && (currentSize == 0 || $0.sizeBytes < currentSize * 3 / 4) })
            .max(by: { $0.seeders < $1.seeders }) {
            return lighter
        }
        return candidates.first(where: { (480...1080).contains($0.resolutionHeight) })
    }

    private var videoGravity: AVLayerVideoGravity {
        switch aspectModeIndex {
        case 1: return .resizeAspectFill
        case 2: return .resize
        default: return .resizeAspect
        }
    }

    private var aspectLabel: String {
        switch aspectModeIndex {
        case 1: return "Зум"
        case 2: return "Растянуть"
        default: return "Вписать"
        }
    }

    init(
        request: CinemaPlaybackRequest,
        liveTorrent: TorrentSummary? = nil,
        isSwitchingQuality: Bool = false,
        loadSavedPosition: @escaping (String) -> Double,
        savePosition: @escaping (String, Double) -> Void,
        onSwitchQuality: @escaping (CinemaQualityVariant, Double) -> Void = { _, _ in },
        onReannounce: @escaping (String) -> Void = { _ in },
        onClose: @escaping () -> Void
    ) {
        self.request = request
        self.liveTorrent = liveTorrent
        self.isSwitchingQuality = isSwitchingQuality
        self.loadSavedPosition = loadSavedPosition
        self.savePosition = savePosition
        self.onSwitchQuality = onSwitchQuality
        self.onReannounce = onReannounce
        self.onClose = onClose
        _currentIndex = State(initialValue: min(max(0, request.startIndex), max(0, request.playlist.count - 1)))
    }

    var body: some View {
        GeometryReader { geo in
            ZStack {
                Color.black.ignoresSafeArea()

                CinemaVideoSurface(
                    player: player,
                    videoGravity: videoGravity
                )
                .ignoresSafeArea()

                // Gesture overlay: tap HUD, cumulative double-tap ±10s, hold-for-2x speed, left-edge swipe brightness
                HStack(spacing: 0) {
                    Color.clear
                        .contentShape(Rectangle())
                        .onTapGesture(count: 2) {
                            guard !isLocked else { return }
                            seekCumulative(forward: false)
                        }
                        .onTapGesture(count: 1) {
                            toggleControls()
                        }
                        .onLongPressGesture(minimumDuration: 0.35, perform: {}, onPressingChanged: { pressing in
                            guard !isLocked else { return }
                            setHold2x(pressing)
                        })
                        .gesture(
                            DragGesture(minimumDistance: 18)
                                .onChanged { value in
                                    guard !isLocked, !isHold2xActive else { return }
                                    if brightnessHUD == nil {
                                        dragStartBrightness = Double(UIScreen.main.brightness)
                                    }
                                    let delta = -Double(value.translation.height) / max(220, Double(geo.size.height) * 0.65)
                                    let next = min(1.0, max(0.05, dragStartBrightness + delta))
                                    UIScreen.main.brightness = CGFloat(next)
                                    brightnessHUD = next
                                }
                                .onEnded { _ in
                                    brightnessHUD = nil
                                }
                        )

                    Color.clear
                        .contentShape(Rectangle())
                        .onTapGesture(count: 2) {
                            guard !isLocked else { return }
                            seekCumulative(forward: true)
                        }
                        .onTapGesture(count: 1) {
                            toggleControls()
                        }
                        .onLongPressGesture(minimumDuration: 0.35, perform: {}, onPressingChanged: { pressing in
                            guard !isLocked else { return }
                            setHold2x(pressing)
                        })
                }
                .ignoresSafeArea()

                // YouTube "2x »" Hold Pill
                if isHold2xActive {
                    VStack {
                        HStack(spacing: 5) {
                            Text("2x")
                                .font(.caption.weight(.bold))
                            Image(systemName: "forward.fill")
                                .font(.caption2)
                        }
                        .foregroundStyle(.white)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 7)
                        .background(.black.opacity(0.78), in: Capsule())
                        .padding(.top, 20)
                        Spacer()
                    }
                    .transition(.opacity)
                }

                // Side-Aligned Cumulative Double-Tap Seek Pill
                if seekAccumSeconds > 0 {
                    HStack {
                        if seekIsForward { Spacer() }
                        HStack(spacing: 6) {
                            Image(systemName: seekIsForward ? "forward.fill" : "backward.fill")
                            Text(seekIsForward ? "+\(seekAccumSeconds) сек" : "-\(seekAccumSeconds) сек")
                                .font(.subheadline.weight(.bold))
                        }
                        .foregroundStyle(.white)
                        .padding(.horizontal, 20)
                        .padding(.vertical, 12)
                        .background(.black.opacity(0.76), in: Capsule())
                        .padding(.horizontal, 32)
                        if !seekIsForward { Spacer() }
                    }
                    .transition(.opacity)
                }

                // Brightness Pill
                if let b = brightnessHUD {
                    VStack {
                        HStack(spacing: 10) {
                            Image(systemName: "sun.max.fill")
                                .foregroundStyle(.white)
                            ProgressView(value: b)
                                .tint(ytRed)
                                .frame(width: 96)
                            Text("\(Int(b * 100))%")
                                .font(.caption.monospacedDigit().weight(.semibold))
                                .foregroundStyle(.white)
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .background(.black.opacity(0.78), in: Capsule())
                        .padding(.top, 56)
                        Spacer()
                    }
                }

                // Stats for Nerds Overlay
                if showStatsForNerds {
                    VStack {
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text("Stats for Nerds")
                                    .font(.caption2.weight(.bold))
                                    .foregroundStyle(ytRed)
                                Text("Видео: \(videoSizeText) \(videoFpsText)")
                                    .font(.caption2.monospaced())
                                    .foregroundStyle(.white)
                                let bufAhead = max(0, bufferedTime - currentTime)
                                Text(String(format: "Буфер вперёд: %.1fс • Скорость: %.2gx", bufAhead, playbackRate))
                                    .font(.caption2.monospaced())
                                    .foregroundStyle(.white)
                                if let t = liveTorrent {
                                    Text("Релей: \(Formatters.speed(t.downloadBps)) • Пиры: \(t.activePeers)/\(t.knownPeers) • RAM: \(Formatters.bytes(t.ramCacheUsedBytes))")
                                        .font(.caption2.monospaced())
                                        .foregroundStyle(.green)
                                }
                            }
                            .padding(10)
                            .background(.black.opacity(0.78), in: RoundedRectangle(cornerRadius: 12))
                            .padding(.leading, 16)
                            .padding(.top, 64)
                            Spacer()
                        }
                        Spacer()
                    }
                }

                // Smart Live Swarm Buffering Overlay
                if (isBuffering || isSwitchingQuality) && errorText == nil {
                    VStack(spacing: 10) {
                        ProgressView()
                            .progressViewStyle(.circular)
                            .tint(ytRed)
                            .scaleEffect(1.35)
                            .padding(18)
                            .background(.black.opacity(0.65), in: Circle())

                        let telemetry: String = {
                            if isSwitchingQuality { return "Переключаем качество..." }
                            if let t = liveTorrent {
                                let buf = max(0, bufferedTime - currentTime)
                                return String(format: "Пиры: %d/%d • %@ • Буфер %.1fс", t.activePeers, t.knownPeers, Formatters.speed(t.downloadBps), buf)
                            }
                            return "Буферизация потока..."
                        }()
                        Text(telemetry)
                            .font(.caption.monospaced())
                            .foregroundStyle(.white.opacity(0.92))
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(.black.opacity(0.72), in: Capsule())

                        if bufferingSeconds >= 5 && !isSwitchingQuality {
                            HStack(spacing: 8) {
                                if let tid = currentItem.torrentId {
                                    Button {
                                        onReannounce(tid)
                                        bufferingSeconds = 0
                                    } label: {
                                        Label("Обновить пиры", systemImage: "arrow.clockwise")
                                            .font(.caption.weight(.semibold))
                                            .lineLimit(1)
                                    }
                                    .buttonStyle(.bordered)
                                    .tint(.white)
                                    .controlSize(.small)
                                }

                                if let fast = fasterVariant {
                                    Button {
                                        onSwitchQuality(fast, currentTime)
                                    } label: {
                                        Text("Быстрее: \(fast.qualityLabel) (\(fast.sizeFormatted))")
                                            .font(.caption.weight(.semibold))
                                            .lineLimit(1)
                                    }
                                    .buttonStyle(.borderedProminent)
                                    .controlSize(.small)
                                }
                            }
                        }
                    }
                    .padding(.horizontal, 20)
                }

                // Error Fallback Card
                if let err = errorText {
                    VStack(spacing: 14) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .font(.largeTitle)
                            .foregroundStyle(.yellow)
                        Text(err)
                            .font(.subheadline)
                            .foregroundStyle(.white)
                            .multilineTextAlignment(.center)
                        HStack(spacing: 10) {
                            Button("Повторить") { loadCurrentItem() }
                                .buttonStyle(.borderedProminent)
                                .controlSize(.small)

                            if let fast = fasterVariant {
                                Button(fast.qualityLabel) {
                                    onSwitchQuality(fast, currentTime)
                                }
                                .buttonStyle(.bordered)
                                .tint(.orange)
                                .controlSize(.small)
                            }

                            Button("VLC") {
                                openInExternal(scheme: "vlc-x-callback://x-callback-url/stream?url=")
                            }
                            .buttonStyle(.bordered)
                            .tint(.green)
                            .controlSize(.small)

                            Button("Infuse") {
                                openInExternal(scheme: "infuse://x-callback-url/play?url=")
                            }
                            .buttonStyle(.bordered)
                            .tint(.indigo)
                            .controlSize(.small)
                        }
                    }
                    .padding(20)
                    .background(.black.opacity(0.88), in: RoundedRectangle(cornerRadius: 20))
                    .padding(24)
                }

                // Main YouTube HUD
                if controlsVisible {
                    if isLocked {
                        VStack {
                            Spacer()
                            Button {
                                isLocked = false
                                scheduleAutoHide()
                            } label: {
                                Label("Экран заблокирован • Нажми", systemImage: "lock.fill")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(.white)
                                    .padding(.horizontal, 16)
                                    .padding(.vertical, 10)
                                    .background(.black.opacity(0.75), in: Capsule())
                            }
                            .padding(.bottom, 28)
                        }
                        .transition(.opacity)
                    } else {
                        cinemaHUD
                            .transition(.opacity)
                    }
                }
            }
            .animation(.easeInOut(duration: 0.2), value: controlsVisible)
            .animation(.easeInOut(duration: 0.15), value: seekAccumSeconds)
        }
        .statusBarHidden(!controlsVisible)
        .persistentSystemOverlays(.hidden)
        .onAppear {
            configureAudioSession()
            UIApplication.shared.isIdleTimerDisabled = true
            attachTimeObserver()
            attachEndObserver()
            loadCurrentItem()
            scheduleAutoHide()
        }
        .onDisappear {
            hideTask?.cancel()
            seekClearTask?.cancel()
            savePosition(currentItem.id, currentTime)
            if let obs = timeObserver {
                player.removeTimeObserver(obs)
                timeObserver = nil
            }
            if let endObs = endObserver {
                NotificationCenter.default.removeObserver(endObs)
                endObserver = nil
            }
            player.pause()
            player.replaceCurrentItem(with: nil)
            UIApplication.shared.isIdleTimerDisabled = false
        }
        .onChange(of: currentIndex) { _, _ in
            loadCurrentItem()
        }
        .onChange(of: request.id) { _, _ in
            currentIndex = min(max(0, request.startIndex), max(0, request.playlist.count - 1))
            loadCurrentItem()
        }
        .sheet(isPresented: $showSettingsSheet) {
            settingsSheet
                .presentationDetents([.medium, .large])
        }
        .sheet(isPresented: $showEpisodesSheet) {
            episodesSheet
                .presentationDetents([.medium, .large])
        }
    }

    private var cinemaHUD: some View {
        VStack(spacing: 0) {
            // Top Bar
            HStack(spacing: 10) {
                Button {
                    savePosition(currentItem.id, currentTime)
                    onClose()
                } label: {
                    Image(systemName: "xmark")
                        .font(.headline.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(9)
                        .background(.white.opacity(0.14), in: Circle())
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(currentItem.title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.white)
                        .lineLimit(1)
                    let subParts = [
                        currentItem.subtitle.isEmpty ? nil : currentItem.subtitle,
                        (liveTorrent?.downloadBps ?? 0) > 0 ? Formatters.speed(liveTorrent!.downloadBps) : (currentItem.sizeBytes > 0 ? Formatters.bytes(currentItem.sizeBytes) : nil),
                        request.playlist.count > 1 ? "\(currentIndex + 1)/\(request.playlist.count)" : nil
                    ].compactMap { $0 }.joined(separator: " • ")
                    if !subParts.isEmpty {
                        Text(subParts)
                            .font(.caption2)
                            .foregroundStyle(.white.opacity(0.72))
                            .lineLimit(1)
                    }
                }

                Spacer()

                if sleepTimerMode != 0 {
                    Button {
                        settingsPage = .sleepTimer
                        showSettingsSheet = true
                    } label: {
                        Label(sleepTimerMode == -1 ? "Конец" : "\((sleepTimerMode + 59) / 60)м", systemImage: "moon.fill")
                            .font(.caption2.weight(.bold))
                            .foregroundStyle(.orange)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 5)
                            .background(.orange.opacity(0.22), in: RoundedRectangle(cornerRadius: 8))
                    }
                }

                // Quick Quality Badge (opens YouTube Quality picker directly)
                Button {
                    settingsPage = .quality
                    showSettingsSheet = true
                } label: {
                    Text(activeQualityBadge)
                        .font(.caption2.weight(.bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 5)
                        .background(.white.opacity(0.16), in: RoundedRectangle(cornerRadius: 8))
                }

                Button {
                    settingsPage = .tracks
                    showSettingsSheet = true
                } label: {
                    Image(systemName: "captions.bubble.fill")
                        .foregroundStyle(selectedSubtitleOption != nil ? ytRed : .white)
                        .padding(6)
                }

                if request.playlist.count > 1 {
                    Button { showEpisodesSheet = true } label: {
                        Image(systemName: "list.bullet")
                            .foregroundStyle(.white)
                            .padding(6)
                    }
                }

                AirPlayRouteButton()
                    .frame(width: 28, height: 28)

                // YouTube Gear Settings Button
                Button {
                    settingsPage = .main
                    showSettingsSheet = true
                } label: {
                    Image(systemName: "gearshape.fill")
                        .foregroundStyle(.white)
                        .padding(6)
                }
            }
            .padding(.horizontal, 14)
            .padding(.top, 10)
            .padding(.bottom, 20)
            .background(
                LinearGradient(colors: [.black.opacity(0.84), .clear], startPoint: .top, endPoint: .bottom)
                    .ignoresSafeArea(edges: .top)
            )

            Spacer()

            // Center Transport Controls
            if !isBuffering && !isSwitchingQuality && errorText == nil {
                HStack(spacing: 28) {
                    if request.playlist.count > 1 {
                        Button {
                            if currentIndex > 0 {
                                savePosition(currentItem.id, currentTime)
                                currentIndex -= 1
                            }
                        } label: {
                            Image(systemName: "backward.end.fill")
                                .font(.title3)
                                .foregroundStyle(currentIndex > 0 ? .white : .white.opacity(0.3))
                                .frame(width: 44, height: 44)
                                .background(.black.opacity(0.45), in: Circle())
                        }
                        .disabled(currentIndex == 0)
                    }

                    Button { seekCumulative(forward: false) } label: {
                        Image(systemName: "gobackward.10")
                            .font(.title2.weight(.semibold))
                            .foregroundStyle(.white)
                            .frame(width: 54, height: 54)
                            .background(.black.opacity(0.55), in: Circle())
                    }

                    Button { togglePlayPause() } label: {
                        Image(systemName: isPlaying ? "pause.fill" : "play.fill")
                            .font(.largeTitle)
                            .foregroundStyle(.white)
                            .frame(width: 70, height: 70)
                            .background(.black.opacity(0.65), in: Circle())
                            .overlay(Circle().stroke(.white.opacity(0.25), lineWidth: 1.5))
                    }

                    Button { seekCumulative(forward: true) } label: {
                        Image(systemName: "goforward.10")
                            .font(.title2.weight(.semibold))
                            .foregroundStyle(.white)
                            .frame(width: 54, height: 54)
                            .background(.black.opacity(0.55), in: Circle())
                    }

                    if request.playlist.count > 1 {
                        Button {
                            if currentIndex + 1 < request.playlist.count {
                                savePosition(currentItem.id, currentTime)
                                currentIndex += 1
                            }
                        } label: {
                            Image(systemName: "forward.end.fill")
                                .font(.title3)
                                .foregroundStyle(currentIndex + 1 < request.playlist.count ? .white : .white.opacity(0.3))
                                .frame(width: 44, height: 44)
                                .background(.black.opacity(0.45), in: Circle())
                        }
                        .disabled(currentIndex + 1 >= request.playlist.count)
                    }
                }
            }

            Spacer()

            // Bottom YouTube Red Scrubber & Controls
            VStack(spacing: 6) {
                let effDuration = max(duration, 1)
                let shownTime = isScrubbing ? scrubTime : currentTime

                if isScrubbing {
                    Text("\(formatClock(scrubTime)) / \(formatClock(duration))")
                        .font(.caption.monospacedDigit().weight(.bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 5)
                        .background(.black.opacity(0.85), in: RoundedRectangle(cornerRadius: 8))
                }

                HStack(spacing: 10) {
                    Text(formatClock(shownTime))
                        .font(.caption.monospacedDigit().weight(.semibold))
                        .foregroundStyle(.white)

                    ZStack(alignment: .leading) {
                        GeometryReader { barGeo in
                            let bufW = barGeo.size.width * CGFloat(min(1, max(0, bufferedTime / effDuration)))
                            Capsule()
                                .fill(.white.opacity(0.24))
                                .frame(height: 4)
                                .overlay(alignment: .leading) {
                                    Capsule()
                                        .fill(.white.opacity(0.52))
                                        .frame(width: bufW, height: 4)
                                }
                                .frame(maxHeight: .infinity)
                        }
                        .frame(height: 28)

                        Slider(
                            value: Binding(
                                get: { isScrubbing ? scrubTime : currentTime },
                                set: { newVal in
                                    isScrubbing = true
                                    scrubTime = newVal
                                }
                            ),
                            in: 0...effDuration,
                            onEditingChanged: { editing in
                                if !editing {
                                    let target = CMTime(seconds: scrubTime, preferredTimescale: 600)
                                    player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero)
                                    currentTime = scrubTime
                                    isScrubbing = false
                                    scheduleAutoHide()
                                }
                            }
                        )
                        .tint(ytRed)
                    }

                    Button {
                        showRemaining.toggle()
                    } label: {
                        Text(showRemaining && duration > 0 ? "-\(formatClock(max(0, duration - shownTime)))" : formatClock(duration))
                            .font(.caption.monospacedDigit().weight(.medium))
                            .foregroundStyle(.white.opacity(0.85))
                    }
                }

                HStack {
                    HStack(spacing: 14) {
                        Button { isLocked = true } label: {
                            Image(systemName: "lock.open")
                                .foregroundStyle(.white.opacity(0.88))
                        }

                        Button { isLoopEnabled.toggle() } label: {
                            Image(systemName: "repeat")
                                .foregroundStyle(isLoopEnabled ? ytRed : .white.opacity(0.88))
                        }

                        Button {
                            settingsPage = .speed
                            showSettingsSheet = true
                        } label: {
                            Text(String(format: "%.2gx", playbackRate))
                                .font(.caption.weight(.bold).monospacedDigit())
                                .foregroundStyle(.white)
                                .padding(.horizontal, 8)
                                .padding(.vertical, 4)
                                .background(.white.opacity(0.15), in: RoundedRectangle(cornerRadius: 7))
                        }
                    }

                    Spacer()

                    HStack(spacing: 10) {
                        Button {
                            aspectModeIndex = (aspectModeIndex + 1) % 3
                            scheduleAutoHide()
                        } label: {
                            Label(aspectLabel, systemImage: "aspectratio")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 9)
                                .padding(.vertical, 5)
                                .background(.white.opacity(0.15), in: RoundedRectangle(cornerRadius: 8))
                        }

                        Menu {
                            Button("Открыть в VLC", systemImage: "play.tv") {
                                openInExternal(scheme: "vlc-x-callback://x-callback-url/stream?url=")
                            }
                            Button("Открыть в Infuse", systemImage: "film") {
                                openInExternal(scheme: "infuse://x-callback-url/play?url=")
                            }
                            Button("Скопировать ссылку", systemImage: "doc.on.doc") {
                                UIPasteboard.general.string = currentItem.streamURL.absoluteString
                            }
                        } label: {
                            Image(systemName: "arrow.up.right.square")
                                .foregroundStyle(.white)
                                .padding(4)
                        }
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 18)
            .padding(.bottom, 14)
            .background(
                LinearGradient(colors: [.clear, .black.opacity(0.90)], startPoint: .top, endPoint: .bottom)
                    .ignoresSafeArea(edges: .bottom)
            )
        }
    }

    // MARK: - Unified YouTube Settings Sheet

    private var settingsSheet: some View {
        NavigationStack {
            Group {
                switch settingsPage {
                case .main:
                    List {
                        Button { settingsPage = .quality } label: {
                            settingsRow(
                                icon: "sparkles.tv",
                                title: "Качество",
                                value: request.qualityVariants.count > 1 ? "\(activeQualityBadge) (\(request.qualityVariants.count) вар.)" : activeQualityBadge
                            )
                        }
                        Button { settingsPage = .speed } label: {
                            settingsRow(
                                icon: "speedometer",
                                title: "Скорость воспроизведения",
                                value: playbackRate == 1.0 ? "Обычная" : String(format: "%.2gx", playbackRate)
                            )
                        }
                        Button { settingsPage = .tracks } label: {
                            settingsRow(
                                icon: "captions.bubble",
                                title: "Аудиодорожка и субтитры",
                                value: selectedAudioOption?.displayName ?? "Стандарт"
                            )
                        }
                        Button { settingsPage = .sleepTimer } label: {
                            settingsRow(
                                icon: "moon.fill",
                                title: "Таймер сна",
                                value: sleepTimerMode == -1 ? "Конец видео" : (sleepTimerMode > 0 ? "\((sleepTimerMode + 59) / 60) мин" : "Выкл")
                            )
                        }

                        Toggle("Повтор видео", isOn: $isLoopEnabled)
                        Toggle("Статистика для сисадминов", isOn: $showStatsForNerds)
                    }
                    .navigationTitle("Настройки видео")

                case .quality:
                    List {
                        if !request.qualityVariants.isEmpty {
                            Section("Варианты раздач (переключение без потери позиции)") {
                                ForEach(request.qualityVariants) { variant in
                                    let isCurrent = variant.id == request.activeQualityId
                                    Button {
                                        showSettingsSheet = false
                                        if !isCurrent {
                                            onSwitchQuality(variant, currentTime)
                                        }
                                    } label: {
                                        HStack {
                                            VStack(alignment: .leading, spacing: 3) {
                                                HStack(spacing: 6) {
                                                    Text(variant.qualityLabel)
                                                        .font(.subheadline.weight(.bold))
                                                        .foregroundStyle(.primary)
                                                    Text("\(variant.sizeFormatted) • ↑\(variant.seeders)")
                                                        .font(.caption.weight(.semibold))
                                                        .foregroundStyle(.green)
                                                }
                                                Text("\(variant.trackerName) • \(variant.title)")
                                                    .font(.caption2)
                                                    .foregroundStyle(.secondary)
                                                    .lineLimit(1)
                                            }
                                            Spacer()
                                            if isCurrent {
                                                Image(systemName: "checkmark").foregroundStyle(.blue)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Section("Лимит разрешения AVPlayer (HLS / авто)") {
                            ForEach([(0, "Авто"), (2160, "2160p (4K)"), (1440, "1440p (2K)"), (1080, "1080p (FHD)"), (720, "720p (HD)"), (480, "480p (SD)"), (360, "360p")], id: \.0) { height, label in
                                Button {
                                    applyResolutionCap(height)
                                    showSettingsSheet = false
                                } label: {
                                    HStack {
                                        Text(label).foregroundStyle(.primary)
                                        Spacer()
                                        if maxResolutionHeight == height {
                                            Image(systemName: "checkmark").foregroundStyle(.blue)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    .navigationTitle("Качество")

                case .speed:
                    List {
                        ForEach([Float(0.25), 0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0], id: \.self) { rate in
                            Button {
                                playbackRate = rate
                                if isPlaying { player.rate = rate }
                                showSettingsSheet = false
                            } label: {
                                HStack {
                                    Text(rate == 1.0 ? "Обычная (1.0x)" : String(format: "%.2gx", rate))
                                        .foregroundStyle(.primary)
                                    Spacer()
                                    if rate == playbackRate {
                                        Image(systemName: "checkmark").foregroundStyle(.blue)
                                    }
                                }
                            }
                        }
                    }
                    .navigationTitle("Скорость")

                case .tracks:
                    List {
                        Section("Аудиодорожки") {
                            if let group = audioGroup, !group.options.isEmpty {
                                ForEach(group.options, id: \.self) { opt in
                                    Button {
                                        player.currentItem?.select(opt, in: group)
                                        selectedAudioOption = opt
                                        showSettingsSheet = false
                                    } label: {
                                        HStack {
                                            Text(opt.displayName).foregroundStyle(.primary)
                                            Spacer()
                                            if selectedAudioOption == opt {
                                                Image(systemName: "checkmark").foregroundStyle(.blue)
                                            }
                                        }
                                    }
                                }
                            } else {
                                Text("Стандартная аудиодорожка").foregroundStyle(.secondary)
                            }
                        }

                        Section("Субтитры") {
                            if let group = subtitleGroup, !group.options.isEmpty {
                                Button {
                                    player.currentItem?.select(nil, in: group)
                                    selectedSubtitleOption = nil
                                    showSettingsSheet = false
                                } label: {
                                    HStack {
                                        Text("Выключены").foregroundStyle(.primary)
                                        Spacer()
                                        if selectedSubtitleOption == nil {
                                            Image(systemName: "checkmark").foregroundStyle(.blue)
                                        }
                                    }
                                }
                                ForEach(group.options, id: \.self) { opt in
                                    Button {
                                        player.currentItem?.select(opt, in: group)
                                        selectedSubtitleOption = opt
                                        showSettingsSheet = false
                                    } label: {
                                        HStack {
                                            Text(opt.displayName).foregroundStyle(.primary)
                                            Spacer()
                                            if selectedSubtitleOption == opt {
                                                Image(systemName: "checkmark").foregroundStyle(.blue)
                                            }
                                        }
                                    }
                                }
                            } else {
                                Text("Субтитры не обнаружены").foregroundStyle(.secondary)
                            }
                        }
                    }
                    .navigationTitle("Аудио и субтитры")

                case .sleepTimer:
                    List {
                        ForEach([(0, "Выключен"), (15 * 60, "15 минут"), (30 * 60, "30 минут"), (45 * 60, "45 минут"), (60 * 60, "60 минут"), (-1, "Конец видео")], id: \.0) { sec, label in
                            Button {
                                sleepTimerMode = sec
                                showSettingsSheet = false
                            } label: {
                                HStack {
                                    Text(label).foregroundStyle(.primary)
                                    Spacer()
                                    let active = (sec == 0 && sleepTimerMode == 0)
                                        || (sec == -1 && sleepTimerMode == -1)
                                        || (sec > 0 && sleepTimerMode > 0 && abs(sleepTimerMode - sec) <= 60)
                                    if active {
                                        Image(systemName: "checkmark").foregroundStyle(.blue)
                                    }
                                }
                            }
                        }
                    }
                    .navigationTitle("Таймер сна")
                }
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if settingsPage != .main {
                    ToolbarItem(placement: .topBarLeading) {
                        Button("Назад") { settingsPage = .main }
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Готово") { showSettingsSheet = false }
                }
            }
        }
    }

    private func settingsRow(icon: String, title: String, value: String) -> some View {
        HStack {
            Label(title, systemImage: icon)
                .foregroundStyle(.primary)
            Spacer()
            Text(value)
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
            Image(systemName: "chevron.right")
                .font(.caption2)
                .foregroundStyle(.tertiary)
        }
    }

    private var episodesSheet: some View {
        NavigationStack {
            List {
                ForEach(Array(request.playlist.enumerated()), id: \.element.id) { idx, item in
                    Button {
                        savePosition(currentItem.id, currentTime)
                        currentIndex = idx
                        showEpisodesSheet = false
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("\(idx + 1). \(item.title)")
                                    .font(.subheadline.weight(idx == currentIndex ? .bold : .regular))
                                    .foregroundStyle(.primary)
                                    .lineLimit(2)
                                if item.sizeBytes > 0 {
                                    Text(Formatters.bytes(item.sizeBytes))
                                        .font(.caption2)
                                        .foregroundStyle(.secondary)
                                }
                            }
                            Spacer()
                            if idx == currentIndex {
                                Image(systemName: "play.fill").foregroundStyle(.blue)
                            }
                        }
                    }
                }
            }
            .navigationTitle("Серии (\(request.playlist.count))")
            .navigationBarTitleDisplayMode(.inline)
        }
    }

    // MARK: - Playback Engine

    private func configureAudioSession() {
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
    }

    private func applyResolutionCap(_ height: Int) {
        maxResolutionHeight = height
        guard let item = player.currentItem else { return }
        if height <= 0 {
            item.preferredMaximumResolution = .zero
        } else {
            item.preferredMaximumResolution = CGSize(width: Double(height) * 16.0 / 9.0, height: Double(height))
        }
    }

    private func loadCurrentItem() {
        errorText = nil
        isBuffering = true
        bufferingSeconds = 0
        currentTime = 0
        bufferedTime = 0
        duration = 0

        let asset = AVURLAsset(url: currentItem.streamURL)
        let item = AVPlayerItem(asset: asset)
        // Fast-start buffer: 6s ahead instead of 20s so 4K/1080p torrent streams start quickly!
        item.preferredForwardBufferDuration = 6
        item.canUseNetworkResourcesForLiveStreamingWhilePaused = true
        if maxResolutionHeight > 0 {
            item.preferredMaximumResolution = CGSize(width: Double(maxResolutionHeight) * 16.0 / 9.0, height: Double(maxResolutionHeight))
        }
        player.automaticallyWaitsToMinimizeStalling = false
        player.replaceCurrentItem(with: item)

        let saved = request.initialSeekSeconds > 3 ? request.initialSeekSeconds : loadSavedPosition(currentItem.id)
        if saved > 3 {
            let target = CMTime(seconds: saved, preferredTimescale: 600)
            player.seek(to: target)
        }

        player.playImmediately(atRate: isHold2xActive ? 2.0 : playbackRate)
        isPlaying = true

        Task {
            await loadTracksAndSpecs(from: asset, item: item)
        }
    }

    private func loadTracksAndSpecs(from asset: AVAsset, item: AVPlayerItem) async {
        let aGroup = try? await asset.loadMediaSelectionGroup(for: .audible)
        let sGroup = try? await asset.loadMediaSelectionGroup(for: .legible)
        let videoTracks = try? await asset.loadTracks(withMediaType: .video)
        var sizeStr = "—"
        var fpsStr = ""
        if let vt = videoTracks?.first {
            if let nat = try? await vt.load(.naturalSize), nat.width > 0 {
                sizeStr = "\(Int(abs(nat.width)))x\(Int(abs(nat.height)))"
            }
            if let fps = try? await vt.load(.nominalFrameRate), fps > 0 {
                fpsStr = String(format: "@ %.1ffps", fps)
            }
        }
        await MainActor.run {
            audioGroup = aGroup
            subtitleGroup = sGroup
            videoSizeText = sizeStr
            videoFpsText = fpsStr
            if let aGroup {
                selectedAudioOption = item.currentMediaSelection.selectedMediaOption(in: aGroup)
            }
            if let sGroup {
                selectedSubtitleOption = item.currentMediaSelection.selectedMediaOption(in: sGroup)
            }
        }
    }

    private func attachEndObserver() {
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: nil,
            queue: .main
        ) { _ in
            if isLoopEnabled {
                player.seek(to: .zero)
                player.playImmediately(atRate: playbackRate)
            } else if sleepTimerMode == -1 {
                sleepTimerMode = 0
                player.pause()
            } else if currentIndex + 1 < request.playlist.count {
                savePosition(currentItem.id, 0)
                currentIndex += 1
            }
        }
    }

    private func attachTimeObserver() {
        let interval = CMTime(seconds: 0.5, preferredTimescale: 600)
        timeObserver = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { time in
            guard let item = player.currentItem else { return }

            if item.status == .failed {
                isBuffering = false
                errorText = "AVPlayer не смог декодировать формат (например MKV/AC3). Переключите качество или откройте в VLC / Infuse."
                return
            }

            isPlaying = player.timeControlStatus == .playing
            isBuffering = player.timeControlStatus == .waitingToPlayAtSpecifiedRate

            if !isScrubbing {
                let secs = time.seconds
                if secs.isFinite && secs >= 0 {
                    currentTime = secs
                }
            }

            let dur = item.duration.seconds
            if dur.isFinite && dur > 0 {
                duration = dur
            }

            if let range = item.loadedTimeRanges.first?.timeRangeValue {
                let end = (range.start + range.duration).seconds
                if end.isFinite && end >= 0 {
                    bufferedTime = end
                }
            }

            tickCount += 1
            if tickCount % 2 == 0 {
                if isBuffering { bufferingSeconds += 1 } else { bufferingSeconds = 0 }
                if sleepTimerMode > 0 && isPlaying {
                    sleepTimerMode -= 1
                    if sleepTimerMode == 0 {
                        player.pause()
                    }
                }
            }
            if tickCount % 10 == 0 && currentTime > 3 {
                savePosition(currentItem.id, currentTime)
            }
        }
    }

    private func setHold2x(_ active: Bool) {
        if active && !isHold2xActive {
            isHold2xActive = true
            player.rate = 2.0
        } else if !active && isHold2xActive {
            isHold2xActive = false
            player.rate = isPlaying ? playbackRate : 0
        }
    }

    private func togglePlayPause() {
        if isPlaying {
            player.pause()
            isPlaying = false
            hideTask?.cancel()
        } else {
            player.playImmediately(atRate: playbackRate)
            isPlaying = true
            scheduleAutoHide()
        }
    }

    private func seekCumulative(forward: Bool) {
        let delta: Double = forward ? 10 : -10
        let targetSec = max(0, min(duration > 0 ? duration : currentTime + 10, currentTime + delta))
        let cm = CMTime(seconds: targetSec, preferredTimescale: 600)
        player.seek(to: cm, toleranceBefore: .zero, toleranceAfter: .zero)
        currentTime = targetSec

        if seekAccumSeconds > 0 && seekIsForward == forward {
            seekAccumSeconds += 10
        } else {
            seekIsForward = forward
            seekAccumSeconds = 10
        }
        seekClearTask?.cancel()
        seekClearTask = Task {
            try? await Task.sleep(nanoseconds: 900_000_000)
            if !Task.isCancelled {
                seekAccumSeconds = 0
            }
        }
    }

    private func toggleControls() {
        controlsVisible.toggle()
        if controlsVisible {
            scheduleAutoHide()
        } else {
            hideTask?.cancel()
        }
    }

    private func scheduleAutoHide() {
        hideTask?.cancel()
        hideTask = Task {
            try? await Task.sleep(nanoseconds: 3_500_000_000)
            if !Task.isCancelled && isPlaying && !isScrubbing && !showSettingsSheet && !showEpisodesSheet {
                controlsVisible = false
            }
        }
    }

    private func openInExternal(scheme: String) {
        guard let enc = currentItem.streamURL.absoluteString.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
              let deep = URL(string: "\(scheme)\(enc)") else { return }
        UIApplication.shared.open(deep)
    }

    private func formatClock(_ secs: Double) -> String {
        guard secs.isFinite && secs >= 0 else { return "00:00" }
        let total = Int(secs)
        let h = total / 3600
        let m = (total % 3600) / 60
        let s = total % 60
        if h > 0 {
            return String(format: "%d:%02d:%02d", h, m, s)
        }
        return String(format: "%02d:%02d", m, s)
    }
}
