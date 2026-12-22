# RPDLShot — Retroid Pocket Duo Lite 双屏一键截图

**最新版本 v1.6.8（versionCode 26）· [下载 APK](https://github.com/maxwall-0125/RPDLShot/releases/latest)**

为 Retroid Pocket Duo Lite（Android 15，主屏 1920×1080 / 副屏 1280×960）制作的双屏截图工具。
基于 [DDS-Shot](https://github.com/bestoko/DDS-Shot) 的 Shizuku + `screencap` 方案，参考
[DualCap](https://github.com/Maditer/DualCap) 的悬浮交互，针对 RP Duo Lite 的双屏分辨率与
SurfaceFlinger display id 做了适配，并新增可拖动悬浮球、快捷设置磁贴、真机外壳带壳合成与 **五种外壳配色（灰彩 / 黑色 / 紫色 / 紫透 / 蓝透）**。v1.6.0 起主界面改为浅色卡片式布局，配合三枚模式图标与像素风标题字体；v1.6.1 进一步简约化头部状态、优化悬浮球贴边吸附与透明度，并在截图成功后弹出可一键分享的气泡；v1.6.2 修复应用内更新下载完成后不安装的链路问题；v1.6.3 收窄标题栏（移除副标题、收紧上下间距），并统一加深开关与「立即截图」按钮的强调色、修复自动更新开关拨开后着色不刷新；v1.6.4 全面上调界面字号与留白、卡片选项垂直居中，标题栏右侧精简为纯文字状态 + 操作链接（无背景不截断）；v1.6.5 将黑色、紫色外壳标记为「待上线」（置灰不可选），并洗白带壳底图背景、去除底部阴影与四周白晕；v1.6.6 修复从下拉通知中心点击快捷磁贴截图时，通知栏尚未完全收回就被截入画面的问题（延长收起等待并改用绝对路径调用收起命令）；v1.6.7 黑色、紫色外壳正式上线（重制黑色外壳与实色紫色外壳，白色玻璃黑边、黑色 ABXY 键与下沉式摇杆阴影），灰彩的十字键与左右摇杆改为暗灰色，五种外壳全部可选；v1.6.8 带壳合成图升级为 2768×3408 高分辨率底图，双屏截图接近原始分辨率贴入、带壳图更清晰，并进一步优化截图保存链路与触发等待耗时。

- 包名：`io.github.maxwall.rpdlshot`
- minSdk 30 / targetSdk 34 / compileSdk 36
- 截图保存：`Pictures/RPDLShot/R_<yyMMdd_HHmmss>_main.png` 与 `_sub.png`（同一组共用时间戳），带壳合成图为 `_frame.png`（v1.6.8 起为 2768×3408）

## 功能

- 一次同时截上下两块屏，也可只截主屏 / 只截副屏（主界面单选，或悬浮球长按临时切换）。
- **外壳配色**：带壳合成图支持 灰彩 / 黑色 / 紫色 / 紫透 / 蓝透 五种配色，主界面色块卡片一键切换、选择记忆；**黑色**与**紫色**为重制后的实色外壳（屏幕四周保留玻璃黑边、下屏下黑边加宽、ABXY 为黑色按键配白色字母、摇杆保留下沉式阴影），**灰彩**的十字键与左右摇杆为暗灰色，**紫透**为半透明紫水晶壳，**蓝透**为半透明冰青绿水晶壳；外壳外统一为白底。
- 三种触发方式：
  1. 主界面「立即截图」按钮（自动退到后台，避免截到设置页）；
  2. 可拖动悬浮球：单击按当前模式截图，长按弹出「截双屏 / 仅截主屏 / 仅截副屏 / 打开设置 / 关闭悬浮球」菜单，位置记忆；靠近屏幕边缘时自动吸附到最近侧边（停在中部则保持松手位置），贴边停靠透明度 10%、中部停留或拖动时 50%，尽量不遮挡页面；
  3. 下拉快捷设置磁贴「双屏截图」（需在 QS 编辑页手动拖入）；点按后会先自动收起通知栏 / QS 面板再截图，不会把面板截进图里。
- 桌面长按图标快捷方式「立即截图」（`rpdl://capture`），应用已在前台时也能触发。
- 无论哪种触发方式，截图瞬间都会自动隐藏悬浮球，不会把球截进画面（截完自动恢复）。
- 成功提示音（可关）：按下截图触发瞬间即响快门声，采用 SoundPool 低延迟播放，样本在启动预热阶段异步加载；后台截图结果通知。截图成功后不再弹出重复的「截图成功」Toast，改由下方分享气泡展示；仅部分失败时提示「主屏截图失败」/「副屏截图失败」，全部失败时提示「截图失败，请重试」。
- **截图提速**：v1.6.0 起启动预热并缓存两块屏的 display id、两屏并行截图、原始帧免掉 PNG 编解码往返、磁贴路径自动收起面板；v1.6.5 进一步引入 FastPng 自研 PNG 编码、原图与带壳图并行落盘、底图预拷贝与玻璃反光贴图缓存；v1.6.8 针对 2768×3408 高分辨率带壳图，PNG 改为 RGB 直写、复用像素缓冲、大到 4 线程并行打包 RGB 行，zlib 压缩保持 level 1，并为不透明图跳过 alpha 扫描；应用内一键截图退到后台后的等待由 300ms 缩短为 150ms。实测 `rpdl://capture` 端到端耗时从约 2.0 秒降到约 1.8 秒（较 v1.6.7 的 1384×1704 底图多花的时间基本追回），带壳图仍为无损 PNG。
- **截图成功分享气泡（v1.6.1）**：截图成功后左下角弹出带缩略图的小气泡，点「分享」直接调起系统分享面板，3 秒无操作自动消失；重复触发先清掉旧气泡。分享图优先带壳合成图，其次主屏图、副屏图。
- **应用内自动更新（v1.5.9）**：启动后按开关静默检查 GitHub Releases 最新正式版，也可在主界面手动点「检查更新」；发现新版本弹窗提示，后台下载并校验大小 / MD5，优先经 Shizuku 静默覆盖安装，Shizuku 不可用时回退系统安装器由用户确认。下载进度弹窗可「取消更新」或「后台下载」，后台下载通过通知展示进度与完成 / 失败提示。自动检查可在主界面开关关闭。

## 截图预览

<p align="center">
  <img src="docs/screenshots/frame-colors.png" alt="五种外壳配色总览：灰彩 / 黑色 / 紫色 / 紫透 / 蓝透" width="820">
</p>
<p align="center"><i>五种外壳配色总览（同一组双屏画面）：灰彩 / 黑色 / 紫色 / 紫透 / 蓝透</i></p>

<p align="center">
  <img src="docs/screenshots/color-picker.png" alt="主界面外壳颜色选择条" width="720">
</p>
<p align="center"><i>主界面「外壳颜色」卡片：灰彩 / 黑色 / 紫色 / 紫透 / 蓝透 五种配色全部可选</i></p>

<p align="center">
  <img src="docs/screenshots/icon-pixel.png" alt="像素风矢量桌面图标（Thor 启动器 3D 卡片）" width="720">
</p>
<p align="center"><i>桌面图标为原创像素风矢量掌机：深蓝底 + 双屏游戏画面，VectorDrawable 无损缩放</i></p>

<p align="center">
  <img src="docs/screenshots/main-ui.png" alt="RPDLShot 主界面" width="720">
</p>
<p align="center"><i>主界面（v1.6.8）：截图模式、带壳合成、外壳颜色与「仅保存带壳图」开关，浅色卡片式布局</i></p>

<p align="center">
  <img src="docs/screenshots/ball-menu.png" alt="悬浮球长按菜单" width="720">
</p>
<p align="center"><i>悬浮球长按菜单：快速切换截图模式</i></p>

<p align="center">
  <img src="docs/screenshots/share-bubble.png" alt="截图成功分享气泡" width="720">
</p>
<p align="center"><i>截图成功后左下角弹出带缩略图的分享气泡，点「分享」调起系统分享面板，3 秒自动消失</i></p>

## 前置条件

- 已安装并启动 [Shizuku](https://shizuku.rikka.app/)（本机已用 root 方式启动 `shizuku_server`）。
- 首次打开本应用后，在 Shizuku 授权弹窗中点「始终允许」。
- 使用悬浮球需授予「显示在其他应用上层」权限（系统设置 → 应用 → RPDLShot → 显示在其他应用上层）。

## 使用步骤

1. 安装 `RPDLShot-v1.6.8-release.apk`（或 `./gradlew :app:assembleDebug` 后安装）。
2. 打开「RPDLShot」，标题栏状态显示「Shizuku 已运行，但本应用还未授权」时，点标题栏右侧「去授权」→「始终允许」；显示「Shizuku 未运行」时先点「启动 Shizuku」。
3. 选择截图模式（默认上下双屏）。
4. 任选一种方式截图：
   - 主界面点「立即截图」；
   - 打开「悬浮球」开关，在游戏中单击悬浮球，或长按选模式；
   - 下拉通知栏 → 编辑（铅笔）→ 把「双屏截图」磁贴拖到快捷设置栏，游戏中下拉点按；
   - 桌面长按图标 →「立即截图」。
5. 到 `Pictures/RPDLShot` 查看 `_main` / `_sub` 两张图（双屏 + 带壳时另有 `_frame.png`）。

## 实现原理（适配要点）

Shizuku UserService 运行在 shell 身份的独立进程，通过 AIDL 向 App 提供 `capture(role)`、`prepare()`（预热解析并缓存两块物理屏的 display id）、`collapsePanel()`（shell 身份收起通知栏 / QS 面板）：

1. `dumpsys display` 解析 `DisplayDeviceInfo{... uniqueId="local:<SF_ID>", <W> x <H> ...}`，
   按物理分辨率匹配主屏（1920×1080，物理面板报告为 1080×1920，兼容宽高互换）与副屏（1280×960）；
   匹配失败再按短边排序、最后用 `dumpsys SurfaceFlinger --display-id` 按 HWC 编号兜底。
2. 关键坑：RP Duo Lite 上 `screencap -d` 需要的是 **SurfaceFlinger display id**
   （`uniqueId="local:..."` 里的长数字串，如 `4630947073007009410`），**不是**逻辑 displayId（0/2）；
   该数字超过 `int` 范围，必须按字符串处理。
3. `screencap -p -d <SF_ID>` 输出到 stdout，经 `ParcelFileDescriptor` 管道回传 App；两屏并行获取，任一屏失败 / 超时都不影响另一屏保存。原始帧直接解码为 Bitmap 用于合成，减少一次 PNG 编解码往返，最后用 MediaStore 写入 `Pictures/RPDLShot`（分区存储，无需存储权限）。

> 未采用 DualCap 的无障碍 `AccessibilityService.takeScreenshot` 路线：该方案在部分 ROM 上有被系统
> 拉黑/服务失效的风险，且直接写公共 Pictures 目录在 targetSdk 34 下有分区存储隐患。

## 构建

需要 JDK 17 与 Android SDK Platform 36 / Build-Tools 35.0.0。

```bash
# 命令行
./gradlew :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk

./gradlew :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk（固定发布签名）

# 或用 Android Studio 打开本目录，直接 Run
```

Release 包使用固定发布签名：密钥配置写在仓库根 `keystore.properties`（`storeFile` / `storePassword` / `keyAlias` / `keyPassword`），
密钥库 `keystore/*.jks` 与 `keystore.properties` 均已 gitignore、不随源码分发；缺密钥时 release 构建回退 debug 签名，保证干净 clone 可编译。

`local.properties` 需自行写入本机 SDK 路径（该文件不随源码分发）：

```properties
sdk.dir=/path/to/Android/Sdk
```

## 常见问题

- **提示未授权 / 截图失败**：确认 Shizuku 服务在运行，且在 Shizuku App「授权管理」里允许了本应用。
- **悬浮球不显示**：确认已授予「显示在其他应用上层」、悬浮球开关已打开；不要划掉前台服务通知。
- **截到了设置页**：在游戏/目标画面中用悬浮球、磁贴或桌面快捷方式触发；主界面按钮会自动退到后台并短暂延迟再截。
- **某一块屏是黑的**：截图前确保两块屏都已点亮（副屏可能休眠，先按电源键唤醒）。
- **磁贴找不到**：下拉 QS → 编辑（铅笔）→ 在「可用磁贴」里找「双屏截图」拖入。
- **图片在哪**：`内部存储/Pictures/RPDLShot/`，相册或文件管理均可查看。

## 带壳合成图

上下双屏模式下，若开启主界面「生成带壳合成图（真机外壳）」开关，会在两张原图之外额外保存一张
`R_<yyMMdd_HHmmss>_frame.png`：把主屏 / 副屏截图按标定坐标贴入 RP Duo Lite 写实外壳底图，
叠加玻璃反光，导出 DDS-Shot 风格的「外壳 + 双屏」合成图。贴入采用铺满标定屏幕框（FILL），
无黑边、不裁切画面；默认同时保留原图 `_main` / `_sub`，也可打开「仅保存带壳合成图」开关只留 `_frame.png`。

自 v1.6.8 起，五套外壳底图与屏幕标定框整体放大至 **2768×3408**：主屏截图以约 1938×1136、副屏以约 1330×1044 贴入，接近两块屏幕的原始分辨率，带壳成图比旧版 1384×1704 底图明显更清晰；输出为无损 PNG（不透明图，约 5 MB）。

**外壳配色**：主界面「外壳颜色」提供 灰彩（默认）、黑色、紫色、紫透、蓝透 五种可选。选择存入 `frame_color` 偏好并记忆，四个触发入口统一继承；颜色只影响 `_frame.png`，不影响上下屏原图，文件名也不带颜色后缀，外壳外统一为白底。其中 **黑色**与**紫色**为 v1.6.7 重制的实色外壳，**紫透**为半透明紫水晶壳，**蓝透**为半透明冰青绿水晶壳（官方 Ice Blue）。

> 版本说明：v1.5.4 曾尝试「透明底 + 紧贴裁剪」去除外壳四周白底，因真机效果有瑕疵已回退；
> v1.5.8 以稳定的 v1.5.3 白底几何为基线，提供 灰彩 / 黑色 / 紫色 / 紫透 / 蓝透 五种外壳配色（紫色按官方渲染图部件级换色、
> 外壳外统一白底，十字键用解析 SDF 几何重建以消除键周毛边；紫透为 AI 半透明紫水晶壳，蓝透为半透明冰青绿水晶壳），并保留冷启动 Toast 修复。
> **v1.5.9** 新增应用内自动更新（GitHub Releases API 检查、下载校验、Shizuku 静默安装 / 系统安装器兜底），并固化发布签名以便后续覆盖升级。
> **v1.5.10** 修复更新弹窗把 Release 说明中的 Markdown 标记（`#` 标题、`**` 加粗、反引号、列表符号等）直接当纯文本显示的问题，客户端自动清洗为干净纯文本。
> **v1.6.0** 主界面重构为浅色卡片式布局（三枚模式图标 + 像素风标题字体）；截图链路提速（display id 预热缓存、双屏并行、raw 帧免 PNG 编解码往返、磁贴自动收起面板、快门声按下即响）；下载窗支持取消更新 / 后台下载并补后台进度与完成通知；通知与 Toast 文案精简；文件名精简为 `R_<yyMMdd_HHmmss>_main/_sub/_frame`；对外壳精修一轮——黑壳压暗去灰、紫壳加深并修直角黑边 / 副屏下沿加宽 / 三处按键摇杆加中性灰、蓝透黑边提纯。
> **v1.6.1** 头部状态简约化：状态文字融入标题栏，去掉胶囊底色 / 描边与独立按钮样式，三态仅靠文字色区分；悬浮球靠近边缘自动吸附最近侧边（停在中部保持松手位置），贴边停靠透明度 10%、中部停留或拖动 50%；截图成功后左下角弹出带缩略图的分享气泡，点「分享」调起系统分享面板、3 秒自动消失，并去掉成功后重复的「截图成功」Toast（部分 / 全部失败提示保留）。
> **v1.6.2** 修复应用内更新「下载完成后不安装」的问题：静默安装前先把安装包搬到 `/data/local/tmp/` 再调 `pm install`（规避 Android 15 下 system_server 无法读取 App 私有目录的 SELinux 限制），补声明 `REQUEST_INSTALL_PACKAGES` 权限以便系统安装器兜底正常拉起，并把 `pm install` 的退出码与输出写入日志便于排查。
> **v1.6.3** 界面微调：标题栏去掉「双屏截图」副标题并收紧上下间距，单行标题让出主页面空间；修复「自动检查更新」开关拨开后轨道不刷新强调色（补着色调用）；开关开启轨道与「立即截图」按钮统一加深为深青绿，按钮由横向渐变改为纯色。
> **v1.6.4** 界面可读性与布局优化：全界面字号整体上调一档（标题、状态、模式 / 配色选项、开关、版本号、提示文字与主按钮），行高、卡片内边距同步放宽；模式与外壳配色按钮在各自卡片内垂直居中；标题栏右侧精简为纯文字状态 + 操作文字链（无胶囊、无背景，自然宽度不截断），未就绪文案精简为「Shizuku 未运行 / 未授权」。
> **v1.6.5** 外壳颜色中的黑色、紫色暂未上线（置灰不可选，点击在外壳颜色后提示「待上线」）；带壳底图背景洗白，去除底部阴影与四周白晕；截图链路提速与界面细节优化。
> **v1.6.6** 修复从下拉通知中心点击「双屏截图」快捷磁贴时，通知栏 / QS 面板尚未收起完成就被截入画面的问题：收起等待由 160ms 延长到 350ms，并改用 `/system/bin/cmd statusbar collapse` 绝对路径。
> **v1.6.7** 黑色、紫色外壳正式上线（重制黑色外壳与实色紫色外壳，屏幕四周保留玻璃黑边、下屏下黑边加宽、ABXY 为黑色按键配白色字母、摇杆保留下沉式阴影）；灰彩的十字键与左右摇杆由黑色改为暗灰色；五种外壳全部可选。
> **v1.6.8** 带壳合成图分辨率提升：五种外壳底图与屏幕标定框整体放大至 2768×3408，主屏 / 副屏截图接近原始分辨率贴入，带壳图更清晰；同步提速高分辨率 PNG 保存（RGB 直写、多线程 RGB 行打包、像素缓冲复用、zlib level 1、不透明图跳过 alpha 扫描），应用内一键截图退后台等待 300→150ms。

## 下载与安装

前往 [Releases](https://github.com/maxwall-0125/RPDLShot/releases/latest) 下载最新 `RPDLShot-v1.6.8-release.apk`，
覆盖安装即可（同包名 `io.github.maxwall.rpdlshot`，自 v1.5.9 起使用固定发布签名，后续版本可直接覆盖升级；Shizuku 授权与设置均保留）。
也可在 App 内「更新」区块点「检查更新」，由应用自动下载并安装新版本。

## 致谢与许可

- 基于 [bestoko/DDS-Shot](https://github.com/bestoko/DDS-Shot)（[MIT License](LICENSE)，Copyright (c) 2026 Toko）的 Shizuku + `screencap` 方案改造；悬浮交互参考 [Maditer/DualCap](https://github.com/Maditer/DualCap)。
- 沿用 [MIT License](LICENSE)，原版权声明与许可条款见 [LICENSE](LICENSE)。
- 桌面图标为原创像素风矢量图（`app/src/main/res/drawable/icon.xml`）；README 中真机截图均来自 RP Duo Lite（Android 15）实测。
