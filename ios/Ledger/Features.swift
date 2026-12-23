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
    var body: some View {
        List {
            ForEach(ledger.book.catalog) { t in
                Button { draft = t } label: {
                    HStack {
                        Label(t.name, systemImage: t.isPinned && !t.archived ? "pin.fill" : t.kind.preset.icon)
                        Spacer()
                        Text(t.archived ? "已归档" : "\(t.minutes) 分钟").foregroundStyle(.secondary)
                    }
                }
            }.onMove { from, to in ledger.update { $0.catalog.move(fromOffsets: from, toOffset: to) } }
        }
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
    @State private var reset = false
    var body: some View {
        NavigationStack {
            Form {
                TextField("活动名称", text: $t.name)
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
                            LabeledContent(restore ? "恢复" : "消耗", value: rate(restore))
                        }
                        Toggle("保存时重置学习记录", isOn: $reset)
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
                        if reset { book.resets[t.id] = Date() }
                    }) { dismiss() }
                }.disabled(!t.valid || ledger.book.catalog.contains { $0.id != t.id && $0.name == t.name })
            }
        }
    }
    func rate(_ restore: Bool) -> String {
        var row = t.draft(ending: .now, cutoff: ledger.book.cutoff)
        row.restore = restore
        let stats = Report.learning(for: row, history: ledger.entries, since: ledger.book.resets[row.key] ?? .distantPast)
        let confidence = stats.count < 3 ? "低" : (stats.count >= 10 && stats.error <= (restore ? 17 : 18) * 0.25 ? "高" : "中")
        return String(format: "%.2f · %d 笔 · 误差 %.2f · 置信度 %@", stats.rate, stats.count, stats.error, confidence)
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

struct Analysis: View {
    @EnvironmentObject var ledger: Ledger
    let day: Date
    let report: Report
    @State private var range = 7
    var body: some View {
        let top = report.lines.filter { $0.delta < 0 }.min { $0.delta < $1.delta }
        let coverage = report.drain > 0 ? String(format: "%.0f%%", report.recovery / report.drain * 100) : "无消耗"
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
        Section("今日分析 · \(report.lines.count) 笔") {
            Text("01｜精力都花哪儿了？\n" + (top.map { "单笔消耗最高的是\($0.entry.title)，共 \(Int(-$0.delta.rounded())) 点。" } ?? "暂无消耗记录。"))
            DrainBreakdown(report: report)
            Text("02｜今天的问题出在哪里？\n恢复覆盖率 \(coverage)。" + (report.energy < 35 ? "日末余量较低。" : "目前还有一些余量。"))
            Text("03｜明天怎么调整？\n" + ((top?.entry.minutes ?? 0) > 90 ? "尝试拆分消耗最高的任务，中间留一段休息。" : "在主要任务后预留一段散步或放松时间。"))
            Text("04｜数据可信度\n" + (report.sleep == nil ? "缺少主睡眠，按默认上限计算。" : "已计入主睡眠。漏记的活动仍会影响估算。"))
            AIComment(report: report, detailed: true)
                .padding(12).frame(maxWidth: .infinity, alignment: .leading)
                .background(Palette.blue.opacity(0.09), in: RoundedRectangle(cornerRadius: 12))
        }
        Section("阶段趋势") {
            Picker("周期", selection: $range) { Text("7 天").tag(7); Text("30 天").tag(30) }.pickerStyle(.segmented)
            let first = Calendar.current.date(byAdding: .day, value: 1 - range, to: day) ?? day
            let rows = ledger.entries.filter { $0.day >= first && $0.day <= day }
            let reports = Dictionary(grouping: rows, by: \.day).values.map { Report($0) }
            Text("有记录 \(reports.count) 天 · 平均日末精力 \(reports.reduce(0) { $0 + $1.energy } / Double(max(1, reports.count)), specifier: "%.1f")")
            let nights = reports.compactMap { $0.sleep?.minutes }
            if !nights.isEmpty { Text("平均主睡眠 \(nights.reduce(0,+) / nights.count) 分钟") }
        }
    }
}
