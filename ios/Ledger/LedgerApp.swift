import SwiftUI
import Combine
import UniformTypeIdentifiers

struct Backup: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    let data: Data

    init(_ entries: [Entry]) throws { data = try JSONEncoder().encode(entries) }
    init(configuration: ReadConfiguration) throws {
        guard let bytes = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        data = bytes
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }

    static func load(_ url: URL) throws -> [Entry] {
        let rows = try JSONDecoder().decode([Entry].self, from: Data(contentsOf: url))
        guard Set(rows.map(\.id)).count == rows.count, rows.allSatisfy(\.valid) else {
            throw CocoaError(.fileReadCorruptFile)
        }
        return rows
    }
}

@MainActor
final class Ledger: ObservableObject {
    @Published private(set) var entries: [Entry] = []
    @Published private(set) var previous: [Entry]?
    @Published var error: String?
    @Published private(set) var locked = false
    private let file = URL.applicationSupportDirectory.appending(path: "ledger.json")

    init() {
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(),
                                                    withIntermediateDirectories: true)
            do { entries = try Backup.load(file) }
            catch CocoaError.fileReadNoSuchFile { entries = [] }
        } catch {
            locked = true
            self.error = "无法读取账本，已暂停写入。\(error.localizedDescription)"
        }
    }

    @discardableResult
    func replace(_ rows: [Entry], undo: Bool = false) -> Bool {
        guard !locked else { return false }
        do {
            try Backup(rows).data.write(to: file, options: [.atomic, .completeFileProtection])
            previous = undo ? nil : entries
            entries = rows
            return true
        } catch {
            self.error = "保存失败，原账本已保留。\(error.localizedDescription)"
            return false
        }
    }

    func save(_ draft: Entry) -> Bool {
        guard draft.valid else { return false }
        var item = draft
        let history = entries.filter { $0.id != item.id }
        item.rate = Report.learnedRate(for: item, history: history)
        item.created = .now
        return replace(history + [item])
    }
}

@main
struct LedgerApp: App {
    @StateObject private var ledger = Ledger()
    var body: some Scene {
        WindowGroup {
            Dashboard().environmentObject(ledger).tint(.pink)
        }
    }
}

struct Dashboard: View {
    @EnvironmentObject var ledger: Ledger
    @Environment(\.scenePhase) private var phase
    @State private var day = Entry.logicalDay(.now)
    @State private var today = Entry.logicalDay(.now)
    @State private var draft: Entry?
    @State private var deleting: Entry?
    @State private var backup: Backup?
    @State private var exporting = false
    @State private var importing = false
    @State private var pending: [Entry]?
    private let clock = Timer.publish(every: 30, on: .main, in: .common).autoconnect()

    private func refresh() {
        let current = Entry.logicalDay(.now)
        if day == today { day = current }
        today = current
    }

    private func add(_ activity: Activity) {
        let calendar = Calendar.current
        let hour = activity == .sleep ? 8 : 12
        let reference = calendar.date(bySettingHour: hour, minute: 0, second: 0, of: day)!
        let now = Date.now
        var item = Entry(activity, ending: day == today && (activity != .sleep || now < reference) ? now : reference)
        if item.day != day {
            item.start = calendar.date(bySettingHour: 4, minute: 0, second: 0, of: day)!
        }
        draft = item
    }

    var body: some View {
        let report = Report(ledger.entries.filter { $0.day == day })
        TabView {
            NavigationStack {
                List {
                    if ledger.locked { Text("账本读取失败，请解锁设备并重新打开。").foregroundStyle(.red) }
                    HStack {
                        DatePicker("账本日期", selection: $day, in: ...today, displayedComponents: .date)
                            .labelsHidden().onChange(of: day) { _, date in day = Calendar.current.startOfDay(for: date) }
                        Spacer()
                        Button("今天") { day = today }.buttonStyle(.borderless)
                    }
                    Summary(report: report)
                    Section("速记") {
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 93))], spacing: 12) {
                            ForEach(Activity.allCases) { activity in
                                Button { add(activity) } label: {
                                    VStack(spacing: 6) {
                                        Image(systemName: activity.preset.icon).font(.title3)
                                        Text(activity.preset.name).font(.caption).lineLimit(1).minimumScaleFactor(0.75)
                                    }
                                    .frame(maxWidth: .infinity, minHeight: 62)
                                    .background((activity.restores ? Color.teal : Color.pink).opacity(0.09),
                                                in: RoundedRectangle(cornerRadius: 14))
                                }
                                .buttonStyle(.plain)
                                .foregroundStyle(activity.restores ? Color.teal : Color.pink)
                            }
                        }.disabled(ledger.locked)
                    }
                    Section("流水 · 点击编辑，左滑删除") {
                        if report.lines.isEmpty { Text("还没有记录，试试从主睡眠开始。").foregroundStyle(.secondary) }
                        ForEach(report.lines.reversed()) { line in
                            Button { draft = line.entry } label: { Row(line: line) }
                                .buttonStyle(.plain)
                                .swipeActions {
                                    Button("删除", role: .destructive) { deleting = line.entry }
                                }
                        }
                    }
                }
                .navigationTitle("精力账本")
                .toolbar {
                    Button("撤销", systemImage: "arrow.uturn.backward") {
                        if let previous = ledger.previous { ledger.replace(previous, undo: true) }
                    }.disabled(ledger.previous == nil)
                }
            }.tabItem { Label("账本", systemImage: "bolt.fill") }

            NavigationStack {
                Review(entries: ledger.entries, day: day)
            }.tabItem { Label("复盘", systemImage: "chart.bar") }

            NavigationStack {
                Form {
                    Section("本机数据 · \(ledger.entries.count) 条记录") {
                        Button("导出 JSON 备份") {
                            do { backup = try Backup(ledger.entries); exporting = true }
                            catch { ledger.error = error.localizedDescription }
                        }
                        Button("从文件恢复") { importing = true }
                    }.disabled(ledger.locked)
                    Section("记账规则") {
                        Text("每天凌晨 4 点换日。主睡眠按醒来时间归属，其他活动按开始时间归属。")
                        Text("三档体感用于调整下次记账的费率。已记录的活动保留当时的费率。")
                        Text("数据保存在本机。备份仅适用于 iOS 版，导出文件为明文，请妥善保管。")
                    }
                }.navigationTitle("我的")
            }.tabItem { Label("我的", systemImage: "person") }
        }
        .onReceive(clock) { _ in refresh() }
        .onChange(of: phase) { _, value in if value == .active { refresh() } }
        .sheet(item: $draft) { item in
            Editor(item: item) { saved in
                if ledger.save(saved) { day = saved.day; draft = nil }
            }
        }
        .confirmationDialog("删除这条记录？", isPresented: showing($deleting), titleVisibility: .visible,
                            presenting: deleting) { item in
            Button("删除\(item.activity.preset.name)", role: .destructive) {
                ledger.replace(ledger.entries.filter { $0.id != item.id })
            }
        }
        .fileExporter(isPresented: $exporting, document: backup, contentType: .json, defaultFilename: "精力账本") {
            if case .failure(let error) = $0 { ledger.error = error.localizedDescription }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json]) { result in
            do {
                let url = try result.get()
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                pending = try Backup.load(url)
            } catch { ledger.error = "无法导入备份。\(error.localizedDescription)" }
        }
        .confirmationDialog("用备份中的 \(pending?.count ?? 0) 条记录替换整个账本？",
                            isPresented: showing($pending), titleVisibility: .visible, presenting: pending) { rows in
            Button("替换账本", role: .destructive) { ledger.replace(rows) }
        }
        .alert("账本提示", isPresented: showing($ledger.error), presenting: ledger.error) { _ in
            Button("好") {}
        } message: { Text($0) }
    }
}

func showing<T>(_ value: Binding<T?>) -> Binding<Bool> {
    Binding(get: { value.wrappedValue != nil }, set: { if !$0 { value.wrappedValue = nil } })
}

struct Editor: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var ledger: Ledger
    @State var item: Entry
    let save: (Entry) -> Void

    var body: some View {
        let sleep = item.activity == .sleep
        let tiers = sleep ? ["睡得差", "一般", "睡得好"] : (item.restore ? ["小回血", "常规", "满血"] : ["轻松", "一般", "很累"])
        NavigationStack {
            Form {
                Section {
                    DatePicker(sleep ? "醒来" : "开始", selection: Binding(get: {
                        sleep ? item.end : item.start
                    }, set: { date in
                        item.start = sleep ? date.addingTimeInterval(-Double(item.minutes) * 60) : date
                    }), in: ...Date.now)
                    Stepper("时长 \(item.minutes) 分钟", value: Binding(get: { item.minutes }, set: changeDuration), in: 1...1440)
                    HStack {
                        ForEach([-15, -5, 5, 15], id: \.self) { step in
                            Button(step > 0 ? "+\(step)" : "\(step)") {
                                changeDuration(min(1440, max(1, item.minutes + step)))
                            }.buttonStyle(.bordered).frame(maxWidth: .infinity)
                        }
                    }
                    Text("\(item.start.formatted(date: .abbreviated, time: .shortened)) – \(item.end.formatted(date: .abbreviated, time: .shortened))")
                        .font(.footnote).foregroundStyle(.secondary)
                } footer: {
                    Text("计入 \(item.day.formatted(date: .abbreviated, time: .omitted)) 的账本")
                }
                if item.activity.dual {
                    Picker("方向", selection: $item.restore) {
                        Text("消耗").tag(false)
                        Text("恢复").tag(true)
                    }.pickerStyle(.segmented)
                }
                Section("体感") {
                    Picker("体感", selection: $item.tier) {
                        ForEach(1...3, id: \.self) { Text(tiers[$0 - 1]).tag($0) }
                    }.pickerStyle(.segmented)
                    TextField("备注（可选）", text: $item.note, axis: .vertical)
                }
            }
            .navigationTitle(item.activity.preset.name)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("保存") { save(item) } }
            }
            .alert("保存失败", isPresented: showing($ledger.error), presenting: ledger.error) { _ in
                Button("好") {}
            } message: { Text($0) }
        }
    }

    func changeDuration(_ value: Int) {
        let wake = item.end
        item.minutes = value
        if item.activity == .sleep { item.start = wake.addingTimeInterval(-Double(value) * 60) }
    }
}
