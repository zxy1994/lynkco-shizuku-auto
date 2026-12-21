# Lynk & Co Shizuku Auto（领克自动签到）

> [!CAUTION]
> **使用前请务必阅读文末[免责声明](#免责声明disclaimer)。** 本项目仅用于个人学习、技术研究与自用设备自动化体验，与领克（Lynk & Co）官方无任何关联，使用产生的任何风险与后果均由使用者自行承担。

领克 App 每日签到与帖子分享自动化工具集，提供 **Android 独立 Shizuku APK（主推）** 以及 **Python / ADB / Termux 脚本链路**，满足无 Root 手机端独立定时运行与桌面/Termux 自动化需求。

---

## 立即下载（Android APK）

前往 [**Releases**](https://github.com/zimiaonei/lynkco-shizuku-auto/releases/latest) 页面下载最新版安装包：

- **最新版本**：[`v1.0.3`](https://github.com/zimiaonei/lynkco-shizuku-auto/releases/tag/v1.0.3)
- **安装包**：[`lynkco-shizuku-auto-v1.0.3-arm64.apk`](https://github.com/zimiaonei/lynkco-shizuku-auto/releases/download/v1.0.3/lynkco-shizuku-auto-v1.0.3-arm64.apk)（Android 10+ / `arm64-v8a`）
- **应用包名**：`io.github.lkyauto.lynkco`（安装后桌面显示名称：`领克自动签到`）

---

## 核心特性

### 1. Android 独立 App（`android/`，推荐）
- **免 Root Shizuku 驱动与冷启动护航**：基于 [Shizuku](https://shizuku.rikka.app/) UserService 执行受控 Shell / 点击 / 亮息屏操作；后台定时冷启动时自动等待 Shizuku Binder 就绪，避免进程刚拉起误报离线；受限国产 ROM 上支持按需临时启用辅助服务（AccessibilityService）兜底，任务结束后自动关闭。
- **领克 App 控件树定位与 v4.3.3 新版适配**：优先使用控件树规则（`resource_id` / `description` / `text` / `xpath`）定位并内置弹窗免疫白名单，支持应用内热覆写规则；已适配 **领克 App v4.3.3 白色新版界面**（底部分享图标与文字分享面板），自动过滤 `com.android.systemui` 状态栏标题干扰，并在 WebView 签到页控件树折叠时自动回退至**离线 OCR + NFKC 文本匹配**。
- **多模式帖子分享与 6 步可视化标定**：除内置 `智能 OCR 优先` / `仅 OCR` / `仅标定坐标` / `仅签到不分享` 微信模式外，新增可选 `链接浏览器分享`：在分享面板复制链接后，优先点击系统“在浏览器中打开”预览；无法识别时通过 Shizuku 读取并校验领克 HTTPS 链接，再用系统浏览器打开，无需微信或标定。两种方式都失败时会安全中止，不复用旧链接。微信模式默认分享至「文件传输助手」（可自定义目标会话），结合离线 ML Kit 中文 OCR、置顶会话零标定锚点与 **6 步引导式标定器（带逐页 OCR 预览）**，无需云端识图即可适配多机型与异形屏。
- **精准定时、可选前台保活与内联控制**：
  - 基于 `AlarmManager` 精确闹钟按日执行，支持**多个每日时间点**（默认 `06:30`，设置页通过时间选择器添加/删除，最多 6 个）；多个时间共用同一任务，任一时间成功后其余自动跳过，锁屏跳过不记完成、下个时间继续弥补；支持瞬时故障延时重试（默认 30 分钟后重试 1 次）与当日防重锁；
  - 支持 **可选常驻前台保活服务（Keep-Alive FGS）**，主页实时展示保活与下次触发状态，提升严格后台管控 ROM 的定时稳定性；
  - 监听开机（`BOOT_COMPLETED`）、时间/时区变更及 **覆盖升级安装（`MY_PACKAGE_REPLACED`）** 事件，自动重排每日定时；
  - 设置页提供内联 **「立即应用定时」** 与 **「清除今日完成锁」** 快捷按钮，调试与重跑无需反复切换。
- **多品牌安全解锁与熔断护栏**：支持 `中止（ABORT）` / `滑动（SWIPE）` / `PIN 码` 三种解锁模式，可配置上滑或回车呼出输密页及输完是否自动确认；内置**单次尝试硬限与跨日熔断机制**，防止密码错误连续重试导致锁机；由自动解锁触发的任务完成后自动息屏锁屏。
- **本地加密、运行历史与多渠道通知**：敏感配置（PIN、推送密钥、Webhook）由 Android Keystore 加密存储；支持运行记录回看与一键导出脱敏诊断 ZIP 包；支持本地系统通知及 **Bark（GET/POST）/ 飞书 / 钉钉 / 企业微信** 推送与连通性测试。

### 2. Python / Termux 自动化链路（`src/` & `scripts/`）
- **UI 控件树自动化（`src/ui_auto/`）**：基于 ADB + `uiautomator2` + `lxml` 实现 PC 端或手机本地 Termux 脱机运行，支持 `--dry-run` 红框预演、`--check-device` 只读巡检、`--skip-if-done` 当日防重与 mDNS 无线调试端口自动发现。
- **协议 API 自动化（`src/lynkco/`）**：支持本地交互登录、Token 自动续期（`workspace/state.json` 原子持久化防回退）、每日签到、文章分享与多渠道通知推送，支持 `--dry-run` 零外网预演与 `--status-only` 只读查验。
- **定时部署脚本（`scripts/`）**：提供 Windows 计划任务注册/卸载脚本与 Termux 一键打包部署脚本（均支持 `-Preview` 预演）。

---

## 快速上手

### 方式一：Android 独立 APK（推荐）

1. **前置要求**：Android 10（API 29）及以上 `arm64-v8a` 设备，已安装并激活 **Shizuku**（可通过无线调试启动，无需 Root）。
2. **安装与首次引导**：安装 Release 中的 APK（已装旧版可直接覆盖升级，保留配置与标定并自动重排定时），打开「领克自动签到」按应用内引导完成：
   - 授予 Shizuku 权限、通知权限与精确闹钟权限；
   - 按手机厂商指引关闭电池优化 / 允许后台自启；在后台管控严格的机型上，可在「设置」中开启 **常驻前台保活服务**；
   - 在「设置」中配置每日定时时间（可点「立即应用定时」即时生效）、解锁模式（如使用 PIN，请务必核对无误）、分享模式及可选通知渠道；链接浏览器模式无需微信，微信模式可自定义目标会话；
   - 默认支持离线 OCR 零标定运行；若特定机型需要坐标兜底，可在「标定」页按 6 步图文引导完成点选并实时预览 OCR 识别结果。
3. **试跑验证**：在主页点击立即执行进行首次完整测试；若同日需再次测试，可在设置页点击「清除今日完成锁」后重新触发。

### 方式二：Python / Termux 脚本运行

1. 准备 Python 虚拟环境并安装依赖：
   ```bash
   python -m venv .venv
   # Windows PowerShell: .\.venv\Scripts\Activate.ps1
   # Linux / macOS:      source .venv/bin/activate
   pip install -r requirements.txt
   ```
2. 复制配置模板为本地 `.env`（已被 `.gitignore` 忽略，**严禁提交到仓库**）并按注释填写所需字段：
   ```bash
   cp .env.example .env
   ```
3. 常用命令示例：
   ```bash
   # UI 自动化：只读检查设备连通性 / 零点击红框预演 / 执行每日任务
   python -m src.ui_auto.runner --check-device
   python -m src.ui_auto.runner --dry-run
   python -m src.ui_auto.runner --skip-if-done

   # 协议 API：零外网预演 / 只读查状态 / 执行每日任务
   python -m src.lynkco.daily_tasks --dry-run
   python -m src.lynkco.daily_tasks --status-only
   python -m src.lynkco.daily_tasks
   ```

---

## 版本更新日志

- **[`v1.0.3`](https://github.com/zimiaonei/lynkco-shizuku-auto/releases/tag/v1.0.3)**：新增冷启动等待 Shizuku Binder 就绪、可选常驻前台保活服务（Keep-Alive FGS）与覆盖升级自动重排定时（`MY_PACKAGE_REPLACED`）。
- **[`v1.0.2`](https://github.com/zimiaonei/lynkco-shizuku-auto/releases/tag/v1.0.2)**：适配领克 App v4.3.3 白色新版界面底部分享图标与文字分享弹窗。
- **[`v1.0.1`](https://github.com/zimiaonei/lynkco-shizuku-auto/releases/tag/v1.0.1)**：设置页新增内联「立即应用定时」与「清除今日完成锁」按钮，过滤 `com.android.systemui` 帖子标题干扰。
- **[`v1.0.0`](https://github.com/zimiaonei/lynkco-shizuku-auto/releases/tag/v1.0.0)**：首个公开版本，包含 Android 独立 Shizuku APK、离线 OCR + 标定微信分享双引擎与 Python / Termux 自动化套件。

---

## 从源码构建与测试

### Android APK 构建与单元测试
```bash
cd android
# 运行全部本地单元测试（离线）
./gradlew testDebugUnitTest

# 构建 Debug APK（arm64-v8a）
./gradlew assembleDebug

# 构建 Release APK（需在 android/local.properties 或环境变量中提供签名配置）
./gradlew assembleRelease
```

### Python 离线测试
```bash
python -m compileall -q src tests
python -m unittest discover -s tests -p "test_*.py" -v
```

---

## 目录结构

```text
.
├── android/            # Android 独立 Shizuku APK（Kotlin + Jetpack Compose + ML Kit OCR）
├── docs/               # 设计文档与实现计划
├── scripts/            # Windows 计划任务与 Termux 脱机部署脚本
├── src/
│   ├── lynkco/         # 协议 API 签到、分享与多渠道通知模块
│   └── ui_auto/        # ADB + uiautomator2 纯控件树 UI 自动化模块
├── tests/              # 全离线 Python 单元测试套件
├── .env.example        # 环境变量配置模板
├── requirements.txt    # 桌面端 Python 依赖清单
└── requirements-termux.txt # Termux 精简依赖清单
```

---

## 免责声明（Disclaimer）

1. **学习研究用途**：本项目（包含源码、脚本、规则文件及编译产物 APK）仅限用于个人学习、Android 自动化技术研究与自用设备的日常效率测试，**严禁**用于任何商业用途、代签牟利、批量控号、恶意请求或任何违反所在地法律法规及平台服务条款的行为。
2. **无官方关联**：本项目为社区个人开源项目，与 **领克（Lynk & Co）**、**吉利汽车**、**腾讯 / 微信**、**Shizuku** 及任何相关方均无从属、合作、授权或官方背书关系。项目文档或代码中提及的品牌与软件名称仅用于说明适配目标，其商标及著作权归各自权利人所有。
3. **风险自担**：
   - 使用自动化脚本或第三方客户端操作存在一定不确定性，可能导致账号触发平台风控、限制活动资格、积分/权益异常或接口失效；
   - 使用自动解锁（PIN / 滑动）及 UI 模拟点击功能时，若配置错误、系统版本升级或界面改版，可能导致误操作（如密码错误触发锁屏冷却、误发消息等）。请在充分了解原理并完成测试后再启用无人值守定时任务。
   - **因使用或无法使用本项目而产生的任何直接或间接损失、账号异常、数据丢失或法律纠纷，均由使用者本人自行承担，项目作者及贡献者不承担任何责任。**
4. **隐私与安全**：本项目不会主动收集或向第三方服务器上传您的个人账号、密码、Token、设备序列号或解锁 PIN（您自行配置的通知推送通道除外）。请务必妥善保管本地 `.env`、Keystore、签名证书及推送 Webhook，切勿将其提交至公开代码仓库或分享给他人。
5. **按现状提供与下架声明**：本项目依据“按现状（AS IS）”原则提供，不附带任何明示或暗示的适用性、稳定性或持续维护保证。若相关权利人认为本项目存在侵犯合法权益的情形，请通过 GitHub Issue 联系，项目维护者将在核实后第一时间配合修改或下架处理。
