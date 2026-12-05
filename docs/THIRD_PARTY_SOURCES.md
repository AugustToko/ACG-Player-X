# 第三方音乐源与网易云兼容 API

第三方源让 ACG Player X 在本地 MediaStore、SAF 音乐之外，连接用户自行配置的音乐服务。播放器继续使用同一个 Media3 播放服务、队列和系统媒体控件；每个在线曲目都有独立的来源身份。

歌单补丁接口复核日期：**2026-12-05**。本文会区分源码已实现的能力、上游接口提供的能力和仍需联调的部分。

## 1. 本轮范围

- 添加、管理和启停来源，不预置公共 API 服务器。
- 支持网易云兼容 API，以及用户自己的 JSON 音乐目录。
- 网易云采用客户端匿名访问，提供搜索、公开歌单导入、分页浏览、本地歌单副本、整单播放、追加队列、播放地址解析和普通 LRC 歌词。
- 队列保存稳定的来源及曲目身份，播放时再解析网易云临时音频地址。在线曲目仅保存本地封面 URI，恢复旧队列时也会跳过远程封面。
- 账号登录、二维码授权、账户歌单同步和逐字歌词不属于本轮实现范围。

在线源是有限的协议配置，不接受可执行 JavaScript、动态代码或远程插件包。服务地址应来自用户自己的部署或其信任的提供方。

### 在线收藏

在搜索结果或正在播放页点星标，再从「音乐源 → 在线收藏」打开。收藏按最近添加排序，可从指定歌曲开始播放，也可以点「播放可用歌曲」连续播放所有已启用来源的收藏。切换到其他页面再返回时会保留页签和列表位置。

收藏保存在本设备，最多 2,000 首，序列化数据上限为 2 MiB。每条记录保存来源 UUID、曲目 ID、标题、歌手、专辑和时长。播放时重新解析音频地址，收藏列表用占位封面。来源停用时会保留条目，重新启用即可播放。移除来源后仍可取消收藏。重新创建的来源会获得新的 UUID。

### 公开歌单

从「音乐源 → 公开歌单」选择网易云兼容 API 来源，粘贴歌单数字 ID 或完整的网易云歌单链接。支持普通 `/playlist?id=...`、`/#/playlist?id=...` 和移动端 `/m/playlist?id=...`。完整分享文本中只有一个这样的链接时也可提取；短链接需要先由用户展开。输入链接仅用于提取 ID，客户端所有接口请求仍发往选定来源。

只有返回 `privacy=0`、ID 匹配且 `trackCount` 与完整 `trackIds` 数量一致的歌单会被接受。先固定所有歌曲 ID 的顺序，再以每页最多 100 个位置调用 `/song/detail`。详情缺失或明确不可用的歌曲保留原编号；重复歌曲位置也保留。歌单在服务器端发生编辑时，当前浏览仍基于打开时的快照，点「刷新歌单」才读取新顺序。

「整单播放」「追加队列」「保存到本机」都会先读取完整元数据；失败或准备阶段取消不会提交半张歌单。整单播放关闭随机并退出单曲循环，追加按当前队列末尾顺序加入且保留现有播放状态。播放时仍逐首检查实际权限，许可试听会显示为试听，明确不可用的歌曲可跳过；网络故障、限流或来源变更不会被当成版权不可用而连续跳过。

本地副本只保存身份、顺序、文字资料及不可用占位，不下载音频，也不保存临时媒体 URL、远程封面 URL 或账号凭据。支持单张最多 10,000 个位置、最多 50 张歌单、合计最多 20,000 个位置及 8 MiB 序列化数据。超限会明确拒绝，不会悄悄截断。来源停用或删除后仍能离线翻页查看、删除副本；新建的同名来源不会自动接管旧副本。

具体实现、取消边界、接口差异及未运行的验证场景见 [Alpha23 公开歌单补丁说明](NETEASE_PLAYLISTS_ALPHA23.md)。本次歌单补丁遵照要求**未运行编译或测试**；前轮 Alpha23 的通过记录不代表本次补丁已通过运行验证。

## 2. 配置服务地址

网易云源填写 **API 服务根地址**，例如：

```text
https://music.example.com/
https://example.com/music-api/
```

第二个例子表示反向代理把服务放在 `/music-api/` 下。请求必须保留这个路径前缀，例如访问 `https://example.com/music-api/cloudsearch`，不能退回主站的 `/cloudsearch`。

这是兼容桥接 API 的地址，不是网易云官网地址，也不是单曲分享链接。配置名称只用于在应用中区分来源。

来源配置包含 UUID、1–80 字符名称、类型（`NETEASE` 或 `JSON_CATALOG`）、服务地址和启用状态，最多保存 32 个来源。源 ID 在重命名或同服务地址迁移时保持稳定；既有来源不能更换协议类型，重新创建来源会获得新的身份。

地址转换为 ASCII 后最多 8,192 字符，全部来源的序列化配置最多 128 KiB。超过限制会在提交前报告错误，避免写入后无法重新读取；读取错误也不会自动清空既有配置。

应用维持现有的 HTTPS 网络策略。使用局域网自建服务时，也应配置具有可验证证书的 HTTPS 入口；本轮不增加明文网络例外，不忽略证书校验。地址中不应附带用户名、密码、Cookie、查询参数或片段。

JSON 目录源填写目录 JSON 文件的完整 HTTPS 地址，其数据格式见下节。

## 3. JSON 音乐目录

目录格式与当前实现的字段和限制保持一致，适用于用户自己托管、已经拥有播放权限的音乐资源。它不是网易云 API 的返回格式。

```json
{
  "schemaVersion": 1,
  "tracks": [
    {
      "id": "my-original-track-001",
      "title": "自己的音乐作品",
      "artist": "作者",
      "album": "作品集",
      "durationMs": 183000,
      "url": "https://media.example.com/audio/original-001.mp3",
      "artworkUrl": "https://media.example.com/art/original-001.jpg",
      "lyrics": "[00:00.00]前奏\n[00:12.50]第一句歌词"
    }
  ]
}
```

示例域名仅用于说明格式，不是随应用提供的音乐服务。

| 字段 | 要求 |
| --- | --- |
| `schemaVersion` | 必须为数字 `1`。 |
| `tracks` | 曲目数组，最多 2,000 首。 |
| `id` | 必填、稳定、在该目录中唯一，最多 256 字符；更新音频或元数据时保持相同 ID。 |
| `title` | 必填、非空，最多 1,024 字符。 |
| `url` | 必填，完整 HTTPS 音频地址。 |
| `artist`、`album` | 可选文本，各最多 1,024 字符。 |
| `durationMs` | 可选非负整数，单位为毫秒，上限为 30 天；缺省时表示尚未获得时长。 |
| `artworkUrl` | 可选，完整 HTTPS 图片地址。 |
| `lyrics` | 可选，内联 LRC 文本，每首最多 128 KiB。 |

整个目录响应最多 2 MiB、JSON 嵌套最多 64 层，重复曲目 ID、无效字段和不支持的媒体地址会报告错误。相对音频路径、`http://`、`file://`、Cookie 和自定义请求头不属于这个格式。目录 URL 自身也不能携带查询参数或片段。

`url` 应指向播放器能够直接解码的音频文件，例如 MP3 或 FLAC。本轮不约定 HLS（`.m3u8`）、DASH（`.mpd`）和需要额外授权请求头的媒体流；仅提供一个 HTTPS 地址不意味着该媒体格式已经受到支持。

JSON 目录在客户端筛选，不需要服务端实现搜索接口。目录适合中小型自托管音乐库；2,000 首上限不是通过音频文件大小计算，音频内容由播放器在播放时请求，不会随目录整体下载。

目录使用 60 秒的短时内存缓存，单个仓库实例最多保留 4 份。刷新连接测试会重新请求目录；它不是离线音频缓存，进程重建或目录过期后仍需访问服务器。

“测试连接”会对 JSON 源实际下载并验证目录格式；对网易云源执行一次 `cloudsearch` 搜索（关键词 `ACG`，最多 1 条）。通过连接测试表示该接口可达并返回可解析内容，不代表每首歌可播放，也不代表用户拥有完整播放权限。

## 4. 网易云接口契约

本轮客户端通过用户填写的服务地址调用以下接口：

| 用途 | 路径与参数 | 处理原则 |
| --- | --- | --- |
| 搜索单曲 | `/cloudsearch`：`keywords`、`type=1`、`limit`、`offset` | 分页加载；从返回歌曲对象提取标题、歌手、专辑、时长和封面。 |
| 公开歌单快照 | `/playlist/detail`：`id`、`s=0` | 读取公开状态、元数据、总数和完整 `trackIds`；不依赖可能不全的 `tracks`。 |
| 固定顺序的歌曲详情分页 | `/song/detail`：`ids` | 从快照按 `offset/limit` 取最多 100 个位置，再按 ID 映射回原位置；缺失项仍消耗原位置。 |
| 解析音频地址 | `/song/url/v1`：`id`、`level=standard`、`unblock=false` | 播放前解析；HTTP 成功不等于歌曲可用，仍检查业务结果和 URL。 |
| 获取普通歌词 | `/lyric`：`id` | 使用 LRC 内容；歌曲没有歌词时应保留正常播放能力。 |

接口调用应携带明确的超时、响应大小和结果数量限制。快速修改查询时取消或忽略旧请求，不能让先发后到的响应覆盖当前结果。搜索结果不会为了显示列表而逐首请求音频 URL。

某些网易云结果仍返回 HTTP 图片或音频地址。当前实现只对 `music.126.net`、`music.163.com` 及其子域名尝试使用等价 HTTPS 地址；其他 HTTP 资源被拒绝，不允许降级到明文。目标 CDN 的 HTTPS 可达性仍需在线验证。

曲目身份包含源 ID 和服务曲目 ID，避免两个来源使用相同数字 ID 时发生收藏、历史或播放队列冲突。网易云播放 URL 是可过期的临时信息，不作为曲目的持久身份。

`/playlist/track/all` 的源码默认读取 1000 首，并支持 `limit/offset`，但它每次都重新读取服务器端的当前歌单再请求歌曲详情，且只返回后一次详情响应。为了在远端歌单编辑、详情缺失或乱序时保持完整顺序，本次客户端直接分页请求已固定的 ID 窗口；不把每页返回的 `songs.size` 当作下一页游标，也不依赖该接口默认上限。

### 上游支持但本轮尚未接入的能力

以下只说明后续扩展的上游契约，不代表当前应用已经提供对应界面：

| 能力 | 上游接口 |
| --- | --- |
| 逐字歌词 | `/lyric/new?id=...`。 |
| 二维码授权 | `/login/qr/key`、`/login/qr/create`、`/login/qr/check`。 |
| 登录状态 | `/login/status`。 |

若后续接入二维码授权，`800/801/802/803` 分别对应过期、待扫码、待确认和授权成功。需要按源隔离会话、离开页面取消轮询并妥善保护 Cookie；本轮不会保存或导入网易云账户凭据。

## 5. 自建网易云兼容服务

### 参考实现

本轮参考 [NeteaseCloudMusicApiEnhanced/api-enhanced](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced)。核实时仓库未归档，`package.json` 为 `4.41.1`，最新公开 Release 为 [v4.41.1](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/releases/tag/v4.41.1)，最近仓库推送时间为 2026-11-22（UTC）。这些是核实时状态，不代表应用运行时自动跟踪最新上游。

原始 [Binaryify/NeteaseCloudMusicApi](https://github.com/Binaryify/NeteaseCloudMusicApi) 的 GitHub 仓库已于 2024-04-16 归档。Enhanced README 仍提到原项目的 npm 渠道，因此不将 GitHub 归档表述为其所有发布渠道彻底停止。

客户端采用兼容接口，并未把 Enhanced 的 Node.js 服务或逆向实现打包进 APK。其他兼容服务器是否可用，仍取决于其实际端点、上游策略和返回格式。

### 部署设置

按照 [上游 README](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/README.MD) 使用 **Node.js 22 或更高版本**。上游 `package.json` 的 `engines` 仍写着 `>=12`，与 README 不一致，部署时应采用较新的要求。推荐固定经自己验证的版本，并在 HTTPS 反向代理后暴露服务。

为确保客户端遵循网易云实际返回的曲目权限，部署环境中显式配置：

```dotenv
ENABLE_GENERAL_UNBLOCK=false
ENABLE_PROXY=false
ENABLE_RANDOM_CN_IP=false
```

不要在客户端请求中开启 `unblock=true`，也不要接入自动匹配其他平台曲目的解锁端点。

这里有一项已核实的上游文档差异：README 的环境变量表将 `ENABLE_GENERAL_UNBLOCK` 默认值列为 `true`，但当前 [`.env.prod.example`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/.env.prod.example) 实际写为 `false`，[`server.js`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/server.js) 仅在环境变量严格等于字符串 `"true"` 时进入通用解锁分支。显式设置 `false` 可以避免依赖文档或镜像默认值。

本轮采用匿名访问，部署方应确认没有通过 `NETEASE_COOKIE` 环境变量向所有访问者共享自己的账户会话。应用目前不提供 Cookie 配置入口，也不承诺匿名请求能够播放所有歌曲。

本次工作没有创建或部署上述服务器，也没有配置用户账户。填写地址后仍需要执行真实服务联调。

## 6. 权限、失败状态与数据边界

- 搜索返回一首歌曲，不代表匿名用户拥有它的完整播放权限。会员、版权、地区、账户状态和上游风控都可能影响响应。
- `url=null`、业务错误码、试听信息、网络失败和服务不可达是不同状态，不能把它们都显示为“没有歌曲”。
- 不从其他平台自动替换不可播放的歌曲，不绕过付费或版权校验；只使用配置服务按实际权限返回的资源。
- 禁用或移除源后，该源的历史队列项目可能无法重新解析。保留曲目身份比将其误识别成本地歌曲更合适。
- 网络目录、标题、歌词及图片地址均视为远端数据，受大小和协议限制；不作为代码执行。
- 不将登录凭据写入日志、曲目标题、分享地址或普通目录 JSON。账号授权是后续单独设计的能力。

原生 Android HTTP 客户端不受浏览器 CORS 检查约束；反向代理、证书、服务端认证和上游可达性仍然会影响连接。不要为了排查原生客户端连接问题而无条件扩大服务端公开访问范围。

## 7. 上游来源与许可

本轮接口参考来源：

| 内容 | 精确来源 |
| --- | --- |
| 搜索参数 | [`module/cloudsearch.js`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/cloudsearch.js) |
| 播放地址与音质参数 | [`module/song_url_v1.js`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/song_url_v1.js) |
| 普通歌词 | [`module/lyric.js`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/lyric.js) |
| 分页读取歌单 | [`module/playlist_track_all.js`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/playlist_track_all.js) |
| 完整歌单 ID 清单与按 ID 详情 | [`module/playlist_detail.js`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/playlist_detail.js)、[`module/song_detail.js`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/song_detail.js) |
| 公开状态与歌曲权限字段 | [`module/playlist_create.js`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/module/playlist_create.js)、[`public/docs/home.md`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/public/docs/home.md) |
| 二维码状态及轮询示例 | [`public/qrlogin.html`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/public/qrlogin.html) |
| 部署与环境配置 | [`README.MD`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/README.MD)、[`.env.prod.example`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/.env.prod.example) |
| HTTP 请求和响应包装 | [`server.js`](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/server.js) |

Enhanced 的 [LICENSE](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced/blob/main/LICENSE) 为 **MIT**，保留 `Copyright (c) 2013-2022 Binaryify`。如果后续直接复制上游实质代码或分发其服务，应保留所需版权及许可文本。本轮只是依据接口实现客户端，没有将上游服务代码复制进应用。

ACG Player 的许可继续以本仓库 [`LICENSE.txt`](../LICENSE.txt) 为准。接口实现的开源许可不授予音乐内容的分发或播放权。

## 8. 验证范围

此次网易云研究完成了 GitHub 仓库状态、上游源码、请求参数、二维码示例和许可的静态核查。没有登录网易云账户，没有连接用户实际自建服务，没有进行真实歌曲的在线播放或音质验证。

本地核心测试与传输夹具结果、独立编译和未完成的应用门禁记录在 [MODERN_SOURCES_VALIDATION.md](MODERN_SOURCES_VALIDATION.md)。

客户端的有界请求、分页和按需 URL 解析是减少多余工作及资源消耗的设计措施；尚无本轮实机性能数据，不据此宣称启动时间、帧率、耗电或内存占用已经提升某个百分比。

配置真实服务后，应验证：路径前缀、HTTPS 证书、中文搜索与分页、合法可播放曲目、不可播放/试听曲目、缺失歌词、慢响应与断网、切换来源、队列恢复和过期 URL 重取。编译或本地 fixture 验证不能替代这些在线及设备场景。
