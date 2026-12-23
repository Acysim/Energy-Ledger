import Foundation

enum Activity: String, Codable, CaseIterable, Identifiable {
    case study, work, exercise, nap, walk, meal, math, read, commute, social, game, sleep
    var id: String { rawValue }

    var preset: (name: String, minutes: Int, icon: String, mental: Double, physical: Double) {
        switch self {
        case .study: return ("学习", 90, "book", 0.85, 0.05)
        case .work: return ("编程/工作", 60, "laptopcomputer", 0.8, 0.1)
        case .exercise: return ("运动", 45, "figure.run", 0.1, 0.8)
        case .nap: return ("午休", 25, "bed.double", 0.55, 0.35)
        case .walk: return ("散步", 30, "figure.walk", 0.25, 0.45)
        case .meal: return ("吃饭/放松", 30, "fork.knife", 0.25, 0.45)
        case .math: return ("数学/高难脑力", 90, "function", 0.9, 0.05)
        case .read: return ("阅读", 60, "text.book.closed", 0.8, 0.05)
        case .commute: return ("通勤/家务", 45, "tram", 0.2, 0.65)
        case .social: return ("社交", 60, "person.2", 0.25, 0.15)
        case .game: return ("游戏/娱乐", 60, "gamecontroller", 0.45, 0.1)
        case .sleep: return ("主睡眠", 420, "moon.stars", 0.45, 0.4)
        }
    }

    var dual: Bool { [.exercise, .walk, .social, .game].contains(self) }
    var restores: Bool { [.nap, .walk, .meal, .sleep].contains(self) }

    func factor(_ minutes: Int) -> Double {
        func smooth(_ x: Double) -> Double { x * x * (3 - 2 * x) }
        let hours = Double(minutes) / 60
        switch self {
        case .study, .work, .math: return hours + 0.12 * pow(max(0, hours - 1.5), 1.5)
        case .nap:
            if minutes < 20 { return smooth(Double(minutes) / 20) }
            if minutes <= 35 { return 1 }
            if minutes < 60 { return 1 - 0.35 * smooth(Double(minutes - 35) / 25) }
            return 0.65
        case .sleep: return min(1, hours / 7.5)
        default: return hours
        }
    }
}

struct Entry: Codable, Identifiable {
    var id = UUID()
    var created = Date()
    var activity: Activity
    var start: Date
    var minutes: Int
    var restore: Bool
    var tier = 2
    var note = ""
    var rate: Double
    var template: Template?
    var cutoff: Int?
    var scale: Double?
    var screen: String?
    var wake: Date?
    var unmatched: String?
    var bedtime: Date?
    var interruptions: Int?
    var screenRuleID: UUID?
    var sourceRule: ScreenRule?
    var sessionEnd: Date?
    var screenActiveSeconds: Double?
    var elapsedMinutes: Int { Int(end.timeIntervalSince(start) / 60) }
    var track: String { (restore ? "restore:" : "drain:") + key }
    var title: String { screen ?? template?.name ?? activity.preset.name }
    var key: String { template?.id ?? activity.id }
    var dual: Bool { screen != nil || (template?.dual ?? activity.dual) }

    init(_ activity: Activity, ending: Date) {
        self.activity = activity
        minutes = activity.preset.minutes
        start = ending.addingTimeInterval(-Double(activity.preset.minutes * 60))
        restore = activity.restores
        rate = activity.restores ? 17 : 18
    }

    var end: Date { sessionEnd ?? wake ?? start.addingTimeInterval(Double(minutes) * 60) }
    var day: Date { Self.logicalDay(activity == .sleep ? end : start, cutoff: cutoff ?? 240) }
    static func logicalDay(_ date: Date, cutoff: Int = 240, calendar: Calendar = .current) -> Date {
        let midnight = calendar.startOfDay(for: date)
        if calendar.component(.hour, from: date) * 60 + calendar.component(.minute, from: date) >= cutoff { return midnight }
        return calendar.date(byAdding: .day, value: -1, to: midnight)!
    }

    var valid: Bool {
        (1...1440).contains(minutes) && (1...3).contains(tier)
            && (dual || restore == (template?.restore ?? activity.restores))
            && (0...480).contains(cutoff ?? 240) && (0.7...1.35).contains(scale ?? 1)
            && (0...200).contains(rate) && (template?.valid ?? true)
            && (template == nil || template?.kind == activity)
            && start.timeIntervalSince1970.isFinite && abs(start.timeIntervalSince1970) < 1e11
            && (wake == nil || ((activity == .sleep || activity == .nap) && end.timeIntervalSince(start) >= Double(minutes * 60) - 0.001 && end.timeIntervalSince(start) <= 172800))
            && (sessionEnd == nil || (screen != nil && end >= start && end.timeIntervalSince(start) <= 172800))
            && (screenActiveSeconds == nil || (0...86400).contains(screenActiveSeconds ?? 0))
            && (bedtime == nil || (bedtime ?? start) <= start) && (interruptions ?? 0) >= 0
    }

    func multiplier(before: Double) -> Double {
        let amplifier: Double = restore ? 1 : (before < 20 ? 1.28 : (before < 35 ? 1.15 : 1))
        return (screen == nil ? activity.factor(minutes) : Double(minutes) / 60) * amplifier
    }
}

struct Line: Identifiable {
    let entry: Entry
    let before: Double
    let after: Double
    var id: UUID { entry.id }
    var delta: Double { after - before }
}

struct Report {
    let cap: Double
    let sleep: Entry?
    let lines: [Line]
    var energy: Double { lines.last?.after ?? cap }
    var drain: Double { lines.reduce(0) { $0 - min(0, $1.delta) } }
    var recovery: Double { lines.reduce(0) { $0 + max(0, $1.delta) } }

    // Input is one logical day. Rates are immutable snapshots of the model at save time.
    init(_ entries: [Entry]) {
        let ordered = entries.sorted {
            ($0.start, $0.created, $0.id.uuidString) < ($1.start, $1.created, $1.id.uuidString)
        }
        let longest = ordered.filter { $0.activity == .sleep }.max { $0.minutes < $1.minutes }
        sleep = longest
        var ceiling = 100.0
        if let night = longest {
            let m = night.minutes
            let debt = m < 390 ? 8 * ceil(Double(390 - m) / 30) : 30 * (1 - Activity.sleep.factor(m))
            let bonus = night.tier == 3 && (420...510).contains(m) ? 5.0 : 0.0
            ceiling = min(100, max(60, 100 - debt - (night.tier == 1 ? 5 : 0) + bonus))
        }
        cap = ceiling
        var energy = ceiling
        lines = ordered.map { item in
            let before = energy
            if item.activity != .sleep {
                let change = item.rate * item.multiplier(before: before) * (item.restore ? 1 : (item.scale ?? 1))
                energy = min(ceiling, max(0, before + (item.restore ? change : -change)))
            }
            return Line(entry: item, before: before, after: energy)
        }
    }

    static func learnedRate(for item: Entry, history: [Entry], since: Date = .distantPast) -> Double {
        learning(for: item, history: history, since: since).rate
    }

    static func learning(for item: Entry, history: [Entry], since: Date, observe: ((Date, Double, Double) -> Void)? = nil) -> (rate: Double, count: Int, error: Double) {
        var rate = item.restore ? 17.0 : 18.0
        var error = 0.0
        guard item.activity != .sleep else { return (rate, 0, 0) }
        let days = Dictionary(grouping: history, by: \.day)
        let samples = days.values.flatMap { Report($0).lines }.filter {
            $0.entry.key == item.key && $0.entry.restore == item.restore && $0.entry.created > since && $0.entry.screen == nil
        }.sorted { ($0.entry.created, $0.id.uuidString) < ($1.entry.created, $1.id.uuidString) }
        let anchors = item.restore ? [7.5, 17, 29] : [9.0, 18, 32]
        for (index, line) in samples.enumerated() {
            let target = anchors[line.entry.tier - 1] / line.entry.multiplier(before: line.before)
            let alpha = index < 3 ? 0.30 : 0.18
            error += alpha * (abs(target - rate) - error)
            let before = rate
            rate += alpha * (target - rate)
            rate = min(item.restore ? 35 : 38, max(item.restore ? 5 : 6, rate))
            observe?(line.entry.created, before, rate)
        }
        return (rate, samples.count, error)
    }
}
