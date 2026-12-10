import AVFoundation
import AVKit
import SwiftUI
import UIKit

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
        picker.activeTintColor = UIColor(red: 0.38, green: 0.65, blue: 0.98, alpha: 1)
        picker.prioritizesVideoDevices = true
        return picker
    }

    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {}
}

// MARK: - Custom Cinema Video Player View

struct CinemaPlayerView: View {
    let request: CinemaPlaybackRequest
    let loadSavedPosition: (String) -> Double
    let savePosition: (String, Double) -> Void
    let onClose: () -> Void

    @State private var currentIndex: Int
    @State private var player = AVPlayer()
    @State private var isPlaying = true
    @State private var isBuffering = true
    @State private var errorText: String?

    @State private var currentTime: Double = 0
    @State private var bufferedTime: Double = 0
    @State private var duration: Double = 0
    @State private var isScrubbing = false
    @State private var scrubTime: Double = 0

    @State private var controlsVisible = true
    @State private var isLocked = false
    @State private var fillScreen = false
    @State private var playbackRate: Float = 1.0
    @State private var showRemaining = false

    @State private var seekBadgeText: String?
    @State private var brightnessHUD: Double?
    @State private var dragStartBrightness: Double = 0.5

    @State private var showEpisodesSheet = false
    @State private var showTracksSheet = false
    @State private var showSpeedSheet = false

    @State private var audioGroup: AVMediaSelectionGroup?
    @State private var subtitleGroup: AVMediaSelectionGroup?
    @State private var selectedAudioOption: AVMediaSelectionOption?
    @State private var selectedSubtitleOption: AVMediaSelectionOption?

    @State private var timeObserver: Any?
    @State private var hideTask: Task<Void, Never>?
    @State private var saveTickCount = 0

    private var currentItem: CinemaPlaylistItem {
        request.playlist[min(max(0, currentIndex), max(0, request.playlist.count - 1))]
    }

    init(
        request: CinemaPlaybackRequest,
        loadSavedPosition: @escaping (String) -> Double,
        savePosition: @escaping (String, Double) -> Void,
        onClose: @escaping () -> Void
    ) {
        self.request = request
        self.loadSavedPosition = loadSavedPosition
        self.savePosition = savePosition
        self.onClose = onClose
        _currentIndex = State(initialValue: min(max(0, request.startIndex), max(0, request.playlist.count - 1)))
    }

    var body: some View {
        GeometryReader { geo in
            ZStack {
                Color.black.ignoresSafeArea()

                CinemaVideoSurface(
                    player: player,
                    videoGravity: fillScreen ? .resizeAspectFill : .resizeAspect
                )
                .ignoresSafeArea()

                // Gesture overlay: tap to toggle HUD, double-tap left/right for ±10s, left-edge swipe for brightness
                HStack(spacing: 0) {
                    Color.clear
                        .contentShape(Rectangle())
                        .onTapGesture(count: 2) {
                            guard !isLocked else { return }
                            seek(by: -10)
                        }
                        .onTapGesture(count: 1) {
                            toggleControls()
                        }
                        .gesture(
                            DragGesture(minimumDistance: 18)
                                .onChanged { value in
                                    guard !isLocked else { return }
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
                            seek(by: 10)
                        }
                        .onTapGesture(count: 1) {
                            toggleControls()
                        }
                }
                .ignoresSafeArea()

                // Buffering Spinner
                if isBuffering && errorText == nil {
                    ProgressView()
                        .progressViewStyle(.circular)
                        .tint(Color(red: 0.38, green: 0.65, blue: 0.98))
                        .scaleEffect(1.4)
                        .padding(20)
                        .background(.black.opacity(0.55), in: Circle())
                }

                // Double-tap seek pill
                if let badge = seekBadgeText {
                    Text(badge)
                        .font(.headline.weight(.bold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 22)
                        .padding(.vertical, 12)
                        .background(.black.opacity(0.75), in: Capsule())
                        .transition(.opacity)
                }

                // Brightness pill
                if let b = brightnessHUD {
                    VStack {
                        HStack(spacing: 10) {
                            Image(systemName: "sun.max.fill")
                                .foregroundStyle(.white)
                            ProgressView(value: b)
                                .tint(.white)
                                .frame(width: 96)
                            Text("\(Int(b * 100))%")
                                .font(.caption.monospacedDigit().weight(.semibold))
                                .foregroundStyle(.white)
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .background(.black.opacity(0.75), in: Capsule())
                        .padding(.top, 56)
                        Spacer()
                    }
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
                        HStack(spacing: 12) {
                            Button("Повторить") {
                                loadCurrentItem()
                            }
                            .buttonStyle(.borderedProminent)

                            Button("Открыть в VLC") {
                                openInExternal(scheme: "vlc-x-callback://x-callback-url/stream?url=")
                            }
                            .buttonStyle(.bordered)
                            .tint(.orange)

                            Button("Infuse") {
                                openInExternal(scheme: "infuse://x-callback-url/play?url=")
                            }
                            .buttonStyle(.bordered)
                            .tint(.indigo)
                        }
                    }
                    .padding(22)
                    .background(.black.opacity(0.85), in: RoundedRectangle(cornerRadius: 20))
                    .padding(24)
                }

                // Main Cinema HUD
                if controlsVisible {
                    if isLocked {
                        VStack {
                            Spacer()
                            HStack {
                                Button {
                                    isLocked = false
                                    scheduleAutoHide()
                                } label: {
                                    Image(systemName: "lock.fill")
                                        .font(.title3)
                                        .foregroundStyle(Color(red: 0.38, green: 0.65, blue: 0.98))
                                        .padding(14)
                                        .background(.black.opacity(0.65), in: Circle())
                                }
                                .padding(.leading, 24)
                                Spacer()
                            }
                            Spacer()
                        }
                        .transition(.opacity)
                    } else {
                        cinemaHUD
                            .transition(.opacity)
                    }
                }
            }
            .animation(.easeInOut(duration: 0.2), value: controlsVisible)
            .animation(.easeInOut(duration: 0.15), value: seekBadgeText)
        }
        .statusBarHidden(!controlsVisible)
        .persistentSystemOverlays(.hidden)
        .onAppear {
            configureAudioSession()
            UIApplication.shared.isIdleTimerDisabled = true
            attachTimeObserver()
            loadCurrentItem()
            scheduleAutoHide()
        }
        .onDisappear {
            hideTask?.cancel()
            savePosition(currentItem.id, currentTime)
            if let obs = timeObserver {
                player.removeTimeObserver(obs)
                timeObserver = nil
            }
            player.pause()
            player.replaceCurrentItem(with: nil)
            UIApplication.shared.isIdleTimerDisabled = false
        }
        .onChange(of: currentIndex) { _, _ in
            loadCurrentItem()
        }
        .sheet(isPresented: $showSpeedSheet) {
            speedSheet
                .presentationDetents([.medium])
        }
        .sheet(isPresented: $showTracksSheet) {
            tracksSheet
                .presentationDetents([.medium])
        }
        .sheet(isPresented: $showEpisodesSheet) {
            episodesSheet
                .presentationDetents([.medium, .large])
        }
    }

    private var cinemaHUD: some View {
        VStack(spacing: 0) {
            // Top Bar
            HStack(spacing: 12) {
                Button {
                    savePosition(currentItem.id, currentTime)
                    onClose()
                } label: {
                    Image(systemName: "xmark")
                        .font(.headline.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(10)
                        .background(.white.opacity(0.14), in: Circle())
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(currentItem.title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.white)
                        .lineLimit(1)
                    let subParts = [
                        currentItem.subtitle.isEmpty ? nil : currentItem.subtitle,
                        currentItem.sizeBytes > 0 ? Formatters.bytes(currentItem.sizeBytes) : nil,
                        request.playlist.count > 1 ? "Серия \(currentIndex + 1)/\(request.playlist.count)" : nil
                    ].compactMap { $0 }.joined(separator: " • ")
                    if !subParts.isEmpty {
                        Text(subParts)
                            .font(.caption2)
                            .foregroundStyle(.white.opacity(0.72))
                            .lineLimit(1)
                    }
                }

                Spacer()

                if request.playlist.count > 1 {
                    Button { showEpisodesSheet = true } label: {
                        Image(systemName: "list.bullet")
                            .foregroundStyle(.white)
                            .padding(8)
                    }
                }

                Button { showTracksSheet = true } label: {
                    Image(systemName: "captions.bubble")
                        .foregroundStyle(.white)
                        .padding(8)
                }

                Button { showSpeedSheet = true } label: {
                    Text(String(format: "%.2gx", playbackRate))
                        .font(.caption.weight(.bold).monospacedDigit())
                        .foregroundStyle(.white)
                        .padding(.horizontal, 9)
                        .padding(.vertical, 5)
                        .background(.white.opacity(0.16), in: RoundedRectangle(cornerRadius: 8))
                }

                AirPlayRouteButton()
                    .frame(width: 30, height: 30)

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
                        .padding(6)
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 12)
            .padding(.bottom, 22)
            .background(
                LinearGradient(colors: [.black.opacity(0.84), .clear], startPoint: .top, endPoint: .bottom)
                    .ignoresSafeArea(edges: .top)
            )

            Spacer()

            // Center Transport Controls
            if !isBuffering && errorText == nil {
                HStack(spacing: 34) {
                    Button { seek(by: -10) } label: {
                        Image(systemName: "gobackward.10")
                            .font(.title2.weight(.semibold))
                            .foregroundStyle(.white)
                            .frame(width: 56, height: 56)
                            .background(.black.opacity(0.55), in: Circle())
                    }

                    Button {
                        togglePlayPause()
                    } label: {
                        Image(systemName: isPlaying ? "pause.fill" : "play.fill")
                            .font(.largeTitle)
                            .foregroundStyle(.white)
                            .frame(width: 72, height: 72)
                            .background(Color(red: 0.15, green: 0.39, blue: 0.92).opacity(0.92), in: Circle())
                            .shadow(color: .black.opacity(0.4), radius: 12)
                    }

                    Button { seek(by: 10) } label: {
                        Image(systemName: "goforward.10")
                            .font(.title2.weight(.semibold))
                            .foregroundStyle(.white)
                            .frame(width: 56, height: 56)
                            .background(.black.opacity(0.55), in: Circle())
                    }
                }
            }

            Spacer()

            // Bottom Scrubber & Cinema Utilities
            VStack(spacing: 8) {
                let effDuration = max(duration, 1)
                let shownTime = isScrubbing ? scrubTime : currentTime

                HStack(spacing: 10) {
                    Text(formatClock(shownTime))
                        .font(.caption.monospacedDigit().weight(.medium))
                        .foregroundStyle(.white)

                    ZStack(alignment: .leading) {
                        GeometryReader { barGeo in
                            let bufW = barGeo.size.width * CGFloat(min(1, max(0, bufferedTime / effDuration)))
                            Capsule()
                                .fill(.white.opacity(0.22))
                                .frame(height: 4)
                                .overlay(alignment: .leading) {
                                    Capsule()
                                        .fill(.white.opacity(0.45))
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
                        .tint(Color(red: 0.23, green: 0.51, blue: 0.96))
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
                    HStack(spacing: 16) {
                        Button {
                            isLocked = true
                        } label: {
                            Image(systemName: "lock.open")
                                .foregroundStyle(.white.opacity(0.88))
                        }

                        if request.playlist.count > 1 {
                            Button {
                                if currentIndex > 0 {
                                    savePosition(currentItem.id, currentTime)
                                    currentIndex -= 1
                                }
                            } label: {
                                Image(systemName: "backward.end.fill")
                                    .foregroundStyle(currentIndex > 0 ? .white : .white.opacity(0.3))
                            }
                            .disabled(currentIndex == 0)

                            Button {
                                if currentIndex + 1 < request.playlist.count {
                                    savePosition(currentItem.id, currentTime)
                                    currentIndex += 1
                                }
                            } label: {
                                Image(systemName: "forward.end.fill")
                                    .foregroundStyle(currentIndex + 1 < request.playlist.count ? .white : .white.opacity(0.3))
                            }
                            .disabled(currentIndex + 1 >= request.playlist.count)
                        }
                    }

                    Spacer()

                    Button {
                        fillScreen.toggle()
                        scheduleAutoHide()
                    } label: {
                        Label(
                            fillScreen ? "Заполнить" : "Экран",
                            systemImage: fillScreen ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right"
                        )
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(.white.opacity(0.16), in: Capsule())
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 22)
            .padding(.bottom, 16)
            .background(
                LinearGradient(colors: [.clear, .black.opacity(0.88)], startPoint: .top, endPoint: .bottom)
                    .ignoresSafeArea(edges: .bottom)
            )
        }
    }

    // MARK: - Sheets

    private var speedSheet: some View {
        NavigationStack {
            List {
                ForEach([Float(0.5), 0.75, 1.0, 1.25, 1.5, 1.75, 2.0], id: \.self) { rate in
                    Button {
                        playbackRate = rate
                        if isPlaying { player.rate = rate }
                        showSpeedSheet = false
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
            .navigationBarTitleDisplayMode(.inline)
        }
    }

    private var tracksSheet: some View {
        NavigationStack {
            List {
                Section("Аудиодорожки") {
                    if let group = audioGroup, !group.options.isEmpty {
                        ForEach(group.options, id: \.self) { opt in
                            Button {
                                player.currentItem?.select(opt, in: group)
                                selectedAudioOption = opt
                                showTracksSheet = false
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
                            showTracksSheet = false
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
                                showTracksSheet = false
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
            .navigationBarTitleDisplayMode(.inline)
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

    private func loadCurrentItem() {
        errorText = nil
        isBuffering = true
        currentTime = 0
        bufferedTime = 0
        duration = 0

        let asset = AVURLAsset(url: currentItem.streamURL)
        let item = AVPlayerItem(asset: asset)
        item.preferredForwardBufferDuration = 20
        player.automaticallyWaitsToMinimizeStalling = true
        player.replaceCurrentItem(with: item)

        let saved = loadSavedPosition(currentItem.id)
        if saved > 5 {
            let target = CMTime(seconds: saved, preferredTimescale: 600)
            player.seek(to: target)
        }

        player.playImmediately(atRate: playbackRate)
        isPlaying = true

        Task {
            await loadTracks(from: asset, item: item)
        }
    }

    private func loadTracks(from asset: AVAsset, item: AVPlayerItem) async {
        let aGroup = try? await asset.loadMediaSelectionGroup(for: .audible)
        let sGroup = try? await asset.loadMediaSelectionGroup(for: .legible)
        await MainActor.run {
            audioGroup = aGroup
            subtitleGroup = sGroup
            if let aGroup {
                selectedAudioOption = item.currentMediaSelection.selectedMediaOption(in: aGroup)
            }
            if let sGroup {
                selectedSubtitleOption = item.currentMediaSelection.selectedMediaOption(in: sGroup)
            }
        }
    }

    private func attachTimeObserver() {
        let interval = CMTime(seconds: 0.5, preferredTimescale: 600)
        timeObserver = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { time in
            guard let item = player.currentItem else { return }

            if item.status == .failed {
                isBuffering = false
                errorText = "AVPlayer не смог декодировать формат (например MKV/AC3). Откройте поток в VLC или Infuse."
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

            saveTickCount += 1
            if saveTickCount % 10 == 0 && currentTime > 3 {
                savePosition(currentItem.id, currentTime)
            }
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

    private func seek(by delta: Double) {
        let targetSec = max(0, min(duration > 0 ? duration : currentTime + delta, currentTime + delta))
        let cm = CMTime(seconds: targetSec, preferredTimescale: 600)
        player.seek(to: cm, toleranceBefore: .zero, toleranceAfter: .zero)
        currentTime = targetSec
        seekBadgeText = delta > 0 ? "+\(Int(delta)) сек" : "\(Int(delta)) сек"
        Task {
            try? await Task.sleep(nanoseconds: 750_000_000)
            if seekBadgeText != nil {
                seekBadgeText = nil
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
            if !Task.isCancelled && isPlaying && !isScrubbing && !showSpeedSheet && !showTracksSheet && !showEpisodesSheet {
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
