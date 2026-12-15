# ACG Player X

ACG Player X 2.0 是面向现代 Android 的本地与可扩展音乐源播放器重写版。活动应用已经迁移到 **Jetpack Compose + Material 3 + AndroidX Media3**；旧 Java/XML/Fragment 源码仅保留作迁移参考，不参与默认构建。

当前开发版本：**2.0.0-alpha24**。本轮完成后台睡眠定时、系统音效入口、外部音频打开、组合筛选、状态恢复，以及歌词、音乐源和小组件的可靠性重构。当前验证结果及边界见 [`docs/ALPHA24_COMPLETION.md`](docs/ALPHA24_COMPLETION.md)；历史 alpha23 验证保留在 [`docs/MODERN_SOURCES_VALIDATION.md`](docs/MODERN_SOURCES_VALIDATION.md)。

## 已实现能力

### 音乐来源与资料库

- MediaStore 系统音乐库，兼容 Android 新旧存储模型
- Storage Access Framework 多目录持久只读授权；没有完整媒体权限时也可只使用授权目录
- 递归扫描 MediaStore 未索引音频，并合并、去重 MediaStore 与 SAF 曲目
- MediaStore 变化监听、去抖刷新、SAF 主动重扫和失效授权降级
- 歌曲、专辑、艺术家、文件夹、收藏、最近播放、最近添加、最常播放和未播放
- 近 7 天、继续听、已听完和 20 分钟以上长音频智能列表
- 标题、艺术家、专辑、显示文件名与目录联合搜索
- 保存排序方式与组合筛选：收藏、播放状态、时长范围、最近收听时间窗口、目录关键词
- 歌单导入、导出与编辑始终使用完整曲库，不受当前搜索、分类或筛选结果影响

### 第三方音乐源（alpha23）

- 独立音乐源入口：添加、编辑、启停、移除及连接测试
- 网易云兼容 API：自建 HTTPS 地址、分页搜索、播放时解析 URL、普通 LRC、试听状态
- 公开网易云歌单：数字 ID / 完整分享链接导入，固定顺序分页，保留不可用位置与重复曲目
- 完整歌单资料保存到本机、离线翻页查看、整单顺序播放及一次批量追加；来源身份按 UUID 隔离
- JSON 音乐目录：HTTPS 音频与封面、稳定曲目 ID、可选内联歌词、目录筛选
- 搜索去抖、取消与迟到响应隔离；网络响应、目录数量和缓存均有上限
- 播放已加载结果、下一首播放、追加到队列，与本地歌曲共享 Media3 服务
- 搜索结果和正在播放页均可点星标收藏。返回「音乐源 → 在线收藏」即可继续播放，来源停用或移除后仍可整理收藏
- 队列保存来源身份，恢复和重新打开音频时解析地址，不持久化网易云临时音频 URL
- 当前采用匿名接口，不内置公共代理；账号登录、云端歌单同步尚未接入

配置方法、JSON 示例、网易云参考项目与来源许可见 [`docs/THIRD_PARTY_SOURCES.md`](docs/THIRD_PARTY_SOURCES.md)。

公开歌单实现、容量限制、取消与提交边界见 [`docs/NETEASE_PLAYLISTS_ALPHA23.md`](docs/NETEASE_PLAYLISTS_ALPHA23.md)。保存的是曲目资料，播放仍需联网且遵循实际权限；当前代码的验证范围以 alpha24 文档为准。

### 播放核心

- Media3 ExoPlayer + MediaSessionService 后台播放
- 系统媒体控件、锁屏、耳机、蓝牙、音频焦点和耳机拔出处理
- 播放、暂停、Seek、上一首、下一首、随机与循环
- 可视化队列：跳转、上下调整、移除与确认清空
- 0.75× / 1× / 1.25× / 1.5× / 2× 倍速及持久化恢复
- 缓冲提示、错误原因与重试；队列结束后重新播放；试听标识
- 持久化队列、当前项、位置、随机和循环状态
- 服务重建后恢复播放上下文并保持暂停
- 真实专辑封面、音频内嵌图片回退、尺寸采样和受限 LRU 缓存
- 服务端睡眠定时：15 / 30 / 60 分钟、自定义 1–1440 分钟、播完当前曲目及取消
- 系统均衡器/音效面板入口，使用当前音频会话，设备没有面板时明确提示
- 从文件管理器打开获得临时读取授权的 content:// 音频；临时文件不会写入恢复队列

### 完成度、统计与隐私

- PlaybackService 按真实播放会话采样收听时长，后台播放和桌面小组件控制同样进入统计
- 明显 Seek 跳转不计入有效收听；完成判定同时要求自然到达曲尾和足够收听时长
- 每首歌曲保存播放次数、最后播放、完成次数、最后完成、累计收听时长和可恢复中途位置
- 设置页提供总播放、总完成、总收听时长，以及收听时长最高的歌曲、艺术家和专辑
- 可通过系统 CreateDocument 导出带 schema 版本的 UTF-8 JSON 或 CSV
- 导出保留当前不可用媒体 ID，避免 SD 卡、USB 或 SAF 暂离线时丢失统计
- 可分别清除最近播放和播放统计；收藏、歌单、歌词、主题与音乐文件保持不变
- 兼容已有 `playback_stats_v1` 和 `playback_stats_v2` 数据

### 桌面播放小组件

- Jetpack Glance 桌面播放小组件
- 显示当前曲目和艺术家
- 上一首、播放/暂停、下一首直接连接现有 MediaSession
- 没有播放队列时提供安全的“打开播放器”入口
- Media3 时间线、媒体元数据和播放状态变化会去抖同步到小组件

### 歌词

- 自动读取音频内嵌同步歌词：ID3v2 USLT/SYLT、歌词类 TXXX/COMM，以及 FLAC Vorbis Comment
- 本地 LRC 导入并复制到应用内部存储；手动导入优先于内嵌歌词，移除后自动回退
- UTF-8、UTF-8 BOM 与 GB18030 解码
- 多时间戳、元数据、文件 offset、排序与去重
- 逐行同步、自动滚动、点击歌词 Seek
- 每首歌曲独立的 ±30 秒偏移校准
- 内嵌标签只读、有界解析，并使用小型进程内 LRU 避免重复扫描
- LRC 原子替换；取消或写入失败保留旧歌词，读取失败不删除文件

### 自定义歌单与 M3U

- DataStore 保存 UUID、名称、有序媒体 ID 和时间戳
- 同一歌单混合 MediaStore 与 SAF 曲目
- 创建、重命名、删除、搜索、添加、移出、清空、顺序或随机播放
- 单曲调整、批量选择、批量置顶/置底/移出、长按拖拽与 Snackbar 撤销
- SD 卡、USB、云盘或 SAF 暂不可用时保留媒体 ID 和原始顺序
- M3U/M3U8 导入、UTF-8 M3U8 导出、导入预览和歧义项手工映射
- 跨设备 MediaStore ID 与 `content://` URI 碰撞保护
- 可用歌曲导出为便携相对路径，并保留同设备精确 URI 注释
- 旧 MediaStore Playlist 支持一次性只读迁移，不回写或删除系统歌单

### Compose 体验

- Material 3 动态配色、亮色、深色与跟随系统
- 首页概览、播放全部、继续听入口，常用分类与更多智能列表
- 矢量播放控件、当前曲目高亮、带进度和状态的迷你播放器
- 本地筛选、统计汇总与专辑/歌手/目录分组转到后台执行
- HTTPS 封面：受限并发、尺寸采样、缓存与取消；不会把在线音频作为图片下载
- 手机 Bottom Navigation 与宽屏 Navigation Rail
- 权限、加载、错误、空内容、Provider warning 和导入结果状态
- 媒体播放通知使用平台豁免，不额外请求通知权限
- 页面、搜索和分组在进程重建后恢复；返回前台时重新核对媒体权限及目录授权
- Android 7.1+ 动态快捷入口

## 性能与质量门禁

- 独立 `:benchmark` 模块，使用 release-like、不可调试的 benchmark 变体
- Baseline Profile 与 Startup Profile 生成并合入应用
- 无编译和 Baseline Profile 两种冷启动 Macrobenchmark
- 设置页 FrameTiming 与 10,000 首混合资料库滚动 FrameTiming
- API 35 AOSP ATD 托管设备执行 Compose、MediaSession、Glance、文件往返和隐私清理测试。强停恢复与宏基准使用 API 35 标准 Google APIs 镜像
- Samsung SM-G970U / Android 12 / API 31 实机覆盖完整应用仪器化、强停恢复、10,000 首滚动与系统 MediaSession
- 性能、托管设备与 Profile 报告作为 GitHub Actions artifact 保留

详细说明见 [`docs/PERFORMANCE.md`](docs/PERFORMANCE.md) 和 [`docs/TESTING.md`](docs/TESTING.md)。

## 技术基线

| 项目 | 版本 |
| --- | --- |
| Android Gradle Plugin | 9.4.0 |
| Gradle | 9.6.0 |
| Kotlin / Compose Compiler plugin | 2.4.20 |
| compileSdk / targetSdk | 37 |
| minSdk | 23 |
| Compose BOM | 2026.08.00 |
| AndroidX Media3 | 1.11.0 |
| AndroidX Glance AppWidget | 1.2.0 |
| AndroidX Benchmark / Baseline Profile | 1.5.0 |
| AndroidX Lifecycle | 2.11.0 |
| AndroidX DataStore | 1.2.1 |
| Java | 17 |

依赖版本集中在 `gradle/libs.versions.toml`。

## 项目结构

```text
modern-app/                       活动 Compose 应用
  src/main/kotlin/.../data/       MediaStore、SAF、统计、歌单、M3U 与性能夹具
  src/main/kotlin/.../lyrics/     LRC 解析、存储与歌词状态
  src/main/kotlin/.../playback/   Media3、队列、恢复和播放进度采样
  src/main/kotlin/.../sources/    来源配置、网易云兼容 API、JSON 目录与有界 HTTPS
  src/main/kotlin/.../widget/     Glance 小组件与 MediaSession 动作
  src/main/kotlin/.../ui/         Compose 页面、统计和编辑器
  src/test/                       JVM 单元测试
  src/androidTest/                应用设备级测试
benchmark/                        Baseline Profile、Macrobenchmark 与强制停止恢复测试
app/                              旧版应用源码，仅供迁移参考
appthemehelper/                   旧版主题辅助源码，仅供迁移参考
```

Gradle 中活动模块仍为 `:app`，实际目录映射到 `modern-app/`。

## 构建与验证

要求 JDK 17 与 Android SDK 37（SDK Manager 包名 `platforms;android-37.0`）、Build Tools 36.0.0：

```bash
./gradlew --no-daemon \
  :app:lintDebug \
  :app:testDebugUnitTest \
  :app:assembleDebug \
  :app:assembleDebugAndroidTest \
  :benchmark:assembleBenchmarkBenchmark
```

API 35 应用仪器化测试：

```bash
./gradlew --no-daemon :app:pixel2Api35DebugAndroidTest
```

生成 Profile 并运行性能/恢复套件：

```bash
./gradlew --no-daemon :app:generateBaselineProfile
./gradlew --no-daemon :benchmark:pixel2Api35BenchmarkBenchmarkAndroidTest
```

托管设备需要 Linux KVM。

## 权限与本地数据

- Android 13+ 系统音乐库：`READ_MEDIA_AUDIO`
- Android 12L 及以下：`READ_EXTERNAL_STORAGE`
- 用户目录：`OpenDocumentTree` + 持久只读 URI 权限
- M3U/M3U8、歌词和统计导出：系统文件选择器
- 播放期间保持 CPU / 网络唤醒：`WAKE_LOCK`（由播放器管理）
- 后台播放：`FOREGROUND_SERVICE_MEDIA_PLAYBACK`
- 用户配置的在线源、音频与封面：`INTERNET`

应用不申请共享存储写权限，不启用明文网络，也不使用 legacy external storage。收藏、历史、统计、歌词、歌单、音乐源配置和小组件快照均保存在设备本地。使用在线源时，搜索、歌词和播放请求会发送给用户配置的服务及其返回的 HTTPS 媒体服务器。

## 当前剩余重点

- 真实 DocumentsProvider、SD 卡、USB、云盘和持久授权撤销矩阵
- 低内存杀进程、系统重启、通知、锁屏、蓝牙、车机与 OEM 后台限制
- Android 多版本实机性能门槛和 PSS / GC 监控
- 已保存规则的多套命名配置、更多统计趋势与跨设备导入样本
- SAF 增量索引、磁盘缓存与 Provider 变更监听
- 同目录 LRC 自动匹配、歌词编辑、双语/逐字歌词、音频标签编辑和 Live2D 隔离适配
- 小组件封面、进度与 Launcher/OEM 尺寸矩阵
- 更多设备的音效兼容、无缝衔接实测与正式签名发布流水线

- 技术说明：[`docs/MODERNIZATION.md`](docs/MODERNIZATION.md)
- 迁移矩阵：[`docs/MIGRATION_MATRIX.md`](docs/MIGRATION_MATRIX.md)
- 测试策略：[`docs/TESTING.md`](docs/TESTING.md)
- 性能策略：[`docs/PERFORMANCE.md`](docs/PERFORMANCE.md)
- 内嵌歌词：[`docs/EMBEDDED_LYRICS.md`](docs/EMBEDDED_LYRICS.md)

## 安全说明

现代化分支已删除当前树中的旧签名材料、Firebase 配置和发布产物，但 Git 历史中的旧凭据不会自动消失。正式发布前仍需轮换签名与服务凭据。

## License

沿用仓库现有 [`LICENSE.txt`](LICENSE.txt)。
