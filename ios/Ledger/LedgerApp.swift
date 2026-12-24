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

struct ExportFile: FileDocument {
    static var readableContentTypes: [UTType] { [.json, .commaSeparatedText] }
    let data: Data

    init(data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws {
        guard let bytes = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        data = bytes
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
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
    static let upgrade = URL.applicationSupportDirectory.appending(path: "before-upgrade.json")
    static let restore = URL.applicationSupportDirectory.appending(path: "before-restore.json")
    @Published private(set) var snapshots: [URL] = []

    private func listSnapshots() {
        snapshots = [Self.upgrade, Self.restore].filter { FileManager.default.fileExists(atPath: $0.path) }
    }

    private func snapshot(_ destination: URL) throws {
        let bytes = try Data(contentsOf: file)
        _ = try Book.decode(bytes)
        try bytes.write(to: destination, options: [.atomic, .completeFileProtection])
        listSnapshots()
    }

    func importBook(_ incoming: Book) -> Bool {
        guard !locked else { return false }
        do {
            if FileManager.default.fileExists(atPath: file.path) { try snapshot(Self.restore) }
        } catch {
            self.error = "无法备份当前账本，已取消恢复。"
            return false
        }
        var next = incoming
        next.shortVisits = nil
        return replace(next)
    }

    func clearAll() -> Bool {
        guard !locked else { return false }
        do {
            if FileManager.default.fileExists(atPath: file.path) { try snapshot(Self.restore) }
        } catch {
            self.error = "无法备份当前账本，已取消清空。"
            return false
        }
        return replace(Book())
    }

    init() {
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(),
                                                    withIntermediateDirectories: true)
            do { book = try Backup.load(file) }
            catch CocoaError.fileReadNoSuchFile {}
            listSnapshots()
            let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""
            if UserDefaults.standard.string(forKey: "lastLedgerBuild") != build {
                do {
                    if FileManager.default.fileExists(atPath: file.path) { try snapshot(Self.upgrade) }
                    UserDefaults.standard.set(build, forKey: "lastLedgerBuild")
                } catch { self.error = "版本切换备份失败，请手动导出备份。" }
            }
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
    @StateObject private var jobs = AIJobs()
    var body: some Scene {
        WindowGroup {
            Dashboard().environmentObject(jobs).environmentObject(ledger).tint(Palette.pink).environment(\.locale, Locale(identifier: "zh_CN"))
        }
    }
}

struct Dashboard: View {
    @EnvironmentObject var jobs: AIJobs
    @EnvironmentObject var ledger: Ledger
    @Environment(\.scenePhase) private var phase
    @State private var selectedTab = 0
    @State private var day = Entry.logicalDay(.now)
    @State private var today = Entry.logicalDay(.now)
    @State private var draft: Entry?
    @State private var deleting: Entry?
    @State private var ruleChange: Entry?
    @State private var exportFile: ExportFile?
    @State private var exportType: UTType = .json
    @State private var exportName = "精力账本"
    @State private var exporting = false
    @State private var importing = false
    @State private var pending: Book?
    @State private var confirmingClear = false
    private let clock = Timer.publish(every: 30, on: .main, in: .common).autoconnect()

    private func refresh() {
        let current = ledger.book.day(.now)
        if day == today { day = current }
        today = current
    }

    private func handleSave(original item: Entry, saved: Entry) {
        var value = saved
        if item.screen != nil {
            value.sourceRule = nil
            value.screenActiveSeconds = nil
            if saved.minutes != item.minutes || saved.start != item.start {
                value.sessionEnd = nil
            }
            if let i = ledger.book.ruleIndex(for: item),
               saved.restore != item.restore || saved.minutes != item.minutes || saved.start != item.start {
                var adjustedRule = ledger.book.rules[i]
                adjustedRule.mode = saved.restore ? "恢复" : "消耗"
                if let recomputed = adjustedRule.entry(start: value.start, minutes: value.minutes,
                                                       cutoff: value.cutoff ?? ledger.book.cutoff, through: value.end) {
                    value.rate = recomputed.rate
                } else {
                    value.rate = adjustedRule.hourly
                }
            }
        }
        if ledger.save(value) {
            day = min(value.day, today)
            draft = nil
            if ledger.book.ruleIndex(for: value) != nil && (item.restore != value.restore || item.tier != value.tier) {
                ruleChange = value
            }
        }
    }

    private func handleImport(_ result: Result<URL, Error>) {
        do {
            let url = try result.get()
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            pending = try Backup.load(url)
        } catch {
            ledger.error = "无法导入备份。\(error.localizedDescription)"
        }
    }

    private var mineTab: some View {
        NavigationStack {
            Form {
                SettingsLinks(day: day)
                NavigationLink {
                    JobMonitor()
                } label: {
                    Label("AI 任务 · 运行中 \(jobs.running.count)", systemImage: "clock.arrow.circlepath")
                }
                if !jobs.warning.isEmpty { Text(jobs.warning).foregroundStyle(.orange) }
                Section("本机数据 · \(ledger.entries.count) 条记录") {
                    Button("导出 JSON 备份") {
                        do {
                            exportFile = ExportFile(data: try Backup(ledger.book).data)
                            exportType = .json
                            exportName = "精力账本"
                            exporting = true
                        } catch { ledger.error = error.localizedDescription }
                    }
                    Button("导出 CSV 流水") {
                        exportFile = ExportFile(data: ledger.book.csvData())
                        exportType = .commaSeparatedText
                        exportName = "精力账本流水"
                        exporting = true
                    }
                    Button("从文件恢复") { importing = true }
                    ForEach(ledger.snapshots, id: \.self) { url in
                        Button(url == Ledger.upgrade ? "恢复版本切换前的账本" : "恢复上次导入前的账本") {
                            do { pending = try Backup.load(url) }
                            catch { ledger.error = error.localizedDescription }
                        }
                    }
                    Button("清空账本数据", role: .destructive) { confirmingClear = true }
                    Text("新版本首次打开、替换或清空账本前各保留一份本机快照。卸载会删除快照，请另行导出。").font(.caption)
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
                    Text("数据保存在本机。支持恢复 iOS 备份和导入 Android v2–5 账本，导出文件为明文，请妥善保管。")
                }
            }.ledgerSurface().navigationTitle("我的").navigationBarTitleDisplayMode(.inline)
        }
    }

    private var tabs: some View {
        TabView(selection: $selectedTab) {
            NavigationStack {
                Home(day: $day, today: today, draft: $draft, deleting: $deleting, onOpenReview: { selectedTab = 2 })
            }.tabItem { Label("首页", systemImage: "house.fill") }.tag(0)

            NavigationStack {
                BatchView(day: day) { targetDay in
                    day = min(targetDay, today)
                    selectedTab = 0
                }
            }.tabItem { Label("补录", systemImage: "plus.circle.fill") }.tag(1)

            NavigationStack {
                Review(entries: ledger.entries, day: day)
            }.tabItem { Label("复盘", systemImage: "calendar") }.tag(2)

            mineTab.tabItem { Label("我的", systemImage: "person.fill") }.tag(3)
        }
    }

    private var tabsWithDialogs: some View {
        tabs
            .onAppear { refresh() }
            .onChange(of: ledger.book.cutoff) { _, _ in refresh() }
            .onReceive(clock) { _ in refresh() }
            .onChange(of: phase) { _, value in if value == .active { jobs.reload(); refresh() } else { jobs.flush() } }
            .sheet(item: $draft) { item in
                Editor(item: item) { saved in handleSave(original: item, saved: saved) }
            }
            .confirmationDialog("也更新此 App 的默认方向与体感？", isPresented: showing($ruleChange),
                                titleVisibility: .visible, presenting: ruleChange) { item in
                Button("同步到后续使用记录") {
                    ledger.update { book in
                        guard let i = book.ruleIndex(for: item) else { return }
                        book.rules[i].mode = item.restore ? "恢复" : "消耗"
                        book.rules[i].tier = item.tier
                    }
                }
                Button("仅此一次", role: .cancel) {}
            }
            .confirmationDialog("删除这条记录？", isPresented: showing($deleting), titleVisibility: .visible,
                                presenting: deleting) { item in
                Button("删除\(item.title)", role: .destructive) {
                    ledger.update { book in book.entries.removeAll { $0.id == item.id } }
                }
                if ledger.book.ruleIndex(for: item) != nil {
                    Button("删除并忽略该 App 后续记录", role: .destructive) {
                        ledger.update { book in
                            if let i = book.ruleIndex(for: item) { book.rules[i].mode = "忽略" }
                            book.entries.removeAll { $0.id == item.id }
                        }
                    }
                }
            }
    }

    var body: some View {
        tabsWithDialogs
            .fileExporter(isPresented: $exporting, document: exportFile, contentType: exportType, defaultFilename: exportName) {
                if case .failure(let error) = $0 { ledger.error = error.localizedDescription }
            }
            .confirmationDialog("清空全部本机记录并恢复默认设置？", isPresented: $confirmingClear, titleVisibility: .visible) {
                Button("清空账本", role: .destructive) {
                    if ledger.clearAll() {
                        jobs.reset()
                        UserDefaults.standard.set(false, forKey: "warm.auto")
                    }
                }
            } message: {
                Text("清空前会自动保留一份本机快照，可在「本机数据」或首页撤销恢复。")
            }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.json], onCompletion: handleImport)
            .confirmationDialog("用备份中的 \(pending?.entries.count ?? 0) 条记录替换整个账本？",
                                isPresented: showing($pending), titleVisibility: .visible, presenting: pending) { rows in
                Button("替换账本", role: .destructive) { if ledger.importBook(rows) { jobs.reset(); UserDefaults.standard.set(false, forKey: "warm.auto") } }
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
        let entryCutoff = item.cutoff ?? ledger.book.cutoff
        let crosses = Entry.logicalDay(item.start, cutoff: entryCutoff) != Entry.logicalDay(item.end, cutoff: entryCutoff)
        let switchable = ledger.book.active.filter { $0.kind != .sleep }
        NavigationStack {
            Form {
                if item.screen == nil && !sleep && !switchable.isEmpty {
                    Section("活动") {
                        Picker("所属活动", selection: Binding(
                            get: { item.key },
                            set: { newID in
                                guard let tpl = switchable.first(where: { $0.id == newID }) else { return }
                                item.activity = tpl.kind
                                item.template = tpl
                                if !tpl.dual { item.restore = tpl.restore }
                            }
                        )) {
                            ForEach(switchable) { tpl in
                                Text(tpl.name).tag(tpl.id)
                            }
                        }
                    }
                }
                Section {
                    if sleep {
                        SleepTimes(item: $item)
                    } else {
                        DatePicker("开始", selection: Binding(get: { item.start }, set: {
                            item.start = $0; item.sessionEnd = nil; item.wake = nil
                        }), in: ...Date.now)
                    }
                    HStack {
                        Text(sleep ? "实睡分钟" : "分钟")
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
                    VStack(alignment: .leading, spacing: 3) {
                        Text("计入 \(item.day.formatted(date: .abbreviated, time: .omitted)) 的账本")
                            .font(.caption.weight(.medium))
                        if sleep {
                            Text("主睡眠按醒来时的逻辑日计算当日精力上限。")
                                .font(.caption2).foregroundStyle(.secondary)
                        } else if crosses {
                            Text(String(format: "跨过 %02d:%02d 日切，按开始时间归账。", entryCutoff / 60, entryCutoff % 60))
                                .font(.caption2).foregroundStyle(.secondary)
                        }
                    }
                    .padding(10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background((sleep || crosses) ? Palette.blue.opacity(0.11) : Color.secondary.opacity(0.07),
                                in: RoundedRectangle(cornerRadius: 10))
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
                ToolbarItem(placement: .confirmationAction) { Button("保存") { save(item) }.disabled(!item.valid || (sleep && item.elapsedMinutes > 1440)) }
            }
            .alert("保存失败", isPresented: showing($ledger.error), presenting: ledger.error) { _ in
                Button("好") {}
            } message: { Text($0) }
        }
    }

    func changeDuration(_ value: Int) {
        if item.activity == .sleep {
            item.wake = item.end
        } else {
            item.sessionEnd = nil
            item.wake = nil
        }
        item.minutes = value
    }
}

struct SleepTimes: View {
    @Binding var item: Entry
    var body: some View {
        Toggle("记录上床时间", isOn: Binding(get: { item.bedtime != nil }, set: { item.bedtime = $0 ? item.start : nil }))
        if item.bedtime != nil {
            DatePicker("上床", selection: Binding(get: { item.bedtime ?? item.start }, set: { item.bedtime = $0 }), in: ...item.start)
        }
        DatePicker("入睡", selection: Binding(get: { item.start }, set: { start in
            let end = item.end
            let awake = max(0, item.elapsedMinutes - item.minutes)
            item.wake = end
            item.start = start
            if let bed = item.bedtime, bed > start { item.bedtime = start }
            let total = item.elapsedMinutes
            item.minutes = min(max(total - awake, 1), max(1, min(total, 1440)))
        }), in: ...Date.now)
        DatePicker("醒来", selection: Binding(get: { item.end }, set: { end in
            let awake = max(0, item.elapsedMinutes - item.minutes)
            item.wake = end
            let total = item.elapsedMinutes
            item.minutes = min(max(total - awake, 1), max(1, min(total, 1440)))
        }), in: ...Date.now)
        Stepper("中途清醒 \(item.interruptions ?? 0) 次", value: Binding(get: { item.interruptions ?? 0 },
                set: { item.interruptions = $0 }), in: 0...100)
        if !(1...1440).contains(item.elapsedMinutes) || item.minutes > item.elapsedMinutes {
            Text("入睡到醒来需在 1–1440 分钟内，实睡不能超过这段时间。").foregroundStyle(.orange)
        } else {
            Text("时段共 \(item.elapsedMinutes) 分钟，扣除清醒 \(item.elapsedMinutes - item.minutes) 分钟。调整起止后请重新核对实睡。")
                .font(.caption).foregroundStyle(.secondary)
        }
    }
}
