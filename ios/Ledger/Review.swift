import SwiftUI
import Charts

struct Row: View {
    let line: Line
    var body: some View {
        let entry = line.entry
        HStack {
            Image(systemName: entry.activity.preset.icon).frame(width: 26)
                .foregroundStyle(entry.restore ? Palette.green : Palette.pink)
            VStack(alignment: .leading, spacing: 4) {
                Text(entry.title)
                Text("\(entry.start, style: .time) · \(entry.minutes) 分钟").font(.caption).foregroundStyle(.secondary)
                if !entry.note.isEmpty { Text(entry.note).font(.footnote) }
            }
            Spacer()
            if entry.activity == .sleep {
                Text("睡眠").foregroundStyle(.secondary)
            } else {
                Text(String(format: "%+.1f", line.delta)).monospacedDigit()
                    .foregroundStyle(entry.restore ? Palette.green : Palette.pink)
            }
        }
    }
}

struct Review: View {
    @EnvironmentObject private var ledger: Ledger
    @State private var period = Period.day
    let entries: [Entry]
    let day: Date

    var body: some View {
        let grouped = Dictionary(grouping: entries, by: \.day)
        let report = Report(grouped[day] ?? [])
        let days = (-6...0).compactMap { Calendar.current.date(byAdding: .day, value: $0, to: day) }
        let drains = report.lines.filter { $0.delta < 0 }
        let mental = drains.reduce(0.0) { $0 - $1.delta * ($1.entry.template?.mental ?? $1.entry.activity.preset.mental) }
        let physical = drains.reduce(0.0) { $0 - $1.delta * ($1.entry.template?.physical ?? $1.entry.activity.preset.physical) }
        List {
            Section(day.formatted(date: .long, time: .omitted)) { Summary(report: report) }
            Calibration(day: day, report: report)
            Picker("报告周期", selection: $period) {
                ForEach(Period.allCases) { Text($0.title).tag($0) }
            }.pickerStyle(.segmented)
            DeepReport(metrics: Insight(period, through: day, grouped: grouped, onboarding: ledger.book.effectiveOnboarding))
            if period == .day {
            Section("消耗构成") {
                LabeledContent("脑力", value: String(format: "%.1f", mental))
                LabeledContent("体力", value: String(format: "%.1f", physical))
                LabeledContent("情绪", value: String(format: "%.1f", max(0, report.drain - mental - physical)))
            }
            Section("消耗最多的三笔") {
                if drains.isEmpty { Text("暂无消耗记录").foregroundStyle(.secondary) }
                ForEach(drains.sorted { $0.delta < $1.delta }.prefix(3)) { Row(line: $0) }
            }
            }
            Section("最近七天 · 日末精力") {
                ForEach(days.reversed(), id: \.self) { date in
                    NavigationLink {
                        List {
                            let daily = Report(grouped[date] ?? [])
                            Summary(report: daily)
                            ForEach(daily.lines) { Row(line: $0) }
                        }.ledgerSurface().navigationTitle(Book.key(date))
                    } label: {
                        HStack {
                        Text(date, format: .dateTime.month().day()).frame(width: 82, alignment: .leading)
                        if let rows = grouped[date] {
                            let energy = Report(rows).energy
                            ProgressView(value: energy, total: 100)
                            Text(energy, format: .number.precision(.fractionLength(1))).monospacedDigit()
                        } else { Text("未记录").foregroundStyle(.secondary) }
                        }
                    }
                }
            }
        }.ledgerSurface().navigationTitle("复盘").navigationBarTitleDisplayMode(.inline)
    }
}

struct DrainBreakdown: View {
    let report: Report
    var body: some View {
        let totals = Dictionary(grouping: report.lines.filter { $0.delta < 0 }, by: {
            $0.entry.screen == nil ? $0.entry.title : "屏幕使用"
        }).mapValues { $0.reduce(0.0) { $0 - $1.delta } }
        VStack(alignment: .leading, spacing: 12) {
            ForEach(totals.keys.sorted {
                let a = totals[$0, default: 0], b = totals[$1, default: 0]
                return a == b ? $0 < $1 : a > b
            }, id: \.self) { name in
                let value = totals[name, default: 0]
                let fraction = value / max(0.000001, report.drain)
                VStack(spacing: 5) {
                    HStack {
                        Text(name).font(.subheadline)
                        Spacer()
                        Text("\(amount(fraction * 100))% · 约 \(amount(value)) 点").font(.caption).foregroundStyle(.secondary)
                    }
                    ProgressView(value: min(1, fraction)).tint(Palette.pink)
                }
            }
        }
    }
}

struct DeepReport: View {
    @EnvironmentObject private var jobs: AIJobs
    @EnvironmentObject private var ledger: Ledger
    let metrics: Insight

    private var person: Persona { ledger.book.persona }
    private var isDaily: Bool { metrics.period == .day }
    private var role: String { isDaily && person.enabled ? person.prompt : "" }
    private var identity: String {
        let snapshot = metrics.days.flatMap { $0.report.lines }.map {
            "\($0.id)|\($0.entry.created.timeIntervalSince1970)|\($0.after)"
        }
        let digest = cacheKey([jobs.revision, role, metrics.summary] + snapshot)
        return "\(metrics.period.title) · \(Book.key(metrics.end))|\(digest)"
    }

    var body: some View {
        let key = identity
        let result = jobs.state.results[key]
        let comments = result?.text.components(separatedBy: "\n") ?? []
        Section {
            Text("\(metrics.stage) · 累计 \(metrics.active) 个有效日（阶段样本 \(metrics.samples) 天）").font(.caption).foregroundStyle(.secondary)
            if metrics.days.isEmpty {
                Text("这段时间还没有流水。").foregroundStyle(.secondary)
            } else {
                if !isDaily { trend }
                if isDaily {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("今日评价 · " + metrics.headline).font(.headline)
                        Text(metrics.overview).font(.subheadline).foregroundStyle(.secondary).lineSpacing(3)
                        let roleNote = metrics.offlineRoleComment(for: person)
                        if !roleNote.isEmpty {
                            HStack(alignment: .top, spacing: 8) {
                                CompanionAvatarThumb(avatar: person.avatar, size: 30)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(person.name).font(.caption.bold()).foregroundStyle(Palette.blue)
                                    Text(roleNote).font(.caption)
                                }
                            }
                            .padding(10)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(Palette.blue.opacity(0.08), in: RoundedRectangle(cornerRadius: 10))
                        }
                    }.padding(.vertical, 4)
                }
                Text("已记录 \(metrics.days.count) 天、\(metrics.count) 笔，消耗 \(amount(metrics.drain)) 点，恢复 \(amount(metrics.recovery)) 点，净结余 \(amount(metrics.recovery - metrics.drain)) 点。")
                if metrics.unlocked {
                    generation(key, result)
                    ForEach(0..<4, id: \.self) { i in
                        VStack(alignment: .leading, spacing: 10) {
                            Text("0\(i + 1)｜\(metrics.headings[i])").font(.headline)
                            Text(metrics.sections[i]).font(.subheadline).lineSpacing(4)
                            if i == 0 {
                                if isDaily, let report = metrics.days.first?.report { DrainBreakdown(report: report) }
                                else {
                                    ForEach(metrics.spending.prefix(3), id: \.name) { item in
                                        LabeledContent(item.name, value: "\(amount(item.cost)) 点 · \(amount(100 * item.cost / max(0.00001, metrics.drain)))%")
                                            .font(.subheadline)
                                    }
                                }
                            }
                            if isDaily && i == 2 {
                                VStack(alignment: .leading, spacing: 6) {
                                    ForEach(Array(metrics.actionItems.enumerated()), id: \.offset) { idx, item in
                                        Text("\(idx + 1). \(item)").font(.caption).foregroundStyle(.secondary)
                                    }
                                }
                            }
                            if i < comments.count {
                                VStack(alignment: .leading, spacing: 5) {
                                    Text(role.isEmpty ? "AI 点评" : "\(person.name)点评").font(.caption.bold()).foregroundStyle(Palette.blue)
                                    Text(comments[i]).font(.subheadline).textSelection(.enabled)
                                }.padding(12).frame(maxWidth: .infinity, alignment: .leading)
                                    .background(Palette.blue.opacity(0.09), in: RoundedRectangle(cornerRadius: 12))
                            }
                        }.padding(.vertical, 5)
                    }
                    if isDaily {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("明日观察重点").font(.caption.bold()).foregroundStyle(Palette.green)
                            Text(metrics.watchpoint).font(.subheadline)
                        }
                        .padding(12)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(Palette.green.opacity(0.11), in: RoundedRectangle(cornerRadius: 12))
                    }
                    Text("仅基于个人记录估算趋势，不用于健康诊断。").font(.caption).foregroundStyle(.secondary)
                } else {
                    Text("需满足启用满 \(metrics.period.required) 天且累计 \(metrics.period.required) 个有效日解锁完整\(metrics.period.title)，还差 \(max(0, metrics.period.required - metrics.samples)) 天。")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
        } header: { Text(metrics.period.title + " · 截至 " + Book.key(metrics.end)) }
    }

    private var trend: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("近 \(metrics.period.rawValue) 天 · 日均结余 \(amount(metrics.average))").font(.headline)
            if !metrics.pairs.isEmpty {
                Text("平均主睡眠 \(Int(metrics.pairs.reduce(0.0) { $0 + $1.0 } / Double(metrics.pairs.count))) 分钟")
                    .font(.caption).foregroundStyle(.secondary)
            }
            let start = Calendar.current.date(byAdding: .day, value: 1 - metrics.period.rawValue, to: metrics.end) ?? metrics.end
            let end = Calendar.current.date(byAdding: .day, value: 1, to: metrics.end) ?? metrics.end
            Chart(metrics.days) { sample in
                BarMark(x: .value("日期", sample.id, unit: .day), y: .value("日末结余", sample.report.energy))
                    .foregroundStyle(sample.report.energy < 35 ? Palette.pink : Palette.blue)
                    .cornerRadius(4)
            }.chartXScale(domain: start...end).chartYScale(domain: 0.0...100.0).frame(height: 135)
            Text("粉色为结余不足 35 点的日期，缺记日期不参与计算。").font(.caption).foregroundStyle(.secondary)
        }
    }

    @ViewBuilder private func generation(_ key: String, _ result: AIResult?) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            Text(result.map { "\($0.model) · 已缓存 · \($0.date.formatted())" } ?? "本地分析 · 离线可用")
                .font(.caption).foregroundStyle(.secondary)
            if jobs.running.contains(key) {
                HStack {
                    ProgressView("生成四段点评中")
                    Spacer()
                    Button("取消") { jobs.cancel(key) }
                }
            } else {
                Button(result == nil ? "生成 AI 四段点评" : "重新生成点评") {
                    let ai = AI.current
                    let input = role + metrics.summary + "按以下四项依次点评：" + metrics.headings.joined(separator: "、")
                    let mature = metrics.isMature
                    jobs.generate(key, title: metrics.period.title, model: ai.model) {
                        let raw = try await ai.chat("输出只包含四个非空中文字符串的 JSON 数组，每项一句具体建议。只依据汇总，不猜测健康状况、睡眠因果或未提供的数据，不编造数值，不要使用电量或充电比喻。", input: input)
                        guard let payload = AIText.extractJSON(raw, opening: "[", closing: "]"),
                              let parts = try? JSONDecoder().decode([String].self, from: payload),
                              parts.count == 4 else { throw ServiceError("点评格式有误，保留原分析。") }
                        let clean = parts.map { AIText.cleanReportText($0, mature: mature) }
                        guard clean.allSatisfy({ (1...800).contains($0.count) }) else { throw ServiceError("点评为空或过长。") }
                        return clean.joined(separator: "\n")
                    }
                }.buttonStyle(.borderless)
            }
            if let error = jobs.state.interrupted[key], !jobs.running.contains(key) {
                AiErrorBanner(message: error)
            }
            Text(role.isEmpty ? "只发送周期汇总和主要消耗分类。" : "发送当日汇总、主要消耗分类、人设及记忆。")
                .font(.caption).foregroundStyle(.secondary)
        }
    }
}
