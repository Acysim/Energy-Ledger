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
    let samples: Int
    let days: [Sample]
    let spending: [(name: String, cost: Double)]
    var unlocked: Bool { samples >= period.required }
    var stage: String { samples < 8 ? "样本收集期" : samples < 30 ? "模型校准期" : "模型成熟期" }
    var isColdStart: Bool { samples < 8 }
    var isMature: Bool { samples >= 30 }
    var drain: Double { days.reduce(0) { $0 + $1.report.drain } }
    var recovery: Double { days.reduce(0) { $0 + $1.report.recovery } }
    var count: Int { days.reduce(0) { $0 + $1.report.lines.count } }
    var average: Double { days.reduce(0) { $0 + $1.report.energy } / Double(max(1, days.count)) }
    var coverage: String { drain > 0 ? "\(fmt(100 * recovery / drain))%" : "无消耗，暂不计算" }
    var low: Int { days.filter { $0.report.energy < 35 }.count }

    init(_ period: Period, through end: Date, grouped: [Date: [Entry]], onboarding: Date? = nil) {
        self.period = period
        self.end = end
        let valid = grouped.keys.filter { $0 <= end && grouped[$0]?.isEmpty == false }
        active = valid.count
        if let onboarding {
            let age = max(1, (Calendar.current.dateComponents([.day], from: Calendar.current.startOfDay(for: onboarding), to: Calendar.current.startOfDay(for: end)).day ?? 0) + 1)
            samples = min(age, active)
        } else {
            samples = active
        }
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

    var headline: String {
        if days.isEmpty { return "暂无当日记录" }
        if low > 0 { return "今天透支偏多，记得留足恢复空间" }
        if recovery >= drain && drain > 0 { return "今天节奏很稳，恢复跟上了消耗" }
        if drain == 0 && recovery > 0 { return "今天以休整恢复为主" }
        return "精力收支基本可控，可继续微调"
    }

    var overview: String {
        guard let report = days.first?.report else { return "记下一两笔活动，看看今天的精力去向。" }
        let net = report.recovery - report.drain
        let sign = net > 0 ? "+" : ""
        let topPair = spending.prefix(2)
        let focus = topPair.count >= 2 && drain > 0 && (topPair[0].cost + topPair[1].cost) / drain > 0.5
            ? "前两项消耗（\(topPair[0].name)、\(topPair[1].name)）合计占比超过一半。"
            : (spending.first.map { "主要消耗集中在「\($0.name)」。" } ?? "")
        return "今日剩余 \(fmt(report.energy))/\(fmt(report.cap))，净结余 \(sign)\(fmt(net)) 点。\(focus)"
    }

    var actionItems: [String] {
        var items: [String] = []
        if let report = days.first?.report, let long = report.lines.first(where: { $0.delta < 0 && $0.entry.minutes > 90 }) {
            items.append("把 \(long.entry.minutes) 分钟的「\(long.entry.title)」拆成两段，中间穿插 10–15 分钟休息。")
        }
        if let first = spending.first {
            items.append("将高耗项「\(first.name)」优先安排在精力高于 60 点的时段，避开低电量放大消耗。")
        }
        if pairs.isEmpty {
            items.append("明早补记昨晚主睡眠，让系统准确校准你的当日精力上限。")
        } else if let sleep = days.first?.report.sleep, sleep.minutes < 390 {
            items.append("昨晚睡眠不足 6.5 小时，今晚尽量提前 30 分钟上床，减少连续睡眠债。")
        }
        if recovery < drain * 0.4 && drain > 0 {
            items.append("在连续消耗后安排一次 20–30 分钟午休或散步，把恢复覆盖率拉升到 40% 以上。")
        }
        if items.isEmpty {
            items.append("保持当前的消耗与恢复节奏，继续在睡前 1 秒校准体感。")
        }
        return Array(items.prefix(4))
    }

    var watchpoint: String {
        if pairs.isEmpty { return "明日重点：补齐主睡眠记录，观察精力上限变化。" }
        if low > 0 { return "明日重点：控制单次连续消耗时长，尽量让日末结余回到 35 点以上。" }
        if let first = spending.first { return "明日重点：留意「\(first.name)」结束后的体感变化，必要时提前插入恢复。" }
        return "明日重点：记录关键活动和恢复片段，观察净结余走势。"
    }

    func offlineRoleComment(for person: Persona) -> String {
        guard person.enabled else { return "" }
        let sharpKeywords = ["毒舌", "吐槽", "暴躁", "嘴臭", "犀利", "刻薄"]
        let isSharp = sharpKeywords.contains { person.character.contains($0) || person.style.contains($0) }
        let call = person.call.isEmpty ? "" : "\(person.call)，"
        if low > 0 {
            return isSharp
                ? "\(call)把精力压到红线以下还硬撑？今晚早点收工，别明天又来喊累。"
                : "\(call)今天辛苦啦，余量已经偏低，今晚先好好歇一会儿吧。"
        }
        if recovery >= drain && drain > 0 {
            return isSharp
                ? "\(call)难得没透支，这波节奏总算在线，明天别松懈。"
                : "\(call)今天的节奏照顾得真好，恢复跟上了付出，继续保持这份从容。"
        }
        return isSharp
            ? "\(call)账单记清楚了，明天记得把最费神的事往前放，别拖到后半段硬扛。"
            : "\(call)今天有好好记录自己的消耗，明天记得在忙完高耗任务后留一点喘息。"
    }

    var sections: [String] {
        let top: String
        if let first = spending.first, drain > 0 {
            let secondNote = spending.count >= 2 && (first.cost + spending[1].cost) / drain > 0.5
                ? "前两项（\(first.name)、\(spending[1].name)）合计占 \(fmt((first.cost + spending[1].cost) / drain * 100))%。"
                : ""
            top = "\(first.name)消耗最多，共 \(fmt(first.cost)) 点，占总消耗的 \(fmt(first.cost / drain * 100))%。\(secondNote)"
        } else {
            top = "这段时间没有记录消耗活动。"
        }
        let issue: String
        let advice: String
        let confidence: String
        let spread = samples >= 30 ? 5.0 : (samples >= 8 ? 8.0 : 12.0)
        if period == .day {
            let multiple = recovery > 0 ? "消耗是恢复的 \(fmt(drain / recovery)) 倍。" : "没有可用的恢复记录。"
            issue = multiple + "恢复覆盖率 \(coverage)。" + (low > 0 ? "日末结余低于 35 点。" : "")
            advice = actionItems.first ?? "先记下一项重点活动，再补充休息时长和体感。"
            confidence = (pairs.isEmpty ? "未记录主睡眠，按默认上限估算。" : "已根据主睡眠调整上限。") +
                "累计 \(active) 个有效日（阶段样本 \(samples) 天），处于\(stage)，当日估算参考区间约 \(fmt(max(0, average - spread)))–\(fmt(min(100, average + spread))) 点。"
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
    case high = "精力充沛", steady = "平稳", low = "精力值偏低"
    init(_ ratio: Double) { self = ratio >= 0.8 ? .high : ratio >= 0.35 ? .steady : .low }

    func messages(_ person: Persona) -> [String] {
        let defaults: [String]
        switch self {
        case .high: defaults = ["精力充沛，先做最想完成的事吧！","今天想把精力花在哪件事上？"]
        case .steady: defaults = ["节奏刚好，记得给自己留点空隙。","喝口水，慢慢来就好。"]
        case .low: defaults = ["留点余量给自己，先歇一会儿吧。","辛苦啦，下一件事可以晚点再开始。"]
        }
        var custom: [String] = []
        for rawLine in person.lines.components(separatedBy: CharacterSet(charactersIn: "\r\n|")) {
            let value = AIText.energyLanguage(rawLine.trimmingCharacters(in: .whitespaces))
            if !value.isEmpty && !custom.contains(value) { custom.append(value) }
        }
        let prefix = person.call.isEmpty ? "" : person.call + "，"
        let builtIn = defaults.map { prefix + $0 }
        if custom.count > 1 { return custom }
        if let single = custom.first {
            return builtIn.flatMap { [single, $0] }
        }
        return builtIn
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
        let sectionMatchers: [(String, String)] = [
            ("离线语料", "lines"), ("离线语录", "lines"), ("离线轮播", "lines"), ("暖心话", "lines"), ("自定义语料", "lines"),
            ("规则", "rules"), ("铁律", "rules"), ("场景", "rules"), ("触发", "rules"),
            ("记忆", "memory"), ("偏好", "memory"), ("背景", "memory"),
            ("语气", "style"), ("语风", "style"), ("说话", "style"), ("口癖", "style"),
            ("性格", "character"), ("个性", "character"),
            ("称呼", "call"),
            ("身份", "role"), ("人设", "role"), ("外貌", "role"), ("设定", "role")
        ]
        let nameQuoteRegex = try? NSRegularExpression(pattern: "(?:你是|你叫|名字叫|名叫)[^「」『』\"“”]{0,8}[「『\"“]([^」』\"”]{1,20})[」』\"”]")
        let bulletRegex = try? NSRegularExpression(pattern: #"^(?:[一二三四五六七八九十]+[、.．]|[0-9]+[、.．\)）]|[-•·*])\s*"#)
        let headingRegex = try? NSRegularExpression(pattern: #"^(?:【([^】]{1,20})】|\[([^\]]{1,20})\])\s*(.*)$"#)
        var section: String?
        let trim = CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "：:=【】•-"))
        for rawLine in raw.components(separatedBy: .newlines) {
            var line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !line.isEmpty else { continue }
            if let regex = headingRegex,
               let match = regex.firstMatch(in: line, range: NSRange(line.startIndex..., in: line)) {
                let headerRange = Range(match.range(at: 1), in: line) ?? Range(match.range(at: 2), in: line)
                let restRange = Range(match.range(at: 3), in: line)
                if let hRange = headerRange {
                    let header = String(line[hRange])
                    if let mapped = sectionMatchers.first(where: { header.contains($0.0) })?.1 {
                        section = mapped
                        line = restRange.map { String(line[$0]).trimmingCharacters(in: trim) } ?? ""
                        if line.isEmpty { continue }
                    }
                }
            }
            if fields["name"] == nil, let regex = nameQuoteRegex,
               let match = regex.firstMatch(in: line, range: NSRange(line.startIndex..., in: line)),
               let nRange = Range(match.range(at: 1), in: line) {
                fields["name"] = String(line[nRange]).trimmingCharacters(in: .whitespacesAndNewlines)
            }
            if section == "lines" {
                for item in line.components(separatedBy: "|") {
                    var cleanItem = item.trimmingCharacters(in: .whitespacesAndNewlines)
                    if let regex = bulletRegex {
                        let range = NSRange(cleanItem.startIndex..., in: cleanItem)
                        cleanItem = regex.stringByReplacingMatches(in: cleanItem, range: range, withTemplate: "")
                    }
                    cleanItem = cleanItem.trimmingCharacters(in: trim)
                    guard !cleanItem.isEmpty else { continue }
                    let sep = fields["lines"] == nil ? "" : "\n"
                    fields["lines", default: ""] += sep + cleanItem
                }
                continue
            }
            for rawPiece in line.components(separatedBy: CharacterSet(charactersIn: "；;，。")) {
                var text = rawPiece.trimmingCharacters(in: .whitespacesAndNewlines)
                if let regex = bulletRegex {
                    let range = NSRange(text.startIndex..., in: text)
                    text = regex.stringByReplacingMatches(in: text, range: range, withTemplate: "")
                }
                text = text.trimmingCharacters(in: trim)
                guard !text.isEmpty else { continue }
                if let (label, key) = labels.first(where: { text.hasPrefix($0.0) }) {
                    section = key
                    text = String(text.dropFirst(label.count)).trimmingCharacters(in: trim)
                } else if section != "lines" {
                    if text.contains("提醒") || text.contains("触发") { section = "rules" }
                    else if text.hasPrefix("我喜欢") || text.hasPrefix("我最近") || text.hasPrefix("我在") { section = "memory" }
                    else if text.hasPrefix("不要") || text.hasPrefix("别说") || text.contains("语气") { section = "style" }
                    else if ["毒舌", "温柔", "开朗", "傲娇", "元气", "冷静", "毒舌吐槽"].contains(where: text.contains) { section = "character" }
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

enum AIText {
    static func stripThinking(_ raw: String) -> String {
        let chars = Array(raw)
        let lower = Array(raw.lowercased())
        let openTag = Array("<think>")
        let closeTag = Array("</think>")
        var out: [Character] = []
        out.reserveCapacity(chars.count)
        var i = 0
        var depth = 0
        while i < chars.count {
            if i + openTag.count <= lower.count && Array(lower[i..<(i + openTag.count)]) == openTag {
                depth += 1
                i += openTag.count
                continue
            }
            if i + closeTag.count <= lower.count && Array(lower[i..<(i + closeTag.count)]) == closeTag {
                if depth > 0 { depth -= 1 }
                i += closeTag.count
                continue
            }
            if depth == 0 { out.append(chars[i]) }
            i += 1
        }
        return String(out).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func extractJSON(_ raw: String, opening: Character, closing: Character) -> Data? {
        let text = stripThinking(raw)
        let chars = Array(text)
        var i = 0
        while i < chars.count {
            if chars[i] == opening {
                var depth = 0
                var inString = false
                var escaped = false
                var j = i
                while j < chars.count {
                    let c = chars[j]
                    if inString {
                        if escaped { escaped = false }
                        else if c == "\\" { escaped = true }
                        else if c == "\"" { inString = false }
                    } else {
                        if c == "\"" { inString = true }
                        else if c == opening { depth += 1 }
                        else if c == closing {
                            depth -= 1
                            if depth == 0 {
                                let data = Data(String(chars[i...j]).utf8)
                                if let obj = try? JSONSerialization.jsonObject(with: data) {
                                    if (opening == "[" && obj is [Any]) || (opening == "{" && obj is [String: Any]) {
                                        return data
                                    }
                                }
                                break
                            }
                        }
                    }
                    j += 1
                }
            }
            i += 1
        }
        return nil
    }

    static func parsePersonaJSON(_ raw: String) -> [String: String]? {
        guard let data = extractJSON(raw, opening: "{", closing: "}"),
              var json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        if let nested = json["profile"] as? [String: Any] { json = nested }
        let keyMap: [String: String] = [
            "name": "name", "role": "role", "persona": "role",
            "character": "character", "personality": "character",
            "style": "style", "speaking_style": "style",
            "call": "call", "user_call_name": "call",
            "memory": "memory",
            "rules": "rules", "warm_message_rules": "rules",
            "lines": "lines", "custom_fallback_lines": "lines"
        ]
        func flatten(_ value: Any, lines: Bool) -> String {
            if let s = value as? String {
                return s.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            if let arr = value as? [Any] {
                let parts = arr.map { flatten($0, lines: lines) }.filter { !$0.isEmpty }
                return parts.joined(separator: lines ? "\n" : "，")
            }
            if let dict = value as? [String: Any] {
                let parts = dict.keys.sorted().compactMap { k -> String? in
                    let v = flatten(dict[k] as Any, lines: false)
                    return v.isEmpty ? nil : "\(k)：\(v)"
                }
                return parts.joined(separator: "\n")
            }
            return ""
        }
        var fields: [String: String] = [:]
        for (rawKey, value) in json {
            guard let target = keyMap[rawKey.lowercased()] else { continue }
            let text = flatten(value, lines: target == "lines")
            if !text.isEmpty { fields[target] = text }
        }
        return fields.isEmpty ? nil : fields
    }

    static func redact(_ text: String, secret: String = "") -> String {
        var result = text
        let trimmed = secret.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.count >= 6 {
            result = result.replacingOccurrences(of: trimmed, with: "[已脱敏]")
        }
        for (pattern, replacement) in [
            (#"(?i)Bearer\s+[A-Za-z0-9._~+/=-]+"#, "Bearer [已脱敏]"),
            (#"(?i)\b(?:sk|api|key)-[A-Za-z0-9_-]{8,}\b"#, "[已脱敏]")
        ] {
            if let regex = try? NSRegularExpression(pattern: pattern) {
                let range = NSRange(result.startIndex..., in: result)
                result = regex.stringByReplacingMatches(in: result, range: range, withTemplate: replacement)
            }
        }
        return result
    }

    static func energyLanguage(_ text: String) -> String {
        var result = text
        for (old, new) in [
            ("满电", "精力充沛"), ("低电量", "精力偏低"), ("电量", "精力值"),
            ("充充电", "恢复精力"), ("充电", "恢复精力"), ("续航", "精力状态"), ("掉电", "消耗精力")
        ] {
            result = result.replacingOccurrences(of: old, with: new)
        }
        return result
    }

    static func cleanReportText(_ text: String, mature: Bool) -> String {
        var cleaned = stripThinking(text)
        for pattern in [#"```[a-zA-Z]*\s*"#, #"```"#, #"<[^>]+>"#, #"\*\*|__|`"#] {
            if let regex = try? NSRegularExpression(pattern: pattern) {
                let range = NSRange(cleaned.startIndex..., in: cleaned)
                cleaned = regex.stringByReplacingMatches(in: cleaned, range: range, withTemplate: "")
            }
        }
        cleaned = energyLanguage(cleaned)
        if !mature {
            for (strong, soft) in [
                ("长期规律", "近期现象"), ("一直如此", "最近几天"), ("总是这样", "近期常出现"), ("固定习惯", "近期习惯")
            ] {
                cleaned = cleaned.replacingOccurrences(of: strong, with: soft)
            }
        }
        return cleaned.components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }.joined(separator: " ")
    }

    static func normalizeBaseURL(_ raw: String) -> URL? {
        var cleaned = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        while cleaned.hasSuffix("/") { cleaned.removeLast() }
        for suffix in ["/chat/completions", "/models"] {
            if cleaned.lowercased().hasSuffix(suffix) {
                cleaned = String(cleaned.dropLast(suffix.count))
                while cleaned.hasSuffix("/") { cleaned.removeLast() }
            }
        }
        guard var components = URLComponents(string: cleaned),
              let scheme = components.scheme?.lowercased(),
              let host = components.host?.lowercased(), !host.isEmpty,
              components.user == nil, components.password == nil,
              components.query == nil, components.fragment == nil else { return nil }
        let localHost = host == "localhost" || host == "127.0.0.1" || host == "::1"
        guard scheme == "https" || (scheme == "http" && localHost) else { return nil }
        if components.path.isEmpty || components.path == "/" {
            components.path = "/v1"
        }
        return components.url
    }
}
