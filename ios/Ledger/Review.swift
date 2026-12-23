import SwiftUI
import Charts

struct Row: View {
    let line: Line
    var body: some View {
        let entry = line.entry
        HStack {
            Image(systemName: entry.activity.preset.icon).frame(width: 26)
                .foregroundStyle(entry.restore ? Color.teal : Color.pink)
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
                    .foregroundStyle(entry.restore ? Color.teal : Color.pink)
            }
        }
    }
}

struct Summary: View {
    let report: Report
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .firstTextBaseline) {
                Text(report.energy, format: .number.precision(.fractionLength(1)))
                    .font(.system(.largeTitle, design: .rounded, weight: .bold)).foregroundStyle(.pink)
                Text("/ \(report.cap, specifier: "%.1f")").foregroundStyle(.secondary)
                Spacer()
                Label(report.sleep.map { "\($0.minutes / 60)时\($0.minutes % 60)分" } ?? "未记录",
                      systemImage: "moon.stars.fill").font(.footnote)
            }
            ProgressView(value: report.energy, total: report.cap)
            if !report.lines.isEmpty {
                Chart {
                    LineMark(x: .value("顺序", 0), y: .value("精力", report.cap))
                    ForEach(Array(report.lines.enumerated()), id: \.element.id) { index, line in
                        LineMark(x: .value("顺序", index + 1), y: .value("精力", line.after))
                            .symbol(.circle)
                    }
                }
                .chartYScale(domain: 0.0...100.0).chartXAxis(.hidden)
                .foregroundStyle(.pink).frame(height: 120)
            }
            HStack {
                Text("消耗 −\(report.drain, specifier: "%.1f")").foregroundStyle(.pink)
                Spacer()
                Text("恢复 +\(report.recovery, specifier: "%.1f")").foregroundStyle(.teal)
            }.font(.subheadline.bold())
        }.padding(.vertical, 6)
    }
}

struct Review: View {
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
            Analysis(day: day, report: report)
            Section("消耗构成") {
                LabeledContent("脑力", value: String(format: "%.1f", mental))
                LabeledContent("体力", value: String(format: "%.1f", physical))
                LabeledContent("情绪", value: String(format: "%.1f", max(0, report.drain - mental - physical)))
            }
            Section("消耗最多的三笔") {
                if drains.isEmpty { Text("暂无消耗记录").foregroundStyle(.secondary) }
                ForEach(drains.sorted { $0.delta < $1.delta }.prefix(3)) { Row(line: $0) }
            }
            Section("最近七天 · 日末精力") {
                ForEach(days.reversed(), id: \.self) { date in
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
        }.navigationTitle("复盘")
    }
}
