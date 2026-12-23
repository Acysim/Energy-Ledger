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
    @Environment(\.dismiss) var dismiss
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
                Menu("选择服务预设") {
                    ForEach(Provider.list, id: \.name) { p in
                        Button(p.name) { base = p.base; model = p.model }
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
            Text("密钥按地址保存在本机钥匙串，不随备份导出。仅主动点击 AI 功能时发送对应输入；点评包含人设、记忆和当日活动摘要。")
            Text(status).foregroundStyle(.secondary)
            Button("保存") {
                do {
                    _ = try AI(base: base, model: model, secret: secret, fast: fast).endpoint("models")
                    try Credentials.save(secret.trimmingCharacters(in: .whitespacesAndNewlines), base: base)
                    UserDefaults.standard.set(base, forKey: "ai.url")
                    UserDefaults.standard.set(model, forKey: "ai.model")
                    UserDefaults.standard.set(!fast, forKey: "ai.thinking")
                    dismiss()
                } catch { status = error.localizedDescription }
            }.disabled(model.isEmpty && !secret.isEmpty)
        }.ledgerSurface().navigationTitle("AI 服务")
    }
}

struct PersonaView: View {
    @EnvironmentObject var ledger: Ledger
    @Environment(\.dismiss) var dismiss
    @State var person: Persona
    @State private var photo: PhotosPickerItem?
    @State private var status = ""
    @State private var busy = false
    var body: some View {
        Form {
            Section("头像与称呼") {
            Toggle("首页显示提醒酱", isOn: $person.enabled)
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
                Button("发送原始设定给 AI 并解析") {
                    busy = true
                    Task {
                        defer { busy = false }
                        do {
                            let result = try await AI.current.chat("将设定拆成 JSON 对象，仅输出字符串字段 name,role,character,style,call,memory,rules,lines。lines 用换行分隔，缺失字段省略。", input: person.raw)
                            guard let a = result.firstIndex(of: "{"), let b = result.lastIndex(of: "}"), a < b else {
                                throw ServiceError("解析失败，请手动编辑。")
                            }
                            let fields = try JSONDecoder().decode([String:String].self, from: Data(result[a...b].utf8))
                            person.name = fields["name"] ?? person.name
                            person.role = fields["role"] ?? person.role
                            person.character = fields["character"] ?? person.character
                            person.style = fields["style"] ?? person.style
                            person.call = fields["call"] ?? person.call
                            person.memory = fields["memory"] ?? person.memory
                            person.rules = fields["rules"] ?? person.rules
                            person.lines = fields["lines"] ?? person.lines
                            status = "请检查下方内容再保存。"
                        } catch { status = error.localizedDescription }
                    }
                }.disabled(busy || person.raw.isEmpty)
                if busy { ProgressView() }
                Text(status)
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
        .toolbar {
            Button("保存") { if ledger.update({ $0.persona = person }) { dismiss() } }
                .disabled(person.name.isEmpty || busy)
        }
    }
}

struct CompanionBubble: View {
    @EnvironmentObject var ledger: Ledger
    @State private var index = 0
    let report: Report
    var body: some View {
        let person = ledger.book.persona
        if person.enabled {
            let lines = person.lines.split(separator: "\n").map(String.init)
            let defaults = report.energy < 35 ? ["留点余量给自己，先歇一会儿吧。","下一件事可以晚点再开始。"] :
                ["今天想把精力花在哪件事上？","记得给休息也留个位置。"]
            let choices = lines.isEmpty ? defaults : lines
            HStack(alignment: .top, spacing: 9) {
                Group {
                    if let bytes = person.avatar, let image = UIImage(data: bytes) {
                        Image(uiImage: image).resizable()
                    } else { Image("Mascot").resizable() }
                }.scaledToFill().frame(width: 44, height: 44).clipShape(Circle())
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text(person.name).font(.caption.bold())
                        Spacer()
                        Button("换一句") { index += 1 }.buttonStyle(.borderless).font(.caption)
                    }
                    Text(person.call + choices[index % choices.count]).font(.subheadline)
                    if UserDefaults.standard.string(forKey: "ai.url") != nil {
                        AIComment(report: report, detailed: false).font(.caption)
                    }
                }
                .padding(.horizontal, 12).padding(.vertical, 9)
                .background(Palette.blue.opacity(0.10), in: UnevenRoundedRectangle(
                    topLeadingRadius: 4, bottomLeadingRadius: 14, bottomTrailingRadius: 14, topTrailingRadius: 14))
                .tint(Palette.blue)
            }
        }
    }
}

struct AIComment: View {
    @EnvironmentObject var ledger: Ledger
    let report: Report
    let detailed: Bool
    @State private var message = ""
    @State private var responseContext = ""
    @State private var busy = false
    private var summary: String {
        let lines = report.lines.filter { $0.entry.activity != .sleep }.map {
            "\($0.entry.title) \($0.entry.minutes)分钟 变化\(Int($0.delta))"
        }
        return "当前余量\(Int(report.energy))，消耗\(Int(report.drain))，恢复\(Int(report.recovery))。" + lines.joined(separator: "，")
    }
    var body: some View {
        let person = ledger.book.persona
        let context = (person.enabled ? person.prompt : "") + summary
        VStack(alignment: .leading) {
            Button(detailed ? "AI 四段点评" : "AI 换一句") {
                busy = true
                responseContext = context
                let task = detailed ? "按去向、问题、调整、可信度四段分析。不要编造记录。" : "只给一句简短状态提醒。"
                Task {
                    defer { busy = false }
                    do { message = try await AI.current.chat(task, input: context) }
                    catch { message = error.localizedDescription }
                }
            }.buttonStyle(.borderless).disabled(busy)
            if busy { ProgressView() }
            if !message.isEmpty && responseContext == context { Text(message).textSelection(.enabled) }
        }.onChange(of: context) { _, _ in message = "" }
    }
}
