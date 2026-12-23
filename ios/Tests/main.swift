import Foundation

func near(_ actual: Double, _ expected: Double) {
    precondition(abs(actual - expected) < 0.000001, "\(actual) != \(expected)")
}

let calendar = Calendar.current
let noon = calendar.date(from: DateComponents(year: 2026, month: 8, day: 12, hour: 12))!
let cutoff = noon.addingTimeInterval(-8 * 3600)
precondition(Entry.logicalDay(cutoff) != Entry.logicalDay(cutoff.addingTimeInterval(-1)))
var sleep = Entry(.sleep, ending: cutoff)
precondition(sleep.day == Entry.logicalDay(noon))
near(Report([sleep]).cap, 98)
sleep.tier = 3
near(Report([sleep]).cap, 100)
var short = Entry(.sleep, ending: noon)
short.minutes = 360
short.tier = 1
near(Report([short]).cap, 87)
near(Report([short, sleep]).cap, 100)
short.minutes = 90
near(Report([short]).cap, 60)

var work = Entry(.work, ending: noon)
work.tier = 3
let nap = Entry(.nap, ending: noon.addingTimeInterval(1800))
let day = Report([nap, work])
near(day.drain, 18)
near(day.recovery, 17)
near(day.energy, 99)
near(Report([nap]).recovery, 0)
near(Report.learnedRate(for: work, history: [work, nap]), 22.2)
near(Report.learnedRate(for: work, history: [nap]), 18)
near(Activity.nap.factor(10), 0.5)
near(Activity.nap.factor(60), 0.65)
near(Activity.study.factor(150), 2.62)
near(work.multiplier(before: 34), 1.15)
near(work.multiplier(before: 19), 1.28)
work.minutes = 1440
near(Report([work]).energy, 0)
let encoded = try JSONEncoder().encode([work, nap])
let decoded = try JSONDecoder().decode([Entry].self, from: encoded)
precondition(decoded.allSatisfy(\.valid) && decoded.first?.id == work.id)
print("Energy Ledger engine checks passed")
