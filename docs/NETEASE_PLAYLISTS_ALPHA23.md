# Alpha23：公开网易云歌单源码补丁

## 基线与交付状态

- 日期：2026-12-05。
- 基线：[PR #7](https://github.com/AugustToko/ACG-Player-X/pull/7)，分支 `feat/modern-sources-20261204`。
- 精确基线提交：`865aba0ef573b8007b9f73122c9e0b18ef719fb2`。
- 本补丁在该提交上修改 `modern-app`；版本号仍为 `2.0.0-alpha23`，未升级依赖。
- 已完成源码实现与交叉静态审查。按本次要求，没有运行 Gradle、编译、Lint、单元测试、仪器测试、设备测试、基准或真实音乐播放联调。
- 初版以补丁交付；本轮用户进一步授权继续完善并合并到 PR #7 的目标分支。代码提交及合并提交使用 `[skip ci]`，遵守暂不编译、测试的要求；合并状态以 PR 记录为准。
- 此前 PR 的构建/测试通过记录只属于旧基线，不能作为新增歌单功能的通过记录。仓库工作流和分支保护设置保持原样。

## 一、现有结构与修改位置

Alpha23 已有 `SourceRepository`/`SourceHttpClient` 音乐源配置与受限 HTTPS 传输，`SourceLocator` 的稳定远程身份，`SourcesScreen` 的搜索/收藏，以及经 `MainViewModel`、`PlayerConnection`、`PlaybackService` 进入 Media3 的在线播放链路。此次补丁复用这些层。

既有 `PlaylistRepository` 以 `UserPlaylist.mediaIds` 对本地 `Song.id` 查找曲目，并在解码时去重。它不能完整表达远程歌曲元数据、缺失占位和重复位置。因此公开歌单采用独立的版本化快照存储，仍汇入同一个 Media3 队列。

| 文件 | 作用 |
| --- | --- |
| `sources/SourcePlaylistModels.kt` | 歌单快照、请求会话、带绝对位置的详情项、分页结果、本地副本、分享链接解析。 |
| `sources/SourcePlaylistProtocol.kt` | 公开状态/完整清单验证，ID 窗口映射，不可用占位，有界文字清理。 |
| `sources/SourceRepository.kt` | `openPlaylist`、`playlistPage`、`playlistSession`、`ensurePlaylistSource`；保留即时 URL 解析并细分可跳过与服务错误。 |
| `sources/SourcePlaylistRepository.kt` | 独立的本地完整快照存储，严格解码、原子覆盖、容量限制和损坏保护。 |
| `ui/SourcePlaylistsViewModel.kt` | 页面状态、分页、准备完整歌单、请求取消、来源变更隔离、本地提交边界、一次队列交接。 |
| `ui/SourcePlaylistsScreen.kt` | 公开歌单导入、详情、加载更多、整单操作、进度、重试、取消及本地副本管理。 |
| `ui/SourcesScreen.kt` / `ui/AcgPlayerApp.kt` | 第三个公开歌单页签与应用级批量播放回调。 |
| `playback/SourceMediaItems.kt` / `ui/MainViewModel.kt` | 后台准备整张歌单的 MediaItem，再在主线程一次交接给控制器。 |
| `playback/PlayerConnection.kt` | 批量替换/追加、连接前命令顺序与容量、连接失败反馈。 |
| `playback/SourceMediaDataSource.kt` / `PlaybackService.kt` / `PlaybackStateStore.kt` | 每个队列位置的临时请求身份、明确不可用歌曲的有界跳过及恢复时重建临时身份。 |
| `ui/NowPlayingScreen.kt` | 显示歌曲跳过/全部不可用等非致命播放说明。 |

上述 Kotlin 文件的共同前缀为 `modern-app/src/main/kotlin/top/geek_studio/chenlongcould/musicplayer/`。

## 二、为什么不直接循环默认的 playlist/track/all

上游 [`playlist_track_all.js`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/playlist_track_all.js) 的真实行为是：默认 `limit=1000`、`offset=0`；先取当前歌单详情，然后对 `trackIds.slice(offset, offset + limit)` 请求歌曲详情，最后只返回歌曲详情结果。源码并没有把原清单/总数附到最终响应，也没有按原位置补齐缺失结果。

只把 `songs` 累加会引入三个错误：歌曲被省略时游标前进不足；返回数组乱序时歌单顺序改变；翻页期间服务器端歌单被编辑时，后续页的 offset 可能对应不同位置。

本补丁采用以下明确契约：

1. `/playlist/detail?id=...&s=0` 返回歌单的公开状态、ID、总数和完整 `trackIds`。
2. 验证 `privacy` 明确为数值 0、返回歌单 ID 与输入一致、`trackCount == trackIds.size`。没有公开状态、列表被截断或计数不一致时，给出错误而不伪装成完整导入。
3. 固定这份有序清单，按最多 100 个原始位置分页。
4. 对该窗口的唯一 ID 调 `/song/detail?ids=...`。网络请求可去重，同一个 ID 的多个歌单位置仍全部恢复。
5. 对响应按 ID 建索引，再按原窗口逐个生成 `SourcePlaylistEntry`。多余、重复或不匹配的响应 ID 作为协议错误；缺失详情则为占位。
6. `nextOffset = min(offset + limit, total)`；是否还有下一页只取决于这个游标与快照总数。一页全部不可用也会正常前进。

上游 [`song_detail.js`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/song_detail.js) 注释要求单次不超过 1000 首；客户端使用 100 个位置/页，也保留原传输层每响应 2 MiB、超时、重定向和 JSON 深度限制。超过传输上限会明确失败，不会静默返回一个缩短的歌单。刷新才重新读取云端顺序；该快照不保证描述/权限在远端仍未变化。

## 三、页面操作与整单语义

入口：**音乐源 → 公开歌单**。

可输入数字 ID，或 `music.163.com`、`y.music.163.com`、`m.music.163.com` 的完整歌单 URL；支持 `/playlist`、`/m/playlist` 和旧式 `/#/playlist`。输入中有且只有一个完整链接时，可从分享文本提取。拒绝重复 ID 参数、非歌单路径、其他主机、含用户信息/端口的 URL；短链接需要用户先展开。客户端只抽取 ID，不向用户粘贴的地址发请求。

读取歌单先展示首个最多 100 个位置；「加载更多」逐页追加详情，列表使用原位置作 key。保存副本打开时，全部条目已在本地，只按每页 100 个位置逐步显示，无需访问来源。

整单准备读取的资料与当前展开的行数分开维护：保存、播放或追加结束后，不会自动把一万行全部展开。后续「加载更多」可以直接展示已经读取的资料。大列表拼接在后台执行，Compose 按可见条目数索引原列表，不在每次进度更新时复制整个已展开前缀。操作进度、取消、重试及可关闭的结果提示固定在列表外底栏，滚动到歌单后部仍可操作。

保存、整单播放、追加队列都会补齐尚未读取的页。中途失败保留已读取资料以供重试；在最终提交前不改动旧副本或播放队列。空歌单允许保存。没有可入队曲目时显示原因，不清空已有队列。

整单播放从首个可入队位置开始，关闭随机播放并退出单曲循环，按原顺序播放。追加只执行一次批量 `addMediaItems`，顺序/重复位置保留，已有播放位置与模式保持；空队列沿用播放器的入队启动行为。

## 四、不可用歌曲与权限

| 情况 | 行为 |
| --- | --- |
| `/song/detail` 没返回某个请求 ID | 为该位置保留不可用占位，不减少分页游标。 |
| 只有 ID、缺少有效标题等必要资料 | 保留该位置和原因，整单操作略过。 |
| `privilege.st < 0` | 保留已知元数据，标记暂不可用。 |
| 没有 privilege 或歌曲需付费 | 不仅凭 `fee` 判断；实际播放时由 URL 解析结果决定。 |
| 有效 URL 与对象类型的 `freeTrialInfo` | 使用接口允许的试听内容并标记试听。字符串 `"null"` 不再误认为试听。 |
| 精确匹配歌曲的 URL 明确为 null/空值，或单曲明确 401/403/404 | 作为不可用；运行中的有序队列可有界跳过。 |
| 播放响应数量异常、ID 不匹配、缺字段、非整数/超范围状态码 | 作为协议错误；不据此跳过歌曲。 |
| 超时、断网、限流、5xx、未知业务/协议错误、来源停用/变更 | 保留错误等待处理，不连续吞掉后宣告整单播放成功。 |
| 取消或线程中断 | 保持取消语义，不计为不可用歌曲。 |

每首歌仍以 `acg-source://<source UUID>/<track ID>` 为稳定身份。播放时才请求 `/song/url/v1?id=...&level=standard&unblock=false`，校验歌曲 ID、状态及 HTTPS 地址，随后才交给音频数据源。不存在跨源找同名歌曲、调用匹配/解锁接口、自动降级权限或保存签名 URL 的路径。

单曲 URL 请求要求恰好一个结果且 ID 精确一致；顶层与单曲状态码只接受范围内的整数，拒绝 `JSONObject.optInt()` 会隐式转换的字符串、浮点数与溢出值。JSON 目录在将缺失曲目判为不可用前，也重新核对来源配置，防止来源变化被误报成歌曲下架。

客户端不发送 Cookie，但服务端可能配置 `NETEASE_COOKIE`；公开状态必须由返回字段显式确认。服务端仍应按 [第三方来源说明](THIRD_PARTY_SOURCES.md) 关闭通用解锁，使用其合法可访问的资源。

## 五、取消、提交、顺序与来源隔离

请求使用独立 Job 和递增 generation。离开页面/页签、返回、修改输入、切换来源、取消及来源配置变化，会取消准备阶段并使旧结果失效。`SourceHttpClient` 原有断开阻塞连接的取消路径继续复用；页内映射、完整加载和后台 MediaItem 构建也检查取消。

在线会话捕获完整的 `MusicSource` 配置，请求前后重新确认该来源未改变、停用或删除。新建同名或相同 URL 的来源有新的 UUID，不会自动接管旧歌单。保存键是 `source UUID + playlist ID`，曲目身份是 `source UUID + track ID`。

队列准备包含后台构建 MediaItem，完成后再次检查来源和 generation，再无挂起地执行一次回调。没有另起一个脱离歌单 Job 的后台任务在取消后继续播放。

本地保存/删除存在一个短暂的最终提交阶段。准备阶段可以取消；进入完整快照的原子写入后，写入会完成，不把已经提交的结果误报成“取消成功”。离开页面不允许旧操作回写到新页面；最终结果可以在本地副本列表查看。该边界只用于本地持久化，不用于继续网络请求或延迟入队。

播放队列中的同一首歌可以出现多次，因此运行时错误/试听状态不能只按 mediaId 缓存。补丁为远程 MediaItem 的每个队列位置生成临时请求身份，结合请求序号和 Media3 period 识别当前错误；临时身份不取代稳定 SourceLocator、不持久化，队列恢复时重新生成。

Media3 默认的会话时间线传输不包含 `localConfiguration`，因此同一临时身份同时放入 MediaMetadata extras，与 Session extras 双重匹配。控制器切到另一个相同 mediaId 的位置时，不会沿用前一个位置的试听或错误状态。

仅当前播放位置的明确 `UNAVAILABLE` 可触发跳过，且需要当前仍有播放意图。重复播放不会形成不可用歌曲的无限循环：以队列位置而非歌曲 ID 记录失败，遍历到没有未尝试的后续位置时暂停并给出说明。连接准备期间以 FIFO 保留最多 32 个操作、20,000 个待提交条目，超过时明确拒绝新操作。首次连接失败或连接后断开都会清空待处理内容、拒绝新的整单提交并显示错误；本次不实现自动重连，提示重新启动应用。

冷启动期间先恢复已有队列，再释放这批 FIFO 操作，避免尚未恢复时的空时间线使「追加」覆盖旧队列。恢复完成标记在已排队的时间线通知之后发布；空快照同样结束等待。恢复错误、连接断开或超过 30 秒等待上限会明确失败并清空待提交操作，迟到的就绪通知不会重新执行它们。服务端还用队列 generation 拒绝旧恢复结果，避免其他控制器的新操作完成后又被旧快照覆盖。

## 六、本地存储边界

独立的 `acg_source_playlists` DataStore 保存完整版本化 JSON。每张快照必须 `entries.size == trackIds.size`，每项 position/track ID 必须与原清单一致，非空歌曲还必须具有相同来源 UUID。保留重复位置和不可用占位。

每次编辑先严格解码已有数据；文件损坏、未知版本或不合法条目会报错并保留原数据，不用空库覆盖。文本校验与网络清理对齐，截断不破坏 UTF-16 代理对，避免包含 emoji 的正常标题导致整张歌单无法保存。

| 项目 | 限制 |
| --- | --- |
| 每页 | 100 个原位置 |
| 每张歌单 | 10,000 个位置 |
| 保存数量 | 50 张歌单 |
| 合计保存位置 | 20,000 个 |
| 序列化 JSON | UTF-8 8 MiB |
| 标题、作者、歌手、专辑 | 每字段 1024 UTF-16 单元，保留完整代理对 |
| 歌单说明 | 4096 UTF-16 单元 |
| 不可用原因 | 256 UTF-16 单元 |

只保存歌单/歌曲身份、顺序、文字资料、时长和时间戳；排除音频 URL、远程封面 URL、来源地址和账号凭据。保存的是资料副本，不是离线音乐文件。

## 七、验证状态和后续验收清单

本次仅进行源码阅读、跨文件调用核查和补丁文本检查。以下是后续获准执行时的验收场景，**本次未运行**：

1. 0、1、99、100、101、1000、1001、10000 个位置的分页；末页与超限行为。
2. 歌曲详情乱序、整页为空、少返回一首、重复/窗口外响应 ID、只有 ID 的歌曲、重复原位置。
3. 导入过程中远端插入/删除歌曲；固定快照稳定，刷新产生新快照。
4. 隐私歌单、缺少公开标志、`trackCount` 不匹配、匿名权限不足、链接/短链接解析。
5. 慢网取消、请求返回瞬间取消、快速切换来源、来源重命名/改地址/停用/删除、退出歌单页面。
6. 多页整单准备中途失败，不覆盖旧副本、不修改队列；重试从保留的游标继续。
7. 数据存储不可写、损坏/版本不符、容量超限、最终原子提交与取消竞争；原文件保留。
8. 追加时已有曲目正常播放、暂停、结束、服务连接中/恢复中/失败；恢复超时与迟到通知；同一歌曲多次出现及跨源同 ID。
9. 合法完整播放与试听、歌曲临时下架、连续/全部不可用、重复模式、网络错误/限流；跳过不会循环或恢复用户暂停的播放。
10. 保存后冷启动、来源缺失时离线分页、队列恢复、临时 URL 过期后重新解析。

本补丁没有运行通过的声明，也没有实机性能提升的测量结论。新增功能需要上述场景的实际验证后再作为已验收版本发布。

`SourceRepositoryNeteaseInstrumentedTest.kt` 中的既有成功夹具与错 ID 断言已经同步到严格单结果契约；这只是源码修改，本次没有执行该测试。

## 八、获取源码与变更范围

初版下载补丁仍以 `865aba0e` 为基线。本轮继续完善后的完整源码以 [PR #7](https://github.com/AugustToko/ACG-Player-X/pull/7) 的提交及合并记录为准；需要本轮全部变更时，应使用合并后的仓库源码，不再把初版补丁重复应用到它上面。

代码提交和合并提交包含 `[skip ci]`，没有修改或关闭仓库工作流，也没有更改分支保护。版本仍为 Alpha23，本轮不产生新 APK 或测试通过记录。

## 九、上游依据

- [playlist_track_all.js](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/playlist_track_all.js)：默认 1000、原位置切片、最后只返回歌曲详情。
- [playlist_detail.js](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/playlist_detail.js)：歌单详情请求。
- [song_detail.js](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/song_detail.js)：按显式 ID 取歌曲详情。
- [playlist_create.js](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/playlist_create.js)：0 为公开、10 为隐私。
- [song_url_v1.js](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/song_url_v1.js)：按音质/权限解析地址，`unblock=true` 另有匹配分支，本补丁明确关闭。
- [util/option.js](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/util/option.js)：服务端账号配置边界。
- [官方接口文档](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/public/docs/home.md)：歌曲费用、privilege、试听字段说明；默认分页条数以真实模块源码为准。
- [Media3 1.11.0 ExoPlaybackException](https://github.com/androidx/media/blob/1.11.0/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/ExoPlaybackException.java)、[MediaItem](https://github.com/androidx/media/blob/1.11.0/libraries/common/src/main/java/androidx/media3/common/MediaItem.java)、[MediaControllerImplBase](https://github.com/androidx/media/blob/1.11.0/libraries/session/src/main/java/androidx/media3/session/MediaControllerImplBase.java)：错误所属 period、队列位置标识传递及断连命令行为的静态依据。
