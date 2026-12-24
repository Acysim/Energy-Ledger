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
    let presets: [String]
    static let list = [
        Provider(name: "DeepSeek", base: "https://api.deepseek.com", model: "deepseek-flash",
                 presets: ["deepseek-chat", "deepseek-flash", "deepseek-reasoner"]),
        Provider(name: "硅基流动", base: "https://api.siliconflow.cn/v1", model: "deepseek-ai/DeepSeek-V3",
                 presets: ["deepseek-ai/DeepSeek-V3", "Qwen/Qwen2.5-72B-Instruct", "Qwen/Qwen3-32B"]),
        Provider(name: "阿里云百炼", base: "https://dashscope.aliyuncs.com/compatible-mode/v1", model: "qwen3.7-plus",
                 presets: ["qwen3.7-plus", "qwen-plus", "qwen-turbo"]),
        Provider(name: "智谱", base: "https://open.bigmodel.cn/api/paas/v4", model: "glm-5",
                 presets: ["glm-5", "glm-4-plus", "glm-4-flash"]),
        Provider(name: "Kimi", base: "https://api.moonshot.cn/v1", model: "kimi-k3.1-pro",
                 presets: ["kimi-k3.1-pro", "moonshot-v1-8k", "moonshot-v1-32k"]),
        Provider(name: "自定义", base: "", model: "", presets: [])
    ]
}

struct CompanionAvatarThumb: View {
    let avatar: Data?
    var size: CGFloat = 44
    var body: some View {
        Group {
            if let bytes = avatar, let image = UIImage(data: bytes) {
                Image(uiImage: image).resizable()
            } else {
                Image("Mascot").resizable()
            }
        }.scaledToFill().frame(width: size, height: size).clipShape(Circle())
    }
}

struct AiErrorBanner: View {
    let message: String
    @State private var copied = false
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(message).font(.caption).foregroundStyle(.orange).textSelection(.enabled)
            Button(copied ? "已复制诊断信息" : "复制错误详情") {
                UIPasteboard.general.string = message
                copied = true
            }.font(.caption2).buttonStyle(.borderless)
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.orange.opacity(0.10), in: RoundedRectangle(cornerRadius: 10))
    }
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
        guard let url = AIText.normalizeBaseURL(base) else {
            throw ServiceError("请填写有效的 HTTPS API 根地址（或本地 localhost）。")
        }
        return url.appending(path: suffix)
    }

    private func serverErrorDetail(_ data: Data) -> String {
        if let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            if let err = object["error"] as? [String: Any], let msg = err["message"] as? String {
                return msg
            }
            if let msg = object["message"] as? String { return msg }
            if let detail = object["detail"] as? String { return detail }
        }
        if let raw = String(data: data, encoding: .utf8) {
            return raw.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return ""
    }

    private func httpMessage(_ status: Int, data: Data) -> String {
        let hint: String
        switch status {
        case 401: hint = "API 密钥无效或已过期"
        case 402: hint = "账户余额不足"
        case 403: hint = "没有访问权限"
        case 404: hint = "接口地址或模型不存在"
        case 429: hint = "请求过于频繁，请稍后重试"
        case 500...599: hint = "服务端暂时异常"
        default: hint = "请检查地址、模型或密钥"
        }
        let detail = AIText.redact(serverErrorDetail(data), secret: secret)
            .components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }.joined(separator: " ")
        let snippet = detail.isEmpty ? "" : "：\(String(detail.prefix(120)))"
        return "请求失败（HTTP \(status)，\(hint)）\(snippet)"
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
        guard (200..<300).contains(status) else { throw ServiceError(httpMessage(status, data: data)) }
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
            switch AIText.normalizeBaseURL(base)?.host {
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
    @State private var testing = false
    @State private var showModelPicker = false
    @State private var confirmingRemoveKey = false
    private var currentProvider: Provider {
        Provider.list.first { $0.name == selected } ?? Provider.list.last!
    }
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
                TextField("HTTPS 根地址（或本地 localhost）", text: $base).keyboardType(.URL)
                    .onChange(of: base) { _, value in
                        secret = Credentials.read(value.trimmingCharacters(in: .whitespacesAndNewlines))
                        models = []
                    }
                if let resolved = AIText.normalizeBaseURL(base) {
                    Text("POST \(resolved.appending(path: "chat/completions").absoluteString)")
                        .font(.caption2).foregroundStyle(.secondary).lineLimit(2)
                }
                SecureField("API Key", text: $secret)
                if !Credentials.read(base.trimmingCharacters(in: .whitespacesAndNewlines)).isEmpty {
                    Button("移除此服务商的密钥", role: .destructive) { confirmingRemoveKey = true }
                        .font(.caption)
                }
                TextField("模型 ID", text: $model)
                if !currentProvider.presets.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(currentProvider.presets, id: \.self) { item in
                                Button(item) { model = item }
                                    .font(.caption).buttonStyle(.bordered)
                                    .tint(model == item ? Palette.pink : .secondary)
                            }
                        }
                    }
                }
                Button(loading ? "正在获取…" : "获取模型列表") {
                    let ai = AI(base: base, model: model, secret: secret.trimmingCharacters(in: .whitespacesAndNewlines), fast: fast)
                    loading = true
                    Task {
                        defer { loading = false }
                        do {
                            let json = try await ai.request("models")
                            guard ai.base == base else { return }
                            let rawList = (json["data"] as? [[String: Any]]) ?? (json["models"] as? [[String: Any]]) ?? []
                            models = rawList.compactMap { ($0["id"] as? String) ?? ($0["name"] as? String) }.sorted()
                            status = "找到 \(models.count) 个模型"
                            if !models.isEmpty { showModelPicker = true }
                        } catch { status = AIText.redact(error.localizedDescription, secret: secret) }
                    }
                }.disabled(loading || testing)
                if !models.isEmpty {
                    Button("搜索并选择模型（共 \(models.count) 个）") { showModelPicker = true }
                }
                Button(testing ? "正在测试连接…" : "测试连接") {
                    let trimmedSecret = secret.trimmingCharacters(in: .whitespacesAndNewlines)
                    let trimmedModel = model.trimmingCharacters(in: .whitespacesAndNewlines)
                    let ai = AI(base: base, model: trimmedModel, secret: trimmedSecret, fast: fast)
                    testing = true
                    status = ""
                    Task {
                        defer { testing = false }
                        do {
                            let reply = try await ai.chat("只回复 OK。", input: "连接测试")
                            let clean = AIText.stripThinking(reply)
                            status = clean.isEmpty ? "连接成功，但未收到文本回复。" : "连接成功（\(trimmedModel)）"
                        } catch { status = AIText.redact(error.localizedDescription, secret: trimmedSecret) }
                    }
                }.disabled(loading || testing || model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || secret.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Toggle("优先关闭思考模式", isOn: $fast)
            }.textInputAutocapitalization(.never).autocorrectionDisabled()
            Text("密钥按地址保存在本机钥匙串，不随备份导出。默认手动请求。开启自动提醒时，会按精力区间发送人设、记忆和状态；切换配置后需重新开启。")
            if !status.isEmpty {
                if status.hasPrefix("请求失败") || status.hasPrefix("请填写") || status.contains("失败") {
                    AiErrorBanner(message: status)
                } else {
                    Text(status).foregroundStyle(.secondary).textSelection(.enabled)
                }
            }
            Button("保存") {
                do {
                    let cleanBase = base.trimmingCharacters(in: .whitespacesAndNewlines)
                    let cleanModel = model.trimmingCharacters(in: .whitespacesAndNewlines)
                    let cleanSecret = secret.trimmingCharacters(in: .whitespacesAndNewlines)
                    _ = try AI(base: cleanBase, model: cleanModel, secret: cleanSecret, fast: fast).endpoint("models")
                    try Credentials.save(cleanSecret, base: cleanBase)
                    let key = "ai.profile." + selected
                    UserDefaults.standard.set(selected, forKey: "ai.selected")
                    UserDefaults.standard.set(cleanBase, forKey: key + ".url")
                    UserDefaults.standard.set(cleanModel, forKey: key + ".model")
                    UserDefaults.standard.set(!fast, forKey: key + ".thinking")
                    UserDefaults.standard.set(cleanBase, forKey: "ai.url")
                    UserDefaults.standard.set(cleanModel, forKey: "ai.model")
                    UserDefaults.standard.set(!fast, forKey: "ai.thinking")
                    UserDefaults.standard.set(false, forKey: "warm.auto")
                    jobs.settingsChanged()
                    dismiss()
                } catch { status = AIText.redact(error.localizedDescription, secret: secret) }
            }.disabled(model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !secret.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }.ledgerSurface().navigationTitle("AI 服务")
        .sheet(isPresented: $showModelPicker) {
            ModelPickerSheet(models: models, selected: $model)
        }
        .confirmationDialog("移除该地址保存的 API 密钥？", isPresented: $confirmingRemoveKey, titleVisibility: .visible) {
            Button("移除密钥", role: .destructive) {
                let cleanBase = base.trimmingCharacters(in: .whitespacesAndNewlines)
                do {
                    try Credentials.save("", base: cleanBase)
                    secret = ""
                    UserDefaults.standard.set(false, forKey: "warm.auto")
                    status = "已移除该服务商的本机密钥。"
                } catch { status = error.localizedDescription }
            }
        }
    }
}

private struct ModelPickerSheet: View {
    @Environment(\.dismiss) private var dismiss
    let models: [String]
    @Binding var selected: String
    @State private var query = ""
    var body: some View {
        let filtered = models.filter { query.isEmpty || $0.localizedCaseInsensitiveContains(query) }
        NavigationStack {
            List(filtered, id: \.self) { id in
                Button {
                    selected = id
                    dismiss()
                } label: {
                    HStack {
                        Text(id).foregroundStyle(.primary)
                        Spacer()
                        if id == selected { Image(systemName: "checkmark").foregroundStyle(Palette.pink) }
                    }
                }
            }
            .searchable(text: $query, prompt: "搜索模型 ID")
            .navigationTitle("选择模型")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } }
            }
        }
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
    @State private var croppingImage: UIImage?
    @State private var status = ""
    private var busy: Bool { jobs.running.contains("人设解析") }
    private var validationError: String? {
        let name = person.name.trimmingCharacters(in: .whitespacesAndNewlines)
        if name.isEmpty || name.count > 40 { return "名字需为 1–40 字。" }
        if person.role.count > 1500 || person.character.count > 1500 || person.style.count > 1500 || person.memory.count > 1500 {
            return "身份、性格、语气和记忆每项不超过 1500 字。"
        }
        if person.rules.count > 4000 { return "触发规则不超过 4000 字。" }
        return nil
    }
    var body: some View {
        Form {
            Section("头像与称呼") {
            Toggle("首页显示提醒酱", isOn: $person.enabled)
            Toggle("离线语料每 30 秒轮换", isOn: $rotate)
            Toggle("按精力区间自动请求 AI 提醒", isOn: $automatic)
                .disabled(!person.enabled || AI.current.secret.isEmpty)
            Text("自动请求默认关闭。打开后，查看当天首页时会把已保存的人设、记忆和精力区间发送至所选服务，可能产生费用。上述轮换和网络开关即时生效。").font(.caption)
            HStack(spacing: 12) {
                CompanionAvatarThumb(avatar: person.avatar, size: 60)
                VStack(alignment: .leading, spacing: 6) {
                    PhotosPicker(selection: $photo, matching: .images) { Label("选择并裁剪头像", systemImage: "photo") }
                    if person.avatar != nil {
                        Button("恢复默认头像") { person.avatar = nil }.font(.caption)
                    }
                }
            }
            .onChange(of: photo) { _, item in
                Task {
                    if let data = try? await item?.loadTransferable(type: Data.self),
                       let image = UIImage(data: data) {
                        croppingImage = image
                    }
                    photo = nil
                }
            }
            TextField("名字（1–40 字）", text: $person.name)
            TextField("如何称呼你", text: $person.call)
            if let validationError {
                Text(validationError).font(.caption).foregroundStyle(.red)
            }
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
                            guard let fields = AIText.parsePersonaJSON(result) else {
                                throw ServiceError("AI 格式有误，可使用本地解析。")
                            }
                            return { $0.personaFields = fields }
                        }
                    }.disabled(person.raw.isEmpty)
                    if let error = jobs.state.interrupted["人设解析"] { AiErrorBanner(message: error) }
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
                TextField("身份（≤1500 字）", text: $person.role, axis: .vertical)
                TextField("性格（≤1500 字）", text: $person.character, axis: .vertical)
                TextField("语气（≤1500 字）", text: $person.style, axis: .vertical)
                TextField("长期记忆（≤1500 字）", text: $person.memory, axis: .vertical)
                TextField("触发规则（≤4000 字）", text: $person.rules, axis: .vertical)
                TextField("离线语料，每行一句（支持 | 分隔）", text: $person.lines, axis: .vertical)
            }
        }.ledgerSurface().navigationTitle("提醒酱")
        .onAppear {
            if !jobs.state.personaSource.isEmpty { person.raw = jobs.state.personaSource }
        }
        .sheet(isPresented: Binding(get: { croppingImage != nil }, set: { if !$0 { croppingImage = nil } })) {
            if let image = croppingImage {
                AvatarCropperSheet(image: image) { cropped in
                    person.avatar = cropped
                    croppingImage = nil
                }
            }
        }
        .toolbar {
            Button("保存") {
                if ledger.update({ $0.persona = person }) {
                    jobs.edit { $0.personaSource = ""; $0.personaFields = [:]; $0.interrupted["人设解析"] = nil }
                    dismiss()
                }
            }
                .disabled(validationError != nil || busy)
        }
    }
}

private struct AvatarCropperSheet: View {
    @Environment(\.dismiss) private var dismiss
    let image: UIImage
    let onConfirm: (Data) -> Void
    @State private var scale: CGFloat = 1.0
    @State private var offset: CGSize = .zero
    @State private var dragStart: CGSize = .zero
    private let frameSize: CGFloat = 260

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                Text("拖动调整位置，滑块缩放（1x–3x）").font(.footnote).foregroundStyle(.secondary)
                ZStack {
                    Image(uiImage: image)
                        .resizable()
                        .scaledToFill()
                        .frame(width: frameSize, height: frameSize)
                        .scaleEffect(scale)
                        .offset(offset)
                        .frame(width: frameSize, height: frameSize)
                        .clipShape(Circle())
                        .overlay(Circle().stroke(Palette.pink, lineWidth: 2))
                        .contentShape(Circle())
                        .gesture(
                            DragGesture()
                                .onChanged { value in
                                    offset = CGSize(width: dragStart.width + value.translation.width,
                                                    height: dragStart.height + value.translation.height)
                                }
                                .onEnded { _ in dragStart = offset }
                        )
                }
                VStack(spacing: 6) {
                    HStack {
                        Text("缩放").font(.caption)
                        Spacer()
                        Text(String(format: "%.1fx", scale)).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    }
                    Slider(value: $scale, in: 1.0...3.0, step: 0.05)
                }.padding(.horizontal, 24)
                Button("重置位置") { scale = 1.0; offset = .zero; dragStart = .zero }.buttonStyle(.bordered)
                Spacer()
            }
            .padding(.top, 20)
            .ledgerSurface()
            .navigationTitle("裁剪头像")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("使用头像") {
                        if let data = renderCropped() { onConfirm(data) }
                    }
                }
            }
        }
    }

    private func renderCropped() -> Data? {
        let output: CGFloat = 512
        let ratio = output / frameSize
        let baseScale = max(frameSize / max(1, image.size.width), frameSize / max(1, image.size.height))
        let drawW = image.size.width * baseScale * scale * ratio
        let drawH = image.size.height * baseScale * scale * ratio
        let drawX = (output - drawW) / 2 + offset.width * ratio
        let drawY = (output - drawH) / 2 + offset.height * ratio
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: output, height: output))
        let rendered = renderer.image { _ in
            image.draw(in: CGRect(x: drawX, y: drawY, width: drawW, height: drawH))
        }
        return rendered.jpegData(compressionQuality: 0.88)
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
    var onOpenReview: (() -> Void)? = nil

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
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                    .onTapGesture { onOpenReview?() }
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
        var totals: [String: Int] = [:]
        for line in report.lines where line.entry.activity != .sleep {
            totals[line.entry.title, default: 0] += line.entry.minutes
        }
        let sortedTotals = totals.sorted { lhs, rhs in
            lhs.value == rhs.value ? lhs.key < rhs.key : lhs.value > rhs.value
        }
        let topActivities = sortedTotals.prefix(3).map { "\($0.key)\($0.value)分钟" }.joined(separator: "、")
        let activityContext = topActivities.isEmpty ? "" : "今日主要活动：\(topActivities)。"
        jobs.generate(key, title: "提醒酱", model: ai.model) {
            let result = try await ai.chat("依据角色卡和精力区间写一句自然的中文提醒，不虚构具体活动和数值，不要使用电量或充电比喻。",
                                           input: person.prompt + "当前状态：" + band.rawValue + "。" + activityContext)
            let clean = AIText.energyLanguage(AIText.stripThinking(result))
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
