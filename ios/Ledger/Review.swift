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
            ForEach(totals.keys.sorted { totals[$0, default: 0] > totals[$1, default: 0] }, id: \.self) { name in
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
