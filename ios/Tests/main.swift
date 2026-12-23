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

let legacy = try Book.decode(encoded)
precondition(legacy.entries.count == 2 && legacy.entries.first?.cutoff == 240)
var book = Book()
let date = calendar.startOfDay(for: noon)
let parsed = LocalParser.parse("上午学两小时数学很累，午睡半小时", day: date, book: book)
precondition(parsed.count == 2 && parsed[0].minutes == 120 && parsed[0].tier == 3)
precondition(parsed[0].activity == .math && parsed[1].minutes == 30)
book.record(parsed)
book.feedback[Book.key(date)] = 1
near(book.scale(), 1.03)
near(book.scale(before: date), 1)
book.feedback[Book.key(date)] = -1
near(book.scale(), 0.97)
let restored = try Book.decode(JSONEncoder().encode(book))
precondition(restored.entries.count == 2 && restored.valid)
let spans = [DateInterval(start: noon.addingTimeInterval(-14400), duration: 7200),
             DateInterval(start: noon.addingTimeInterval(-10800), duration: 3600),
             DateInterval(start: noon.addingTimeInterval(-6600), duration: 6600)]
let night = mainSleep(spans, day: date, cutoff: 240)
precondition(night?.minutes == 230 && night?.end == noon)
let rule = ScreenRule(name: "App", mode: "恢复", hourly: 12)
near(rule.entry(start: noon, minutes: 120, cutoff: 240)!.rate, 7.5)
let midnight = rule.entry(start: date, minutes: 60, cutoff: 240)!
precondition(!midnight.restore)
near(midnight.rate, 6)
let android = """
{"schema_version":5,"user_profile":[{"day_cutoff_minutes":120,"global_drain_scale":1.03}],
"app_energy_rules":[{"package_name":"org.demo","app_label":"阅读器","default_polarity":"restore","default_rate_per_hour":10,
"min_threshold_min":7,"overtime_decay_min":60,"late_night_flip_drain":false}],
"activities":[{"id":"a","name":"阅读","code":"read","default_duration_min":60,"sort_order":1,
"default_polarity":"drain","is_dual_attribute":false,"is_archived":false,"mental_weight":0.8,"physical_weight":0.05}],
"energy_logs":[{"id":"1493f04d-8718-4faa-a279-c8252e6da720","activity_id":"a","activity_name_snapshot":"看书",
"polarity":"drain","source":"manual_form","note":"","feedback_tier":2,"duration_min":30,
"started_at":1700000000000,"ended_at":1700001800000,"created_at":1700001800000,"used_rate_per_hour":18,"is_deleted":false}]}
"""
let imported = try Book.decode(Data(android.utf8))
precondition(imported.entries.first?.title == "看书" && imported.cutoff == 120)
near(imported.entries[0].start.timeIntervalSince1970, 1700000000)
near(Report(imported.entries).drain, 9.27)
print("Migration, calibration, sleep, screen and batch checks passed")
precondition(imported.rules.first?.threshold == 7 && imported.rules.first?.flip == false)
let clockText = LocalParser.parse("下午三点散步三十五分钟", day: date, book: book)
precondition(clockText.first?.minutes == 35 && calendar.component(.hour, from: clockText[0].start) == 15)
let stats = Report.learning(for: parsed[0], history: book.entries, since: .distantPast)
precondition(stats.count == 1 && stats.error > 0)
near(stats.rate, book.learned(parsed[0]))
var invalid = book
invalid.entries.append(book.entries[0])
let corrupt = try JSONEncoder().encode(invalid)
precondition((try? Book.decode(corrupt)) == nil)

var pins = legacy
precondition(pins.quick.map(\.id) == Array(Activity.allCases.prefix(6)).map(\.id))
pins.catalog[0].pinned = false
pins.catalog[6].pinned = true
pins.catalog[1].archived = true
let pinnedBackup = try Book.decode(JSONEncoder().encode(pins))
precondition(pinnedBackup.quick.map(\.id) == ["exercise","nap","walk","meal","math"])
print("Quick activity migration and persistence checks passed")

let samples = Dictionary(uniqueKeysWithValues: (0..<30).map { offset -> (Date, [Entry]) in
    let time = calendar.date(byAdding: .day, value: -offset, to: noon)!
    return (calendar.startOfDay(for: time), [Entry(.work, ending: time)])
})
let weekly = Insight(.week, through: date, grouped: samples)
let monthly = Insight(.month, through: date, grouped: samples)
precondition(weekly.unlocked && weekly.days.count == 7 && weekly.count == 7)
precondition(monthly.unlocked && monthly.days.count == 30 && monthly.sections.count == 4)
near(monthly.drain, 540)
near(weekly.average, 82)
let seven = Dictionary(uniqueKeysWithValues: samples.sorted { $0.key > $1.key }.prefix(7).map { ($0.key,$0.value) })
precondition(!Insight(.week, through: date, grouped: seven).unlocked)
precondition(Insight.correlation([(1,1),(2,2)]) == nil)
precondition(Insight.correlation([(1,1),(1,2),(1,3)]) == nil)
near(Insight.correlation([(1,3),(2,2),(3,1)])!, -1)
let band = Insight.interval([10,20,30])!
near(band.0, 20 - 1.96 * sqrt(100.0 / 3))
near(band.1, 20 + 1.96 * sqrt(100.0 / 3))
precondition(EnergyBand(0.8) == .high && EnergyBand(0.35) == .steady && EnergyBand(0.349) == .low)
var assistant = Persona()
let oldStyle = assistant.style
assistant.merge(Persona.parse("你叫小雨，叫我阿遥；长期记忆：喜欢散步\n【离线语料】喝水\n休息"))
precondition(assistant.name == "小雨" && assistant.call == "阿遥" && assistant.style == oldStyle)
precondition(assistant.memory == "喜欢散步" && EnergyBand.low.messages(assistant) == ["喝水","休息"])
assistant.merge(Persona.parse(#"{"speaking_style":"简短","custom_fallback_lines":["慢慢来"]}"#))
precondition(assistant.style == "简短" && EnergyBand.high.messages(assistant).count > 1)
print("Period thresholds, confidence interval, sleep correlation and persona checks passed")

let mixed = LocalParser.parse("做陶艺40分钟，学习一小时", day: date, book: Book(), retainUnknown: true)
precondition(mixed.count == 2 && mixed[0].unmatched != nil && mixed[1].unmatched == nil)
let remapped = mixed[0].rematched(to: Template(.walk), cutoff: 120)
precondition(remapped.valid && remapped.restore && remapped.minutes == 40 && remapped.unmatched == nil)
var usage = Book()
func moment(_ seconds: Int) -> Date { noon.addingTimeInterval(Double(seconds)) }
precondition(usage.closeVisit(rule: rule, start: noon, end: moment(100)) == .pending)
let savedVisits = try JSONEncoder().encode(usage)
usage = try Book.decode(savedVisits)
precondition(usage.closeVisit(rule: rule, start: moment(280), end: moment(360)) == .recorded)
precondition(usage.entries[0].minutes == 3 && usage.entries[0].end == moment(360))
precondition(usage.closeVisit(rule: rule, start: moment(370), end: moment(430)) == .merged)
precondition(usage.entries.count == 1 && usage.entries[0].minutes == 4)
precondition(usage.closeVisit(rule: rule, start: moment(611), end: moment(800)) == .recorded)
precondition(usage.entries.count == 2 && usage.valid)
let sleeps = sleepCandidates(spans + [DateInterval(start: moment(3600), duration: 1800)],
                             day: date, cutoff: 240, beds: [DateInterval(start: moment(-15000), duration: 15000)])
precondition(sleeps.count == 2 && sleeps[0].interruptions == 1 && sleeps[0].bedtime == moment(-15000))
precondition(sleeps[1].activity == .nap && sleeps[1].minutes == 30)
var exercise = Entry(.exercise, ending: noon)
var coaching = Book()
exercise.tier = 3
coaching.record([exercise])
var relaxed = Entry(.exercise, ending: noon)
relaxed.restore = true
relaxed.tier = 1
coaching.record([relaxed])
let recoveryRate = coaching.learned(relaxed)
precondition(recoveryRate != 17 && coaching.learned(exercise) != 18)
coaching.trackResets = [exercise.track: Date.distantFuture]
near(coaching.learned(exercise),18)
near(coaching.learned(relaxed),recoveryRate)
print("Unmatched input, session merging, sleep, naps and independent resets passed")
