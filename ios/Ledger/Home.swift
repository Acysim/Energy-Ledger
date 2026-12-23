import SwiftUI
import Charts

enum Palette {
    static let pink = Color(red: 251/255, green: 114/255, blue: 153/255)
    static let green = Color(red: 0, green: 181/255, blue: 120/255)
    static let blue = Color(red: 0, green: 174/255, blue: 236/255)
    static let sleep = Color(red: 123/255, green: 147/255, blue: 1)
    static let surface = Color(uiColor: .secondarySystemGroupedBackground)
}

private struct LedgerBackground: View {
    var body: some View {
        ZStack {
            Color(uiColor: .systemGroupedBackground)
            LinearGradient(colors: [Palette.pink.opacity(0.11), Palette.blue.opacity(0.08), .clear],
                           startPoint: .topLeading, endPoint: .bottomTrailing)
                .frame(height: 420).frame(maxHeight: .infinity, alignment: .top)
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
    private func metric(_ name: String, _ value: Double, _ tint: Color) -> some View {
        VStack(spacing: 4) {
            Text(name).font(.caption).foregroundStyle(.secondary)
            Text(amount(value)).font(.headline).monospacedDigit().foregroundStyle(tint)
        }.frame(maxWidth: .infinity)
    }
    var body: some View {
        let accent = ratio < 0.35 ? Color(red: 0.94, green: 0.32, blue: 0.5) : Palette.pink
        VStack(spacing: 10) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("剩余精力").font(.subheadline).foregroundStyle(.secondary)
                    HStack(alignment: .firstTextBaseline, spacing: 5) {
                        Text(amount(report.energy)).font(.system(size: 40, weight: .bold, design: .rounded))
                            .foregroundStyle(accent).contentTransition(.numericText())
                        Text("/ \(amount(report.cap))").font(.title3).foregroundStyle(.secondary)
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
                metric("净结余", report.recovery - report.drain, .primary)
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
    @AppStorage("sleep.suggest") private var suggestSleep = false
    @State private var showDate = false
    @State private var showCutoff = false
    @State private var showCatalog = false
    @State private var showAll = false
    @State private var quick: Entry?
    @State private var receipt: UUID?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let report = Report(ledger.entries.filter { $0.day == day })
        List {
            dateBar.homeRow()
            if ledger.locked { Text("账本暂时无法读取，请解锁设备后重新打开。").foregroundStyle(.red).homeRow() }
            if ledger.book.persona.enabled { CompanionBubble(report: report, day: day).homeRow() }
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
                        if let row = report.sleep { draft = row }
                        else { draft = makeEntry(Template(.sleep)) }
                    } label: {
                        Label(report.sleep.map { "昨晚 \($0.minutes / 60)时\($0.minutes % 60)分" } ?? "记录睡眠",
                              systemImage: "moon.fill")
                            .font(.caption).foregroundStyle(.primary).glassControl()
                    }.buttonStyle(.plain).disabled(ledger.locked)
                }
                EnergyChart(report: report, day: day, cutoff: ledger.book.cutoff)
                Rhythm(report: report, day: day)
            }.panel().homeRow()
            HStack {
                Text("精力流水").font(.headline)
                Spacer()
                Text("\(report.lines.count) 笔 · 左滑删除").font(.caption).foregroundStyle(.secondary)
            }.homeRow()
            if report.lines.isEmpty {
                Text("还没有记录，试试从主睡眠开始。").font(.subheadline).foregroundStyle(.secondary).panel().homeRow()
            }
            ForEach(report.lines.reversed()) { line in
                Button { draft = line.entry } label: { Row(line: line).panel() }
                    .buttonStyle(.plain).homeRow()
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
                    Button {
                        withAnimation(reduceMotion ? nil : .snappy) {
                            quick = quick?.key == t.id ? nil : makeEntry(t)
                        }
                    } label: {
                        VStack(spacing: 6) {
                            HStack(spacing: 4) {
                                Circle().fill(color).frame(width: 6, height: 6)
                                Text(t.name).font(.subheadline.weight(.medium)).lineLimit(1).minimumScaleFactor(0.7)
                            }
                            Text("\(t.minutes) 分钟").font(.caption).foregroundStyle(.secondary)
                        }.frame(maxWidth: .infinity, minHeight: 60)
                            .background(color.opacity(0.10), in: RoundedRectangle(cornerRadius: 14))
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(color, lineWidth: quick?.key == t.id ? 1.5 : 0))
                    }.buttonStyle(.plain)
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
                    Button {
                        if delta == 0 { text = String(row.minutes); custom = true }
                        else { change(row.minutes + delta) }
                    } label: {
                        Text(delta == 0 ? "\(row.minutes) 分钟" : String(format: "%+d分", delta))
                            .font(.footnote.weight(.medium)).lineLimit(1).minimumScaleFactor(0.7)
                            .frame(maxWidth: .infinity, minHeight: 42)
                            .foregroundStyle(delta == 0 ? Palette.pink : Color.primary)
                            .background(delta == 0 ? Palette.pink.opacity(0.1) : Color.secondary.opacity(0.08),
                                        in: RoundedRectangle(cornerRadius: 10))
                    }.buttonStyle(.plain)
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
        .alert("自定义时长", isPresented: $custom) {
            TextField("1–1440 分钟", text: $text).keyboardType(.numberPad)
            Button("取消", role: .cancel) {}
            Button("确定") { if let m = Int(text) { change(m) } }.disabled(!(1...1440).contains(Int(text) ?? 0))
        }
    }
}

private struct EnergyChart: View {
    let report: Report
    let day: Date
    let cutoff: Int
    var body: some View {
        let calendar = Calendar.current
        let start = calendar.date(bySettingHour: cutoff / 60, minute: cutoff % 60, second: 0, of: day) ?? day
        let end = calendar.date(byAdding: .day, value: 1, to: start) ?? start.addingTimeInterval(86400)
        let ticks = (0...4).map { start.addingTimeInterval(Double($0) * end.timeIntervalSince(start) / 4) }
        VStack(spacing: 4) {
        Chart {
            RuleMark(y: .value("上限", report.cap))
                .foregroundStyle(Palette.blue.opacity(0.5)).lineStyle(StrokeStyle(lineWidth: 1, dash: [4,4]))
            LineMark(x: .value("时间", start), y: .value("精力", report.cap)).foregroundStyle(Palette.pink)
            ForEach(report.lines.filter { $0.entry.activity != .sleep }) { line in
                let time = min(end, max(start, line.entry.start))
                LineMark(x: .value("时间", time), y: .value("精力", line.after)).foregroundStyle(Palette.pink)
                PointMark(x: .value("时间", time), y: .value("精力", line.after))
                    .symbolSize(24).foregroundStyle(Palette.pink)
            }
        }
        .chartXScale(domain: start...end).chartYScale(domain: 0...report.cap)
        .chartXAxis(.hidden)
        .chartYAxis { AxisMarks(position: .leading, values: [0.0,report.cap / 2,report.cap]) }
        .frame(height: 112)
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
