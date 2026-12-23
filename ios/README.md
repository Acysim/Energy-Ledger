# 精力账本 · iPhone 版

独立 SwiftUI 客户端，最低 iOS 17，面向 iPhone 竖屏。Android 工程仍在仓库根目录。

## 运行

1. 在 Mac 上用 Xcode 16 或更新版本打开 `ios/EnergyLedger.xcodeproj`。
2. 选择 EnergyLedger 和 iOS 17 或更高版本的 iPhone 模拟器，按 ⌘R。无需安装第三方依赖。
3. 真机运行时，在 Signing & Capabilities 选择自己的 Team，按需替换默认 Bundle ID `com.acysim.energyledger`。

## 当前范围

- 12 个预设活动、三档体感、双属性切换、时间补录、备注、编辑、删除与单步撤销。
- 主睡眠手动录入醒来时间和时长。按当地时间凌晨 4 点换日，睡眠归入醒来所在的逻辑日。曲线横轴按流水顺序展示。
- 移植 Android 的睡眠上限、时长曲线、低精力放大和分方向费率学习。全局消耗系数固定为 1。复盘包括脑力、体力、情绪消耗、前三笔消耗和七日趋势。
- 本机 Application Support 下的 JSON 文件采用原子写入和文件保护。导出为明文，仅支持本版备份。恢复会替换现有数据，请先导出备份。

尚未接入 Android 的自动屏幕记账、自动睡眠推断、AI 补录和提醒酱、活动自定义、全局校准及跨平台备份。没有 APK 更新流程。

## 验证

在 macOS 的 `ios` 目录运行以下命令，或查看仓库的 iOS 工作流。

```sh
swiftc Ledger/Engine.swift Tests/main.swift -o /tmp/energy-ledger-tests
/tmp/energy-ledger-tests
xcodebuild -project EnergyLedger.xcodeproj -target EnergyLedger -sdk iphonesimulator -configuration Debug CODE_SIGNING_ALLOWED=NO build
```

手动验收时，可在空账本中按时间先后记入 7 小时普通主睡眠、60 分钟工作和 25 分钟午休。预期上限 98、消耗 18、恢复 17、剩余 97。再检查删除与撤销、重启后持久化以及导出恢复。
