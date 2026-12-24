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

// Parity checks: default rules, main_sleep + daily_states import, created preservation
precondition(Book().rules.first(where: { $0.name == "小红书" })?.hourly == 10)
let day1Start = calendar.date(from: DateComponents(year: 2026, month: 8, day: 10, hour: 10))!
let day2SleepStart = calendar.date(from: DateComponents(year: 2026, month: 8, day: 11, hour: 0))!
let day2SleepEnd = calendar.date(from: DateComponents(year: 2026, month: 8, day: 11, hour: 6))!
let day2WorkStart = calendar.date(from: DateComponents(year: 2026, month: 8, day: 11, hour: 10))!
let androidWithStates = """
{"schema_version":5,"user_profile":[{"day_cutoff_minutes":240,"global_drain_scale":1.03}],
"daily_states":[
  {"logical_date":"2026-08-10","calibration_status":"higher_than_felt"},
  {"logical_date":"2026-08-11","calibration_status":"accurate"}
],
"activities":[
  {"id":"s","name":"主睡眠","code":"main_sleep","default_duration_min":420,"sort_order":0,
   "default_polarity":"restore","is_dual_attribute":false,"is_archived":false,"mental_weight":0.45,"physical_weight":0.4},
  {"id":"w","name":"编程/工作","code":"work","default_duration_min":60,"sort_order":1,
   "default_polarity":"drain","is_dual_attribute":false,"is_archived":false,"mental_weight":0.8,"physical_weight":0.1}
],
"energy_logs":[
  {"id":"11111111-1111-4111-8111-111111111111","activity_id":"w","activity_name_snapshot":"编程/工作",
   "polarity":"drain","source":"manual_form","note":"","feedback_tier":2,"duration_min":60,
   "started_at":\(Int(day1Start.timeIntervalSince1970 * 1000)),"ended_at":\(Int(day1Start.addingTimeInterval(3600).timeIntervalSince1970 * 1000)),
   "created_at":\(Int(day1Start.addingTimeInterval(3600).timeIntervalSince1970 * 1000)),"used_rate_per_hour":18,"is_deleted":false},
  {"id":"22222222-2222-4222-8222-222222222222","activity_id":"s","activity_name_snapshot":"主睡眠",
   "polarity":"restore","source":"manual_form","note":"","feedback_tier":2,"duration_min":360,
   "started_at":\(Int(day2SleepStart.timeIntervalSince1970 * 1000)),"ended_at":\(Int(day2SleepEnd.timeIntervalSince1970 * 1000)),
   "created_at":\(Int(day2SleepEnd.timeIntervalSince1970 * 1000)),"used_rate_per_hour":17,"is_deleted":false},
  {"id":"33333333-3333-4333-8333-333333333333","activity_id":"w","activity_name_snapshot":"编程/工作",
   "polarity":"drain","source":"manual_form","note":"","feedback_tier":2,"duration_min":60,
   "started_at":\(Int(day2WorkStart.timeIntervalSince1970 * 1000)),"ended_at":\(Int(day2WorkStart.addingTimeInterval(3600).timeIntervalSince1970 * 1000)),
   "created_at":\(Int(day2WorkStart.addingTimeInterval(3600).timeIntervalSince1970 * 1000)),"used_rate_per_hour":18,"is_deleted":false}
]}
"""
let migrated = try Book.decode(Data(androidWithStates.utf8))
near(migrated.baseScale, 1.0)
near(migrated.scale(), 1.03)
let importedSleep = migrated.entries.first { $0.id.uuidString.lowercased() == "22222222-2222-4222-8222-222222222222" }!
precondition(importedSleep.activity == .sleep && importedSleep.wake == day2SleepEnd)
let day1Log = migrated.entries.first { $0.id.uuidString.lowercased() == "11111111-1111-4111-8111-111111111111" }!
let day2Log = migrated.entries.first { $0.id.uuidString.lowercased() == "33333333-3333-4333-8333-333333333333" }!
near(day1Log.scale ?? 0, 1.0)
near(day2Log.scale ?? 0, 1.03)
near(Report([importedSleep, day2Log]).cap, 92)

var editBook = Book()
let originalEntry = Entry(.study, ending: noon)
editBook.record([originalEntry])
let originalCreated = editBook.entries[0].created
var editedEntry = editBook.entries[0]
editedEntry.note = "已更新备注"
editBook.record([editedEntry])
precondition(editBook.entries.count == 1 && editBook.entries[0].created == originalCreated && editBook.entries[0].note == "已更新备注")

// Parity checks: AIText think stripping, JSON extraction, persona arrays, redaction & URL normalization
precondition(AIText.stripThinking("<think>先想想<think>嵌套</think></think>最终回复") == "最终回复")
let noisyArray = "<think>草稿 [1, 2]</think>\n说明：[占位]\n```json\n[{\"name\":\"学习\",\"minute\":540}]\n```"
let extracted = AIText.extractJSON(noisyArray, opening: "[", closing: "]")
precondition(extracted != nil && String(data: extracted!, encoding: .utf8)?.contains("学习") == true)
let personaRaw = "<think>思考中</think>{\"profile\":{\"name\":\"小晴\",\"custom_fallback_lines\":[\"慢一点\",\"先喝水\"]}}"
let personaFields = AIText.parsePersonaJSON(personaRaw)
precondition(personaFields?["name"] == "小晴" && personaFields?["lines"] == "慢一点\n先喝水")
let redacted = AIText.redact("Auth Bearer tok123 and sk-abcdefgh123456 with mySecret999", secret: "mySecret999")
precondition(!redacted.contains("tok123") && !redacted.contains("sk-abcdefgh123456") && !redacted.contains("mySecret999"))
precondition(AIText.energyLanguage("低电量快去充电") == "精力偏低快去恢复精力")
precondition(AIText.normalizeBaseURL("https://api.deepseek.com")?.absoluteString == "https://api.deepseek.com/v1")
precondition(AIText.normalizeBaseURL("https://api.openai.com/v1/chat/completions/")?.absoluteString == "https://api.openai.com/v1")
precondition(AIText.normalizeBaseURL("http://localhost:11434")?.absoluteString == "http://localhost:11434/v1")
precondition(AIText.normalizeBaseURL("http://example.com") == nil)

// Parity checks: Enhanced LocalParser (connectors, decimal hours, clock stripping, relative dates, tiers)
let richParsed = LocalParser.parse("上午9点30分学习1.5小时然后散步一刻钟！", day: date, book: book)
precondition(richParsed.count == 2)
precondition(richParsed[0].minutes == 90 && calendar.component(.hour, from: richParsed[0].start) == 9 && calendar.component(.minute, from: richParsed[0].start) == 30)
precondition(richParsed[1].activity == .walk && richParsed[1].minutes == 15)
let relativeParsed = LocalParser.parse("昨天下午2点开会1小时，昨晚睡了7小时", day: date, book: book)
precondition(relativeParsed.count == 2)
precondition(calendar.isDate(relativeParsed[0].day, inSameDayAs: calendar.date(byAdding: .day, value: -1, to: date)!))
precondition(calendar.component(.hour, from: relativeParsed[0].start) == 14 && relativeParsed[0].minutes == 60)
precondition(relativeParsed[1].activity == .sleep && relativeParsed[1].minutes == 420 && calendar.isDate(relativeParsed[1].day, inSameDayAs: date))
let tierParsed = LocalParser.parse("写代码两小时烧脑，学习一小时一般，凌晨12点刷手机30分钟", day: date, book: book)
precondition(tierParsed.count == 3 && tierParsed[0].tier == 3 && tierParsed[1].tier == 2 && calendar.component(.hour, from: tierParsed[2].start) == 0 && tierParsed[2].minutes == 30)

// Parity checks: 24-column UTF-8 BOM CSV export with formula injection defense
var csvBook = Book()
var risky = Entry(.work, ending: noon)
risky.note = "=SUM(A1) \"quote\""
csvBook.record([risky])
let csvText = String(data: csvBook.csvData(), encoding: .utf8)!
precondition(csvText.hasPrefix("\u{FEFF}逻辑日,活动,类型,"))
let csvRows = csvText.components(separatedBy: "\r\n").filter { !$0.isEmpty }
precondition(csvRows.count == 2 && csvRows[0].components(separatedBy: ",").count == 24)
precondition(csvRows[1].contains("\"'=SUM(A1) \"\"quote\"\"\""))
print("Android parity, AI parsing, enhanced offline parser and CSV export checks passed")

// Full parity checks: activity management, onboarding gating, 4-color rhythm, sleep diff, screen split, daily report, demo
var mgmt = Book()
let customTpl = Template.custom("冥想")
mgmt.catalog.append(customTpl)
precondition(mgmt.canDelete(customTpl) && mgmt.deleteTemplate(customTpl.id))
let customKeep = Template.custom("画画")
mgmt.catalog.append(customKeep)
mgmt.record([customKeep.draft(ending: noon, cutoff: mgmt.cutoff)])
precondition(!mgmt.canDelete(customKeep))
mgmt.renameTemplateHistory(id: customKeep.id, to: "速写")
precondition(mgmt.entries.first?.title == "速写")
mgmt.catalog[0].name = "自习室"
mgmt.resetPresetNames()
precondition(mgmt.catalog[0].name == Activity.study.preset.name)

let coldWeek = Insight(.week, through: date, grouped: samples, onboarding: date)
precondition(!coldWeek.unlocked && coldWeek.isColdStart && coldWeek.samples == 1)
let matureMonth = Insight(.month, through: date, grouped: samples,
                          onboarding: calendar.date(byAdding: .day, value: -29, to: date))
precondition(matureMonth.unlocked && matureMonth.isMature)

let crossDawn = calendar.date(bySettingHour: 3, minute: 30, second: 0, of: date)!
let dawnEntry = rule.entry(start: crossDawn, minutes: 60, cutoff: 240)!
precondition(dawnEntry.restore)
near(dawnEntry.rate, 3.0)
var rhythmBook = Book()
rhythmBook.rules = [rule]
rhythmBook.record([dawnEntry])
let rhythmResult = rhythmBook.dayRhythm(for: date)
precondition(rhythmResult.parts.contains { $0.kind == .nightDrain } && rhythmResult.parts.contains { $0.kind == .restore })

var sleepBook = Book()
for d in 1...3 {
    let pastDay = calendar.date(byAdding: .day, value: -d, to: date)!
    let wake = calendar.date(bySettingHour: 7, minute: 0, second: 0, of: pastDay)!
    var nightEntry = Entry(.sleep, ending: wake)
    nightEntry.minutes = 420
    nightEntry.start = wake.addingTimeInterval(-420 * 60)
    nightEntry.wake = wake
    sleepBook.record([nightEntry])
}
precondition(sleepBook.usualSleepDifference(day: date, minutes: 450) == 30)
precondition(night?.tier == 1)
let longSleep = sleepCandidates([DateInterval(start: noon.addingTimeInterval(-450 * 60), duration: 450 * 60)], day: date, cutoff: 240).first
precondition(longSleep?.tier == 3)

let dailyInsight = Insight(.day, through: date, grouped: [date: [work]])
precondition(!dailyInsight.headline.isEmpty && !dailyInsight.overview.isEmpty && !dailyInsight.actionItems.isEmpty && !dailyInsight.watchpoint.isEmpty)
var sharpPersona = Persona()
sharpPersona.character = "毒舌吐槽"
var gentlePersona = Persona()
precondition(dailyInsight.offlineRoleComment(for: sharpPersona) != dailyInsight.offlineRoleComment(for: gentlePersona))
let blockPersona = Persona.parse("你是我的伙伴「小星」\n【性格】毒舌吐槽\n【离线语料】慢一点|多喝水")
precondition(blockPersona["name"] == "小星" && blockPersona["character"] == "毒舌吐槽" && blockPersona["lines"] == "慢一点\n多喝水")
let cleanedReport = AIText.cleanReportText("**低电量**是长期规律", mature: false)
precondition(!cleanedReport.contains("**") && cleanedReport.contains("精力偏低") && !cleanedReport.contains("长期规律"))

var demoBook = Book()
demoBook.seedDemo(today: date)
precondition(demoBook.entries.count == 22 && demoBook.valid)
print("Full Android design and feature parity checks passed")
