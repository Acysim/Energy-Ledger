import SwiftUI

private struct Suggestion: Decodable {
    let name: String
    let minute, duration, tier: Int
    let restore: Bool
}

extension AIJobs {
    func parse(_ day: Date, book: Book, online: Bool) {
        let text = state.batchInput
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        edit { state in
            state.batchDay = day
            state.batchRows = []
            state.batchStatus = ""
            state.interrupted["一句话补录"] = nil
        }
        if !online {
            let rows = LocalParser.parse(text, day: day, book: book, retainUnknown: true)
            edit { state in
                state.batchRows = rows
                state.batchStatus = rows.isEmpty ? "请用逗号分隔活动，写明名称和时长。" : "请检查有无漏记的片段。"
            }
            return
        }
        let ai = AI.current
        start("一句话补录", title: "补录") {
            do {
                let options = book.active.map(\.name).joined(separator: "、")
                let prompt = """
                拆分活动为纯 JSON 数组，每项字段 name 从这组选取：\(options)。没有匹配时原样保留活动名称，不要省略该项。
                minute 为开始时间距零点分钟数（主睡眠用醒来时间），duration 为持续分钟数，tier 为体感 1/2/3，restore 为恢复布尔值。
                """
                let result = try await ai.chat(prompt, input: text)
                guard let payload = AIText.extractJSON(result, opening: "[", closing: "]") else {
                    throw ServiceError("AI 未返回有效的 JSON 数组。")
                }
                let items = try JSONDecoder().decode([Suggestion].self, from: payload)
                guard (1...100).contains(items.count) else { throw ServiceError("未识别活动或条目过多。") }
                let rows = try items.map { suggestion in
                    let match = book.active.first(where: { $0.name == suggestion.name })
                    let t = match ?? Template(.read)
                    guard (0..<1440).contains(suggestion.minute), (1...1440).contains(suggestion.duration),
                          (1...3).contains(suggestion.tier),
                          let time = Calendar.current.date(byAdding: .minute, value: suggestion.minute, to: day) else {
                        throw ServiceError("AI 条目无效。")
                    }
                    var row = t.draft(ending: time, cutoff: book.cutoff)
                    if match == nil { row.unmatched = suggestion.name; row.note = suggestion.name }
                    row.minutes = suggestion.duration
                    row.start = t.kind == .sleep ? time.addingTimeInterval(-Double(row.minutes * 60)) : time
                    row.tier = suggestion.tier
                    if t.dual { row.restore = suggestion.restore }
                    return row
                }
                return { $0.batchRows = rows }
            } catch {
                try Task.checkCancellation()
                let message = error.localizedDescription
                let local = LocalParser.parse(text, day: day, book: book, retainUnknown: true)
                return { state in
                    state.batchStatus = message + " 已尝试离线解析，放弃候选后可重新请求 AI。"
                    state.batchRows = local
                }
            }
        }
    }
}

struct BatchView: View {
    @EnvironmentObject var ledger: Ledger
    @EnvironmentObject private var batch: AIJobs
    private var busy: Bool { batch.running.contains("一句话补录") }
    @State private var excluded = Set<UUID>()
    @State private var draft: Entry?
    @State private var creatingActivity: Template?
    @State private var manual = false
    let day: Date
    var onCommitted: (Date) -> Void = { _ in }

    private func isChecked(_ row: Entry) -> Bool {
        row.unmatched == nil && !excluded.contains(row.id)
    }

    private func isStale(_ row: Entry) -> Bool {
        row.cutoff != ledger.book.cutoff || !ledger.book.active.contains(where: { $0 == row.template }) ||
            ledger.entries.contains(where: { $0.id == row.id })
    }

    private var selectedRows: [Entry] {
        batch.state.batchRows.filter { isChecked($0) }
    }

    private var hasStaleSelected: Bool {
        selectedRows.contains { isStale($0) }
    }

    var body: some View {
        Form {
            Picker("模式", selection: $manual) {
                Text("一句话批量补录").tag(false)
                Text("标准手动补录").tag(true)
            }.pickerStyle(.segmented)
            if manual {
                Section("快捷入口") {
                    Button {
                        let clock = Calendar.current
                        let yesterday = clock.date(byAdding: .day, value: -1, to: day) ?? day
                        let start = clock.date(bySettingHour: 23, minute: 0, second: 0, of: yesterday) ?? yesterday
                        let tpl = ledger.book.catalog.first { $0.id == Activity.sleep.id } ?? Template(.sleep)
                        var sleepDraft = tpl.draft(ending: start.addingTimeInterval(Double(tpl.minutes * 60)), cutoff: ledger.book.cutoff)
                        sleepDraft.start = start
                        sleepDraft.wake = start.addingTimeInterval(Double(tpl.minutes * 60))
                        draft = sleepDraft
                    } label: {
                        Label("补记昨晚主睡眠 · 23:00 开始", systemImage: "moon.stars.fill")
                    }.tint(Palette.sleep)
                    Button {
                        creatingActivity = .custom("")
                    } label: {
                        Label("新建自定义活动", systemImage: "plus.circle")
                    }.tint(Palette.blue)
                }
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
                    TextField("上午学两小时数学很累，午睡半小时", text: Binding(get: { batch.state.batchInput }, set: { batch.input($0) }), axis: .vertical).lineLimit(3...8).disabled(busy || !batch.state.batchRows.isEmpty)
                    HStack {
                        Button("离线解析") { excluded.removeAll(); batch.parse(day, book: ledger.book, online: false) }
                        Spacer()
                        Button("AI 解析") { excluded.removeAll(); batch.parse(day, book: ledger.book, online: true) }.primaryAction()
                    }.buttonStyle(.bordered).disabled(batch.state.batchInput.isEmpty || busy || !batch.state.batchRows.isEmpty)
                    Text("AI 解析会将输入和活动名称发送到已配置的服务。").font(.caption)
                    if busy {
                        ProgressView("解析中，可以切换页面")
                        Button("取消解析") { batch.cancel("一句话补录") }
                    } else if let error = batch.state.interrupted["一句话补录"] {
                        AiErrorBanner(message: error)
                    }
                    if let date = batch.state.batchDay, date != day {
                        Text("原任务日期为 " + Book.key(date) + "，重新解析将使用首页当前日期。").font(.caption)
                    }
                    if !batch.state.batchRows.isEmpty {
                        Button("放弃候选，重新编辑") {
                            excluded.removeAll()
                            batch.edit { $0.batchRows = []; $0.batchStatus = "" }
                        }
                    }
                    if !batch.state.batchStatus.isEmpty { Text(batch.state.batchStatus) }
                }
                if !batch.state.batchRows.isEmpty {
                    Section("核对候选 · 勾选要记入的条目，点按可编辑") {
                        ForEach(batch.state.batchRows) { row in
                            VStack(alignment: .leading, spacing: 6) {
                                HStack(alignment: .top, spacing: 10) {
                                    Button {
                                        if excluded.contains(row.id) { excluded.remove(row.id) }
                                        else { excluded.insert(row.id) }
                                    } label: {
                                        Image(systemName: isChecked(row) ? "checkmark.circle.fill" : "circle")
                                            .foregroundStyle(row.unmatched != nil ? Color.secondary.opacity(0.4) : (isChecked(row) ? Palette.pink : Color.secondary))
                                            .font(.title3)
                                    }.buttonStyle(.plain).disabled(row.unmatched != nil)
                                    if let part = row.unmatched {
                                        VStack(alignment: .leading, spacing: 2) {
                                            Label("未匹配（默认跳过）· " + part, systemImage: "questionmark.circle")
                                                .foregroundStyle(.orange).font(.subheadline)
                                            Text("可在下方为其指定活动，或保持未勾选直接跳过。").font(.caption2).foregroundStyle(.secondary)
                                        }
                                    } else {
                                        Button { draft = row } label: {
                                            VStack(alignment: .leading, spacing: 4) {
                                                Text("\(row.title) · \(row.minutes) 分钟 · \(row.restore ? "恢复" : "消耗")")
                                                    .foregroundStyle(row.restore ? Palette.green : Palette.pink)
                                                Text("\(row.start.formatted(date: .abbreviated, time: .shortened)) · 体感 \(row.tier)")
                                                    .font(.caption).foregroundStyle(.secondary)
                                            }.frame(maxWidth: .infinity, alignment: .leading)
                                        }.buttonStyle(.plain)
                                    }
                                }
                                HStack {
                                    Menu(row.unmatched == nil ? "更换活动" : "指定活动") {
                                        ForEach(ledger.book.active) { t in
                                            Button(t.name) {
                                                excluded.remove(row.id)
                                                batch.edit { state in
                                                    if let i = state.batchRows.firstIndex(where: { $0.id == row.id }) {
                                                        state.batchRows[i] = row.rematched(to: t, cutoff: ledger.book.cutoff)
                                                    }
                                                }
                                            }
                                        }
                                        Button("移除这条", role: .destructive) {
                                            excluded.remove(row.id)
                                            batch.edit { $0.batchRows.removeAll { $0.id == row.id } }
                                        }
                                    }.font(.caption).buttonStyle(.borderless)
                                    if isChecked(row) && isStale(row) {
                                        Text("设置已变，请重选活动").font(.caption2).foregroundStyle(.orange)
                                    }
                                }
                            }.padding(.vertical, 2)
                        }.onDelete { indices in
                            for i in indices where i < batch.state.batchRows.count { excluded.remove(batch.state.batchRows[i].id) }
                            batch.edit { $0.batchRows.remove(atOffsets: indices) }
                        }
                        if hasStaleSelected {
                            Text("已勾选条目中存在日切或活动配置变更，请先重选活动或取消勾选。").foregroundStyle(.orange).font(.caption)
                        }
                        Button("确认记入已选 \(selectedRows.count) 笔") {
                            let toSave = selectedRows
                            guard !toSave.isEmpty else { return }
                            let focusDay = toSave.map(\.day).max() ?? day
                            if ledger.update({ $0.record(toSave) }) {
                                excluded.removeAll()
                                batch.edit {
                                    $0.batchRows = []
                                    $0.batchInput = ""
                                    $0.batchDay = nil
                                    $0.batchStatus = "已保存 \(toSave.count) 笔，可在首页撤销本批。"
                                }
                                onCommitted(focusDay)
                            }
                        }.primaryAction().disabled(busy || selectedRows.isEmpty || hasStaleSelected || ledger.locked)
                    }
                }
            }
        }.ledgerSurface().navigationTitle("补录").navigationBarTitleDisplayMode(.inline)
        .sheet(item: $draft) { row in
            Editor(item: row) { updated in
                if manual {
                    guard ledger.save(updated) else { return }
                    draft = nil
                    onCommitted(updated.day)
                } else {
                    if let i = batch.state.batchRows.firstIndex(where: { $0.id == row.id }) {
                        batch.edit { $0.batchRows[i] = updated }
                    }
                    draft = nil
                }
            }
        }
        .sheet(item: $creatingActivity) { ActivityEditor(t: $0) }
    }
}
