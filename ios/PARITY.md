# Android 与 iOS 对照 · 0.5.0

基于本仓库 Android `app/src/main/java/com/energy/ledger` 与 iOS `ios/Ledger` 的源码和 `docs/images` 四张界面图。下表描述代码覆盖范围。系统授权、重签安装、真实 AI 服务和跨平台迁移仍需真机验证。

| 模块 | 已有或本次补齐 | iOS 仍有差异 |
|---|---|---|
| 首页 · Home.kt / Home.swift | 同序日期、提醒酱、余量、净结余、六格置顶、曲线、节奏带、流水。点活动、选体感两步记账，5 秒撤销提示，支持手输时长 | 标准编辑、日期、滑动删除使用系统交互。曲线按开始时间，睡眠支持上床、入睡、醒来、实睡和清醒次数 |
| 活动 · ActivityManager / Features | 新增、编辑、排序、置顶、双属性、权重、归档，导入 Android 置顶字段 | 可按名称及分类搜索，分方向重置并回放上次重置后的样本；没有 Android 独立历史事件表 |
| 补录 · Batch / Manual | 一句话与标准手动两种入口，离线或 AI 生成可编辑候选，批量确认 | 离线未匹配的片段和 AI 返回的未知名称可重选或略过。补录草稿与候选会持久化，进程中断后需手动重试 |
| 复盘 · Review / DailyReportCard | 四段分析、活动消耗占比、三维消耗、校准、七天明细、7/30 天汇总、手动 AI 点评 | 已补齐 8/30 天周月报告、睡眠关联、负荷建议与分段点评。按有效日计数，未额外限制开户天数，AI 缓存独立于账本 |
| 提醒酱 · CompanionPanel / Assistant | Android 默认头像、自选照片、称呼、语气、记忆、规则、AI 解析与离线语料 | 已支持离线标签与部分自然语言拆解、三档缓存、可选自动请求与轮换；复杂人设建议核对 |
| AI · ApiPanel / Assistant | 五个预设和自定义 HTTPS、模型列表、关闭思考偏好、钥匙串 | 每个服务分别保存地址、模型、思考偏好，已提供任务面板与中断标记；iOS 仅申请有限后台执行时间 |
| 屏幕 · UsageCollector / Collection | 快捷指令按 App 打开和关闭，时长门槛、恢复递减、夜间反转、手动补记、按时长排序 | 不读取全机 App 清单和系统使用事件，已补齐三分钟内短片段合并与手动修改时同步方向和体感，无法自动回填漏触发的记录。iOS 屏幕时间报告扩展有独立沙箱 |
| 睡眠 · Sleep / Collection | Apple 健康读取、重叠去重、短间隔合并、前台建议与手动记入 | 需要 HealthKit 签名与授权；支持健康数据午睡识别、中断统计；没有 Android 亮灭屏推断，健康样本缺口不能证明清醒 |
| 数据 · Backup / Book | 本机 JSON、原子写入、文件保护，兼容旧版 iOS，单向导入 Android schema 3–5 核心数据 | 不反向导出 Android 格式，不迁移报告、学习事件、已删流水、权限、凭据。旧账按导入系数重算，可能与 Android 不同 |
| 维护 · Mine / UpdatePanel | 版本入口、导出备份、三天演示数据、Actions 未签名 IPA | 切换版本首次打开及导入前保存本机快照。需要手动重签，无自动更新检查、忽略版本、完整调试工具或导演模式 |

## 界面与验收

- 采用 Android 粉、蓝、薄荷绿和圆角布局，操作层使用系统导航、原生标签栏和 iOS 26 的液态玻璃，正文使用实色卡片。iOS 17–18 使用系统材质与普通强调按钮。开启「降低透明度」时自定义胶囊使用实色。
- 检查 0.2.0 账本升级后默认置顶前六项。取消置顶、置顶其他活动、排序并重启，核对顺序。选双属性活动、切换方向、调时长、选体感、撤销，检查流水与净结余。
- 在不同日期测试手动补录和跨日时间，确认曲线、七天明细、复盘占比一致。检查小屏、深色模式、放大字体和降低透明度。
- 自动验证覆盖引擎、迁移、置顶持久化、模拟器编译、真机编译和 IPA 结构；工作流另在 iOS 26 模拟器启动空账本并保存首页截图。

参考 Apple 的 [Liquid Glass 设计说明](https://developer.apple.com/documentation/technologyoverviews/adopting-liquid-glass) 和 [DeviceActivityReport 隐私边界](https://developer.apple.com/documentation/deviceactivity/deviceactivityreport)。
