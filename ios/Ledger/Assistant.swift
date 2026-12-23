import SwiftUI
import PhotosUI
import Security

struct ServiceError: LocalizedError {
    let reason: String
    init(_ reason: String) { self.reason = reason }
    var errorDescription: String? { reason }
}

struct Provider {
    let name: String
    let base: String
    let model: String
    static let list = [
        Provider(name: "DeepSeek", base: "https://api.deepseek.com", model: "deepseek-flash"),
        Provider(name: "硅基流动", base: "https://api.siliconflow.cn/v1", model: "deepseek-ai/DeepSeek-V3"),
        Provider(name: "阿里云百炼", base: "https://dashscope.aliyuncs.com/compatible-mode/v1", model: "qwen3.7-plus"),
        Provider(name: "智谱", base: "https://open.bigmodel.cn/api/paas/v4", model: "glm-5"),
        Provider(name: "Kimi", base: "https://api.moonshot.cn/v1", model: "kimi-k3.1-pro"),
        Provider(name: "自定义", base: "", model: "")
    ]
}

enum Credentials {
    static func query(_ base: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: "EnergyLedger.AI",
         kSecAttrAccount as String: base]
    }
    static func read(_ base: String) -> String {
        var request = query(base)
        request[kSecReturnData as String] = true
        var result: CFTypeRef?
        guard SecItemCopyMatching(request as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { return "" }
        return String(decoding: data, as: UTF8.self)
    }
    static func save(_ secret: String, base: String) throws {
        let q = query(base)
        var status: OSStatus
        if secret.isEmpty {
            status = SecItemDelete(q as CFDictionary)
            if status == errSecItemNotFound { return }
        } else {
            let values: [String: Any] = [kSecValueData as String: Data(secret.utf8),
                                       kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
            status = SecItemUpdate(q as CFDictionary, values as CFDictionary)
            if status == errSecItemNotFound {
                status = SecItemAdd(q.merging(values) { _, new in new } as CFDictionary, nil)
            }
        }
        guard status == errSecSuccess else { throw ServiceError("钥匙串写入失败（\(status)），请检查签名。") }
    }
}

private final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}

struct AI {
    let base: String
    let model: String
    let secret: String
    let fast: Bool
    static var current: AI {
        let defaults = UserDefaults.standard
        let base = defaults.string(forKey: "ai.url") ?? Provider.list[0].base
        return AI(base: base, model: defaults.string(forKey: "ai.model") ?? Provider.list[0].model,
                  secret: Credentials.read(base), fast: !defaults.bool(forKey: "ai.thinking"))
    }

    func endpoint(_ suffix: String) throws -> URL {
        guard let url = URL(string: base), url.scheme == "https", url.host != nil,
              url.user == nil, url.password == nil, url.query == nil, url.fragment == nil else {
            throw ServiceError("请填写 HTTPS API 根地址。")
        }
        return url.appending(path: suffix)
    }

    func request(_ path: String, body: [String: Any]? = nil) async throws -> [String: Any] {
        guard !secret.isEmpty else { throw ServiceError("请先在「我的」配置 API 密钥。") }
        var request = URLRequest(url: try endpoint(path), timeoutInterval: 60)
        request.setValue("Bearer " + secret, forHTTPHeaderField: "Authorization")
        if let body {
            request.httpMethod = "POST"
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        let session = URLSession(configuration: .ephemeral, delegate: NoRedirect(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (data, response) = try await session.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else { throw ServiceError("请求失败（HTTP \(status)），请检查地址、模型或密钥。") }
        guard let object = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw ServiceError("API 返回格式不匹配。")
        }
        return object
    }

    func chat(_ instruction: String, input: String) async throws -> String {
        var body: [String: Any] = ["model": model, "messages": [
            ["role": "system", "content": instruction], ["role": "user", "content": input]
        ]]
        if fast {
            switch URL(string: base)?.host {
            case "api.deepseek.com", "open.bigmodel.cn", "api.moonshot.cn": body["thinking"] = ["type":"disabled"]
            case "dashscope.aliyuncs.com", "api.siliconflow.cn": body["enable_thinking"] = false
            default: break
            }
        }
        let json: [String: Any]
        do {
            json = try await request("chat/completions", body: body)
        } catch let error as ServiceError where (error.reason.contains("HTTP 400") || error.reason.contains("HTTP 422")) &&
            (body["thinking"] != nil || body["enable_thinking"] != nil) {
            body.removeValue(forKey: "thinking")
            body.removeValue(forKey: "enable_thinking")
            json = try await request("chat/completions", body: body)
        }
        guard let choices = json["choices"] as? [[String: Any]], let message = choices.first?["message"] as? [String: Any],
              let content = message["content"] as? String, !content.isEmpty else { throw ServiceError("未收到有效回复。") }
        return content
    }
}

struct AISettings: View {
    @EnvironmentObject private var jobs: AIJobs
    @Environment(\.dismiss) var dismiss
    @State private var selected = UserDefaults.standard.string(forKey: "ai.selected")
        ?? Provider.list.first(where: { $0.base == AI.current.base })?.name ?? "自定义"
    @State private var base = AI.current.base
    @State private var model = AI.current.model
    @State private var secret = AI.current.secret
    @State private var fast = AI.current.fast
    @State private var status = ""
    @State private var models: [String] = []
    @State private var loading = false
    var body: some View {
        Form {
            Section("OpenAI 兼容服务") {
                Menu("当前服务 · " + selected) {
                    ForEach(Provider.list, id: \.name) { p in
                        Button(p.name) {
                            selected = p.name
                            let key = "ai.profile." + p.name
                            base = UserDefaults.standard.string(forKey: key + ".url") ?? p.base
                            model = UserDefaults.standard.string(forKey: key + ".model") ?? p.model
                            fast = !UserDefaults.standard.bool(forKey: key + ".thinking")
                            secret = Credentials.read(base)
                            status = ""
                            models = []
                        }
                    }
                }
                TextField("HTTPS 根地址", text: $base).keyboardType(.URL)
                    .onChange(of: base) { _, value in secret = Credentials.read(value); models = [] }
                SecureField("API Key，留空保存可删除", text: $secret)
                TextField("模型 ID", text: $model)
                Button(loading ? "正在获取…" : "获取模型列表") {
                    let ai = AI(base: base, model: model, secret: secret, fast: fast)
                    loading = true
                    Task {
                        defer { loading = false }
                        do {
                            let json = try await ai.request("models")
                            guard ai.base == base else { return }
                            models = (json["data"] as? [[String: Any]])?.compactMap { $0["id"] as? String }.sorted() ?? []
                            status = "找到 \(models.count) 个模型"
                        } catch { status = error.localizedDescription }
                    }
                }.disabled(loading)
                if !models.isEmpty {
                    Menu("选择模型") { ForEach(models, id: \.self) { id in Button(id) { model = id } } }
                }
                Toggle("优先关闭思考模式", isOn: $fast)
            }.textInputAutocapitalization(.never).autocorrectionDisabled()
            Text("密钥按地址保存在本机钥匙串，不随备份导出。默认手动请求。开启自动提醒时，会按精力区间发送人设、记忆和状态；切换配置后需重新开启。")
            Text(status).foregroundStyle(.secondary)
            Button("保存") {
                do {
                    _ = try AI(base: base, model: model, secret: secret, fast: fast).endpoint("models")
                    try Credentials.save(secret.trimmingCharacters(in: .whitespacesAndNewlines), base: base)
                    let key = "ai.profile." + selected
                    UserDefaults.standard.set(selected, forKey: "ai.selected")
                    UserDefaults.standard.set(base, forKey: key + ".url")
                    UserDefaults.standard.set(model, forKey: key + ".model")
                    UserDefaults.standard.set(!fast, forKey: key + ".thinking")
                    UserDefaults.standard.set(base, forKey: "ai.url")
                    UserDefaults.standard.set(model, forKey: "ai.model")
                    UserDefaults.standard.set(!fast, forKey: "ai.thinking")
                    UserDefaults.standard.set(false, forKey: "warm.auto")
                    jobs.settingsChanged()
                    dismiss()
                } catch { status = error.localizedDescription }
            }.disabled(model.isEmpty && !secret.isEmpty)
        }.ledgerSurface().navigationTitle("AI 服务")
    }
}

struct PersonaView: View {
    @EnvironmentObject private var jobs: AIJobs
    @AppStorage("warm.auto") private var automatic = false
    @AppStorage("warm.rotate") private var rotate = true
    @EnvironmentObject var ledger: Ledger
    @Environment(\.dismiss) var dismiss
    @State var person: Persona
    @State private var photo: PhotosPickerItem?
    @State private var status = ""
    private var busy: Bool { jobs.running.contains("人设解析") }
    var body: some View {
        Form {
            Section("头像与称呼") {
            Toggle("首页显示提醒酱", isOn: $person.enabled)
            Toggle("离线语料每 30 秒轮换", isOn: $rotate)
            Toggle("按精力区间自动请求 AI 提醒", isOn: $automatic)
                .disabled(!person.enabled || AI.current.secret.isEmpty)
            Text("自动请求默认关闭。打开后，查看当天首页时会把已保存的人设、记忆和精力区间发送至所选服务，可能产生费用。上述轮换和网络开关即时生效。").font(.caption)
            PhotosPicker(selection: $photo, matching: .images) { Label("选择头像", systemImage: "photo") }
                .onChange(of: photo) { _, item in
                    Task {
                        if let data = try? await item?.loadTransferable(type: Data.self), let image = UIImage(data: data),
                           let small = await image.byPreparingThumbnail(ofSize: CGSize(width: 360, height: 360)) {
                            person.avatar = small.jpegData(compressionQuality: 0.85)
                        }
                    }
                }
            if let bytes = person.avatar, let image = UIImage(data: bytes) {
                HStack {
                    Image(uiImage: image).resizable().scaledToFill().frame(width: 60, height: 60).clipShape(Circle())
                    Button("移除头像") { person.avatar = nil }
                }
            }
            TextField("名字", text: $person.name)
            TextField("如何称呼你", text: $person.call)
            }
            Section("粘贴人设") {
                TextField("原始设定", text: $person.raw, axis: .vertical)
                    .disabled(busy).onChange(of: person.raw) { _, raw in
                        if raw != jobs.state.personaSource { jobs.input(raw, persona: true) }
                    }
                Button("本地解析") {
                    person.merge(Persona.parse(person.raw))
                    status = "已离线解析，请核对下方字段。"
                }.disabled(person.raw.isEmpty || busy)
                if busy {
                    ProgressView("正在解析，可以离开本页")
                    Button("取消解析") { jobs.cancel("人设解析") }
                } else {
                    Button("发送原始设定给 AI 并解析") {
                        let raw = person.raw
                        let ai = AI.current
                        jobs.edit { $0.personaSource = raw; $0.personaFields = [:] }
                        jobs.start("人设解析", title: "人设解析") {
                            let result = try await ai.chat("将设定拆成 JSON 对象，仅输出字符串字段 name,role,character,style,call,memory,rules,lines。lines 用换行分隔，缺失字段省略。", input: raw)
                            guard let a = result.firstIndex(of: "{"), let b = result.lastIndex(of: "}"), a < b,
                                  let fields = try? JSONDecoder().decode([String:String].self, from: Data(result[a...b].utf8)),
                                  !fields.isEmpty else { throw ServiceError("AI 格式有误，可使用本地解析。") }
                            return { $0.personaFields = fields }
                        }
                    }.disabled(person.raw.isEmpty)
                    if let error = jobs.state.interrupted["人设解析"] { Text(error).foregroundStyle(.orange) }
                    if !jobs.state.personaFields.isEmpty && jobs.state.personaSource == person.raw {
                        Button("应用 AI 解析结果") {
                            person.merge(jobs.state.personaFields)
                            status = "已填入，保存前请核对。"
                        }
                    }
                }
                if !status.isEmpty { Text(status) }
            }
            Section("人设与记忆") {
                TextField("身份", text: $person.role, axis: .vertical)
                TextField("性格", text: $person.character, axis: .vertical)
                TextField("语气", text: $person.style, axis: .vertical)
                TextField("长期记忆", text: $person.memory, axis: .vertical)
                TextField("触发规则", text: $person.rules, axis: .vertical)
                TextField("离线语料，每行一句", text: $person.lines, axis: .vertical)
            }
        }.ledgerSurface().navigationTitle("提醒酱")
        .onAppear {
            if !jobs.state.personaSource.isEmpty { person.raw = jobs.state.personaSource }
        }
        .toolbar {
            Button("保存") {
                if ledger.update({ $0.persona = person }) {
                    jobs.edit { $0.personaSource = ""; $0.personaFields = [:]; $0.interrupted["人设解析"] = nil }
                    dismiss()
                }
            }
                .disabled(person.name.isEmpty || busy)
        }
    }
}


struct CompanionBubble: View {
    @EnvironmentObject private var ledger: Ledger
    @EnvironmentObject private var jobs: AIJobs
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @AppStorage("warm.auto") private var automatic = false
    @AppStorage("warm.rotate") private var rotate = true
    @State private var index = 0
    @State private var local = false
    let report: Report
    let day: Date

    var body: some View {
        let person = ledger.book.persona
        let band = EnergyBand(report.energy / report.cap)
        let choices = band.messages(person)
        let key = "提醒酱 · \(Book.key(day)) · \(band.rawValue)|" + cacheKey([person.prompt, jobs.revision])
        let message = jobs.state.results[key]?.text
        let busy = jobs.running.contains(key)
        let auto = automatic && day == ledger.book.day(.now) && phase == .active
        HStack(alignment: .top, spacing: 9) {
            Group {
                if let bytes = person.avatar, let image = UIImage(data: bytes) {
                    Image(uiImage: image).resizable()
                } else { Image("Mascot").resizable() }
            }.scaledToFill().frame(width: 44, height: 44).clipShape(Circle())
            VStack(alignment: .leading, spacing: 5) {
                HStack {
                    Text(person.name).font(.caption.bold())
                    Spacer()
                    Button("换一句") { index += 1; local = true }.buttonStyle(.borderless).font(.caption)
                }
                Text(!local ? message ?? choices[index % choices.count] : choices[index % choices.count]).font(.subheadline)
                if busy {
                    HStack {
                        ProgressView().controlSize(.small)
                        Button("取消生成") { jobs.cancel(key) }.buttonStyle(.borderless)
                    }.font(.caption)
                } else if UserDefaults.standard.string(forKey: "ai.url") != nil {
                    HStack {
                        Button("AI 换一句") { local = false; generate(key, person, band) }.buttonStyle(.borderless)
                        if local && message != nil { Button("查看缓存") { local = false }.buttonStyle(.borderless) }
                    }.font(.caption)
                    if let error = jobs.state.interrupted[key] { Text(error).font(.caption).foregroundStyle(.secondary) }
                }
            }.padding(.horizontal, 12).padding(.vertical, 9)
                .background(Palette.blue.opacity(0.10), in: UnevenRoundedRectangle(
                    topLeadingRadius: 4, bottomLeadingRadius: 14, bottomTrailingRadius: 14, topTrailingRadius: 14))
                .tint(Palette.blue)
        }
        .onChange(of: key) { _, _ in local = false; index = 0 }
        .task(id: "\(key)-\(auto)") {
            if auto && message == nil && jobs.state.interrupted[key] == nil && !AI.current.secret.isEmpty {
                generate(key, person, band)
            }
        }
        .task(id: "\(rotate)-\(phase == .active)-\(reduceMotion)") {
            guard rotate && phase == .active && !reduceMotion else { return }
            while !Task.isCancelled {
                do { try await Task.sleep(for: .seconds(30)) } catch { return }
                index += 1
            }
        }
    }

    private func generate(_ key: String, _ person: Persona, _ band: EnergyBand) {
        let ai = AI.current
        jobs.generate(key, title: "提醒酱", model: ai.model) {
            let result = try await ai.chat("依据角色卡和精力区间写一句自然的中文提醒，不虚构具体活动和数值。",
                                           input: person.prompt + "当前状态：" + band.rawValue)
            let clean = result.trimmingCharacters(in: .whitespacesAndNewlines)
            guard (1...240).contains(clean.count) else { throw ServiceError("回复为空或过长，可换一句。") }
            return clean
        }
    }
}

struct JobMonitor: View {
    @EnvironmentObject private var jobs: AIJobs
    var body: some View {
        List {
            Section("运行中") {
                if jobs.running.isEmpty { Text("暂无任务").foregroundStyle(.secondary) }
                ForEach(jobs.running.sorted(), id: \.self) { key in
                    HStack {
                        ProgressView()
                        Text(title(key))
                        Spacer()
                        Button("取消") { jobs.cancel(key) }
                    }
                }
            }
            let failed = jobs.state.interrupted.keys.filter { !jobs.running.contains($0) }.sorted()
            if !failed.isEmpty {
                Section("已中断 · 回原页面重试") {
                    ForEach(failed, id: \.self) { key in
                        VStack(alignment: .leading) {
                            Text(title(key))
                            Text(jobs.state.interrupted[key] ?? "").font(.caption).foregroundStyle(.secondary)
                        }
                    }.onDelete { offsets in
                        jobs.edit { state in for i in offsets { state.interrupted[failed[i]] = nil } }
                    }
                }
            }
            Section("本机结果 · 最多保留 90 条") {
                ForEach(jobs.state.results.keys.sorted {
                    (jobs.state.results[$0]?.date ?? .distantPast) > (jobs.state.results[$1]?.date ?? .distantPast)
                }, id: \.self) { key in
                    if let result = jobs.state.results[key] {
                        DisclosureGroup(title(key)) {
                            Text(result.date.formatted() + " · " + result.model).font(.caption)
                            Text(result.text).textSelection(.enabled)
                        }
                    }
                }
                Button("清除已缓存的点评与提醒", role: .destructive) { jobs.edit { $0.results = [:] } }
            }
            Text("切换页面后任务继续。进入后台时系统可能暂停任务；重启后可查看待确认补录和中断提示。不会自动重发中断的请求。").font(.footnote)
        }.ledgerSurface().navigationTitle("AI 任务")
    }

    private func title(_ key: String) -> String { String(key.prefix { $0 != "|" }) }
}
