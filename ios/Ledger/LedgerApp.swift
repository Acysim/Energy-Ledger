import SwiftUI
import Combine
import UniformTypeIdentifiers

struct Backup: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    let data: Data

    init(_ entries: Book) throws { data = try JSONEncoder().encode(entries) }
    init(configuration: ReadConfiguration) throws {
        guard let bytes = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        data = bytes
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }

    static func load(_ url: URL) throws -> Book {
        try Book.decode(Data(contentsOf: url))
    }
}

@MainActor
final class Ledger: ObservableObject {
    static let shared = Ledger()
    @Published private(set) var book = Book()
    var entries: [Entry] { book.entries }
    @Published private(set) var previous: Book?
    @Published var error: String?
    @Published private(set) var locked = false
    private let file = URL.applicationSupportDirectory.appending(path: "ledger.json")

    init() {
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(),
                                                    withIntermediateDirectories: true)
            do { book = try Backup.load(file) }
            catch CocoaError.fileReadNoSuchFile {}
        } catch {
            locked = true
            self.error = "无法读取账本，已暂停写入。\(error.localizedDescription)"
        }
    }

    @discardableResult
    func replace(_ rows: Book, undo: Bool = false) -> Bool {
        guard !locked else { return false }
        guard rows.valid else { error = "请检查时长、名称和活动参数。"; return false }
        do {
            try Backup(rows).data.write(to: file, options: [.atomic, .completeFileProtection])
            previous = undo ? nil : book
            book = rows
            return true
        } catch {
            self.error = "保存失败，原账本已保留。\(error.localizedDescription)"
            return false
        }
    }

    @discardableResult
    func update(_ change: (inout Book) -> Void) -> Bool {
        var next = book
        change(&next)
        return replace(next)
    }

    func save(_ draft: Entry) -> Bool {
        update { $0.record([draft]) }
    }
}

@main
struct LedgerApp: App {
    @StateObject private var ledger = Ledger.shared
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
    @State private var pending: Book?
    private let clock = Timer.publish(every: 30, on: .main, in: .common).autoconnect()

    private func refresh() {
        let current = ledger.book.day(.now)
        if day == today { day = current }
        today = current
    }

    private func add(_ template: Template) {
        let activity = template.kind
        let calendar = Calendar.current
        let hour = activity == .sleep ? 8 : 12
        let reference = calendar.date(bySettingHour: hour, minute: 0, second: 0, of: day)!
        let now = Date.now
        var item = template.draft(ending: day == today && (activity != .sleep || now < reference) ? now : reference, cutoff: ledger.book.cutoff)
        if item.day != day {
            item.start = calendar.date(bySettingHour: ledger.book.cutoff / 60, minute: ledger.book.cutoff % 60, second: 0, of: day)!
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
                    if day == today && report.sleep == nil && !ledger.locked {
                        SleepSuggestion(day: day)
                    }
                    CompanionBubble(report: report)
                    Rhythm(report: report, day: day)
                    Section("速记") {
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 93))], spacing: 12) {
                            ForEach(ledger.book.active) { activity in
                                Button { add(activity) } label: {
                                    VStack(spacing: 6) {
                                        Image(systemName: activity.kind.preset.icon).font(.title3)
                                        Text(activity.name).font(.caption).lineLimit(1).minimumScaleFactor(0.75)
                                    }
                                    .frame(maxWidth: .infinity, minHeight: 62)
                                    .background((activity.restore ? Color.teal : Color.pink).opacity(0.09),
                                                in: RoundedRectangle(cornerRadius: 14))
                                }
                                .buttonStyle(.plain)
                                .foregroundStyle(activity.restore ? Color.teal : Color.pink)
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
                BatchView(day: day)
            }.tabItem { Label("补录", systemImage: "square.and.pencil") }

            NavigationStack {
                Review(entries: ledger.entries, day: day)
            }.tabItem { Label("复盘", systemImage: "chart.bar") }

            NavigationStack {
                Form {
                    SettingsLinks(day: day)
                    Section("本机数据 · \(ledger.entries.count) 条记录") {
                        Button("导出 JSON 备份") {
                            do { backup = try Backup(ledger.book); exporting = true }
                            catch { ledger.error = error.localizedDescription }
                        }
                        Button("从文件恢复") { importing = true }
                    }.disabled(ledger.locked)
                    Section("版本与更新") {
                        LabeledContent("精力账本", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "iOS")
                        Link("查看 iOS 构建", destination: URL(string: "https://github.com/Acysim/Energy-Ledger/actions/workflows/ios.yml")!)
                        Text("更新前请先导出备份。下载未签名 IPA 后，使用相同的签名身份和应用标识符安装。").font(.footnote)
                    }
                    Section("记账规则") {
                        Text("换日时间可调整，已保存的记录保留原换日规则。主睡眠按醒来时间归属，其他活动按开始时间归属。")
                        Text("三档体感用于调整下次记账的费率。已记录的活动保留当时的费率。")
                        Text("导入将替换账本和人设。Android 历史报告、任务和学习事件不会迁移，历史分数按导入的全局系数重算。")
                    Text("数据保存在本机。支持恢复 iOS 备份和导入 Android v3–5 账本，导出文件为明文，请妥善保管。")
                    }
                }.navigationTitle("我的")
            }.tabItem { Label("我的", systemImage: "person") }
        }
        .onAppear { refresh() }
        .onChange(of: ledger.book.cutoff) { _, _ in refresh() }
        .onReceive(clock) { _ in refresh() }
        .onChange(of: phase) { _, value in if value == .active { refresh() } }
        .sheet(item: $draft) { item in
            Editor(item: item) { saved in
                if ledger.save(saved) { day = min(saved.day, today); draft = nil }
            }
        }
        .confirmationDialog("删除这条记录？", isPresented: showing($deleting), titleVisibility: .visible,
                            presenting: deleting) { item in
            Button("删除\(item.title)", role: .destructive) {
                ledger.update { book in book.entries.removeAll { $0.id == item.id } }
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
        .confirmationDialog("用备份中的 \(pending?.entries.count ?? 0) 条记录替换整个账本？",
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
                        item.wake = nil
                        item.start = sleep ? date.addingTimeInterval(-Double(item.minutes) * 60) : date
                    }), in: ...Date.now)
                    HStack {
                        Text("分钟")
                        TextField("1–1440", value: Binding(get: { item.minutes }, set: {
                            changeDuration(min(1440, max(1, $0)))
                        }), format: .number).keyboardType(.numberPad).multilineTextAlignment(.trailing)
                    }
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
                if item.dual {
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
            .navigationTitle(item.title)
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
        item.wake = nil
        item.minutes = value
        if item.activity == .sleep { item.start = wake.addingTimeInterval(-Double(value) * 60) }
    }
}
