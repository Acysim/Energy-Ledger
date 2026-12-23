import Foundation
import Combine
import CryptoKit
#if canImport(UIKit)
import UIKit
#endif

struct AIResult: Codable {
    var text: String
    var model: String
    var date = Date()
}

struct JobState: Codable {
    var results: [String: AIResult] = [:]
    var interrupted: [String: String] = [:]
    var batchInput = ""
    var batchDay: Date?
    var batchRows: [Entry] = []
    var personaSource = ""
    var personaFields: [String: String] = [:]
    var batchStatus = ""
}

func cacheKey(_ components: [String]) -> String {
    let data = (try? JSONEncoder().encode(components)) ?? Data()
    return Data(SHA256.hash(data: data)).base64EncodedString()
}

// No keys or network requests are serialized. Jobs interrupted by iOS require an explicit retry.
@MainActor
final class AIJobs: ObservableObject {
    @Published private(set) var state = JobState()
    @Published private(set) var running = Set<String>()
    @Published private(set) var revision = UserDefaults.standard.string(forKey: "ai.revision") ?? "initial"
    @Published var warning = ""
    private var tasks: [String: Task<Void, Never>] = [:]
    private var ids: [String: UUID] = [:]
    private var draftWrite: Task<Void, Never>?
    private let url: URL
    private var storageReady = false
    #if canImport(UIKit)
    private var leases: [String: UIBackgroundTaskIdentifier] = [:]
    #endif

    init(url: URL = URL.applicationSupportDirectory.appending(path: "assistant-v1.json")) {
        self.url = url
        reload()
    }

    func reload() {
        guard !storageReady else { return }
        do {
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            let data = try Data(contentsOf: url)
            state = try JSONDecoder().decode(JobState.self, from: data)
            storageReady = true
        } catch CocoaError.fileReadNoSuchFile {
            storageReady = true
        } catch {
            warning = "任务存档暂时不可用，请解锁后重试。"
        }
    }

    func flush() {
        guard storageReady else { return }
        do {
            #if os(iOS)
            let options: Data.WritingOptions = [.atomic, .completeFileProtection]
            #else
            let options: Data.WritingOptions = [.atomic]
            #endif
            try JSONEncoder().encode(state).write(to: url, options: options)
            warning = ""
        } catch { warning = "任务存档写入失败，退出前请重试。" }
    }

    func edit(_ change: (inout JobState) -> Void) {
        change(&state)
        flush()
    }

    func input(_ value: String, persona: Bool = false) {
        if persona {
            state.personaSource = value
            state.personaFields = [:]
        } else {
            state.batchInput = value
            state.batchDay = nil
            state.batchRows = []
            state.batchStatus = ""
        }
        draftWrite?.cancel()
        draftWrite = Task {
            try? await Task.sleep(for: .milliseconds(350))
            if !Task.isCancelled { flush() }
        }
    }

    func settingsChanged() {
        for key in Array(running) { cancel(key) }
        revision = UUID().uuidString
        UserDefaults.standard.set(revision, forKey: "ai.revision")
        state.results = [:]
        state.interrupted = [:]
        flush()
    }

    func reset() {
        settingsChanged()
        state = JobState()
        flush()
    }

    func cancel(_ key: String, expired: Bool = false) {
        guard running.contains(key) else { return }
        tasks[key]?.cancel()
        state.interrupted[key] = expired ? "后台时间已用完，回到页面后可重试。" : "任务已取消，可重新生成。"
        finish(key)
    }

    private func finish(_ key: String) {
        tasks[key] = nil
        ids[key] = nil
        running.remove(key)
        flush()
        #if canImport(UIKit)
        if let lease = leases.removeValue(forKey: key), lease != .invalid {
            UIApplication.shared.endBackgroundTask(lease)
        }
        #endif
    }

    func start(_ key: String, title: String,
               operation: @escaping @MainActor () async throws -> (inout JobState) -> Void) {
        guard !running.contains(key) else { return }
        let id = UUID()
        ids[key] = id
        running.insert(key)
        state.interrupted[key] = "上次\(title)中断，请确认后重试。"
        flush()
        #if canImport(UIKit)
        leases[key] = UIApplication.shared.beginBackgroundTask(withName: title) { [weak self] in
            Task { @MainActor in
                guard self?.ids[key] == id else { return }
                self?.cancel(key, expired: true)
            }
        }
        #endif
        tasks[key] = Task {
            guard ids[key] == id, !Task.isCancelled else { return }
            do {
                let apply = try await operation()
                guard ids[key] == id, !Task.isCancelled else { return }
                apply(&state)
                state.interrupted[key] = nil
            } catch {
                guard ids[key] == id else { return }
                state.interrupted[key] = error.localizedDescription
            }
            finish(key)
        }
    }

    func generate(_ key: String, title: String, model: String,
                  operation: @escaping @MainActor () async throws -> String) {
        start(key, title: title) {
            let text = try await operation()
            return { state in
                state.results[key] = AIResult(text: text, model: model)
                if state.results.count > 90, let oldest = state.results.min(by: { $0.value.date < $1.value.date }) {
                    state.results[oldest.key] = nil
                }
            }
        }
    }
}
