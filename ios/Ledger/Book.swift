import Foundation

struct Template: Codable, Identifiable, Equatable {
    var id: String
    var kind: Activity
    var name: String
    var minutes: Int
    var restore: Bool
    var dual: Bool
    var mental: Double
    var physical: Double
    var archived = false
    var pinned: Bool?
    var category: String?
    var isPinned: Bool { pinned ?? (Activity.allCases.prefix(6).contains(kind) && id == kind.id) }

    init(_ kind: Activity) {
        self.kind = kind
        id = kind.id
        name = kind.preset.name
        minutes = kind.preset.minutes
        restore = kind.restores
        dual = kind.dual
        mental = kind.preset.mental
        physical = kind.preset.physical
    }

    static func custom(_ name: String) -> Self {
        var t = Template(.read)
        t.id = UUID().uuidString
        t.name = name
        t.mental = 0.4
        t.physical = 0.3
        return t
    }

    var valid: Bool {
        !id.isEmpty && !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && (1...1440).contains(minutes) && mental >= 0 && physical >= 0
            && mental + physical <= 1.000001 && (kind != .sleep || (restore && !dual))
    }

    func draft(ending: Date, cutoff: Int) -> Entry {
        var item = Entry(kind, ending: ending)
        item.minutes = minutes
        item.start = ending.addingTimeInterval(-Double(minutes * 60))
        item.template = self
        item.restore = restore
        item.cutoff = cutoff
        return item
    }
}

struct Persona: Codable, Equatable {
    var enabled = true
    var name = "提醒酱"
    var role = "陪你记录精力的伙伴"
    var character = "细心、平和"
    var style = "温柔克制，不说教"
    var call = ""
    var memory = ""
    var rules = "精力低时提醒休息，忙完后肯定付出"
    var lines = ""
    var raw = ""
    var avatar: Data?

    var prompt: String {
        "你是\(name)，\(role)。性格：\(character)。语气：\(style)。称呼：\(call)。记忆：\(memory)。规则：\(rules)。"
    }
}

struct ScreenRule: Codable, Identifiable, Equatable {
    var id = UUID()
    var name: String
    var mode: String
    var hourly: Double
    var tier: Int?
    var threshold = 3
    var decay = 90
    var flip = true

    func entry(start: Date, minutes: Int, cutoff: Int, through: Date? = nil) -> Entry? {
        guard mode != "忽略", (1...1440).contains(minutes) else { return nil }
        let rawFinish = through ?? start.addingTimeInterval(Double(minutes * 60))
        let finish = rawFinish > start ? rawFinish : start.addingTimeInterval(Double(minutes * 60))
        var item = Entry(.game, ending: finish)
        item.start = start
        item.minutes = minutes
        item.screen = name
        item.screenRuleID = id
        item.tier = tier ?? 2
        item.cutoff = cutoff
        if mode == "消耗" {
            item.restore = false
            item.rate = hourly
            return item
        }
        let spanSeconds = max(1.0, finish.timeIntervalSince(start))
        let limit = Double(decay <= 0 ? 90 : decay)
        func area(_ x: Double) -> Double {
            let capped = min(max(0, x), limit)
            return capped <= 60 ? capped : 60 + 0.5 * (capped - 60)
        }
        let calendar = Calendar.current
        var cursor = start
        var elapsed = 0.0
        var totalCredit = 0.0
        while cursor < finish {
            let dayStart = calendar.startOfDay(for: cursor)
            let fourAM = calendar.date(byAdding: .hour, value: 4, to: dayStart) ?? dayStart.addingTimeInterval(14400)
            let nextDay = calendar.date(byAdding: .day, value: 1, to: dayStart) ?? dayStart.addingTimeInterval(86400)
            let isNight = cursor < fourAM
            let boundary = min(finish, isNight ? fourAM : nextDay)
            let chunkSeconds = max(0.0, boundary.timeIntervalSince(cursor))
            let chunkMinutes = Double(minutes) * (chunkSeconds / spanSeconds)
            if isNight {
                if flip { totalCredit -= 0.5 * chunkMinutes }
            } else {
                totalCredit += area(elapsed + chunkMinutes) - area(elapsed)
            }
            elapsed += chunkMinutes
            cursor = boundary
        }
        item.restore = totalCredit >= 0
        item.rate = abs(totalCredit) * hourly / Double(minutes)
        return item
    }
}

enum RhythmKind: Int, CaseIterable {
    case sleep = 0, nightDrain = 1, drain = 2, restore = 3
}

struct RhythmPart: Equatable {
    let kind: RhythmKind
    let start: Double
    let end: Double
}

struct Book: Codable {
    var version = 2
    var shortVisits: [String: Visit]?
    var trackResets: [String: Date]?
    var onboardingDate: String?
    var skippedCalibration: Set<String>?
    var entries: [Entry] = []
    var catalog = Activity.allCases.map(Template.init)
    var cutoff = 240
    var baseScale = 1.0
    var feedback: [String: Int] = [:]
    var resets: [String: Date] = [:]
    var persona = Persona()
    var rules = [ScreenRule(name: "哔哩哔哩", mode: "恢复", hourly: 12),
                 ScreenRule(name: "网易云音乐", mode: "恢复", hourly: 10),
                 ScreenRule(name: "微信", mode: "消耗", hourly: 15),
                 ScreenRule(name: "抖音", mode: "消耗", hourly: 10),
                 ScreenRule(name: "QQ 音乐", mode: "恢复", hourly: 10),
                 ScreenRule(name: "小宇宙", mode: "恢复", hourly: 10),
                 ScreenRule(name: "微信读书", mode: "恢复", hourly: 10),
                 ScreenRule(name: "WPS", mode: "消耗", hourly: 18),
                 ScreenRule(name: "钉钉", mode: "消耗", hourly: 16),
                 ScreenRule(name: "飞书", mode: "消耗", hourly: 16),
                 ScreenRule(name: "Notion", mode: "消耗", hourly: 16),
                 ScreenRule(name: "百词斩", mode: "消耗", hourly: 15),
                 ScreenRule(name: "王者荣耀", mode: "消耗", hourly: 20),
                 ScreenRule(name: "和平精英", mode: "消耗", hourly: 20),
                 ScreenRule(name: "金铲铲之战", mode: "消耗", hourly: 18),
                 ScreenRule(name: "快手", mode: "消耗", hourly: 10),
                 ScreenRule(name: "小红书", mode: "消耗", hourly: 10)]

    var active: [Template] { catalog.filter { !$0.archived } }
    var quick: [Template] { Array(active.filter(\.isPinned).prefix(6)) }

    func day(_ date: Date) -> Date { Entry.logicalDay(date, cutoff: cutoff) }
    static func key(_ date: Date) -> String {
        let c = Calendar.current.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", c.year ?? 0, c.month ?? 0, c.day ?? 0)
    }
    func scale(before day: Date? = nil) -> Double {
        let last = day.map(Self.key) ?? "9999-99-99"
        return feedback.keys.sorted().filter { $0 < last }.reduce(baseScale) { scale, key in
            min(1.35, max(0.70, scale + Double(feedback[key] ?? 0) * 0.03))
        }
    }

    func resetDate(_ item: Entry) -> Date {
        max(trackResets?[item.track] ?? .distantPast, resets[item.key] ?? .distantPast)
    }

    func learned(_ item: Entry) -> Double {
        Report.learnedRate(for: item, history: entries, since: resetDate(item))
    }

    mutating func record(_ drafts: [Entry]) {
        for var item in drafts.sorted(by: { $0.start < $1.start }) {
            let existing = entries.first { $0.id == item.id }
            entries.removeAll { $0.id == item.id }
            item.cutoff = item.cutoff ?? cutoff
            item.scale = scale(before: item.day)
            if item.screen == nil { item.rate = learned(item) }
            item.created = existing?.created ?? .now
            entries.append(item)
            if onboardingDate == nil {
                onboardingDate = Self.key(item.day)
            }
        }
    }

    var valid: Bool {
        version == 2 && (0...480).contains(cutoff) && (0.7...1.35).contains(baseScale)
            && feedback.values.allSatisfy { (-1...1).contains($0) }
            && entries.allSatisfy({ $0.valid && $0.unmatched == nil }) && Set(entries.map(\.id)).count == entries.count
            && !catalog.isEmpty && catalog.allSatisfy(\.valid) && Set(catalog.map(\.id)).count == catalog.count
            && Set(rules.map(\.id)).count == rules.count
            && rules.allSatisfy { (1...3).contains($0.tier ?? 2) && !$0.name.isEmpty && (0...200).contains($0.hourly) && ["恢复","忽略","消耗"].contains($0.mode) }
    }

    static func decode(_ data: Data) throws -> Book {
        var book = Book()
        let decoder = JSONDecoder()
        if let old = try? decoder.decode([Entry].self, from: data) {
            book.entries = old.map { row in
                var fixed = row
                fixed.cutoff = row.cutoff ?? 240
                return fixed
            }
        } else if let android = try? decoder.decode(AndroidBackup.self, from: data) {
            book = try android.convert()
        } else {
            book = try decoder.decode(Book.self, from: data)
        }
        guard book.valid else { throw CocoaError(.fileReadCorruptFile) }
        return book
    }
}

// Only decode fields needed by iOS. Android timestamps are milliseconds since 1970.
private struct AndroidBackup: Decodable {
    struct Profile: Decodable {
        let day_cutoff_minutes: Int
        let global_drain_scale: Double
        let onboarding_start_date: String?
    }
    struct Preset: Decodable {
        let id, code, name, default_polarity: String
        let default_duration_min, sort_order: Int
        let is_dual_attribute, is_archived: Bool
        let is_pinned_quick: Bool?
        let category: String?
        let mental_weight, physical_weight: Double
    }
    struct Log: Decodable {
        let id, activity_id, activity_name_snapshot, polarity, source, note: String
        let feedback_tier, duration_min: Int
        let started_at, ended_at, created_at, used_rate_per_hour: Double
        let is_deleted: Bool
        let package_name: String?
    }
    struct DayState: Decodable {
        let logical_date: String
        let calibration_status: String
    }
    struct Companion: Decodable {
        let name, persona, personality, speaking_style, user_call_name, memory, warm_message_rules: String
        let custom_fallback_lines: [String]
        let raw_prompt_backup: String?
    }
    struct Rule: Decodable {
        let package_name, app_label, default_polarity: String
        let default_rate_per_hour: Double
        let overtime_decay_min, min_threshold_min, default_feedback_tier: Int?
        let late_night_flip_drain, is_ignored, auto_import_enabled: Bool?
    }
    let app_energy_rules: [Rule]?
    let daily_states: [DayState]?
    let schema_version: Int
    let user_profile: [Profile]
    let activities: [Preset]
    let energy_logs: [Log]
    let companion_profile: [Companion]?

    func convert() throws -> Book {
        guard (2...5).contains(schema_version), user_profile.count == 1,
              let profile = user_profile.first else { throw CocoaError(.fileReadCorruptFile) }
        var b = Book()
        b.cutoff = profile.day_cutoff_minutes
        b.onboardingDate = profile.onboarding_start_date
        var importedFeedback: [String: Int] = [:]
        var skipped: Set<String> = []
        if let states = daily_states {
            for state in states {
                switch state.calibration_status {
                case "higher_than_felt": importedFeedback[state.logical_date] = 1
                case "accurate": importedFeedback[state.logical_date] = 0
                case "lower_than_felt": importedFeedback[state.logical_date] = -1
                case "skipped": skipped.insert(state.logical_date)
                default: break
                }
            }
        }
        if !skipped.isEmpty { b.skippedCalibration = skipped }
        if !importedFeedback.isEmpty {
            let computed = importedFeedback.keys.sorted().reduce(1.0) { scale, key in
                min(1.35, max(0.70, scale + Double(importedFeedback[key] ?? 0) * 0.03))
            }
            if abs(computed - profile.global_drain_scale) < 1e-6 {
                b.baseScale = 1.0
                b.feedback = importedFeedback
            } else {
                b.baseScale = profile.global_drain_scale
            }
        } else {
            b.baseScale = profile.global_drain_scale
        }
        var byId: [String: Template] = [:]
        b.catalog = try activities.sorted { $0.sort_order < $1.sort_order }.map { row in
            guard byId[row.id] == nil else { throw CocoaError(.fileReadCorruptFile) }
            let code = row.code == "main_sleep" ? Activity.sleep.rawValue : row.code
            var t = Activity(rawValue: code).map(Template.init) ?? Template.custom(row.name)
            t.id = code
            t.name = row.name
            t.minutes = row.default_duration_min
            t.restore = row.default_polarity == "restore"
            t.dual = row.is_dual_attribute
            t.archived = row.is_archived
            t.pinned = row.is_pinned_quick
            t.category = row.category
            t.mental = row.mental_weight
            t.physical = row.physical_weight
            guard t.valid else { throw CocoaError(.fileReadCorruptFile) }
            byId[row.id] = t
            return t
        }
        var names: [String: String] = [:]
        if let rules = app_energy_rules {
            b.rules = []
            var used = Set<String>()
            for r in rules {
                let name = used.insert(r.app_label).inserted ? r.app_label : r.package_name
                names[r.package_name] = name
                let ignored = r.is_ignored == true || r.auto_import_enabled == false
                let mode = ignored ? "忽略" : (r.default_polarity == "restore" ? "恢复" : "消耗")
                b.rules.append(ScreenRule(name: name, mode: mode, hourly: r.default_rate_per_hour,
                                          tier: r.default_feedback_tier, threshold: max(1, r.min_threshold_min ?? 3),
                                          decay: max(1, r.overtime_decay_min ?? 90),
                                          flip: r.late_night_flip_drain ?? true))
            }
        }
        for row in energy_logs where !row.is_deleted {
            guard var t = byId[row.activity_id], let id = UUID(uuidString: row.id),
                  ["drain","restore"].contains(row.polarity) else { throw CocoaError(.fileReadCorruptFile) }
            t.name = row.activity_name_snapshot
            t.restore = row.polarity == "restore"
            let end = Date(timeIntervalSince1970: row.ended_at / 1000)
            var e = t.draft(ending: end, cutoff: b.cutoff)
            e.id = id
            e.start = Date(timeIntervalSince1970: row.started_at / 1000)
            e.created = Date(timeIntervalSince1970: row.created_at / 1000)
            e.minutes = row.duration_min
            e.tier = row.feedback_tier
            e.note = row.note
            e.scale = b.scale(before: e.day)
            e.rate = row.used_rate_per_hour
            if t.kind == .sleep { e.wake = end }
            if row.source == "auto_screen_time" { e.screen = names[row.package_name ?? ""] ?? row.package_name ?? t.name }
            b.entries.append(e)
        }
        if let p = companion_profile?.first {
            b.persona = Persona(name: p.name, role: p.persona, character: p.personality,
                                style: p.speaking_style, call: p.user_call_name, memory: p.memory,
                                rules: p.warm_message_rules, lines: p.custom_fallback_lines.joined(separator: "\n"),
                                raw: p.raw_prompt_backup ?? "")
        }
        return b
    }
}

func mainSleep(_ spans: [DateInterval], day: Date, cutoff: Int) -> Entry? {
    sleepCandidates(spans, day: day, cutoff: cutoff).first { $0.activity == .sleep }
}

func sleepCandidates(_ spans: [DateInterval], day: Date, cutoff: Int, beds: [DateInterval] = []) -> [Entry] {
    var groups: [(start: Date, end: Date, seconds: Double, gaps: Int)] = []
    for span in spans.sorted(by: { $0.start < $1.start }) where span.duration > 0 {
        if var last = groups.last, span.start.timeIntervalSince(last.end) <= 900 {
            if span.start > last.end { last.gaps += 1 }
            last.seconds += max(0, span.end.timeIntervalSince(max(last.end, span.start)))
            last.end = max(last.end, span.end)
            groups[groups.count - 1] = last
        } else {
            groups.append((span.start, span.end, span.duration, 0))
        }
    }
    let clock = Calendar.current
    var result: [Entry] = []
    var chosenMain: (start: Date, end: Date)?
    for group in groups.sorted(by: { $0.seconds > $1.seconds }) {
        let finish = clock.component(.hour, from: group.end) * 60 + clock.component(.minute, from: group.end)
        let nap = clock.isDate(group.start, inSameDayAs: group.end) &&
            clock.component(.hour, from: group.start) >= 12 && finish <= 990 &&
            (1200...7200).contains(group.seconds)
        if !nap && (group.seconds < 5400 || chosenMain != nil) { continue }
        if nap, let main = chosenMain, group.start < main.end && main.start < group.end { continue }
        var row = Entry(nap ? .nap : .sleep, ending: group.end)
        row.start = group.start
        row.wake = group.end
        row.minutes = Int(group.seconds / 60)
        row.cutoff = cutoff
        row.interruptions = group.gaps
        row.bedtime = beds.filter { $0.start <= group.start && $0.end > group.start }.map(\.start).max()
        if !nap {
            row.tier = row.minutes < 330 ? 1 : (row.minutes >= 432 ? 3 : 2)
        }
        row.note = "Apple 健康"
        if row.day == day && row.valid {
            if !nap { chosenMain = (group.start, group.end) }
            result.append(row)
        }
    }
    return result
}

extension Book {
    var effectiveOnboarding: Date? {
        if let text = onboardingDate {
            let parts = text.split(separator: "-").compactMap { Int($0) }
            if parts.count == 3, let date = Calendar.current.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2])) {
                return Calendar.current.startOfDay(for: date)
            }
        }
        return entries.map(\.day).min()
    }

    var accurateCalibrationCount: Int {
        feedback.values.filter { $0 == 0 }.count
    }

    func entryCount(for template: Template) -> Int {
        entries.filter { $0.key == template.id }.count
    }

    func canDelete(_ template: Template) -> Bool {
        Activity(rawValue: template.id) == nil && entryCount(for: template) == 0
    }

    @discardableResult
    mutating func deleteTemplate(_ id: String) -> Bool {
        guard let target = catalog.first(where: { $0.id == id }), canDelete(target) else { return false }
        catalog.removeAll { $0.id == id }
        return true
    }

    mutating func renameTemplateHistory(id: String, to newName: String) {
        let trimmed = newName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        for i in entries.indices where entries[i].screen == nil && entries[i].key == id {
            if entries[i].template != nil {
                entries[i].template?.name = trimmed
            } else if var tpl = catalog.first(where: { $0.id == id }) {
                tpl.name = trimmed
                entries[i].template = tpl
            }
        }
    }

    mutating func resetPresetNames() {
        for i in catalog.indices {
            if let preset = Activity(rawValue: catalog[i].id) {
                catalog[i].name = preset.preset.name
            }
        }
    }

    func usualSleepDifference(day: Date, minutes: Int) -> Int? {
        guard let start = Calendar.current.date(byAdding: .day, value: -14, to: day) else { return nil }
        let grouped = Dictionary(grouping: entries.filter { $0.activity == .sleep && $0.day >= start && $0.day < day }, by: \.day)
        let nights = grouped.values.compactMap { Report($0).sleep?.minutes }.filter { $0 > 0 }
        guard nights.count >= 3 else { return nil }
        let avg = Double(nights.reduce(0, +)) / Double(nights.count)
        return minutes - Int(avg.rounded())
    }

    func dayRhythm(for day: Date) -> (sleep: Entry?, parts: [RhythmPart]) {
        let calendar = Calendar.current
        let midnight = calendar.startOfDay(for: day)
        let next = calendar.date(byAdding: .day, value: 1, to: midnight) ?? midnight.addingTimeInterval(86400)
        let span = max(1.0, next.timeIntervalSince(midnight))
        let report = Report(entries.filter { $0.day == day })
        let main = report.sleep
        func fraction(_ date: Date) -> Double {
            if date <= midnight { return 0 }
            if date >= next { return 1 }
            return date.timeIntervalSince(midnight) / span
        }
        let morning = 4.0 / 24.0
        var raw: [RhythmPart] = []
        for row in entries {
            guard row.end > midnight && row.start < next else { continue }
            if row.activity == .sleep {
                if row.id == main?.id {
                    let s = fraction(row.start), e = fraction(row.end)
                    if e > s { raw.append(RhythmPart(kind: .sleep, start: s, end: e)) }
                }
                continue
            }
            let s = fraction(row.start), e = fraction(row.end)
            guard e > s else { continue }
            let rule = ruleIndex(for: row).map { rules[$0] }
            let lateNightFlip = row.screen != nil && rule?.mode == "恢复" && (rule?.flip ?? false)
            if lateNightFlip {
                if s < morning { raw.append(RhythmPart(kind: .nightDrain, start: s, end: min(e, morning))) }
                if e > morning { raw.append(RhythmPart(kind: .restore, start: max(s, morning), end: e)) }
            } else {
                raw.append(RhythmPart(kind: row.restore ? .restore : .drain, start: s, end: e))
            }
        }
        // Scanline merge with Android priority: SLEEP > NIGHT_DRAIN > DRAIN > RESTORE
        var edges: [Double: [Int]] = [:]
        for part in raw {
            edges[part.start, default: [0, 0, 0, 0]][part.kind.rawValue] += 1
            edges[part.end, default: [0, 0, 0, 0]][part.kind.rawValue] -= 1
        }
        var active = [0, 0, 0, 0]
        var merged: [RhythmPart] = []
        var prevX = 0.0
        for x in edges.keys.sorted() {
            if x > prevX, let top = RhythmKind.allCases.first(where: { active[$0.rawValue] > 0 }) {
                if let last = merged.last, last.kind == top && abs(last.end - prevX) < 1e-9 {
                    merged[merged.count - 1] = RhythmPart(kind: top, start: last.start, end: x)
                } else {
                    merged.append(RhythmPart(kind: top, start: prevX, end: x))
                }
            }
            if let delta = edges[x] {
                for i in 0..<4 { active[i] += delta[i] }
            }
            prevX = x
        }
        return (main, merged)
    }

    mutating func seedDemo(today: Date) {
        let calendar = Calendar.current
        func template(for kind: Activity) -> Template? {
            catalog.first { $0.id == kind.id && !$0.archived }
        }
        var drafts: [Entry] = []
        for offset in (-2...0) {
            guard let base = calendar.date(byAdding: .day, value: offset, to: today) else { continue }
            let isLateNight = (offset == -1)
            if isLateNight, let gameTpl = template(for: .game),
               let start = calendar.date(bySettingHour: 1, minute: 15, second: 0, of: base) {
                var g = gameTpl.draft(ending: start.addingTimeInterval(35 * 60), cutoff: cutoff)
                g.start = start
                g.minutes = 35
                g.restore = false
                g.tier = 3
                g.note = "演示 · 熬夜娱乐"
                drafts.append(g)
            }
            if let sleepTpl = template(for: .sleep) {
                let sleepHour = isLateNight ? 2 : 0
                let sleepMins = isLateNight ? 330 : 435
                if let start = calendar.date(bySettingHour: sleepHour, minute: 0, second: 0, of: base) {
                    let wake = start.addingTimeInterval(Double(sleepMins * 60))
                    var s = sleepTpl.draft(ending: wake, cutoff: cutoff)
                    s.start = start
                    s.wake = wake
                    s.minutes = sleepMins
                    s.tier = isLateNight ? 1 : 3
                    s.note = "演示数据"
                    drafts.append(s)
                }
            }
            let workMinutes = 90 + (offset + 2) * 15
            let plan: [(Activity, Int, Int, Int, Int)] = [
                (.study, 9, 0, 90, 2),
                (.meal, 12, 0, 40, 2),
                (.nap, 13, 0, 25, 2),
                (.work, 14, 30, workMinutes, isLateNight ? 3 : 2),
                (.walk, 18, 0, 30, 2),
                (.read, 20, 30, 45, 1)
            ]
            for (kind, h, m, dur, tier) in plan {
                guard let tpl = template(for: kind),
                      let start = calendar.date(bySettingHour: h, minute: m, second: 0, of: base) else { continue }
                var row = tpl.draft(ending: start.addingTimeInterval(Double(dur * 60)), cutoff: cutoff)
                row.start = start
                row.minutes = dur
                row.tier = tier
                row.note = "演示数据"
                drafts.append(row)
            }
        }
        if onboardingDate == nil, let earliest = calendar.date(byAdding: .day, value: -2, to: today) {
            onboardingDate = Self.key(earliest)
        }
        record(drafts)
    }

    func hasSleep(_ row: Entry) -> Bool {
        entries.contains {
            if row.activity == .sleep && $0.activity == .sleep && row.day == $0.day { return true }
            return ($0.activity == .nap || $0.activity == .sleep) && $0.start < row.end && row.start < $0.end
        }
    }
}

enum LocalParser {
    static let aliases: [Activity: [String]] = [
        .math: ["数学","高数","刷题","线代","概率","做题","奥数"],
        .study: ["学习","上课","自习","复习","背单词","写作业","看课","听课","备考"],
        .work: ["工作","编程","上班","开会","加班","写代码","敲代码","写报告","写文档","改bug"],
        .nap: ["午休","午睡","小睡","眯一会","补觉"],
        .meal: ["吃饭","吃午饭","吃晚饭","吃早饭","午饭","晚饭","早饭","放松","休息","发呆","喝咖啡"],
        .walk: ["散步","走路","溜达","遛弯","逛街"],
        .exercise: ["运动","健身","跑步","打球","撸铁","瑜伽","游泳","骑行","跳绳","锻炼"],
        .social: ["社交","聊天","聚会","约饭","打电话","视频通话","见朋友"],
        .game: ["娱乐","游戏","打游戏","刷视频","刷手机","刷抖音","看剧","追剧","看电影","b站","B站"],
        .commute: ["通勤","家务","地铁","坐车","开车","洗碗","打扫","做饭","收拾"],
        .read: ["阅读","看书","读书","看论文","看文章"],
        .sleep: ["睡觉","睡眠","睡了","主睡眠","入睡"]
    ]

    private static func convertChineseNumbers(_ input: String) -> String {
        var text = input
            .replacingOccurrences(of: "〇", with: "零")
            .replacingOccurrences(of: "半个小时", with: "30分钟")
            .replacingOccurrences(of: "半小时", with: "30分钟")
            .replacingOccurrences(of: "三刻钟", with: "45分钟")
            .replacingOccurrences(of: "一刻钟", with: "15分钟")
        let digitMap: [Character: Int] = ["零": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4, "五": 5, "六": 6, "七": 7, "八": 8, "九": 9]

        func parseChineseInt(_ token: String) -> Int? {
            var total = 0
            var current = 0
            var hasUnit = false
            for ch in token {
                if let d = digitMap[ch] {
                    current = d
                } else if ch == "百" {
                    total += (current == 0 ? 1 : current) * 100
                    current = 0
                    hasUnit = true
                } else if ch == "十" {
                    total += (current == 0 ? 1 : current) * 10
                    current = 0
                    hasUnit = true
                } else {
                    return nil
                }
            }
            if hasUnit && current > 0 && token.contains("百") && !token.contains("十") && !token.contains("零") {
                total += current * 10
            } else {
                total += current
            }
            return total
        }

        if let regex = try? NSRegularExpression(pattern: "[一二两三四五六七八九]?百(?:零?[一二两三四五六七八九十]{1,3})?|[一二两三四五六七八九]?十[一二三四五六七八九]?") {
            let matches = regex.matches(in: text, range: NSRange(text.startIndex..., in: text)).reversed()
            for match in matches {
                if let range = Range(match.range, in: text), let num = parseChineseInt(String(text[range])) {
                    text.replaceSubrange(range, with: String(num))
                }
            }
        }
        for (word, value) in [("零","0"),("一","1"),("二","2"),("三","3"),("四","4"),("五","5"),("六","6"),("七","7"),("八","8"),("九","9"),("两","2")] {
            text = text.replacingOccurrences(of: word, with: value)
        }
        return text
    }

    static func parse(_ text: String, day: Date, book: Book, retainUnknown: Bool = false) -> [Entry] {
        var cursor = max(book.cutoff, 9 * 60)
        var result: [Entry] = []
        let calendar = Calendar.current
        var splitText = text
        for connector in ["然后", "接着", "之后", "再去"] {
            splitText = splitText.replacingOccurrences(of: connector, with: "，")
        }
        let parts = splitText.components(separatedBy: CharacterSet(charactersIn: "，,。；;！!\n、"))
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .prefix(40)

        let clockRegex = try? NSRegularExpression(pattern: #"([0-9]{1,2})\s*(?:点|:|：)\s*(?:([0-5]?[0-9])\s*分?|半)?"#)
        let hourRegex = try? NSRegularExpression(pattern: #"(?i)([0-9]+(?:\.[0-9]+)?)\s*(?:个?小时|个?钟头|hours?|hrs?|h)(?![a-z])"#)
        let minRegex = try? NSRegularExpression(pattern: #"(?i)([0-9]{1,4})\s*(?:分钟|分|mins?|m)(?![a-z])"#)

        for part in parts {
            let lowerPart = part.lowercased()
            let options = book.active.filter { lowerPart.contains($0.name.lowercased()) }
            let alias = book.active.filter { $0.id == $0.kind.id && (aliases[$0.kind] ?? []).contains(where: { lowerPart.contains($0.lowercased()) }) }
            let matched = options.max(by: { $0.name.count < $1.name.count }) ?? alias.first(where: { $0.kind == .math }) ?? alias.first
            guard retainUnknown || matched != nil else { continue }
            let t = matched ?? Template(.read)

            let phrase = convertChineseNumbers(part)
            var durationSource = phrase
            var explicitClock: (hour: Int, minute: Int)?
            if let regex = clockRegex,
               let match = regex.firstMatch(in: phrase, range: NSRange(phrase.startIndex..., in: phrase)),
               let fullRange = Range(match.range, in: phrase),
               let hourRange = Range(match.range(at: 1), in: phrase),
               let rawHour = Int(phrase[hourRange]), rawHour < 24 {
                let matchedStr = String(phrase[fullRange])
                var minute = 0
                if let minRange = Range(match.range(at: 2), in: phrase), let m = Int(phrase[minRange]) {
                    minute = m
                } else if matchedStr.contains("半") {
                    minute = 30
                }
                var hour = rawHour
                if part.contains("凌晨") {
                    if hour == 12 { hour = 0 }
                } else if !part.contains("上午") && !part.contains("早上") && !part.contains("早晨") && !part.contains("清晨") &&
                    (part.contains("下午") || part.contains("晚上") || part.contains("傍晚") || part.contains("今晚") || part.contains("昨晚")) && hour < 12 {
                    hour += 12
                }
                explicitClock = (hour, minute)
                durationSource.replaceSubrange(fullRange, with: " ")
            }

            var hoursMinutes = 0
            if let regex = hourRegex,
               let match = regex.firstMatch(in: durationSource, range: NSRange(durationSource.startIndex..., in: durationSource)),
               let valRange = Range(match.range(at: 1), in: durationSource),
               let h = Double(durationSource[valRange]) {
                hoursMinutes = Int((h * 60).rounded())
            }
            var extraMinutes = 0
            if let regex = minRegex,
               let match = regex.firstMatch(in: durationSource, range: NSRange(durationSource.startIndex..., in: durationSource)),
               let valRange = Range(match.range(at: 1), in: durationSource),
               let m = Int(durationSource[valRange]) {
                extraMinutes = m
            }
            let halfHourExtra = (durationSource.contains("小时半") || durationSource.contains("钟头半")) ? 30 : 0
            let duration = hoursMinutes + extraMinutes + halfHourExtra
            guard duration <= 1440 || retainUnknown else { continue }

            let dayOffset: Int
            if part.contains("前天") || part.contains("前晚") { dayOffset = -2 }
            else if part.contains("昨天") || part.contains("昨晚") { dayOffset = -1 }
            else { dayOffset = 0 }
            let targetDay = calendar.date(byAdding: .day, value: dayOffset, to: day) ?? day

            let minutes = (1...1440).contains(duration) ? duration : t.minutes
            let startDate: Date
            let endDate: Date
            if let clock = explicitClock {
                let startOffset = clock.hour * 60 + clock.minute
                cursor = startOffset
                guard let s = calendar.date(byAdding: .minute, value: startOffset, to: targetDay) else { continue }
                startDate = s
                endDate = s.addingTimeInterval(Double(minutes * 60))
            } else {
                if part.contains("凌晨") { cursor = 60 }
                else if part.contains("早上") || part.contains("早晨") || part.contains("清晨") { cursor = 420 }
                else if part.contains("上午") { cursor = 540 }
                else if part.contains("中午") || t.kind == .nap { cursor = 780 }
                else if part.contains("下午") { cursor = 900 }
                else if part.contains("傍晚") || part.contains("晚上") || part.contains("今晚") || part.contains("昨晚") {
                    cursor = t.kind == .sleep ? 23 * 60 : 19 * 60
                }
                if t.kind == .sleep {
                    let wakeDay: Date
                    if part.contains("昨晚") { wakeDay = day }
                    else if part.contains("前晚") { wakeDay = calendar.date(byAdding: .day, value: -1, to: day) ?? day }
                    else { wakeDay = targetDay }
                    guard let wake = calendar.date(byAdding: .minute, value: 480, to: wakeDay) else { continue }
                    endDate = wake
                    startDate = wake.addingTimeInterval(-Double(minutes * 60))
                } else {
                    guard let s = calendar.date(byAdding: .minute, value: cursor, to: targetDay) else { continue }
                    startDate = s
                    endDate = s.addingTimeInterval(Double(minutes * 60))
                }
            }

            var row = t.draft(ending: endDate, cutoff: book.cutoff)
            row.minutes = minutes
            row.start = startDate
            if t.kind == .sleep { row.wake = endDate }
            if t.dual {
                if part.contains("回血") || part.contains("放松") || part.contains("解压") || part.contains("很爽") { row.restore = true }
                if part.contains("累") || part.contains("消耗") || part.contains("疲惫") || part.contains("耗神") { row.restore = false }
            }
            let neutralTier = ["一般", "常规", "普通", "还好"].contains(where: part.contains)
            if !neutralTier {
                if ["轻松", "小回血", "睡得差", "没睡好", "失眠", "不累", "挺轻松"].contains(where: part.contains) { row.tier = 1 }
                if ["很累", "极累", "疲惫", "烧脑", "透支", "筋疲力尽", "满血", "精力充沛", "很爽", "解压", "睡得好", "睡得很香"].contains(where: part.contains) { row.tier = 3 }
            }
            if matched == nil || duration > 1440 { row.unmatched = part }
            row.note = part
            result.append(row)
            cursor += minutes
        }
        return result
    }
}

// A pending visit has no effect on the balance until the configured threshold is reached.
struct Visit: Codable {
    let start: Date
    let end: Date
    let seconds: Double
    let rule: ScreenRule
}

extension Entry {
    func rematched(to t: Template, cutoff: Int) -> Entry {
        var row = self
        row.unmatched = nil
        row.activity = t.kind
        row.template = t
        row.cutoff = cutoff
        row.restore = t.dual && unmatched == nil && key == t.id ? restore : t.restore
        row.rate = row.restore ? 17 : 18
        if t.kind != .sleep { row.wake = nil; row.bedtime = nil; row.interruptions = nil }
        return row
    }
}

extension Book {
    func ruleIndex(for row: Entry) -> Int? {
        guard let name = row.screen else { return nil }
        if let id = row.screenRuleID { return rules.firstIndex { $0.id == id } }
        return rules.firstIndex { $0.name == name }
    }

    enum VisitResult { case ignored, pending, recorded, merged }

    mutating func closeVisit(rule: ScreenRule, start: Date, end: Date) -> VisitResult {
        let seconds = end.timeIntervalSince(start)
        guard seconds > 0, seconds <= 86400, rule.mode != "忽略" else { return .ignored }
        let key = rule.id.uuidString
        var pending = (shortVisits ?? [:]).filter {
            (0...180).contains(start.timeIntervalSince($0.value.end)) && $0.value.seconds.isFinite &&
            $0.value.seconds > 0 && $0.value.seconds <= 86400
        }
        var first = start
        var used = seconds
        var prior: Entry?
        if let small = pending[key], small.rule == rule, day(small.start) == day(start),
           small.start <= small.end, end.timeIntervalSince(small.start) <= 86400 {
            first = small.start
            used += small.seconds
        } else if let last = entries.last(where: { $0.screenRuleID == rule.id }),
                  let finish = last.sessionEnd, let active = last.screenActiveSeconds,
                  last.day == day(start), (0...180).contains(start.timeIntervalSince(finish)),
                  end.timeIntervalSince(last.start) <= 86400, last.sourceRule == rule {
            prior = last
            first = last.start
            used += active
        }
        let minutes = Int(used / 60)
        if minutes < rule.threshold {
            pending[key] = Visit(start: first, end: end, seconds: used, rule: rule)
            shortVisits = pending
            return .pending
        }
        pending[key] = nil
        shortVisits = pending
        guard var row = rule.entry(start: first, minutes: minutes, cutoff: cutoff, through: end) else { return .ignored }
        if let old = prior { row.id = old.id }
        row.sessionEnd = end
        row.screenActiveSeconds = used
        row.sourceRule = rule
        record([row])
        return prior == nil ? .recorded : .merged
    }

    func csvData() -> Data {
        func quote(_ value: String) -> String {
            let first = value.drop(while: { $0.isWhitespace }).first
            let prefix = (first == "=" || first == "+" || first == "-" || first == "@") ? "'" : ""
            return "\"" + prefix + value.replacingOccurrences(of: "\"", with: "\"\"") + "\""
        }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = .current
        formatter.dateFormat = "yyyy-MM-dd HH:mm:ss"

        var confidenceCache: [String: String] = [:]
        func confidence(for entry: Entry) -> String {
            if entry.activity == .sleep { return "none" }
            if let cached = confidenceCache[entry.track] { return cached }
            let stats = Report.learning(for: entry, history: entries, since: resetDate(entry))
            let prior = entry.restore ? 17.0 : 18.0
            let level = stats.count < 3 ? "low" : (stats.count >= 10 && stats.error <= prior * 0.25 ? "high" : "medium")
            confidenceCache[entry.track] = level
            return level
        }

        var lines = ["\u{FEFF}逻辑日,活动,类型,反馈档位,开始时间,结束时间,时长（分钟）,跨日切,记录前精力,记录后精力,精力变动,脑力变动,体力变动,情绪变动,使用速率,模型可信度,来源,备注,流水ID,活动ID,批次ID,包名,外部关联键,用户已修正"]
        let grouped = Dictionary(grouping: entries, by: \.day)
        for day in grouped.keys.sorted() {
            let report = Report(grouped[day] ?? [])
            let dayText = Self.key(day)
            for line in report.lines {
                let e = line.entry
                let entryCutoff = e.cutoff ?? cutoff
                let crosses = Entry.logicalDay(e.start, cutoff: entryCutoff) != Entry.logicalDay(e.end, cutoff: entryCutoff)
                let mentalW = e.template?.mental ?? e.activity.preset.mental
                let physicalW = e.template?.physical ?? e.activity.preset.physical
                let emotionalW = max(0.0, 1.0 - mentalW - physicalW)
                let source = e.screen != nil ? "auto_screen_time" : (e.note == "Apple 健康" ? "health_kit" : "manual")
                let columns: [String] = [
                    dayText,
                    quote(e.title),
                    e.restore ? "恢复" : "消耗",
                    String(e.tier),
                    formatter.string(from: e.start),
                    formatter.string(from: e.end),
                    String(e.minutes),
                    crosses ? "是" : "否",
                    String(format: "%.2f", line.before),
                    String(format: "%.2f", line.after),
                    String(format: "%.2f", line.delta),
                    String(format: "%.2f", line.delta * mentalW),
                    String(format: "%.2f", line.delta * physicalW),
                    String(format: "%.2f", line.delta * emotionalW),
                    String(format: "%.2f", e.rate),
                    quote(confidence(for: e)),
                    quote(source),
                    quote(e.note),
                    quote(e.id.uuidString),
                    quote(e.key),
                    quote(""),
                    quote(e.screen ?? ""),
                    quote(""),
                    "否"
                ]
                lines.append(columns.joined(separator: ","))
            }
        }
        return Data((lines.joined(separator: "\r\n") + "\r\n").utf8)
    }
}
