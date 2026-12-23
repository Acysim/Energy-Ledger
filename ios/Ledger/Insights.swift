import Foundation

enum Period: Int, CaseIterable, Identifiable {
    case day = 1, week = 7, month = 30
    var id: Int { rawValue }
    var title: String { self == .day ? "今日分析" : self == .week ? "本周趋势" : "月度画像" }
    var required: Int { self == .day ? 1 : self == .week ? 8 : 30 }
}

struct Insight {
    struct Sample: Identifiable {
        let id: Date
        let report: Report
    }

    let period: Period
    let end: Date
    let active: Int
    let days: [Sample]
    let spending: [(name: String, cost: Double)]
    var unlocked: Bool { active >= period.required }
    var stage: String { active < 8 ? "样本收集期" : active < 30 ? "模型校准期" : "模型成熟期" }
    var drain: Double { days.reduce(0) { $0 + $1.report.drain } }
    var recovery: Double { days.reduce(0) { $0 + $1.report.recovery } }
    var count: Int { days.reduce(0) { $0 + $1.report.lines.count } }
    var average: Double { days.reduce(0) { $0 + $1.report.energy } / Double(max(1, days.count)) }
    var coverage: String { drain > 0 ? "\(fmt(100 * recovery / drain))%" : "无消耗，暂不计算" }
    var low: Int { days.filter { $0.report.energy < 35 }.count }

    init(_ period: Period, through end: Date, grouped: [Date: [Entry]]) {
        self.period = period
        self.end = end
        let valid = grouped.keys.filter { $0 <= end && grouped[$0]?.isEmpty == false }
        active = valid.count
        let start = Calendar.current.date(byAdding: .day, value: 1 - period.rawValue, to: end) ?? end
        days = valid.filter { $0 >= start }.sorted().map { Sample(id: $0, report: Report(grouped[$0] ?? [])) }
        var totals: [String: Double] = [:]
        for day in days {
            for line in day.report.lines where line.delta < 0 {
                totals[line.entry.screen == nil ? line.entry.title : "屏幕使用", default: 0] -= line.delta
            }
        }
        spending = totals.map { (name: $0.key, cost: $0.value) }.sorted {
            if $0.cost == $1.cost { return $0.name < $1.name }
            return $0.cost > $1.cost
        }
    }

    private func fmt(_ x: Double) -> String { String(format: "%.1f", x) }

    var pairs: [(Double, Double)] {
        days.compactMap { day in
            guard let sleep = day.report.sleep else { return nil }
            return (Double(sleep.minutes), day.report.energy)
        }
    }

    static func correlation(_ pairs: [(Double, Double)]) -> Double? {
        guard pairs.count >= 3 else { return nil }
        let n = Double(pairs.count)
        let x = pairs.reduce(0.0) { $0 + $1.0 } / n
        let y = pairs.reduce(0.0) { $0 + $1.1 } / n
        var xx = 0.0, yy = 0.0, xy = 0.0
        for (sleep, balance) in pairs {
            xx += pow(sleep - x, 2)
            yy += pow(balance - y, 2)
            xy += (sleep - x) * (balance - y)
        }
        let denominator = sqrt(xx * yy)
        return denominator < 1e-8 ? nil : xy / denominator
    }

    static func interval(_ values: [Double]) -> (Double, Double)? {
        guard values.count >= 3 else { return nil }
        let n = Double(values.count)
        let mean = values.reduce(0,+) / n
        let margin = 1.96 * sqrt(values.reduce(0) { $0 + pow($1 - mean, 2) } / (n - 1) / n)
        return (max(0, mean - margin), mean + margin)
    }

    var headings: [String] {
        period == .day ? ["精力都花哪儿了？", "今天的问题出在哪里？", "明天怎么调整？", "数据可信度"] :
            ["主要消耗", period == .month ? "睡眠与结余" : "本周节奏", "明日负荷建议", "数据可信度"]
    }

    var sections: [String] {
        let top = spending.first.map { "\($0.name)消耗最多，共 \(fmt($0.cost)) 点，占总消耗的 \(fmt($0.cost / drain * 100))%。" } ?? "这段时间没有记录消耗活动。"
        let issue: String
        let advice: String
        let confidence: String
        if period == .day {
            let report = days.first?.report
            let long = report?.lines.first { $0.delta < 0 && $0.entry.minutes > 90 }
            let multiple = recovery > 0 ? "消耗是恢复的 \(fmt(drain / recovery)) 倍。" : "没有可用的恢复记录。"
            issue = multiple + "恢复覆盖率 \(coverage)。" + (low > 0 ? "日末结余低于 35 点。" : "")
            if let long {
                advice = "把\(long.entry.minutes) 分钟的「\(long.entry.title)」拆成两段，段间留出一次休息。"
            } else if let first = spending.first {
                advice = "明天把「\(first.name)」安排在精力较足的时段，结束后留几分钟记录体感。"
            } else { advice = "先记下一项重点活动，再补充休息时长和体感。" }
            confidence = (pairs.isEmpty ? "未记录主睡眠，按默认上限估算。" : "已根据主睡眠调整上限。") +
                "累计 \(active) 个有效日，处于\(stage)。漏记活动会影响结果。"
        } else {
            if period == .month {
                if let r = Self.correlation(pairs) {
                    issue = "主睡眠按醒来日配对。\(pairs.count) 组睡眠时长与日末结余的相关系数为 \(fmt(r))，关联不代表因果。"
                } else {
                    issue = pairs.count < 3 ? "仅有 \(pairs.count) 组睡眠与结余，至少需要 3 组。" : "睡眠时长或结余变化太小，无法估算关联。"
                }
            } else {
                issue = "有 \(low) 天结余低于 35 点。恢复覆盖率 \(coverage)。"
            }
            if period == .month, let (lower, upper) = Self.interval(days.map({ $0.report.drain })) {
                advice = "平均日消耗的近似 95% 置信区间为 \(fmt(lower))–\(fmt(upper)) 点。可从下限安排明天的任务，再按体感调整。"
            } else if days.count < 3 {
                advice = "近期样本较少，明天先安排一项重点任务。"
            } else {
                advice = drain > recovery ? "在主要消耗活动后预留休息时间，观察日末结余变化。" : "继续记录休息后的体感，校准恢复效果。"
            }
            let spread = active >= 30 ? 5.0 : 8.0
            confidence = "近 \(period.rawValue) 天有 \(days.count) 天记录。日均结余的阶段参考区间为 \(fmt(max(0, average - spread)))–\(fmt(min(100, average + spread))) 点，缺失日期不计入平均值。"
        }
        return [top, issue, advice, confidence]
    }

    // Only aggregate facts leave the device. Exclude notes, package names and sleep samples.
    var summary: String {
        let top = spending.prefix(3).map { "\($0.name) \(fmt($0.cost))" }.joined(separator: "、")
        return "\(period.title)，\(stage)，\(days.count) 天 \(count) 笔，消耗 \(fmt(drain))，恢复 \(fmt(recovery))，日均结余 \(fmt(average))，低结余 \(low) 天。主要消耗：\(top)。"
    }
}

enum EnergyBand: String {
    case high = "精力充沛", steady = "节奏平稳", low = "精力偏低"
    init(_ ratio: Double) { self = ratio >= 0.8 ? .high : ratio >= 0.35 ? .steady : .low }

    func messages(_ person: Persona) -> [String] {
        let defaults: [String]
        switch self {
        case .high: defaults = ["精力充沛，先做最想完成的事吧！","今天想把精力花在哪件事上？"]
        case .steady: defaults = ["节奏刚好，记得给自己留点空隙。","喝口水，慢慢来就好。"]
        case .low: defaults = ["留点余量给自己，先歇一会儿吧。","辛苦啦，下一件事可以晚点再开始。"]
        }
        var custom: [String] = []
        for line in person.lines.components(separatedBy: .newlines) {
            let value = line.trimmingCharacters(in: .whitespaces)
            if !value.isEmpty && !custom.contains(value) { custom.append(value) }
        }
        let prefix = person.call.isEmpty ? "" : person.call + "，"
        return custom.count > 1 ? custom : custom + defaults.map { prefix + $0 }
    }
}

extension Persona {
    mutating func merge(_ fields: [String: String]) {
        func field(_ key: String, _ original: String) -> String {
            let text = fields[key]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return text.isEmpty ? original : String(text.prefix(8000))
        }
        name = String(field("name", name).prefix(40))
        role = field("role", role)
        character = field("character", character)
        style = field("style", style)
        call = field("call", call)
        memory = field("memory", memory)
        rules = field("rules", rules)
        lines = field("lines", lines)
    }

    static func parse(_ raw: String) -> [String: String] {
        let aliases = [
            "name": "名字|你的名字|角色名|姓名|昵称|你叫|名叫|name",
            "role": "核心身份|角色设定|身份|你是|人设|persona|role",
            "character": "性格特点|性格|个性|personality|character",
            "style": "说话风格|说话方式|语气|口癖|speaking_style|style",
            "call": "对我的称呼|用户称呼|称呼我|叫我|喊我|我叫|称呼|user_call_name|call",
            "memory": "长期记忆|记忆|记得|记住|偏好|近期目标|memory",
            "rules": "暖心话规则|提醒规则|触发规则|提醒场景|场景|warm_message_rules|rules",
            "lines": "自定义暖心话|离线语录|离线语料|离线轮播|暖心话|语录|custom_fallback_lines|lines"
        ]
        var fields: [String: String] = [:]
        if let json = try? JSONSerialization.jsonObject(with: Data(raw.utf8)) as? [String: Any] {
            for (key, names) in aliases {
                for label in names.components(separatedBy: "|") {
                    if let value = json[label] as? String { fields[key] = value }
                    if let values = json[label] as? [String] { fields[key] = values.joined(separator: "\n") }
                }
            }
            if !fields.isEmpty { return fields }
        }
        let labels = aliases.flatMap { key, value in value.components(separatedBy: "|").map { ($0,key) } }
            .sorted { $0.0.count > $1.0.count }
        var section: String?
        let trim = CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "：:=【】•-"))
        for line in raw.components(separatedBy: .newlines) {
            for piece in line.components(separatedBy: CharacterSet(charactersIn: "；;，。")) {
                var text = piece.trimmingCharacters(in: trim)
                guard !text.isEmpty else { continue }
                if let (label,key) = labels.first(where: { text.hasPrefix($0.0) }) {
                    section = key
                    text = String(text.dropFirst(label.count)).trimmingCharacters(in: trim)
                } else if section != "lines" {
                    if text.contains("提醒") { section = "rules" }
                    else if text.hasPrefix("我喜欢") || text.hasPrefix("我最近") { section = "memory" }
                    else if text.hasPrefix("不要") || text.hasPrefix("别说") { section = "style" }
                }
                guard let key = section, !text.isEmpty else { continue }
                let separator = fields[key] == nil ? "" : (key == "lines" ? "\n" : "，")
                fields[key, default: ""] += separator + text
            }
        }
        if fields.isEmpty && !raw.isEmpty { fields["role"] = raw }
        return fields
    }
}
