# 精力账本 v2.2 · BYOK 升级验收

2026 年 12 月 23 日，M098FE，Android 17。应用包 `com.energy.ledger` 从 v2.1（3）覆盖升级至 v2.2（4）。Room 和账本备份协议仍为 v3。

## 测试与安装

| 检查 | 结果 | 记录 |
| --- | --- | --- |
| 常规调试包 | 执行 `gradlew.bat testDebugUnitTest assembleDebug --rerun-tasks`，43 个任务全部完成 | [构建日志](BYOK-final.log) |
| JVM | 82 项全部通过，无跳过。含地址规范化、模型列表、错误脱敏、条件重试、思考块与围栏、结构校验和离线回退 | [分组测试数、失败数、错误数、跳过数](BYOK-tests.log) |
| 真机 | 26 项全部通过。使用独立包、临时 DataStore、真实 Android Keystore 和临时 Room 数据库 | [真机测试](BYOK-device.log) |
| 覆盖安装 | `adb install -r` 成功，首次安装时间保持不变，`MainActivity` 启动成功 | [安装前](BYOK-before.log) · [安装后](BYOK-install.log) |
| 常规包冒烟 | 进入 API 设置并核对控件，返回首页，进程稳定。手机安装包与本地调试包的 SHA-256 一致 | [界面与安装包核对](BYOK-ui.log) |

## 交互验证

- [六组预设](BYOK-presets.png)支持独立地址、模型与密钥。[硅基流动预设](BYOK-sf.png)包含三个推荐项。切换预设后返回，未保存的测试输入仍在。保存后重新打开页面未显示明文密钥。
- 独立验证包通过本地模拟接口发送最小连接测试，[失败提示](BYOK-failure.png)展示 HTTP 404、最终 URL 和服务端返回的错误摘要。接着[拉取并点选模型](BYOK-models.png)，[再次测试成功](BYOK-success.png)。[模拟请求记录](BYOK-mock.log)仅包含请求方式、路径和状态码。
- 关闭本地模拟接口后，[补录显示连接失败原因](BYOK-fallback.png)并保留可编辑候选。复盘测试验证 429 降级、缓存复用、显式重试和带思考块的 JSON 报告。
- 已移除独立验证包、测试包和临时 USB 端口转发。常规包未写入测试配置或测试流水。服务商端点与模型名依照[根目录规格第 5 节](../精力账本.md)设置，未使用用户密钥访问外部付费服务，各厂商实际可用模型取决于账号和地区。
