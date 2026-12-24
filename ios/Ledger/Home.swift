import SwiftUI
import Charts

enum Palette {
    static let pink = Color(red: 251/255, green: 114/255, blue: 153/255)
    static let nightDrain = Color(red: 214/255, green: 51/255, blue: 108/255)
    static let green = Color(red: 0, green: 181/255, blue: 120/255)
    static let blue = Color(red: 0, green: 174/255, blue: 236/255)
    static let sleep = Color(red: 123/255, green: 147/255, blue: 1)
    static let surface = Color(uiColor: .secondarySystemGroupedBackground)
}

private struct LedgerBackground: View {
    var body: some View {
        ZStack {
            Color(uiColor: .systemGroupedBackground)
            RadialGradient(colors: [Palette.pink.opacity(0.095), .clear],
                           center: .topLeading, startRadius: 10, endRadius: 340)
            RadialGradient(colors: [Palette.blue.opacity(0.085), .clear],
                           center: UnitPoint(x: 0.92, y: 0.22), startRadius: 10, endRadius: 300)
        }.ignoresSafeArea()
    }
}

private struct GlassControl: ViewModifier {
    @Environment(\.accessibilityReduceTransparency) var reduce
    func body(content: Content) -> some View {
        if reduce {
            content.background(Palette.surface, in: Capsule())
        } else {
            #if compiler(>=6.2)
            if #available(iOS 26, *) {
                content.glassEffect(.regular.interactive(), in: Capsule())
            } else {
                content.background(.regularMaterial, in: Capsule())
            }
            #else
            content.background(.regularMaterial, in: Capsule())
            #endif
        }
    }
}

extension View {
    func ledgerSurface() -> some View {
        scrollContentBackground(.hidden).background(LedgerBackground())
    }
    func glassControl() -> some View {
        padding(.horizontal, 12).frame(minHeight: 36).modifier(GlassControl())
    }
    func panel() -> some View {
        padding(14).frame(maxWidth: .infinity, alignment: .leading)
            .background(Palette.surface, in: RoundedRectangle(cornerRadius: 18))
            .overlay(RoundedRectangle(cornerRadius: 18).stroke(.primary.opacity(0.055), lineWidth: 1))
    }
    func homeRow() -> some View {
        listRowInsets(EdgeInsets(top: 5, leading: 14, bottom: 5, trailing: 14))
            .listRowSeparator(.hidden).listRowBackground(Color.clear)
    }
    @ViewBuilder func primaryAction() -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26, *) { buttonStyle(.glassProminent) }
        else { buttonStyle(.borderedProminent).buttonBorderShape(.capsule) }
        #else
        buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
        #endif
    }
}

func amount(_ value: Double) -> String {
    value.formatted(.number.precision(.fractionLength(0...1)))
}

struct Summary: View {
    let report: Report
    private var ratio: Double { report.energy / report.cap }
    private var state: String {
        if report.lines.isEmpty { return "等待第一笔" }
        return ratio >= 0.8 ? "精力充沛" : (ratio >= 0.35 ? "节奏平稳" : "需要休息")
    }
    private func metric(_ name: String, _ value: Double, _ tint: Color, signed: Bool = false) -> some View {
        let prefix = signed && value > 0.05 ? "+" : ""
        return VStack(spacing: 4) {
            Text(name).font(.caption).foregroundStyle(.secondary)
            Text(prefix + amount(value)).font(.headline).monospacedDigit().foregroundStyle(tint)
        }.frame(maxWidth: .infinity)
    }
    var body: some View {
        let accent = ratio < 0.35 ? Color(red: 0.94, green: 0.32, blue: 0.5) : Palette.pink
        VStack(spacing: 10) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("剩余精力").font(.subheadline).foregroundStyle(.secondary)
                    HStack(alignment: .firstTextBaseline, spacing: 5) {
                        Text(amount(report.energy)).font(.system(size: 40, weight: .bold, design: .rounded)).monospacedDigit()
                            .foregroundStyle(accent).contentTransition(.numericText())
                        Text("/ \(amount(report.cap))").font(.title3).monospacedDigit().foregroundStyle(.secondary)
                    }.lineLimit(1).minimumScaleFactor(0.65)
                }
                Spacer()
                Text(state).font(.caption.bold()).foregroundStyle(accent)
                    .padding(.horizontal, 12).padding(.vertical, 8).background(accent.opacity(0.11), in: Capsule())
            }
            GeometryReader { proxy in
                Capsule().fill(.quaternary).overlay(alignment: .leading) {
                    Capsule().fill(LinearGradient(colors: [Palette.blue, Palette.sleep, Palette.pink],
                                                  startPoint: .leading, endPoint: .trailing))
                        .frame(width: proxy.size.width * ratio)
                }
            }.frame(height: 10).accessibilityHidden(true)
            HStack {
                metric("消耗", report.drain, Palette.pink)
                Divider().frame(height: 25)
                metric("恢复", report.recovery, Palette.green)
                Divider().frame(height: 25)
                metric("净结余", report.recovery - report.drain, .primary, signed: true)
            }
        }
    }
}

struct Home: View {
    @EnvironmentObject var ledger: Ledger
    @Binding var day: Date
    let today: Date
    @Binding var draft: Entry?
    @Binding var deleting: Entry?
    var onOpenReview: () -> Void = {}
    @AppStorage("sleep.suggest") private var suggestSleep = false
    @State private var showDate = false
    @State private var showCutoff = false
    @State private var showCatalog = false
    @State private var showAll = false
    @State private var showSleepDetails = false
    @State private var editingActivity: Template?
    @State private var editingRule: ScreenRule?
    @State private var expandedLogID: UUID?
    @State private var quick: Entry?
    @State private var receipt: UUID?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let report = Report(ledger.entries.filter { $0.day == day })
        List {
            dateBar.homeRow()
            if ledger.locked { Text("账本暂时无法读取，请解锁设备后重新打开。").foregroundStyle(.red).homeRow() }
            if ledger.book.persona.enabled {
                CompanionBubble(report: report, day: day, onOpenReview: onOpenReview).homeRow()
            }
            if day == today && suggestSleep && !ledger.locked {
                SleepSuggestion(day: day).homeRow()
            }
            Summary(report: report).panel().homeRow()
            quickPad.panel().homeRow().disabled(ledger.locked)
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text(day == today ? "今日精力曲线" : "精力曲线").font(.headline)
                    Spacer()
                    Button {
                        showSleepDetails = true
                    } label: {
                        Label(report.sleep.map { "昨晚 \($0.minutes / 60)时\($0.minutes % 60)分" } ?? "记录睡眠",
                              systemImage: "moon.fill")
                            .font(.caption).foregroundStyle(.primary).glassControl()
                    }.buttonStyle(.plain).disabled(ledger.locked)
                }
                EnergyChart(report: report, day: day, cutoff: ledger.book.cutoff)
                Rhythm(report: report, day: day, onOpenSleep: { showSleepDetails = true }, onEditRule: { editingRule = $0 })
            }.panel().homeRow()
            HStack {
                Text("精力流水").font(.headline)
                Spacer()
                Text("\(report.lines.count) 笔 · 点按展开 · 左滑删除").font(.caption).foregroundStyle(.secondary)
            }.homeRow()
            if report.lines.isEmpty {
                Text("还没有记录，试试从主睡眠开始。").font(.subheadline).foregroundStyle(.secondary).panel().homeRow()
            }
            ForEach(report.lines) { line in
                HomeLogRow(line: line,
                           cutoff: ledger.book.cutoff,
                           expanded: expandedLogID == line.id,
                           onTap: {
                               if line.entry.screen != nil {
                                   draft = line.entry
                               } else {
                                   withAnimation(reduceMotion ? nil : .snappy) {
                                       expandedLogID = expandedLogID == line.id ? nil : line.id
                                   }
                               }
                           },
                           onEdit: { draft = line.entry },
                           onDelete: { deleting = line.entry })
                    .panel().homeRow()
                    .swipeActions {
                        Button("删除", role: .destructive) { deleting = line.entry }
                    }
            }
        }
        .listStyle(.plain).ledgerSurface().toolbar(.hidden, for: .navigationBar)
        .sheet(isPresented: $showDate) {
            VStack {
                DatePicker("账本日期", selection: $day, in: ...today, displayedComponents: .date)
                    .datePickerStyle(.graphical)
                Button("回到今天") { day = today; showDate = false }.primaryAction()
            }.padding().presentationDetents([.medium, .large])
        }
        .sheet(isPresented: $showCutoff) {
            NavigationStack { CutoffView(minutes: ledger.book.cutoff) }
                .presentationDetents([.medium, .large])
        }
        .sheet(isPresented: $showCatalog) {
            NavigationStack { CatalogView().toolbar { ToolbarItem(placement: .cancellationAction) {
                Button("完成") { showCatalog = false }
            } } }
        }
        .sheet(item: $editingActivity) { ActivityEditor(t: $0) }
        .sheet(item: $editingRule) { RuleEditor(rule: $0) }
        .sheet(isPresented: $showSleepDetails) {
            SleepDetailsSheet(day: day, report: report,
                              onEditSleep: { existing in
                                  showSleepDetails = false
                                  draft = existing ?? makeEntry(Template(.sleep))
                              })
                .presentationDetents([.medium, .large])
        }
        .sheet(isPresented: $showAll) {
            NavigationStack {
                List(ledger.book.active) { t in
                    Button {
                        showAll = false
                        quick = makeEntry(t)
                    } label: {
                        HStack {
                            Label(t.name, systemImage: t.kind.preset.icon)
                            Spacer()
                            Text("\(t.minutes) 分钟").foregroundStyle(.secondary)
                        }
                    }.foregroundStyle(t.restore ? Palette.green : Palette.pink)
                }.ledgerSurface().navigationTitle("全部活动").navigationBarTitleDisplayMode(.inline)
            }.presentationDetents([.medium, .large])
        }
        .onChange(of: day) { _, value in
            day = Calendar.current.startOfDay(for: value)
            showDate = false
            quick = nil
            expandedLogID = nil
        }
        .onChange(of: ledger.book.catalog) { _, _ in quick = nil }
        .safeAreaInset(edge: .bottom) {
            if let id = receipt, ledger.previous != nil, ledger.entries.last?.id == id {
                HStack(spacing: 16) {
                    Label("已记入账本", systemImage: "checkmark.circle.fill")
                    Button("撤销", action: undo).buttonStyle(.borderless)
                }.font(.subheadline).glassControl().padding(.bottom, 4)
                    .task(id: id) {
                        try? await Task.sleep(for: .seconds(5))
                        if !Task.isCancelled && receipt == id { receipt = nil }
                    }
            }
        }
    }

    private var dateBar: some View {
        HStack(spacing: 10) {
            Button { showDate = true } label: {
                HStack(spacing: 5) {
                    Text(day, format: .dateTime.month().day().weekday()).font(.title3.bold())
                    Image(systemName: "chevron.down").font(.caption.bold())
                }.frame(minHeight: 44)
            }.buttonStyle(.plain)
            Spacer()
            if day != today { Button("今天") { day = today }.buttonStyle(.borderless) }
            if ledger.previous != nil {
                Button(action: undo) { Image(systemName: "arrow.uturn.backward").glassControl() }
                    .accessibilityLabel("撤销").buttonStyle(.plain)
            }
            Button { showCutoff = true } label: {
                Text(String(format: "%02d:%02d 日切", ledger.book.cutoff / 60, ledger.book.cutoff % 60))
                    .font(.caption).foregroundStyle(.secondary).glassControl()
            }.buttonStyle(.plain).disabled(ledger.locked)
        }.lineLimit(1).minimumScaleFactor(0.75)
    }

    private func undo() {
        if let prior = ledger.previous { ledger.replace(prior, undo: true) }
        receipt = nil
    }

    private func makeEntry(_ t: Template) -> Entry {
        let cutoff = ledger.book.cutoff
        let time = Calendar.current.date(bySettingHour: t.kind == .sleep ? 8 : 12, minute: 0, second: 0, of: day) ?? day
        let end = day == today && (t.kind != .sleep || Date.now < time) ? Date.now : time
        var row = t.draft(ending: end, cutoff: cutoff)
        if row.day != day {
            row.start = Calendar.current.date(byAdding: .minute, value: cutoff, to: day) ?? day
        }
        return row
    }

    private var quickPad: some View {
        VStack(spacing: 10) {
            HStack {
                Text("快速记一笔").font(.headline)
                Spacer()
                Button("全部活动") { showAll = true }.foregroundStyle(Palette.blue)
                Button("管理") { showCatalog = true }
            }.font(.subheadline).buttonStyle(.borderless)
            if ledger.book.quick.isEmpty { Text("在管理中置顶常用活动").font(.footnote) }
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 7), count: 3), spacing: 7) {
                ForEach(ledger.book.quick) { t in
                    let color = t.restore ? Palette.green : Palette.pink
                    VStack(spacing: 6) {
                        HStack(spacing: 4) {
                            Circle().fill(color).frame(width: 6, height: 6)
                            Text(t.name).font(.subheadline.weight(.medium)).lineLimit(1).minimumScaleFactor(0.7)
                        }
                        Text("\(t.minutes) 分钟").font(.caption).foregroundStyle(.secondary)
                    }.frame(maxWidth: .infinity, minHeight: 60)
                        .background(color.opacity(0.10), in: RoundedRectangle(cornerRadius: 14))
                        .overlay(RoundedRectangle(cornerRadius: 14).stroke(color, lineWidth: quick?.key == t.id ? 1.5 : 0))
                        .contentShape(RoundedRectangle(cornerRadius: 14))
                        .onTapGesture {
                            withAnimation(reduceMotion ? nil : .snappy) {
                                quick = quick?.key == t.id ? nil : makeEntry(t)
                            }
                        }
                        .onLongPressGesture {
                            editingActivity = t
                        }
                }
            }
            if let row = quick {
                QuickControls(row: row, edit: { draft = $0; quick = nil }) { saved in
                    if ledger.save(saved) {
                        quick = nil
                        day = min(today, saved.day)
                        receipt = saved.id
                    }
                }.id(row.id)
            }
        }
    }
}

private struct QuickControls: View {
    @State var row: Entry
    let edit: (Entry) -> Void
    let save: (Entry) -> Void
    @State private var custom = false
    @State private var text = ""

    private func change(_ value: Int) {
        let end = row.end
        row.minutes = min(1440, max(1, value))
        row.start = end.addingTimeInterval(-Double(row.minutes * 60))
    }

    var body: some View {
        let labels = row.activity == .sleep ? ["睡得差","一般","睡得好"] :
            (row.restore ? ["小回血","常规","满血"] : ["轻松","一般","很累"])
        VStack(spacing: 10) {
            HStack {
                Text(row.title).font(.subheadline.bold())
                Spacer()
                Button { edit(row) } label: {
                    Label(row.start.formatted(date: .abbreviated, time: .shortened), systemImage: "pencil")
                }.font(.caption).buttonStyle(.borderless)
            }
            if row.dual {
                Picker("方向", selection: $row.restore) {
                    Text("偏消耗").tag(false)
                    Text("偏恢复").tag(true)
                }.pickerStyle(.segmented)
            }
            HStack(spacing: 4) {
                ForEach([-15,-5,0,5,15], id: \.self) { delta in
                    let disabled = (delta < 0 && row.minutes <= 1) || (delta > 0 && row.minutes >= 1440)
                    Button {
                        if delta == 0 { text = String(row.minutes); custom = true }
                        else { change(row.minutes + delta) }
                    } label: {
                        Text(delta == 0 ? "\(row.minutes) 分钟" : String(format: "%+d分", delta))
                            .font(.footnote.weight(.medium)).lineLimit(1).minimumScaleFactor(0.7)
                            .frame(maxWidth: .infinity, minHeight: 42)
                            .foregroundStyle(delta == 0 ? Palette.pink : (disabled ? Color.secondary.opacity(0.45) : Color.primary))
                            .background(delta == 0 ? Palette.pink.opacity(0.1) : Color.secondary.opacity(0.08),
                                        in: RoundedRectangle(cornerRadius: 10))
                    }.buttonStyle(.plain).disabled(disabled)
                }
            }
            HStack(spacing: 8) {
                ForEach(0..<3, id: \.self) { i in
                    Button { row.tier = i + 1; save(row) } label: {
                        Text(labels[i]).frame(maxWidth: .infinity, minHeight: 28)
                    }.primaryAction().tint(row.restore ? Palette.green : Palette.pink)
                }
            }
        }
        .sheet(isPresented: $custom) {
            NavigationStack {
                Form {
                    Section("快捷时长") {
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 3), spacing: 8) {
                            ForEach([15, 25, 30, 45, 60, 120], id: \.self) { preset in
                                Button("\(preset) 分钟") {
                                    change(preset)
                                    custom = false
                                }.buttonStyle(.bordered).tint(row.minutes == preset ? Palette.pink : .secondary)
                            }
                        }.padding(.vertical, 4)
                    }
                    Section("精确输入") {
                        TextField("1–1440 分钟", text: $text).keyboardType(.numberPad)
                        if let val = Int(text), !(1...1440).contains(val) {
                            Text("请输入 1 到 1440 之间的整数分钟。").font(.caption).foregroundStyle(.red)
                        }
                    }
                }.ledgerSurface().navigationTitle("自定义时长").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("取消") { custom = false } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("确定") {
                            if let m = Int(text), (1...1440).contains(m) {
                                change(m)
                                custom = false
                            }
                        }.disabled(!(1...1440).contains(Int(text) ?? 0))
                    }
                }
            }.presentationDetents([.medium])
        }
    }
}

private struct HomeLogRow: View {
    let line: Line
    let cutoff: Int
    let expanded: Bool
    let onTap: () -> Void
    let onEdit: () -> Void
    let onDelete: () -> Void

    private var tierLabel: String {
        let e = line.entry
        let labels = e.activity == .sleep ? ["睡得差", "一般", "睡得好"]
            : (e.restore ? ["小回血", "常规", "满血"] : ["轻松", "一般", "很累"])
        return labels[min(2, max(0, e.tier - 1))]
    }

    var body: some View {
        let e = line.entry
        let entryCutoff = e.cutoff ?? cutoff
        let crosses = Entry.logicalDay(e.start, cutoff: entryCutoff) != Entry.logicalDay(e.end, cutoff: entryCutoff)
        VStack(alignment: .leading, spacing: 8) {
            Button(action: onTap) {
                HStack(spacing: 10) {
                    Image(systemName: e.activity.preset.icon).frame(width: 24)
                        .foregroundStyle(e.activity == .sleep ? Palette.sleep : (e.restore ? Palette.green : Palette.pink))
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            Text(e.title).font(.subheadline.weight(.medium))
                            if e.screen != nil {
                                Text("屏幕").font(.caption2).padding(.horizontal, 5).padding(.vertical, 1)
                                    .background(Palette.blue.opacity(0.14), in: Capsule()).foregroundStyle(Palette.blue)
                            }
                            if crosses {
                                Text("跨日切").font(.caption2).padding(.horizontal, 5).padding(.vertical, 1)
                                    .background(Palette.sleep.opacity(0.15), in: Capsule()).foregroundStyle(Palette.sleep)
                            }
                        }
                        Text("\(e.start, style: .time) · \(e.minutes) 分钟 · \(tierLabel)")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    if e.activity == .sleep {
                        Text("睡眠").font(.subheadline).foregroundStyle(Palette.sleep)
                    } else {
                        Text(String(format: "%+.1f", line.delta)).font(.subheadline.weight(.semibold)).monospacedDigit()
                            .foregroundStyle(e.restore ? Palette.green : Palette.pink)
                    }
                }
            }.buttonStyle(.plain)
            if expanded {
                Divider()
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text("时段：\(e.start, style: .time) – \(e.end, style: .time)")
                        Spacer()
                        Text("精力：\(amount(line.before)) → \(amount(line.after))").monospacedDigit()
                    }.font(.caption).foregroundStyle(.secondary)
                    if !e.note.isEmpty {
                        Text("备注：\(e.note)").font(.caption).foregroundStyle(.secondary)
                    }
                    HStack(spacing: 12) {
                        Button("编辑", action: onEdit).buttonStyle(.bordered).tint(Palette.blue)
                        Button("删除", role: .destructive, action: onDelete).buttonStyle(.bordered)
                    }.font(.caption)
                }
            }
        }
    }
}

struct EnergyChart: View {
    let report: Report
    let day: Date
    let cutoff: Int
    @State private var selectedID: UUID?

    private struct Node: Identifiable {
        let id: UUID
        let time: Date
        let energy: Double
        let line: Line
    }

    private struct CurvePoint: Identifiable {
        let id: String
        let time: Date
        let energy: Double
    }

    var body: some View {
        let calendar = Calendar.current
        let start = calendar.date(bySettingHour: cutoff / 60, minute: cutoff % 60, second: 0, of: day) ?? day
        let end = calendar.date(byAdding: .day, value: 1, to: start) ?? start.addingTimeInterval(86400)
        let ticks = (0...4).map { start.addingTimeInterval(Double($0) * end.timeIntervalSince(start) / 4) }
        let nodes: [Node] = report.lines.map { line in
            let clamped = min(end, max(start, line.entry.start))
            return Node(id: line.id, time: clamped, energy: line.after, line: line)
        }
        let selected = nodes.first { $0.id == selectedID }

        VStack(alignment: .leading, spacing: 6) {
            if let chosen = selected {
                let e = chosen.line.entry
                let deltaText = e.activity == .sleep ? "上限 \(amount(report.cap))" : String(format: "%+.1f", chosen.line.delta)
                HStack(spacing: 6) {
                    Text("\(e.start, style: .time) \(e.title) \(deltaText) · 余 \(amount(chosen.energy))")
                        .font(.caption.monospacedDigit()).foregroundStyle(.white)
                    Spacer(minLength: 4)
                    Button { selectedID = nil } label: {
                        Image(systemName: "xmark.circle.fill").foregroundStyle(.white.opacity(0.75))
                    }.buttonStyle(.plain)
                }
                .padding(.horizontal, 10).padding(.vertical, 6)
                .background(Color.black.opacity(0.82), in: Capsule())
            }
            if nodes.isEmpty {
                ZStack {
                    RoundedRectangle(cornerRadius: 12).fill(Color.secondary.opacity(0.06))
                    Text("记一笔，看看精力变化").font(.caption).foregroundStyle(.secondary)
                }.frame(height: 60)
            } else {
                let curvePoints: [CurvePoint] =
                    [CurvePoint(id: "start", time: start, energy: report.cap)] +
                    nodes.map { CurvePoint(id: $0.id.uuidString, time: $0.time, energy: $0.energy) }
                Chart {
                    RuleMark(y: .value("上限", report.cap))
                        .foregroundStyle(Palette.blue.opacity(0.45)).lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 4]))
                    if let chosen = selected {
                        RuleMark(x: .value("选中", chosen.time))
                            .foregroundStyle(Color.secondary.opacity(0.5))
                            .lineStyle(StrokeStyle(lineWidth: 1, dash: [3, 3]))
                    }
                    ForEach(curvePoints) { pt in
                        AreaMark(x: .value("时间", pt.time), yStart: .value("底", 0.0), yEnd: .value("精力", pt.energy))
                            .foregroundStyle(LinearGradient(colors: [Palette.pink.opacity(0.22), Palette.pink.opacity(0.01)],
                                                            startPoint: .top, endPoint: .bottom))
                        LineMark(x: .value("时间", pt.time), y: .value("精力", pt.energy))
                            .foregroundStyle(Palette.pink).lineStyle(StrokeStyle(lineWidth: 2))
                    }
                    PointMark(x: .value("时间", start), y: .value("精力", report.cap))
                        .symbolSize(24).foregroundStyle(Palette.blue)
                    ForEach(nodes) { node in
                        let dotColor: Color = node.line.entry.activity == .sleep ? Palette.sleep
                            : (node.line.entry.restore ? Palette.green : Palette.pink)
                        PointMark(x: .value("时间", node.time), y: .value("精力", node.energy))
                            .symbolSize(selectedID == node.id ? 64 : 34)
                            .foregroundStyle(dotColor)
                        PointMark(x: .value("时间", node.time), y: .value("精力", node.energy))
                            .symbolSize(selectedID == node.id ? 24 : 12)
                            .foregroundStyle(Palette.surface)
                    }
                }
                .chartXScale(domain: start...end).chartYScale(domain: 0...report.cap)
                .chartXAxis(.hidden)
                .chartYAxis { AxisMarks(position: .leading, values: [0.0, report.cap / 2, report.cap]) }
                .chartOverlay { proxy in
                    GeometryReader { geo in
                        Color.clear.contentShape(Rectangle())
                            .onTapGesture { location in
                                guard let plotFrame = proxy.plotFrame else { return }
                                let origin = geo[plotFrame].origin
                                let local = CGPoint(x: location.x - origin.x, y: location.y - origin.y)
                                let hits = nodes.compactMap { node -> (Node, CGFloat)? in
                                    guard let pt = proxy.position(for: (x: node.time, y: node.energy)) else { return nil }
                                    let dist = hypot(pt.x - local.x, pt.y - local.y)
                                    return dist <= 28 ? (node, dist) : nil
                                }.sorted { $0.1 < $1.1 }.map(\.0)
                                guard !hits.isEmpty else { selectedID = nil; return }
                                if let current = selectedID, let idx = hits.firstIndex(where: { $0.id == current }) {
                                    selectedID = hits[(idx + 1) % hits.count].id
                                } else {
                                    selectedID = hits[0].id
                                }
                            }
                    }
                }
                .frame(height: 126)
                HStack(spacing: 0) {
                    ForEach(ticks, id: \.self) { tick in
                        if tick != start { Spacer(minLength: 2) }
                        Text(String(format: "%02d:%02d", calendar.component(.hour, from: tick),
                                    calendar.component(.minute, from: tick)))
                            .font(.caption2.monospacedDigit()).foregroundStyle(.secondary)
                            .lineLimit(1).minimumScaleFactor(0.7)
                    }
                }.padding(.leading, 16)
            }
        }
    }
}
