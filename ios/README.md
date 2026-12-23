# 精力账本 · iPhone 版

独立 SwiftUI 客户端，最低 iOS 17，面向 iPhone 竖屏。Android 工程仍在仓库根目录。

## 运行

1. 在 Mac 上用 Xcode 26打开 `ios/EnergyLedger.xcodeproj`。
2. 选择 EnergyLedger 和 iOS 17 或更高版本的 iPhone 模拟器，按 ⌘R。无需安装第三方依赖。
3. 真机运行时，在 Signing & Capabilities 选择自己的 Team，按需替换默认 Bundle ID `com.acysim.energyledger`。

## 0.3.0 使用指南

[Android 与 iOS 功能对照及真机验收项](PARITY.md)

首页使用 Android 版的日期、提醒酱、余额、六格速记、精力曲线和流水布局。在「管理」中排序和置顶，点击卡片后选体感即可记入。点击时间打开完整编辑，点击分钟数可直接输入。默认兼容 iOS 17，使用 Xcode 26 构建后，iOS 26 上的导航、操作胶囊和主按钮采用原生液态玻璃。


GitHub Actions 在 `ios` 分支的工程或工作流更新后运行引擎测试、模拟器编译和真机 Release 构建。下载 [iOS 工作流](https://github.com/Acysim/Energy-Ledger/actions/workflows/ios.yml) 的 EnergyLedger-unsigned 产物，解开外层 ZIP 后自行签名。升级前先导出备份。

- **账本**支持 12 个预设和自定义活动、体感速记、精确时长、编辑、左滑删除、撤销、24 小时节奏和屏幕时间汇总。在「我的」中可以改名、调整顺序、归档、配置权重、查看或重置费率学习。换日时间可在 00:00 到 08:00 之间调整，仅影响新流水。
- **补录**可输入“上午学两小时数学很累，午睡半小时”。离线按标点分段和关键词匹配，不识别的片段可能被跳过。日期和时长需核对，点击条目可修改，确认后整批写入。AI 补录仅在主动点击时发送文本和活动名。
- **复盘**提供当日四段分析、体感校准、三维消耗、7 天和 30 天统计。偏高或偏低会从次日起将消耗系数加减 0.03，同日重选会替换之前的反馈。
- **提醒酱**支持头像、称呼、性格、语气、记忆、触发规则、离线语料和 AI 解析。可在「我的」配置 DeepSeek、硅基流动、百炼、智谱、Kimi 或自定义 HTTPS 服务。建议通过获取模型列表选择可用模型。API 密钥按地址保存在钥匙串，备份不含密钥。主动请求点评会发送精力汇总、非睡眠活动名称和时长，启用角色时还会发送人设和记忆。无密钥时可用本地复盘和离线补录。

### 睡眠和屏幕记录

1. 在「我的 → 屏幕记账与睡眠采集」读取 Apple 健康睡眠。需要签名配置支持 HealthKit 并包含 `com.apple.developer.healthkit` 权限。健康数据来自用户授权的已睡着样本。重叠样本按并集计算，间隔不超过 15 分钟的片段合并且不计空档，取醒来所在逻辑日最长且至少 90 分钟的一段。可打开前台检查，在首页确认后记入。没有睡眠数据或权限时请手动记录。
2. 先配置 App 规则，再在「快捷指令 → 自动化 → App」选择目标 App 并分别建立打开、关闭两条自动化，设为立即运行。两条都选「精力账本 · 记录 App 使用」，填相同的规则名和各自的事件。关掉目标 App 时按时长门槛记账。不需要屏幕时间报告扩展，也不会自动读取已安装应用。漏触发、锁屏时账本受保护或自动化未运行可能导致缺记，可手工补记。
3. 这些机制与 Android 全局使用事件、息屏推断不同。没有自动午睡推断、全局使用事件回填、系统后台常驻任务或 APK 更新。iOS 更新入口指向构建页面，仍需自行签名。

### 数据迁移

本地 Application Support 账本使用原子写入与文件保护。可读取 iOS 0.1.0 的数组格式，导出使用新版 JSON，包含人设、头像、活动、校准、使用规则和流水。导出文件为明文，请妥善保管。导入前建议保留原始备份，确认恢复会替换整个账本。

支持单向导入 Android schema 3–5 的 JSON，读取有效流水、活动、可用人设、App 规则、换日时间和全局系数。历史数据按设备本地时区、导入的换日时间和当前全局系数重算，分数可能有差异。不迁移 Android 的已删除记录、AI 报告和任务、学习事件、头像、凭据、系统授权。iOS 导出文件不能直接恢复到 Android。

## 验证

在 macOS 的 `ios` 目录运行以下命令，或查看仓库的 iOS 工作流。

```sh
swiftc Ledger/Engine.swift Ledger/Book.swift Tests/main.swift -o /tmp/energy-ledger-tests
/tmp/energy-ledger-tests
xcodebuild -project EnergyLedger.xcodeproj -target EnergyLedger -sdk iphonesimulator -configuration Debug CODE_SIGNING_ALLOWED=NO build
```

手动验收时，可在空账本中按时间先后记入 7 小时普通主睡眠、60 分钟工作和 25 分钟午休。预期上限 98、消耗 18、恢复 17、剩余 97。再检查删除与撤销、重启后持久化以及导出恢复。
