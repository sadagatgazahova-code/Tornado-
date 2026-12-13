import Foundation
import UserNotifications

/// High-speed direct transfer manager from the Rust server to iPhone's shared Documents/ (Files app).
/// Supports:
/// 1. Background `URLSessionDownloadTask` (continues seamlessly when the iPhone screen is locked)
/// 2. Turbo 4-Stream Parallel HTTP Range (`206 Partial Content`) acceleration for large files on Wi-Fi/5G
final class BackgroundDownloadManager: NSObject, URLSessionDownloadDelegate {
    static let shared = BackgroundDownloadManager()
    static let sessionIdentifier = "com.magflow.ios.background.transfers"

    var backgroundCompletionHandler: (() -> Void)?
    var onTransferUpdate: ((LocalTransfer) -> Void)?
    var onFileSaved: ((URL) -> Void)?

    private var bgSession: URLSession!
    private var activeBgTasks: [Int: (transfer: LocalTransfer, lastBytes: Int64, lastTime: Date)] = [:]
    private var activeTurboTasks: [String: Task<Void, Never>] = [:]
    private let lock = NSLock()

    private override init() {
        super.init()
        let config = URLSessionConfiguration.background(withIdentifier: Self.sessionIdentifier)
        config.isDiscretionary = false
        config.sessionSendsLaunchEvents = true
        config.allowsCellularAccess = true
        config.httpMaximumConnectionsPerHost = 6
        self.bgSession = URLSession(configuration: config, delegate: self, delegateQueue: nil)
    }

    func startDownload(
        id: String,
        torrentId: String,
        fileIndex: Int?,
        fileName: String,
        expectedSize: Int64,
        url: URL,
        turboParallel: Bool,
        allowCellular: Bool
    ) {
        let initial = LocalTransfer(
            id: id,
            torrentId: torrentId,
            fileIndex: fileIndex,
            fileName: fileName,
            totalBytes: expectedSize,
            receivedBytes: 0,
            speedBps: 0,
            state: .downloading,
            destinationURL: nil,
            errorMessage: nil
        )
        notifyUpdate(initial)

        // Use 4-stream parallel Range transfer for files >= 8 MB when Turbo mode is enabled & not ZIP stream
        if turboParallel && fileIndex != nil && expectedSize >= 8 * 1024 * 1024 {
            startTurboRangeDownload(transfer: initial, url: url, allowCellular: allowCellular)
        } else {
            startBackgroundDownload(transfer: initial, url: url, allowCellular: allowCellular)
        }
    }

    func cancelDownload(id: String) {
        lock.lock()
        let turboTask = activeTurboTasks.removeValue(forKey: id)
        let bgEntry = activeBgTasks.first(where: { $0.value.transfer.id == id })
        lock.unlock()

        turboTask?.cancel()

        if let (taskId, entry) = bgEntry {
            bgSession.getAllTasks { tasks in
                tasks.first(where: { $0.taskIdentifier == taskId })?.cancel()
            }
            var updated = entry.transfer
            updated.state = .cancelled
            self.notifyUpdate(updated)
        }
    }

    // MARK: - Mode 1: Background URLSession (survives screen lock & app suspension)

    private func startBackgroundDownload(transfer: LocalTransfer, url: URL, allowCellular: Bool) {
        var req = URLRequest(url: url)
        req.allowsCellularAccess = allowCellular
        let task = bgSession.downloadTask(with: req)
        task.taskDescription = transfer.id

        lock.lock()
        activeBgTasks[task.taskIdentifier] = (transfer, 0, Date())
        lock.unlock()

        task.resume()
    }

    // MARK: - Mode 2: Turbo 4-Stream Parallel HTTP 206 Range Downloader

    private func startTurboRangeDownload(transfer: LocalTransfer, url: URL, allowCellular: Bool) {
        let task = Task.detached(priority: .userInitiated) { [weak self] in
            guard let self else { return }
            let destURL = SharedFilesManager.shared.uniqueDestinationURL(for: transfer.fileName)
            let tempURL = FileManager.default.temporaryDirectory
                .appendingPathComponent("magflow_turbo_\(UUID().uuidString).part")

            do {
                // Pre-create temp file at full target size
                FileManager.default.createFile(atPath: tempURL.path, contents: nil)
                let preHandle = try FileHandle(forWritingTo: tempURL)
                try preHandle.truncate(atOffset: UInt64(transfer.totalBytes))
                try preHandle.close()

                let streams = 4
                let total = transfer.totalBytes
                let chunkSize = total / Int64(streams)

                let cfg = URLSessionConfiguration.ephemeral
                cfg.allowsCellularAccess = allowCellular
                cfg.httpMaximumConnectionsPerHost = streams
                let session = URLSession(configuration: cfg)

                let progressActor = TurboProgressActor(total: total)
                let baseTransfer = transfer

                try await withThrowingTaskGroup(of: Void.self) { group in
                    for idx in 0..<streams {
                        let start = Int64(idx) * chunkSize
                        let end = (idx == streams - 1) ? (total - 1) : ((Int64(idx + 1) * chunkSize) - 1)

                        group.addTask {
                            var req = URLRequest(url: url)
                            req.setValue("bytes=\(start)-\(end)", forHTTPHeaderField: "Range")
                            let (bytesStream, response) = try await session.bytes(for: req)
                            guard let http = response as? HTTPURLResponse,
                                  http.statusCode == 206 || http.statusCode == 200 else {
                                throw APIError.serverError(0, "Сервер не вернул HTTP 206 Partial Content")
                            }

                            let handle = try FileHandle(forWritingTo: tempURL)
                            defer { try? handle.close() }
                            try handle.seek(toOffset: UInt64(start))

                            var buffer = Data()
                            buffer.reserveCapacity(256 * 1024)

                            for try await byte in bytesStream {
                                try Task.checkCancellation()
                                buffer.append(byte)
                                if buffer.count >= 256 * 1024 {
                                    try handle.write(contentsOf: buffer)
                                    let count = Int64(buffer.count)
                                    buffer.removeAll(keepingCapacity: true)
                                    if let snap = await progressActor.add(bytes: count) {
                                        var t = baseTransfer
                                        t.receivedBytes = snap.received
                                        t.speedBps = snap.speedBps
                                        self.notifyUpdate(t)
                                    }
                                }
                            }
                            if !buffer.isEmpty {
                                try handle.write(contentsOf: buffer)
                                let count = Int64(buffer.count)
                                if let snap = await progressActor.add(bytes: count) {
                                    var t = baseTransfer
                                    t.receivedBytes = snap.received
                                    t.speedBps = snap.speedBps
                                    self.notifyUpdate(t)
                                }
                            }
                        }
                    }
                    try await group.waitForAll()
                }

                // Atomically move finished file into shared Documents/ (iOS Files app)
                try FileManager.default.moveItem(at: tempURL, to: destURL)
                var finishedTransfer = baseTransfer
                finishedTransfer.receivedBytes = total
                finishedTransfer.speedBps = 0
                finishedTransfer.state = .completed
                finishedTransfer.destinationURL = destURL
                self.notifyUpdate(finishedTransfer)
                self.notifyFileSaved(destURL, fileName: transfer.fileName)
            } catch is CancellationError {
                try? FileManager.default.removeItem(at: tempURL)
                var t = transfer
                t.state = .cancelled
                self.notifyUpdate(t)
            } catch {
                try? FileManager.default.removeItem(at: tempURL)
                var t = transfer
                t.state = .failed
                t.errorMessage = error.localizedDescription
                self.notifyUpdate(t)
            }

            self.removeTurboTask(id: transfer.id)
        }

        lock.withLock {
            activeTurboTasks[transfer.id] = task
        }
    }

    private func removeTurboTask(id: String) {
        lock.withLock {
            activeTurboTasks.removeValue(forKey: id)
        }
    }

    // MARK: - URLSessionDownloadDelegate

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        lock.lock()
        guard var entry = activeBgTasks[downloadTask.taskIdentifier] else {
            lock.unlock()
            return
        }
        let now = Date()
        let elapsed = now.timeIntervalSince(entry.lastTime)
        if elapsed >= 0.35 {
            let delta = totalBytesWritten - entry.lastBytes
            entry.transfer.speedBps = Double(max(0, delta)) / elapsed
            entry.lastBytes = totalBytesWritten
            entry.lastTime = now
        }
        entry.transfer.receivedBytes = totalBytesWritten
        if totalBytesExpectedToWrite > 0 {
            entry.transfer.totalBytes = totalBytesExpectedToWrite
        }
        activeBgTasks[downloadTask.taskIdentifier] = entry
        let snapshot = entry.transfer
        lock.unlock()

        notifyUpdate(snapshot)
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
    ) {
        lock.lock()
        let entry = activeBgTasks.removeValue(forKey: downloadTask.taskIdentifier)
        lock.unlock()

        let fileName = entry?.transfer.fileName
            ?? downloadTask.response?.suggestedFilename
            ?? "torrent_file.bin"
        let destURL = SharedFilesManager.shared.uniqueDestinationURL(for: fileName)

        do {
            try FileManager.default.moveItem(at: location, to: destURL)
            if var transfer = entry?.transfer {
                transfer.receivedBytes = max(transfer.totalBytes, transfer.receivedBytes)
                transfer.speedBps = 0
                transfer.state = .completed
                transfer.destinationURL = destURL
                notifyUpdate(transfer)
            }
            notifyFileSaved(destURL, fileName: fileName)
        } catch {
            if var transfer = entry?.transfer {
                transfer.state = .failed
                transfer.errorMessage = error.localizedDescription
                notifyUpdate(transfer)
            }
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let error else { return }
        lock.lock()
        let entry = activeBgTasks.removeValue(forKey: task.taskIdentifier)
        lock.unlock()

        if var transfer = entry?.transfer {
            let nsErr = error as NSError
            transfer.state = nsErr.code == NSURLErrorCancelled ? .cancelled : .failed
            transfer.errorMessage = nsErr.code == NSURLErrorCancelled ? nil : error.localizedDescription
            notifyUpdate(transfer)
        }
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        DispatchQueue.main.async {
            self.backgroundCompletionHandler?()
            self.backgroundCompletionHandler = nil
        }
    }

    private func notifyUpdate(_ transfer: LocalTransfer) {
        DispatchQueue.main.async {
            self.onTransferUpdate?(transfer)
        }
    }

    private func notifyFileSaved(_ url: URL, fileName: String) {
        DispatchQueue.main.async {
            self.onFileSaved?(url)
        }
        let content = UNMutableNotificationContent()
        content.title = "Файл сохранён в «Файлы»"
        content.body = "\(fileName) готов в папке На моём iPhone → MagFlow"
        content.sound = .default
        let req = UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil)
        UNUserNotificationCenter.current().add(req)
    }
}

private actor TurboProgressActor {
    private let total: Int64
    private var received: Int64 = 0
    private var lastReportedBytes: Int64 = 0
    private var lastReportedTime = Date()

    init(total: Int64) {
        self.total = total
    }

    func add(bytes: Int64) -> (received: Int64, speedBps: Double)? {
        received += bytes
        let now = Date()
        let elapsed = now.timeIntervalSince(lastReportedTime)
        guard elapsed >= 0.35 || received >= total else { return nil }
        let speed = elapsed > 0 ? Double(received - lastReportedBytes) / elapsed : 0
        lastReportedBytes = received
        lastReportedTime = now
        return (received, speed)
    }
}
