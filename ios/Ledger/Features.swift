import SwiftUI

struct SettingsLinks: View {
    @EnvironmentObject var ledger: Ledger
    let day: Date
    var body: some View {
        Section("个性化") {
            NavigationLink("活动管理与学习模型") { CatalogView() }
            NavigationLink("提醒酱 · 人设与头像") { PersonaView(person: ledger.book.persona) }
            NavigationLink("AI 服务与模型") { AISettings() }
            NavigationLink("屏幕记账与睡眠采集") { CollectionView(day: day) }
            NavigationLink("换日时间") { CutoffView(minutes: ledger.book.cutoff) }
        }.disabled(ledger.locked)
        Section("体验") {
            Button("追加三天演示数据") {
                let calendar = Calendar.current
                var drafts: [Entry] = []
                for offset in -3 ... -1 {
                    guard let date = calendar.date(byAdding: .day, value: offset, to: day) else { continue }
                    for (kind, hour) in [(Activity.sleep, 8), (.study, 11), (.meal, 12), (.nap, 13), (.work, 17), (.walk, 19)] {
                        guard let end = calendar.date(bySettingHour: hour, minute: 0, second: 0, of: date) else { continue }
                        var item = Entry(kind, ending: end)
                        item.tier = -offset
                        item.note = "演示记录"
                        drafts.append(item)
                    }
                }
                ledger.update { $0.record(drafts) }
            }.disabled(ledger.locked || ledger.entries.contains { $0.note == "演示记录" })
            Text("在选定日期之前追加，可在账本页撤销。").font(.footnote)
        }
    }
}

struct CutoffView: View {
    @EnvironmentObject var ledger: Ledger
    @Environment(\.dismiss) var dismiss
    @State var minutes: Int
    var body: some View {
        Form {
            Stepper(String(format: "每日 %02d:%02d 换日", minutes / 60, minutes % 60),
                    value: $minutes, in: 0...480, step: 1)
            Slider(value: Binding(get: { Double(minutes) }, set: { minutes = Int($0) }), in: 0...480, step: 15)
            Text("仅影响新记录，历史记录保留记账时的换日时间。")
            Button("保存") { if ledger.update({ $0.cutoff = minutes }) { dismiss() } }
        }.ledgerSurface().navigationTitle("换日时间")
    }
}

struct CatalogView: View {
    @EnvironmentObject var ledger: Ledger
    @State private var draft: Template?
    @State private var query = ""
    var body: some View {
        List {
            ForEach(ledger.book.catalog.filter { query.isEmpty || $0.name.localizedCaseInsensitiveContains(query) || ($0.category ?? "").localizedCaseInsensitiveContains(query) }) { t in
                Button { draft = t } label: {
                    HStack {
                        Label(t.name, systemImage: t.isPinned && !t.archived ? "pin.fill" : t.kind.preset.icon)
                        Spacer()
                        Text(t.archived ? "已归档" : "\(t.minutes) 分钟").foregroundStyle(.secondary)
                    }
                }.moveDisabled(!query.isEmpty)
            }.onMove { from, to in guard query.isEmpty else { return }; ledger.update { $0.catalog.move(fromOffsets: from, toOffset: to) } }
        }
        .searchable(text: $query, prompt: "活动名称或分类")
        .navigationTitle("活动管理")
        .toolbar {
            EditButton()
            Button("新增", systemImage: "plus") { draft = .custom("") }
        }
        .sheet(item: $draft) { ActivityEditor(t: $0) }
    }
}

struct ActivityEditor: View {
    @EnvironmentObject var ledger: Ledger
    @Environment(\.dismiss) var dismiss
    @State var t: Template
    @State private var resets = Set<Bool>()
    var body: some View {
        NavigationStack {
            Form {
                TextField("活动名称", text: $t.name)
                TextField("自定义分类", text: Binding(get: { t.category ?? "" }, set: { t.category = $0 }))
                Stepper("默认 \(t.minutes) 分钟", value: $t.minutes, in: 1...1440)
                Slider(value: Binding(get: { Double(t.minutes) }, set: { t.minutes = Int($0) }), in: 1...1440, step: 1)
                if t.kind != .sleep {
                    Toggle("默认恢复", isOn: $t.restore)
                    Toggle("允许切换消耗和恢复", isOn: $t.dual)
                    Section("消耗权重") {
                        Text("脑力 \(Int(t.mental * 100))% · 体力 \(Int(t.physical * 100))% · 情绪 \(max(0, Int((1 - t.mental - t.physical) * 100)))%")
                        Slider(value: $t.mental, in: 0...1, step: 0.05).accessibilityLabel("脑力")
                            .onChange(of: t.mental) { _, value in t.physical = min(t.physical, 1 - value) }
                        Slider(value: $t.physical, in: 0...1, step: 0.05).accessibilityLabel("体力")
                            .onChange(of: t.physical) { _, value in t.mental = min(t.mental, 1 - value) }
                    }
                    Section("当前学习费率") {
                        ForEach(t.dual ? [false,true] : [t.restore], id: \.self) { restore in
                            ModelHistory(template: t, restore: restore)
                            Toggle(restore ? "保存时重置恢复费率" : "保存时重置消耗费率",
                                   isOn: Binding(get: { resets.contains(restore) }, set: { value in
                                if value { resets.insert(restore) } else { resets.remove(restore) }
                            }))
                        }
                    }
                }
                Toggle("首页速记", isOn: Binding(get: { t.isPinned }, set: { t.pinned = $0 }))
                Text("首页按活动顺序展示前六个已置顶且未归档的活动。").font(.caption).foregroundStyle(.secondary)
                Toggle("归档，保留历史流水", isOn: $t.archived)
            }.navigationTitle("活动设置")
            .toolbar {
                Button("保存") {
                    if ledger.update({ book in
                        if let i = book.catalog.firstIndex(where: { $0.id == t.id }) { book.catalog[i] = t }
                        else { book.catalog.append(t) }
                        for direction in resets {
                            var target = t.draft(ending: .now, cutoff: book.cutoff)
                            target.restore = direction
                            if book.trackResets == nil { book.trackResets = [:] }
                            book.trackResets?[target.track] = Date()
                        }
                    }) { dismiss() }
                }.disabled(!t.valid || ledger.book.catalog.contains { $0.id != t.id && $0.name == t.name })
            }
        }
    }
}

struct ModelHistory: View {
    @EnvironmentObject var ledger: Ledger
    let template: Template
    let restore: Bool

    private var model: (String, [String]) {
        var row = template.draft(ending: .now, cutoff: ledger.book.cutoff)
        row.restore = restore
        var history: [String] = []
        let since = ledger.book.resetDate(row)
        let stats = Report.learning(for: row, history: ledger.entries, since: since) { date, from, to in
            history.append("\(Book.key(date))  \(amount(from)) → \(amount(to))")
        }
        let confidence = stats.count < 3 ? "低" : (stats.count >= 10 && stats.error <= (restore ? 17 : 18) * 0.25 ? "高" : "中")
        if since != .distantPast { history.insert("\(Book.key(since)) 重置费率", at: 0) }
        return (String(format: "%.2f · %d 笔 · 误差 %.2f · 置信度 %@", stats.rate, stats.count, stats.error, confidence), history)
    }

    var body: some View {
        let data = model
        DisclosureGroup {
            if data.1.isEmpty { Text("暂无校准记录") }
            ForEach(data.1.indices.reversed(), id: \.self) { i in Text(data.1[i]).font(.caption.monospacedDigit()) }
        } label: {
            VStack(alignment: .leading) {
                Text(restore ? "恢复 · 学习明细" : "消耗 · 学习明细")
                Text(data.0).font(.caption).foregroundStyle(.secondary)
            }
        }
    }
}

struct Rhythm: View {
    let report: Report
    let day: Date
    @EnvironmentObject var ledger: Ledger
    var body: some View {
        let totals = Dictionary(grouping: report.lines.filter { $0.entry.screen != nil },
                                by: { $0.entry.title }).mapValues { $0.reduce(0) { $0 + $1.entry.minutes } }
        VStack(alignment: .leading, spacing: 8) {
            Text("节奏与屏幕时间").font(.subheadline.bold())
            Canvas { context, size in
                let calendar = Calendar.current
                let start = calendar.date(bySettingHour: ledger.book.cutoff / 60, minute: ledger.book.cutoff % 60, second: 0, of: day) ?? day
                let end = calendar.date(byAdding: .day, value: 1, to: start) ?? start.addingTimeInterval(86400)
                let unit = size.width / end.timeIntervalSince(start)
                for row in report.lines.map(\.entry) {
                    let color: Color = row.activity == .sleep ? Palette.sleep : (row.restore ? Palette.green : Palette.pink)
                    let rect = CGRect(x: row.start.timeIntervalSince(start) * unit, y: 0,
                                      width: max(1, row.end.timeIntervalSince(row.start) * unit), height: size.height)
                    context.fill(Path(rect), with: .color(color))
                }
            }.frame(height: 12).background(.quaternary).clipShape(Capsule())
            HStack {
                Text(String(format: "%02d:%02d 起",ledger.book.cutoff / 60,ledger.book.cutoff % 60))
                Spacer()
                Text("睡眠").foregroundStyle(Palette.sleep)
                Text("消耗").foregroundStyle(Palette.pink)
                Text("恢复").foregroundStyle(Palette.green)
            }.font(.caption)
            if let sleep = report.sleep {
                DisclosureGroup("主睡眠 · \(sleep.minutes) 分钟") {
                    if let bed = sleep.bedtime {
                        LabeledContent("上床", value: bed.formatted(date: .abbreviated, time: .shortened))
                    }
                    if let count = sleep.interruptions { LabeledContent("睡眠中断", value: "\(count) 次") }
                    LabeledContent("入睡", value: sleep.start.formatted(date: .abbreviated, time: .shortened))
                    LabeledContent("醒来", value: sleep.end.formatted(date: .abbreviated, time: .shortened))
                    let gap = max(0, Int(sleep.end.timeIntervalSince(sleep.start) / 60) - sleep.minutes)
                    LabeledContent("时段内未计入时间", value: "\(gap) 分钟")
                    let since = Calendar.current.date(byAdding: .day, value: -7, to: day) ?? day
                    let nights = ledger.entries.filter { $0.activity == .sleep && $0.day >= since && $0.day < day }
                    let values = Dictionary(grouping: nights, by: \.day).values.compactMap { Report($0).sleep?.minutes }
                    if !values.isEmpty {
                        LabeledContent("前七天平均", value: "\(values.reduce(0,+) / values.count) 分钟")
                    }
                }
            }
            if !totals.isEmpty {
                DisclosureGroup("屏幕时间 · \(totals.values.reduce(0,+)) 分钟") {
                    ForEach(totals.keys.sorted { totals[$0, default: 0] > totals[$1, default: 0] }, id: \.self) { name in
                        LabeledContent(name, value: "\(totals[name, default: 0]) 分钟")
                    }
                }
            }
        }.font(.subheadline)
    }
}

struct Calibration: View {
    @EnvironmentObject var ledger: Ledger
    let day: Date
    let report: Report
    var body: some View {
        let key = Book.key(day)
        Section("睡前 1 秒校准") {
            Text("今天账本算得准不准？").font(.headline)
            Text("和真实体感相比，剩余精力估算值如何？").font(.subheadline).foregroundStyle(.secondary)
            Picker("体感", selection: Binding(get: { ledger.book.feedback[key] ?? 2 }, set: { answer in
                ledger.update { $0.feedback[key] = answer == 2 ? nil : answer }
            })) {
                Text("偏高").tag(1)
                Text("刚好").tag(0)
                Text("偏低").tag(-1)
                Text("未评").tag(2)
            }.pickerStyle(.segmented).disabled(day != ledger.book.day(.now) || ledger.locked)
            Text("同日改选会替换上次反馈。下次换日后的消耗系数 \(ledger.book.scale(), specifier: "%.2f")。")
                .font(.footnote)
        }
    }
}
