import SwiftUI
import AppIntents
import HealthKit

enum UsageAction: String, AppEnum {
    case open, close
    static var typeDisplayRepresentation: TypeDisplayRepresentation = "使用事件"
    static var caseDisplayRepresentations: [UsageAction: DisplayRepresentation] = [
        .open: "打开", .close: "关闭"
    ]
}

struct TrackUsage: AppIntent {
    static var title: LocalizedStringResource = "精力账本 · 记录 App 使用"
    @Parameter(title: "App 规则名") var name: String
    @Parameter(title: "事件") var action: UsageAction

    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let store = Ledger.shared
        guard !store.locked, let rule = store.book.rules.first(where: { $0.name == name }) else {
            return .result(dialog: "请检查账本权限和规则名称。")
        }
        let key = "session." + rule.id.uuidString
        let defaults = UserDefaults.standard
        if action == .open {
            defaults.set(Date(), forKey: key)
            return .result(dialog: "已开始计时。")
        }
        guard let start = defaults.object(forKey: key) as? Date else {
            return .result(dialog: "没有对应的开始记录。")
        }
        let minutes = Int(Date().timeIntervalSince(start) / 60)
        guard minutes >= rule.threshold, let row = rule.entry(start: start, minutes: minutes, cutoff: store.book.cutoff) else {
            defaults.removeObject(forKey: key)
            return .result(dialog: "已忽略短时、超时或不计入的记录。")
        }
        guard store.save(row) else { return .result(dialog: "保存失败，请打开账本检查。") }
        defaults.removeObject(forKey: key)
        return .result(dialog: "已记录使用时长。")
    }
}

struct CollectionView: View {
    @EnvironmentObject var ledger: Ledger
    let day: Date
    @AppStorage("sleep.suggest") private var suggest = false
    @State private var busy = false
    @State private var status = ""
    @State private var night: Entry?
    @State private var rule: ScreenRule?
    @State private var search = ""
    @State private var minutes = 30
    @State private var end = Date()

    var body: some View {
        Form {
            Section("Apple 健康 · \(Book.key(day))") {
                Toggle("回到首页时检查当日睡眠", isOn: $suggest)
                Text("开启后回到前台会请求健康读取授权，找到睡眠会在账本显示待确认建议。").font(.caption)
                Button("读取主睡眠") {
                    busy = true
                    Task {
                        defer { busy = false }
                        do {
                            let result = try await SleepReader.read(day, cutoff: ledger.book.cutoff)
                            night = result
                            status = result == nil ? "没有可用睡眠记录，请检查授权、数据来源和所选日期。" : ""
                        } catch { status = "读取失败，请确认签名包含 HealthKit 权限。\n\(error.localizedDescription)" }
                    }
                }.disabled(busy)
                if busy { ProgressView() }
                if !status.isEmpty { Text(status).font(.footnote) }
                if let row = night {
                    Text("醒来 \(row.end, style: .time) · 实睡 \(row.minutes) 分钟")
                    let exists = ledger.entries.contains { $0.day == row.day && $0.activity == .sleep }
                    Button(exists ? "已有主睡眠，已跳过" : "确认记入") {
                        if ledger.save(row) { night = nil; status = "已保存" }
                    }.disabled(exists)
                }
                Text("仅读取已睡着的样本，合并重叠时段和不超过 15 分钟的间隔，扣除清醒时间。未配置健康权限时可手动速记。").font(.caption)
            }
            Section("App 使用规则") {
                Text("在「快捷指令 → 自动化 → App」分别创建打开和关闭自动化。选择立即运行，添加「精力账本 · 记录 App 使用」，填写相同规则名和对应事件。达到规则时长后自动记账。").font(.footnote)
                TextField("搜索规则", text: $search)
                ForEach(ledger.book.rules.filter { search.isEmpty || $0.name.localizedCaseInsensitiveContains(search) }) { r in
                    Button { rule = r } label: { LabeledContent(r.name, value: "\(r.mode) · \(Int(r.hourly))/小时") }
                }.onDelete { indices in
                    let rows = ledger.book.rules.filter { search.isEmpty || $0.name.localizedCaseInsensitiveContains(search) }
                    let ids = indices.map { rows[$0].id }
                    ledger.update { $0.rules.removeAll { ids.contains($0.id) } }
                }
                Button("新增规则") { rule = ScreenRule(name: "", mode: "恢复", hourly: 12) }
            }
            Section("手动补记屏幕时间") {
                DatePicker("结束", selection: $end, in: ...Date.now)
                Stepper("\(minutes) 分钟", value: $minutes, in: 1...1440)
                Slider(value: Binding(get: { Double(minutes) }, set: { minutes = Int($0) }), in: 1...1440, step: 1)
                Menu("按规则记入") {
                    ForEach(ledger.book.rules.filter { $0.mode != "忽略" }) { r in
                        Button(r.name) {
                            if let row = r.entry(start: end.addingTimeInterval(-Double(minutes * 60)), minutes: minutes,
                                                 cutoff: ledger.book.cutoff), ledger.save(row) {
                                status = "已记录 \(r.name) \(minutes) 分钟"
                            }
                        }
                    }
                }
                Text("默认恢复类前 60 分钟全额计入，随后 30 分钟减半，再往后无增益。凌晨 0–4 点按半价消耗。").font(.caption)
            }
        }.navigationTitle("采集与规则")
        .sheet(item: $rule) { RuleEditor(rule: $0) }
    }
}

struct RuleEditor: View {
    @EnvironmentObject var ledger: Ledger
    @Environment(\.dismiss) var dismiss
    @State var rule: ScreenRule
    var body: some View {
        NavigationStack {
            Form {
                TextField("App 名称", text: $rule.name)
                Picker("计入方式", selection: $rule.mode) {
                    ForEach(["恢复","消耗","忽略"], id: \.self) { Text($0) }
                }
                Stepper("自动记账门槛 \(rule.threshold) 分钟", value: $rule.threshold, in: 1...1440)
                if rule.mode == "恢复" {
                    Stepper("恢复上限 \(rule.decay) 分钟", value: $rule.decay, in: 1...1440, step: 5)
                    Toggle("凌晨 0–4 点转为半价消耗", isOn: $rule.flip)
                }
                Stepper("每小时 \(Int(rule.hourly)) 点", value: $rule.hourly, in: 1...100)
            }.navigationTitle("使用规则")
            .toolbar {
                Button("保存") {
                    if ledger.update({ book in
                        book.rules.removeAll { $0.id == rule.id }
                        book.rules.append(rule)
                    }) { dismiss() }
                }.disabled(rule.name.trimmingCharacters(in: .whitespaces).isEmpty ||
                           ledger.book.rules.contains { $0.id != rule.id && $0.name == rule.name })
            }
        }
    }
}

enum SleepReader {
    static func read(_ day: Date, cutoff: Int) async throws -> Entry? {
        guard HKHealthStore.isHealthDataAvailable(),
              let type = HKObjectType.categoryType(forIdentifier: .sleepAnalysis) else { return nil }
        let store = HKHealthStore()
        try await store.requestAuthorization(toShare: [], read: [type])
        let calendar = Calendar.current
        guard let start = calendar.date(byAdding: .hour, value: -12, to: day),
              let end = calendar.date(byAdding: .hour, value: 24 + cutoff / 60 + 1, to: day) else { return nil }
        let predicate = HKQuery.predicateForSamples(withStart: start, end: min(end, Date()))
        let query = HKSampleQueryDescriptor(predicates: [.categorySample(type: type, predicate: predicate)],
                                            sortDescriptors: [SortDescriptor(\HKCategorySample.startDate)])
        let samples = try await query.result(for: store)
        let asleep = HKCategoryValueSleepAnalysis.allAsleepValues.map(\.rawValue)
        let spans = samples.filter { asleep.contains($0.value) }.map { DateInterval(start: $0.startDate, end: $0.endDate) }
        return mainSleep(spans, day: day, cutoff: cutoff)
    }
}

struct SleepSuggestion: View {
    @EnvironmentObject var ledger: Ledger
    @Environment(\.scenePhase) private var phase
    @AppStorage("sleep.suggest") private var suggest = false
    @AppStorage("sleep.dismissed") private var hiddenDay = ""
    @State private var candidate: Entry?
    @State private var lastAttempt = Date.distantPast
    let day: Date

    var body: some View {
        let key = Book.key(day)
        if suggest && hiddenDay != key {
            Group {
                if let row = candidate, row.day == day {
                    VStack(alignment: .leading) {
                        Label("Apple 健康 · 实睡 \(row.minutes) 分钟", systemImage: "bed.double")
                        Text("\(row.start, style: .time) – \(row.end, style: .time)")
                        HStack {
                            Button("确认记入") {
                                if !ledger.entries.contains(where: { $0.day == day && $0.activity == .sleep }),
                                   ledger.save(row) { hiddenDay = key }
                            }
                            Spacer()
                            Button("今天忽略") { hiddenDay = key }
                        }.buttonStyle(.borderless)
                    }
                } else {
                    Text("尚未确认主睡眠，可在「我的」检查健康数据。").font(.caption).foregroundStyle(.secondary)
                }
            }
            .task(id: "\(key)-\(phase == .active)-\(ledger.book.cutoff)") {
                guard phase == .active, Date().timeIntervalSince(lastAttempt) > 30 else { return }
                lastAttempt = .now
                let result = try? await SleepReader.read(day, cutoff: ledger.book.cutoff)
                if !Task.isCancelled { candidate = result }
            }
        }
    }
}
