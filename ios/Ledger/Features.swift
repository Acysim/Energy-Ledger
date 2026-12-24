import SwiftUI

struct SettingsLinks: View {
    @EnvironmentObject var ledger: Ledger
    let day: Date
    @State private var showDirector = false
    var body: some View {
        Section("个性化") {
            NavigationLink("活动管理") { CatalogView() }
            NavigationLink("个人模型 · 学习与校准") { PersonalModelView(day: day) }
            NavigationLink("提醒酱 · 人设与头像") { PersonaView(person: ledger.book.persona) }
            NavigationLink("AI 服务与模型") { AISettings() }
            NavigationLink("屏幕记账与睡眠采集") { CollectionView(day: day) }
            NavigationLink("换日时间") { CutoffView(minutes: ledger.book.cutoff) }
        }.disabled(ledger.locked)
        Section("体验与预览") {
            Button("追加三天演示数据（含熬夜与跨日）") {
                ledger.update { $0.seedDemo(today: day) }
            }.disabled(ledger.locked || ledger.entries.contains { $0.note == "演示数据" || $0.note == "演示记录" })
            Button("宣传片导演模式") { showDirector = true }
            Text("演示数据会写入最近三天，可在首页撤销；导演模式仅做虚拟预览，不会写入账本。").font(.footnote)
        }
        .fullScreenCover(isPresented: $showDirector) {
            DirectorPreviewSheet()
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
    @State private var showArchived = false
    @State private var confirmingResetNames = false

    private func matches(_ t: Template) -> Bool {
        query.isEmpty || t.name.localizedCaseInsensitiveContains(query) || (t.category ?? "").localizedCaseInsensitiveContains(query)
    }

    var body: some View {
        let activeList = ledger.book.catalog.filter { !$0.archived && matches($0) }
        let archivedList = ledger.book.catalog.filter { $0.archived && matches($0) }
        let pinnedCount = ledger.book.active.filter(\.isPinned).count
        List {
            Section {
                ForEach(activeList) { t in
                    Button { draft = t } label: {
                        HStack {
                            Label(t.name, systemImage: t.isPinned ? "pin.fill" : t.kind.preset.icon)
                                .foregroundStyle(t.kind == .sleep ? Palette.sleep : (t.restore ? Palette.green : Palette.pink))
                            Spacer()
                            Text("\(t.minutes) 分钟").foregroundStyle(.secondary)
                        }
                    }.moveDisabled(!query.isEmpty)
                }.onMove { from, to in
                    guard query.isEmpty else { return }
                    ledger.update { book in
                        var active = book.catalog.filter { !$0.archived }
                        let archived = book.catalog.filter(\.archived)
                        active.move(fromOffsets: from, toOffset: to)
                        book.catalog = active + archived
                    }
                }
            } header: {
                Text("使用中 · 首页已置顶 \(min(6, pinnedCount))/6")
            }
            if !archivedList.isEmpty {
                Section {
                    DisclosureGroup("已归档活动（\(archivedList.count)）", isExpanded: $showArchived) {
                        ForEach(archivedList) { t in
                            Button { draft = t } label: {
                                HStack {
                                    Label(t.name, systemImage: t.kind.preset.icon).foregroundStyle(.secondary)
                                    Spacer()
                                    Text("已归档").font(.caption).foregroundStyle(.secondary)
                                }
                            }
                        }
                    }
                }
            }
            Section {
                Button("恢复默认预设名称") { confirmingResetNames = true }
            }
        }
        .searchable(text: $query, prompt: "活动名称或分类")
        .navigationTitle("活动管理")
        .toolbar {
            EditButton()
            Button("新增", systemImage: "plus") { draft = .custom("") }
        }
        .sheet(item: $draft) { ActivityEditor(t: $0) }
        .confirmationDialog("将内置预设恢复为默认名称？", isPresented: $confirmingResetNames, titleVisibility: .visible) {
            Button("恢复默认名称") { ledger.update { $0.resetPresetNames() } }
        } message: {
            Text("自定义活动和已有历史流水名称保持不变。")
        }
    }
}

struct ActivityEditor: View {
    @EnvironmentObject var ledger: Ledger
    @Environment(\.dismiss) var dismiss
    @State var t: Template
    @State private var resets = Set<Bool>()
    @State private var renameHistory = false
    @State private var confirmingDelete = false
    private var protectedSleep: Bool { t.id == Activity.sleep.id || t.id == Activity.nap.id }
    private var normalizedName: String { t.name.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var originalTemplate: Template? { ledger.book.catalog.first { $0.id == t.id } }
    private var duplicateName: Bool {
        let candidate = normalizedName.lowercased()
        guard !candidate.isEmpty else { return false }
        return ledger.book.catalog.contains {
            $0.id != t.id && $0.name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == candidate
        }
    }
    private var otherPinnedCount: Int {
        ledger.book.active.filter { $0.id != t.id && $0.isPinned }.count
    }
    private var canPin: Bool { t.isPinned || otherPinnedCount < 6 }
    private var historyCount: Int { ledger.book.entryCount(for: t) }
    private var nameChanged: Bool {
        guard let original = originalTemplate else { return false }
        return original.name.trimmingCharacters(in: .whitespacesAndNewlines) != normalizedName
    }
    var body: some View {
        NavigationStack {
            Form {
                TextField("活动名称", text: $t.name)
                if nameChanged && historyCount > 0 {
                    Toggle("同步更新 \(historyCount) 笔历史流水名称", isOn: $renameHistory)
                }
                TextField("自定义分类", text: Binding(get: { t.category ?? "" }, set: { t.category = $0 }))
                if protectedSleep {
                    LabeledContent("默认时长", value: "\(t.minutes) 分钟")
                    Text("主睡眠与午休为核心恢复活动，不可修改默认时长、方向或归档。").font(.caption).foregroundStyle(.secondary)
                } else {
                    Stepper("默认 \(t.minutes) 分钟", value: $t.minutes, in: 1...1440)
                    Slider(value: Binding(get: { Double(t.minutes) }, set: { t.minutes = Int($0) }), in: 1...1440, step: 1)
                }
                if t.kind != .sleep {
                    if !protectedSleep {
                        Toggle("默认恢复", isOn: $t.restore)
                        Toggle("允许切换消耗和恢复", isOn: $t.dual)
                    }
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
                Section("首页快捷") {
                    Toggle("首页速记置顶", isOn: Binding(get: { t.isPinned }, set: { t.pinned = $0 }))
                        .disabled(!canPin || t.archived)
                    Text(canPin ? "首页最多置顶 6 项常用活动（当前已置顶 \(otherPinnedCount + (t.isPinned && !t.archived ? 1 : 0))/6）。" : "首页已置顶满 6 项，请先取消其他活动的置顶。")
                        .font(.caption).foregroundStyle(.secondary)
                }
                if !protectedSleep {
                    Section("管理") {
                        Toggle("归档，保留历史流水", isOn: Binding(get: { t.archived }, set: { archived in
                            t.archived = archived
                            if archived { t.pinned = false }
                        }))
                        if originalTemplate != nil && ledger.book.canDelete(t) {
                            Button("永久删除自定义活动", role: .destructive) { confirmingDelete = true }
                        } else if originalTemplate != nil && historyCount > 0 {
                            Text("该活动已有 \(historyCount) 笔历史流水，仅支持归档以保留统计。").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
            }.navigationTitle("活动设置")
            .toolbar {
                Button("保存") {
                    var clean = t
                    clean.name = normalizedName
                    if let category = clean.category?.trimmingCharacters(in: .whitespacesAndNewlines) {
                        clean.category = category.isEmpty ? nil : category
                    }
                    if protectedSleep { clean.archived = false }
                    if clean.archived { clean.pinned = false }
                    if ledger.update({ book in
                        if let i = book.catalog.firstIndex(where: { $0.id == clean.id }) { book.catalog[i] = clean }
                        else { book.catalog.append(clean) }
                        if renameHistory { book.renameTemplateHistory(id: clean.id, to: clean.name) }
                        for direction in resets {
                            var target = clean.draft(ending: .now, cutoff: book.cutoff)
                            target.restore = direction
                            if book.trackResets == nil { book.trackResets = [:] }
                            book.trackResets?[target.track] = Date()
                        }
                    }) { dismiss() }
                }.disabled(normalizedName.isEmpty || !t.valid || duplicateName)
            }
            .confirmationDialog("永久删除「\(normalizedName)」？", isPresented: $confirmingDelete, titleVisibility: .visible) {
                Button("永久删除", role: .destructive) {
                    if ledger.update({ _ = $0.deleteTemplate(t.id) }) { dismiss() }
                }
            } message: {
                Text("该自定义活动没有关联流水，删除后可在首页撤销恢复。")
            }
        }
    }
}

struct PersonalModelView: View {
    @EnvironmentObject var ledger: Ledger
    let day: Date
    @State private var resetTarget: (template: Template, restore: Bool)?

    var body: some View {
        let grouped = Dictionary(grouping: ledger.entries, by: \.day)
        let metrics = Insight(.day, through: day, grouped: grouped, onboarding: ledger.book.effectiveOnboarding)
        let items = ledger.book.active.filter { $0.kind != .sleep }
        List {
            Section("模型状态") {
                LabeledContent("当前阶段", value: metrics.stage)
                LabeledContent("有效记录天数", value: "\(metrics.active) 天（阶段样本 \(metrics.samples) 天）")
                LabeledContent("全局消耗系数", value: String(format: "%.2f", ledger.book.scale()))
                LabeledContent("睡前校准 · 预测刚好", value: "\(ledger.book.accurateCalibrationCount) 次")
                if metrics.isColdStart {
                    Text("记录满 8 天（且启用满 8 天）后解锁各活动个性化学习速率对比，目前使用安全先验值逐步学习。")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            Section("活动费率轨道") {
                ForEach(items) { tpl in
                    let directions = tpl.dual ? [false, true] : [tpl.restore]
                    ForEach(directions, id: \.self) { restore in
                        let row = { () -> Entry in
                            var e = tpl.draft(ending: .now, cutoff: ledger.book.cutoff)
                            e.restore = restore
                            return e
                        }()
                        let stats = Report.learning(for: row, history: ledger.entries, since: ledger.book.resetDate(row))
                        let prior = restore ? 17.0 : 18.0
                        let confidence = stats.count < 3 ? "低" : (stats.count >= 10 && stats.error <= prior * 0.25 ? "高" : "中")
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                HStack(spacing: 6) {
                                    Text(tpl.name).font(.subheadline.weight(.medium))
                                    Text(restore ? "恢复" : "消耗").font(.caption2)
                                        .padding(.horizontal, 5).padding(.vertical, 1)
                                        .background((restore ? Palette.green : Palette.pink).opacity(0.14), in: Capsule())
                                        .foregroundStyle(restore ? Palette.green : Palette.pink)
                                }
                                if metrics.isColdStart {
                                    Text("先验 \(Int(prior))/时 · 范围 \(restore ? "5–35" : "6–38") · 满 8 天解锁对比")
                                        .font(.caption).foregroundStyle(.secondary)
                                } else {
                                    Text(String(format: "当前 %.2f/时（先验 %d）· %d 笔 · 置信度 %@", stats.rate, Int(prior), stats.count, confidence))
                                        .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                                }
                            }
                            Spacer()
                            if !metrics.isColdStart && stats.count > 0 {
                                Button("重置") { resetTarget = (tpl, restore) }
                                    .font(.caption).buttonStyle(.bordered)
                            }
                        }
                    }
                }
            }
        }
        .ledgerSurface()
        .navigationTitle("个人模型")
        .confirmationDialog("重置该轨道的学习费率？", isPresented: Binding(get: { resetTarget != nil }, set: { if !$0 { resetTarget = nil } }),
                            titleVisibility: .visible) {
            if let target = resetTarget {
                Button("重置为先验费率", role: .destructive) {
                    ledger.update { book in
                        var row = target.template.draft(ending: .now, cutoff: book.cutoff)
                        row.restore = target.restore
                        if book.trackResets == nil { book.trackResets = [:] }
                        book.trackResets?[row.track] = Date()
                    }
                }
            }
        } message: {
            Text("仅重置此后记账的费率起点，不影响已保存的历史流水。")
        }
    }
}

struct DirectorPreviewSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var step = 0
    @State private var playing = false

    private var today: Date { Calendar.current.startOfDay(for: .now) }
    private var scenes: [(title: String, entry: Entry)] {
        let cal = Calendar.current
        let specs: [(String, Activity, Int, Bool, Double)] = [
            ("晨间学习", .study, 9, false, 24),
            ("午间休息", .nap, 12, true, 12),
            ("专注工作", .work, 14, false, 31),
            ("散步放松", .walk, 18, true, 14)
        ]
        return specs.map { label, kind, hour, restore, rate in
            let start = cal.date(bySettingHour: hour, minute: 0, second: 0, of: today) ?? today
            var tpl = Template(kind)
            tpl.name = label
            tpl.restore = restore
            var entry = tpl.draft(ending: start.addingTimeInterval(3600), cutoff: 240)
            entry.start = start
            entry.minutes = 60
            entry.restore = restore
            entry.rate = rate
            entry.scale = 1.0
            return (label, entry)
        }
    }

    var body: some View {
        let currentScenes = scenes
        let visible = Array(currentScenes.prefix(step + 1))
        let report = Report(visible.map(\.entry))
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Text("演示画面 · \(step + 1) / \(currentScenes.count)    \(visible.last?.title ?? "")")
                        .font(.subheadline).foregroundStyle(.secondary)
                    Summary(report: report).panel()
                    VStack(alignment: .leading, spacing: 10) {
                        Text("今日精力曲线").font(.headline)
                        EnergyChart(report: report, day: today, cutoff: 240)
                    }.panel()
                    Text("此处仅预览虚拟流水，个人账本和学习模型不会发生任何变化。")
                        .font(.footnote).foregroundStyle(.secondary)
                    HStack {
                        Button("上一幕") { playing = false; step = max(0, step - 1) }
                            .buttonStyle(.bordered).disabled(step == 0)
                        Spacer()
                        Button(playing ? "暂停" : "播放") {
                            if !playing && step == currentScenes.count - 1 { step = 0 }
                            playing.toggle()
                        }.primaryAction()
                        Spacer()
                        Button("下一幕") { playing = false; step = min(currentScenes.count - 1, step + 1) }
                            .buttonStyle(.bordered).disabled(step >= currentScenes.count - 1)
                    }
                }.padding()
            }
            .ledgerSurface()
            .navigationTitle("宣传片导演模式")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("退出") { dismiss() } }
            }
            .task(id: "\(playing)-\(step)") {
                guard playing else { return }
                do { try await Task.sleep(for: .milliseconds(2400)) } catch { return }
                if step == currentScenes.count - 1 { playing = false } else { step += 1 }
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
    var onOpenSleep: () -> Void = {}
    var onEditRule: (ScreenRule) -> Void = { _ in }
    @EnvironmentObject var ledger: Ledger
    @State private var showScreenApps = false

    private struct AppTotal: Identifiable {
        let id: String
        let name: String
        let minutes: Int
        let visits: Int
        let netEnergy: Double
        let rule: ScreenRule?
    }

    var body: some View {
        let rhythm = ledger.book.dayRhythm(for: day)
        let screenLines = report.lines.filter { $0.entry.screen != nil }
        let grouped = Dictionary(grouping: screenLines, by: { $0.entry.title })
        let totals: [AppTotal] = grouped.map { name, rows in
            let minutes = rows.reduce(0) { $0 + $1.entry.minutes }
            let net = rows.reduce(0.0) { $0 + $1.delta }
            let rule = rows.first.flatMap { ledger.book.ruleIndex(for: $0.entry) }.map { ledger.book.rules[$0] }
            return AppTotal(id: name, name: name, minutes: minutes, visits: rows.count, netEnergy: net, rule: rule)
        }.sorted { $0.minutes == $1.minutes ? $0.name < $1.name : $0.minutes > $1.minutes }

        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("24 小时节奏").font(.subheadline.bold())
                Spacer()
                if let sleep = report.sleep {
                    Button("睡眠详单") { onOpenSleep() }.font(.caption).buttonStyle(.borderless)
                        .foregroundStyle(Palette.sleep)
                        .accessibilityLabel("查看\(sleep.minutes)分钟主睡眠详单")
                }
            }
            GeometryReader { geo in
                Canvas { context, size in
                    for part in rhythm.parts {
                        let color: Color
                        switch part.kind {
                        case .sleep: color = Palette.sleep
                        case .nightDrain: color = Palette.nightDrain
                        case .drain: color = Palette.pink
                        case .restore: color = Palette.green
                        }
                        let x = CGFloat(part.start) * size.width
                        let w = max(CGFloat(1.5), CGFloat(part.end - part.start) * size.width)
                        context.fill(Path(CGRect(x: x, y: 0, width: w, height: size.height)), with: .color(color))
                    }
                }
                .background(.quaternary)
                .clipShape(Capsule())
                .contentShape(Rectangle())
                .onTapGesture { location in
                    let frac = max(0.0, min(1.0, Double(location.x / max(1, geo.size.width))))
                    let hitSleep = rhythm.parts.contains { $0.kind == .sleep && frac >= $0.start && frac < $0.end }
                    if hitSleep { onOpenSleep() }
                    else if !totals.isEmpty { showScreenApps.toggle() }
                }
            }.frame(height: 14)
            HStack {
                ForEach(["00:00", "06:00", "12:00", "18:00", "24:00"], id: \.self) { label in
                    if label != "00:00" { Spacer(minLength: 2) }
                    Text(label).font(.caption2.monospacedDigit()).foregroundStyle(.secondary)
                }
            }
            HStack(spacing: 10) {
                legendDot("睡眠", Palette.sleep)
                legendDot("熬夜", Palette.nightDrain)
                legendDot("消耗", Palette.pink)
                legendDot("恢复", Palette.green)
                Spacer()
            }.font(.caption2)
            if !totals.isEmpty {
                DisclosureGroup("屏幕时间 · \(totals.reduce(0) { $0 + $1.minutes }) 分钟", isExpanded: $showScreenApps) {
                    VStack(spacing: 8) {
                        ForEach(totals) { item in
                            HStack(spacing: 8) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(item.name).font(.subheadline)
                                    Text("\(item.minutes) 分钟 · \(item.visits) 次 · \(String(format: "%+.1f", item.netEnergy)) 点")
                                        .font(.caption.monospacedDigit())
                                        .foregroundStyle(item.netEnergy >= 0 ? Palette.green : Palette.pink)
                                }
                                Spacer()
                                if let rule = item.rule {
                                    Button("规则") { onEditRule(rule) }
                                        .font(.caption).buttonStyle(.bordered)
                                }
                            }
                        }
                    }.padding(.top, 4)
                }
            }
        }.font(.subheadline)
    }

    private func legendDot(_ title: String, _ color: Color) -> some View {
        HStack(spacing: 4) {
            Circle().fill(color).frame(width: 6, height: 6)
            Text(title).foregroundStyle(.secondary)
        }
    }
}

struct SleepDetailsSheet: View {
    @EnvironmentObject var ledger: Ledger
    @Environment(\.dismiss) private var dismiss
    let day: Date
    let report: Report
    let onEditSleep: (Entry?) -> Void

    private func cell(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.caption).foregroundStyle(.secondary)
            Text(value).font(.subheadline.weight(.semibold)).monospacedDigit()
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 12))
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if let sleep = report.sleep {
                        let gap = max(0, Int(sleep.end.timeIntervalSince(sleep.start) / 60) - sleep.minutes)
                        let diff = ledger.book.usualSleepDifference(day: day, minutes: sleep.minutes)
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 10), count: 2), spacing: 10) {
                            cell("实睡时长", "\(sleep.minutes / 60) 小时 \(sleep.minutes % 60) 分")
                            cell("中途清醒", sleep.interruptions.map { "\($0) 次 · \(gap) 分" } ?? "\(gap) 分钟")
                            cell("当日精力上限", "\(amount(report.cap)) 点")
                            cell("上床时间", sleep.bedtime.map { $0.formatted(date: .omitted, time: .shortened) } ?? "未记录")
                            cell("约入睡", sleep.start.formatted(date: .omitted, time: .shortened))
                            cell("醒来时间", sleep.end.formatted(date: .omitted, time: .shortened))
                        }
                        if let diff {
                            let label = diff == 0 ? "与近 14 天平均持平" : (diff > 0 ? "比近 14 天平均多睡 \(diff) 分钟" : "比近 14 天平均少睡 \(-diff) 分钟")
                            Text(label).font(.footnote).foregroundStyle(diff >= 0 ? Palette.green : Palette.pink)
                        } else {
                            Text("连续记录满 3 天主睡眠后，将展示与近 14 天均值的差值。").font(.caption).foregroundStyle(.secondary)
                        }
                        Button("修改睡眠记录") { onEditSleep(sleep) }.primaryAction().frame(maxWidth: .infinity)
                    } else {
                        Text("这一天还没有主睡眠记录。补记主睡眠后，系统会根据时长和质量校准当日精力上限。")
                            .font(.subheadline).foregroundStyle(.secondary)
                        Button("立即记录主睡眠") { onEditSleep(nil) }.primaryAction().frame(maxWidth: .infinity)
                    }
                }.padding()
            }
            .ledgerSurface()
            .navigationTitle("睡眠详情 · \(Book.key(day))")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } }
            }
        }
    }
}

struct Calibration: View {
    @EnvironmentObject var ledger: Ledger
    let day: Date
    let report: Report

    private func currentTag(_ key: String) -> Int {
        if let value = ledger.book.feedback[key] { return value }
        if ledger.book.skippedCalibration?.contains(key) == true { return 3 }
        return 2
    }

    var body: some View {
        let key = Book.key(day)
        let selection = currentTag(key)
        Section("睡前 1 秒校准") {
            HStack(spacing: 10) {
                CompanionAvatarThumb(avatar: ledger.book.persona.avatar, size: 38)
                VStack(alignment: .leading, spacing: 2) {
                    Text("系统估算今日剩余 \(amount(report.energy)) 点").font(.headline).monospacedDigit()
                    Text("和真实体感相比，这个数字偏高还是偏低？").font(.caption).foregroundStyle(.secondary)
                }
            }
            Picker("体感", selection: Binding(get: { selection }, set: { answer in
                ledger.update { book in
                    if answer == 3 {
                        book.feedback[key] = nil
                        if book.skippedCalibration == nil { book.skippedCalibration = [] }
                        book.skippedCalibration?.insert(key)
                    } else if answer == 2 {
                        book.feedback[key] = nil
                        book.skippedCalibration?.remove(key)
                    } else {
                        book.skippedCalibration?.remove(key)
                        book.feedback[key] = answer
                    }
                }
            })) {
                Text("偏高").tag(1)
                Text("刚好").tag(0)
                Text("偏低").tag(-1)
                Text("跳过").tag(3)
            }.pickerStyle(.segmented).disabled(day != ledger.book.day(.now) || ledger.locked)
            let hint: String = switch selection {
            case 1: "已记录偏高，次日起消耗系数上调 +0.03（变为 \(String(format: "%.2f", ledger.book.scale()))）。"
            case -1: "已记录偏低，次日起消耗系数下调 -0.03（变为 \(String(format: "%.2f", ledger.book.scale()))）。"
            case 0: "已记录预测刚好，保持当前系数 \(String(format: "%.2f", ledger.book.scale()))。"
            case 3: "今天已跳过校准，不影响消耗系数。"
            default: "同日改选会替换上次反馈。下次换日后的消耗系数 \(String(format: "%.2f", ledger.book.scale()))。"
            }
            Text(hint).font(.footnote).foregroundStyle(.secondary)
        }
    }
}
