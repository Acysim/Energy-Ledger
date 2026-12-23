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
        var item = Entry(.game, ending: start.addingTimeInterval(Double(minutes * 60)))
        item.start = start
        item.minutes = minutes
        item.screen = name
        item.screenRuleID = id
        item.tier = tier ?? 2
        item.cutoff = cutoff
        var credit = 0.0
        let step = through.map { $0.timeIntervalSince(start) / Double(minutes) } ?? 60
        for minute in 0..<minutes {
            let hour = Calendar.current.component(.hour, from: start.addingTimeInterval(Double(minute) * step))
            if mode == "消耗" { credit -= 1 }
            else if hour < 4 { if flip { credit -= 0.5 } }
            else if minute < decay { credit += minute < 60 ? 1 : 0.5 }
        }
        item.restore = credit >= 0
        item.rate = abs(credit) * hourly / Double(minutes)
        return item
    }
}

struct Book: Codable {
    var version = 2
    var shortVisits: [String: Visit]?
    var trackResets: [String: Date]?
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
                 ScreenRule(name: "小红书", mode: "消耗", hourly: 9)]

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
            entries.removeAll { $0.id == item.id }
            item.cutoff = item.cutoff ?? cutoff
            item.scale = scale(before: item.day)
            if item.screen == nil { item.rate = learned(item) }
            item.created = .now
            entries.append(item)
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
    let schema_version: Int
    let user_profile: [Profile]
    let activities: [Preset]
    let energy_logs: [Log]
    let companion_profile: [Companion]?

    func convert() throws -> Book {
        guard (3...5).contains(schema_version), user_profile.count == 1,
              let profile = user_profile.first else { throw CocoaError(.fileReadCorruptFile) }
        var b = Book()
        b.cutoff = profile.day_cutoff_minutes
        b.baseScale = profile.global_drain_scale
        var byId: [String: Template] = [:]
        b.catalog = try activities.sorted { $0.sort_order < $1.sort_order }.map { row in
            guard byId[row.id] == nil else { throw CocoaError(.fileReadCorruptFile) }
            var t = Activity(rawValue: row.code).map(Template.init) ?? Template.custom(row.name)
            t.id = row.code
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
            e.scale = b.baseScale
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
    for group in groups.sorted(by: { $0.seconds > $1.seconds }) {
        let finish = clock.component(.hour, from: group.end) * 60 + clock.component(.minute, from: group.end)
        let nap = clock.isDate(group.start, inSameDayAs: group.end) &&
            clock.component(.hour, from: group.start) >= 12 && finish <= 990 &&
            (1200...7200).contains(group.end.timeIntervalSince(group.start))
        if !nap && (group.seconds < 5400 || result.contains(where: { $0.activity == .sleep })) { continue }
        var row = Entry(nap ? .nap : .sleep, ending: group.end)
        row.start = group.start
        row.wake = group.end
        row.minutes = Int(group.seconds / 60)
        row.cutoff = cutoff
        row.interruptions = group.gaps
        row.bedtime = beds.filter { $0.start <= group.start && $0.end > group.start }.map(\.start).max()
        row.note = "Apple 健康"
        if row.day == day && row.valid { result.append(row) }
    }
    return result
}

extension Book {
    func hasSleep(_ row: Entry) -> Bool {
        entries.contains {
            if row.activity == .sleep && $0.activity == .sleep && row.day == $0.day { return true }
            return ($0.activity == .nap || $0.activity == .sleep) && $0.start < row.end && row.start < $0.end
        }
    }
}

enum LocalParser {
    static let aliases: [Activity: [String]] = [
        .math: ["数学","高数","刷题"], .study: ["学习","上课","自习","复习"],
        .work: ["工作","编程","上班","开会","加班","写代码"], .nap: ["午休","午睡","小睡"],
        .meal: ["吃饭","吃午饭","晚饭","放松","休息"], .walk: ["散步","走路"],
        .exercise: ["运动","健身","跑步","打球"], .social: ["社交","聊天","聚会"],
        .game: ["娱乐","游戏","刷视频","刷手机"], .commute: ["通勤","家务","地铁"],
        .read: ["阅读","看书"], .sleep: ["睡觉","睡眠","睡了"]
    ]

    static func parse(_ text: String, day: Date, book: Book, retainUnknown: Bool = false) -> [Entry] {
        var cursor = max(book.cutoff, 9 * 60)
        var result: [Entry] = []
        let calendar = Calendar.current
        let parts = text.components(separatedBy: CharacterSet(charactersIn: "，,。；;\n、"))
        for raw in parts {
            let part = raw.trimmingCharacters(in: .whitespaces)
            guard !part.isEmpty else { continue }
            let options = book.active.filter { part.contains($0.name) }
            let alias = book.active.filter { $0.id == $0.kind.id && (aliases[$0.kind] ?? []).contains(where: part.contains) }
            let matched = options.max(by: { $0.name.count < $1.name.count }) ?? alias.first(where: { $0.kind == .math }) ?? alias.first
            guard retainUnknown || matched != nil else { continue }
            let t = matched ?? Template(.read)
            var phrase = part.replacingOccurrences(of: "半个小时", with: "30分钟").replacingOccurrences(of: "半小时", with: "30分钟")
            let digits = ["零","一","二","三","四","五","六","七","八","九"]
            for tens in (1...9).reversed() {
                let prefix = (tens == 1 ? "" : digits[tens]) + "十"
                for ones in (0...9).reversed() {
                    let word = prefix + (ones == 0 ? "" : digits[ones])
                    phrase = phrase.replacingOccurrences(of: word, with: String(10 * tens + ones))
                }
            }
            for (i, word) in ["零","一","二","三","四","五","六","七","八","九","十","两"].enumerated() {
                phrase = phrase.replacingOccurrences(of: word, with: String(i == 11 ? 2 : i))
            }
            func value(_ pattern: String) -> Int? {
                guard let match = phrase.range(of: pattern, options: .regularExpression) else { return nil }
                return Int(phrase[match])
            }
            let hours = value(#"[0-9]{1,2}(?=个?小时|h)"#) ?? 0
            let mins = value(#"[0-9]{1,4}(?=分|min)"#) ?? 0
            let duration = hours * 60 + mins + (phrase.contains("小时半") ? 30 : 0)
            guard duration <= 1440 || retainUnknown else { continue }
            if let h = value(#"[0-9]{1,2}(?=点|:|：)"#), h < 24 {
                let pm = phrase.contains("下午") || phrase.contains("晚上")
                let m = value(#"(?<=[:：])[0-5]?[0-9]"#) ?? (phrase.contains("点半") ? 30 : 0)
                cursor = (h + (pm && h < 12 ? 12 : 0)) * 60 + m
            } else if phrase.contains("上午") { cursor = 540 }
            else if phrase.contains("下午") { cursor = 840 }
            else if phrase.contains("晚上") { cursor = 1140 }
            else if t.kind == .nap { cursor = 780 }
            let minutes = (1...1440).contains(duration) ? duration : t.minutes
            let offset = t.kind == .sleep ? 480 - minutes : cursor
            guard let date = calendar.date(byAdding: .minute, value: offset + minutes, to: day) else { continue }
            var row = t.draft(ending: date, cutoff: book.cutoff)
            row.minutes = minutes
            row.start = date.addingTimeInterval(-Double(minutes * 60))
            if t.dual {
                if phrase.contains("回血") || phrase.contains("放松") { row.restore = true }
                if phrase.contains("累") || phrase.contains("消耗") { row.restore = false }
            }
            if phrase.contains("轻松") || phrase.contains("小回血") || phrase.contains("睡得差") { row.tier = 1 }
            if phrase.contains("很累") || phrase.contains("满血") || phrase.contains("睡得好") { row.tier = 3 }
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
}
