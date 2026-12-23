import Foundation

@main
struct JobChecks {
    @MainActor static func main() async throws {
        let url = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url) }
        let jobs = AIJobs(url: url)
        jobs.input("读书 40 分钟")
        jobs.edit { $0.batchRows = [Entry(.read, ending: .now)] }
        jobs.generate("report", title: "复盘", model: "mock") {
            try await Task.sleep(for: .seconds(5))
            return "stale"
        }
        jobs.generate("report", title: "复盘", model: "mock") { fatalError("duplicate request") }
        let interrupted = AIJobs(url: url)
        precondition(interrupted.state.interrupted["report"] != nil)
        precondition(interrupted.state.batchRows.count == 1 && interrupted.state.batchInput == "读书 40 分钟")
        await Task.yield()
        jobs.cancel("report", expired: true)
        precondition(jobs.state.interrupted["report"]?.contains("后台") == true)
        jobs.generate("report", title: "复盘", model: "mock") { "new" }
        jobs.generate("warm", title: "提醒酱", model: "mock") { "hello" }
        for _ in 0..<100 where !jobs.running.isEmpty {
            try await Task.sleep(for: .milliseconds(10))
        }
        let restored = AIJobs(url: url)
        precondition(jobs.running.isEmpty && restored.state.interrupted.isEmpty)
        precondition(restored.state.results["report"]?.text == "new")
        precondition(restored.state.results["warm"]?.text == "hello")
        precondition(cacheKey(["a","bc"]) != cacheKey(["ab","c"]))
        print("Duplicate, interruption, expiry, retry, stale result and persistence checks passed")
    }
}
