import SwiftUI

private struct Suggestion: Decodable {
    let name: String
    let minute, duration, tier: Int
    let restore: Bool
}

@MainActor
final class BatchModel: ObservableObject {
    @Published var input = ""
    @Published var rows: [Entry] = []
    @Published var status = ""
    @Published var busy = false

    func parse(_ day: Date, book: Book, online: Bool) {
        let text = input
        busy = true
        status = ""
        Task {
            defer { busy = false }
            if online {
                do {
                    let options = book.active.map(\.name).joined(separator: "、")
                    let prompt = """
                    拆分活动为纯 JSON 数组，每项字段 name 从这组选取：\(options)。
                    minute 为开始时间距零点分钟数（主睡眠用醒来时间），duration 为持续分钟数，tier 为体感 1/2/3，restore 为恢复布尔值。
                    """
                    let result = try await AI.current.chat(prompt, input: text)
                    guard let a = result.firstIndex(of: "["), let b = result.lastIndex(of: "]"), a < b else {
                        throw ServiceError("AI 未返回数组。")
                    }
                    let items = try JSONDecoder().decode([Suggestion].self, from: Data(result[a...b].utf8))
                    guard (1...100).contains(items.count) else { throw ServiceError("未识别活动或条目过多。") }
                    rows = try items.map { suggestion in
                        guard let t = book.active.first(where: { $0.name == suggestion.name }),
                              (0..<1440).contains(suggestion.minute), (1...1440).contains(suggestion.duration),
                              (1...3).contains(suggestion.tier),
                              let time = Calendar.current.date(byAdding: .minute, value: suggestion.minute, to: day) else {
                            throw ServiceError("AI 条目无效。")
                        }
                        var row = t.draft(ending: time, cutoff: book.cutoff)
                        row.minutes = suggestion.duration
                        row.start = t.kind == .sleep ? time.addingTimeInterval(-Double(row.minutes * 60)) : time
                        row.tier = suggestion.tier
                        if t.dual { row.restore = suggestion.restore }
                        return row
                    }
                    return
                } catch { status = error.localizedDescription + " 已尝试离线解析。" }
            }
            rows = LocalParser.parse(text, day: day, book: book)
            if rows.isEmpty { status += " 请用逗号分隔活动，写明名称和时长。" }
        }
    }
}

struct BatchView: View {
    @EnvironmentObject var ledger: Ledger
    @StateObject private var batch = BatchModel()
    @State private var draft: Entry?
    @State private var manual = false
    let day: Date
    var body: some View {
        Form {
            Picker("模式", selection: $manual) {
                Text("一句话批量补录").tag(false)
                Text("标准手动补录").tag(true)
            }.pickerStyle(.segmented)
            if manual {
                Section("选择活动 · \(Book.key(day))") {
                    ForEach(ledger.book.active) { t in
                        Button {
                            let clock = Calendar.current
                            let end = clock.date(bySettingHour: t.kind == .sleep ? 8 : 12, minute: 0, second: 0, of: day) ?? day
                            draft = t.draft(ending: min(end, Date()), cutoff: ledger.book.cutoff)
                        } label: {
                            HStack {
                                Label(t.name, systemImage: t.kind.preset.icon)
                                Spacer()
                                Text("\(t.minutes) 分钟").foregroundStyle(.secondary)
                            }
                        }.tint(t.restore ? Palette.green : Palette.pink)
                    }
                }
            } else {
            Section("补录到 \(Book.key(day)) · 在首页切换日期") {
                Text("描述做过的事").font(.headline)
                TextField("上午学两小时数学很累，午睡半小时", text: $batch.input, axis: .vertical).lineLimit(3...8)
                HStack {
                    Button("离线解析") { batch.parse(day, book: ledger.book, online: false) }
                    Spacer()
                    Button("AI 解析") { batch.parse(day, book: ledger.book, online: true) }.primaryAction()
                }.buttonStyle(.bordered).disabled(batch.input.isEmpty || batch.busy)
                Text("AI 解析会将输入和活动名称发送到已配置的服务。").font(.caption)
                if batch.busy { ProgressView() }
                if !batch.status.isEmpty { Text(batch.status) }
            }
            if !batch.rows.isEmpty {
                Section("请核对日期和时长 · 点按修改，左滑移除") {
                    ForEach(batch.rows) { row in
                        Button { draft = row } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("\(row.title) · \(row.minutes) 分钟 · \(row.restore ? "恢复" : "消耗")")
                                Text(row.start.formatted(date: .abbreviated, time: .shortened)).font(.caption)
                            }
                        }.tint(row.restore ? Palette.green : Palette.pink)
                    }.onDelete { batch.rows.remove(atOffsets: $0) }
                    Button("确认记入 \(batch.rows.count) 笔") {
                        if ledger.update({ $0.record(batch.rows) }) {
                            batch.rows = []
                            batch.input = ""
                            batch.status = "已保存，可在首页撤销本批。"
                        }
                    }.disabled(batch.busy || ledger.locked)
                }
            }
            }
        }.ledgerSurface().navigationTitle("补录").navigationBarTitleDisplayMode(.inline)
        .sheet(item: $draft) { row in
            Editor(item: row) { updated in
                if manual { guard ledger.save(updated) else { return } }
                else if let i = batch.rows.firstIndex(where: { $0.id == row.id }) { batch.rows[i] = updated }
                draft = nil
            }
        }
    }
}
