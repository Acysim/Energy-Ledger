# 精力账本 v2.3 改动与验证

本轮修改以下 48 个工程文件，另附本清单、[最终构建日志](v23-device-build.log)和[真机仪器测试日志](v23-instrumented.log)。[Debug APK](../app/build/outputs/apk/debug/app-debug.apk) 的版本号为 2.3，versionCode 为 5。

## 验证结论

- 运行 `./gradlew testDebugUnitTest assembleDebug`，18 个测试类、113 项 JVM 测试全部通过，失败、错误和跳过均为 0。Debug 构建成功。
- 本地模拟服务验证了简短探测成功后，取消页面收集，后台补录继续请求并收到 422。客户端仅移除不受支持的 `response_format` 后重试一次，地址、密钥和模型保持一致，最后得到可核对的活动。其他测试覆盖 400、DNS、连接与读取超时、JSON 片段脱敏、离线解析、缓存、时长和旧备份升级。
- 用户确认手机已连接后，在 M098FE（Android 17）恢复验证。首次安装前没有发现同包名应用。新装后在隔离测试中发现 v3 → v4 的人设初始化 SQL 为 9 列只提供了 8 个值。已显式列出所有列，按顺序绑定 9 个值，并新增 v3 直升后编辑人设、重新开库读取的回归测试。
- 运行 `./gradlew -PisolatedLedger connectedDebugAndroidTest`，27 项真机测试全部通过，失败、错误和跳过均为 0。覆盖 v2 → v3 → v4 与 v3 → v4 升级、角色信息读写、备份与回滚、自动采集、账本重放和 Android Keystore 密钥隔离。已清理本次安装的两个隔离测试包。
- 重新构建普通 Debug 包并通过 `adb install -r` 覆盖安装。设备端与本地 APK 的 SHA-256 均为 `fdc46f9304d42643931effc5906d661db7497054abdcf95c129d0b52cce0499f`。启动成功，前台包名为 `com.energy.ledger`。
- 真机界面验证了四个 Tab、47 分钟精确输入和跨页保留、暖心话刷新、离线人设解析回填、补录核对跨页恢复、API 设置入口。未授予使用情况访问权限时「全部已安装」显示 102 个应用，「已配置规则」显示 17 项，搜索本应用包名返回 0 条。未保存测试人设，已清空补录草稿，首页流水仍为 0 笔。
- 未使用真实服务商密钥发起付费请求，未选取相册私人照片或修改系统授权。本轮旧库迁移在隔离测试库中完成。

## 第 4 项定位

原测试连接读取当前表单草稿，业务读取上次保存的配置。测试只发送单条短消息，业务请求额外启用 JSON 模式，旧版未处理 422 格式拒绝，读取超时为 60 秒。部分 I/O 异常提示笼统，降级原因又只保留首行，导致地址与服务端摘要丢失。以上来自代码检查与本地模拟，无法据此确定某次真机失败对应的具体服务端响应。

现在测试前会保存并激活本组配置，即使测试失败也会保留。连接、读取、写入超时分别为 15、90、30 秒。业务失败时保留可复制的脱敏详情，报告入库只保留简短原因。

## 数据范围

跨页任务和分档缓存跟随应用进程。人设与记忆保存到 Room 并随 JSON 导出，头像压缩保存至应用私有目录，不随备份导出。启用 AI 和气泡后，生成暖心话时会发送人设、记忆、当前精力区间和当日主要活动，屏幕使用仅发送合并名称。

## 工程文件

### 规格与构建

- [`精力账本.md`](../精力账本.md)
- [`README.md`](../README.md)
- [`app/build.gradle.kts`](../app/build.gradle.kts)
- [`app/src/main/AndroidManifest.xml`](../app/src/main/AndroidManifest.xml)
- [`app/schemas/com.energy.ledger.data.LedgerDatabase/4.json`](../app/schemas/com.energy.ledger.data.LedgerDatabase/4.json)

### 跨页任务、记账与时长

- [`app/src/main/java/com/energy/ledger/data/AiTaskCoordinator.kt`](../app/src/main/java/com/energy/ledger/data/AiTaskCoordinator.kt)
- [`app/src/main/java/com/energy/ledger/data/TaskState.kt`](../app/src/main/java/com/energy/ledger/data/TaskState.kt)
- [`app/src/main/java/com/energy/ledger/domain/QuickDuration.kt`](../app/src/main/java/com/energy/ledger/domain/QuickDuration.kt)
- [`app/src/main/java/com/energy/ledger/ui/LedgerApp.kt`](../app/src/main/java/com/energy/ledger/ui/LedgerApp.kt)
- [`app/src/main/java/com/energy/ledger/ui/LedgerViewModel.kt`](../app/src/main/java/com/energy/ledger/ui/LedgerViewModel.kt)
- [`app/src/main/java/com/energy/ledger/ui/Home.kt`](../app/src/main/java/com/energy/ledger/ui/Home.kt)
- [`app/src/main/java/com/energy/ledger/ui/Batch.kt`](../app/src/main/java/com/energy/ledger/ui/Batch.kt)
- [`app/src/main/java/com/energy/ledger/ui/Review.kt`](../app/src/main/java/com/energy/ledger/ui/Review.kt)

### 接口、结构化响应与诊断

- [`app/src/main/java/com/energy/ledger/data/AiResult.kt`](../app/src/main/java/com/energy/ledger/data/AiResult.kt)
- [`app/src/main/java/com/energy/ledger/data/ApiProvider.kt`](../app/src/main/java/com/energy/ledger/data/ApiProvider.kt)
- [`app/src/main/java/com/energy/ledger/data/Chat.kt`](../app/src/main/java/com/energy/ledger/data/Chat.kt)
- [`app/src/main/java/com/energy/ledger/data/JsonExtraction.kt`](../app/src/main/java/com/energy/ledger/data/JsonExtraction.kt)
- [`app/src/main/java/com/energy/ledger/data/Parser.kt`](../app/src/main/java/com/energy/ledger/data/Parser.kt)
- [`app/src/main/java/com/energy/ledger/data/Preferences.kt`](../app/src/main/java/com/energy/ledger/data/Preferences.kt)
- [`app/src/main/java/com/energy/ledger/data/Reports.kt`](../app/src/main/java/com/energy/ledger/data/Reports.kt)
- [`app/src/main/java/com/energy/ledger/ui/ApiPanel.kt`](../app/src/main/java/com/energy/ledger/ui/ApiPanel.kt)
- [`app/src/main/java/com/energy/ledger/ui/AiErrorCard.kt`](../app/src/main/java/com/energy/ledger/ui/AiErrorCard.kt)

### 应用规则与采集

- [`app/src/main/java/com/energy/ledger/data/AppCatalog.kt`](../app/src/main/java/com/energy/ledger/data/AppCatalog.kt)
- [`app/src/main/java/com/energy/ledger/data/UsageCollector.kt`](../app/src/main/java/com/energy/ledger/data/UsageCollector.kt)
- [`app/src/main/java/com/energy/ledger/data/UsageImport.kt`](../app/src/main/java/com/energy/ledger/data/UsageImport.kt)
- [`app/src/main/java/com/energy/ledger/ui/CollectionPanel.kt`](../app/src/main/java/com/energy/ledger/ui/CollectionPanel.kt)

### 提醒酱、人设和头像

- [`app/src/main/java/com/energy/ledger/data/CompanionProfile.kt`](../app/src/main/java/com/energy/ledger/data/CompanionProfile.kt)
- [`app/src/main/java/com/energy/ledger/data/PersonaParser.kt`](../app/src/main/java/com/energy/ledger/data/PersonaParser.kt)
- [`app/src/main/java/com/energy/ledger/data/WarmMessages.kt`](../app/src/main/java/com/energy/ledger/data/WarmMessages.kt)
- [`app/src/main/java/com/energy/ledger/ui/CompanionAvatar.kt`](../app/src/main/java/com/energy/ledger/ui/CompanionAvatar.kt)
- [`app/src/main/java/com/energy/ledger/ui/CompanionPanel.kt`](../app/src/main/java/com/energy/ledger/ui/CompanionPanel.kt)
- [`app/src/main/java/com/energy/ledger/ui/Mine.kt`](../app/src/main/java/com/energy/ledger/ui/Mine.kt)
- [`app/src/main/java/com/energy/ledger/ui/Theme.kt`](../app/src/main/java/com/energy/ledger/ui/Theme.kt)

### 数据库与备份

- [`app/src/main/java/com/energy/ledger/data/Database.kt`](../app/src/main/java/com/energy/ledger/data/Database.kt)
- [`app/src/main/java/com/energy/ledger/data/Entities.kt`](../app/src/main/java/com/energy/ledger/data/Entities.kt)
- [`app/src/main/java/com/energy/ledger/data/Migration3To4.kt`](../app/src/main/java/com/energy/ledger/data/Migration3To4.kt)
- [`app/src/main/java/com/energy/ledger/data/Seed.kt`](../app/src/main/java/com/energy/ledger/data/Seed.kt)
- [`app/src/main/java/com/energy/ledger/data/Backup.kt`](../app/src/main/java/com/energy/ledger/data/Backup.kt)
- [`app/src/main/java/com/energy/ledger/ui/BackupPanel.kt`](../app/src/main/java/com/energy/ledger/ui/BackupPanel.kt)

### JVM 单元测试

- [`app/src/test/java/com/energy/ledger/data/AiDiagnosticsTest.kt`](../app/src/test/java/com/energy/ledger/data/AiDiagnosticsTest.kt)
- [`app/src/test/java/com/energy/ledger/data/AppCatalogTest.kt`](../app/src/test/java/com/energy/ledger/data/AppCatalogTest.kt)
- [`app/src/test/java/com/energy/ledger/data/BackupTest.kt`](../app/src/test/java/com/energy/ledger/data/BackupTest.kt)
- [`app/src/test/java/com/energy/ledger/data/CompanionTest.kt`](../app/src/test/java/com/energy/ledger/data/CompanionTest.kt)
- [`app/src/test/java/com/energy/ledger/data/ProcessTaskTest.kt`](../app/src/test/java/com/energy/ledger/data/ProcessTaskTest.kt)
- [`app/src/test/java/com/energy/ledger/data/SeedTest.kt`](../app/src/test/java/com/energy/ledger/data/SeedTest.kt)
- [`app/src/test/java/com/energy/ledger/domain/QuickDurationTest.kt`](../app/src/test/java/com/energy/ledger/domain/QuickDurationTest.kt)

### Android 仪器测试源码

- [`app/src/androidTest/java/com/energy/ledger/BackupDatabaseTest.kt`](../app/src/androidTest/java/com/energy/ledger/BackupDatabaseTest.kt)
- [`app/src/androidTest/java/com/energy/ledger/MigrationTest.kt`](../app/src/androidTest/java/com/energy/ledger/MigrationTest.kt)
