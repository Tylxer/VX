# 朋友圈「已导出预览」R96 第二轮改动 · 装机前只读交叉复核

- 复核对象：按成员/时间分组 + 视频支持（预览页第二轮）
- 复核方式：**只读**。不落码、不跑 gradle、不碰 adb、不改任何开关/配置/既有文件。
- 复核时间：2026-11-29
- 复核者：moments-preview-r96-review（独立子代理，非主会话）

## 复核点骨架

- V1 视频识别与导出命名对齐
- V2 分组逻辑
- V3 adapter 契约
- V4 播放器生命周期
- V5 只读性
- V6 单测与变异有效性
- V7 分包/档位/红线
- V8 反向判据

---

## 复核对象与基线（先定坐标）

- 改动面（`git diff --stat` 独立核验）：`feature/MomentsExportPreviewPage.kt`（268 → 498 行）+ `feature/MomentsExportPreviewTest.kt`（215 → 321 行）+ 台账 `docs/派发审计台账.md`（文档）。`MomentsLogic.kt` / `Rows.kt` / `UiKit.kt` **本轮未改**。
- ⚠️ 阅读期间源码又被改了一处（23:17:49 加入 `playingDialog` 单例守卫，文件 498 → 508 行），本复核以 **508 行的当前工作树** 为准；APK mtime `23:18:21` **晚于**该修改，故构建产物覆盖当前源码（台账写「23:16:18 新产物」与实际 mtime 不符，属记录偏差，见 V6）。
- 测试产物独立核对（**未复跑 gradle**，只读既有报告）：`TEST-…MomentsExportPreviewTest.xml` → `tests=20 failures=0 errors=0`（23:16:07）；全量 71 个类 `1285 / 0 / 0 / 0`（23:16:09）。数字与台账一致。

---

## V1 视频识别与导出命名对齐

**结论：对齐，通过。**

1. 扩展名集合逐字一致：`MomentsExportPreviewPage.kt:46` `VIDEO_EXTS = setOf("mp4","mov","m4v")` ↔ `MomentsLogic.kt:873` 同值。`MomentsLogic.CT_EXT`（:874-878）里视频只有 `video/mp4→mp4`、`video/quicktime→mov`、`video/x-m4v→m4v`，其余 CT 一律落 `extFromContentType()==""` → `extOfKind(VIDEO)="mp4"`（:886）⇒ **导出侧可能产出的视频扩展名 ⊆ 预览侧的集合**，不存在「导出了但预览不认」。
2. 实际调用点更窄：`MomentsExport.kt:1521` 是唯一的视频落盘点，且 `contentType` 传 `null`、`index` 固定 `0` ⇒ 真实文件名恒为 `vid_<snsId>_0.mp4`。`.mov/.m4v` 属防御性冗余，无副作用。
3. 前缀 + 序号守卫（:136-141）：先 `startsWith("img_${id}_"/"vid_${id}_")` 再 substring。`vid_12_0`（snsId=1 场景，缺结尾下划线）被挡；`vid_1_.mp4`（空序号）被 `seq.isNotEmpty()` 挡；`vid_1_abc.mp4` 被 `all{isDigit()}` 挡。三例同在一个用例里（测试 :221-233）。
4. 扩展名大小写：`extOf` 做 `lowercase()`（:220-221）⇒ `vid_8_0.MP4` 能认（测试 :248-256）。反向（`VID_8_0.mp4` 大写前缀）不认，但导出侧恒写小写 `vid`，不会出现。
5. 同 id 图/视互不污染：先按扩展名分 `imgFiles`/`vidFiles` 两桶（:108-109），再各自按 `img_`/`vid_` 前缀归属 ⇒ 天然隔离（测试 :235-246 断言 1 图 1 视）。
6. 负 snsId（真机常态 `-3447438253133393222`）：前缀是字符串拼接 `vid_-3447…_`，序号仍为纯数字 ⇒ 命中；txt 侧 `parseExportedId`（:179-194）已吃负号（测试 :38-54 覆盖 txt，视频侧同构、无独立用例，属可接受的最小缺口）。
7. 残留（P3，非本轮引入）：`VIDEO_EXTS` 是从 `MomentsLogic` **私有常量**复制过来的，两边无共享符号 ⇒ 将来导出侧加 `webm/3gp` 会出现「导出有、预览无」的静默退化。建议后续把该集合提成 `MomentsLogic` 的 `internal` 常量被引用，而不是复制。
8. 已排除的伪风险：`img_<id>_<i>.mp4` 这类"图前缀+视频扩展名"文件名，导出侧不可能产出（前缀由最终扩展名决定，`fileNameFor:893-897`），故预览只收 `vid_` 前缀不会漏。

[DONE V1]

---

## V2 分组逻辑

**结论：符合「成员外层 / 时间内层 / 最新在前」，通过。**

1. 外层成员：`groupByUser`（:144-152）先 `groupBy { userDir }`，再对每组 `sortedWith(compareByDescending{dayDir}.thenByDescending{snsId})`，最后组间 `compareByDescending{latestDay}.thenBy{displayUser}`。Kotlin `sortedWith` 稳定 ⇒ 同 latestDay 同显示名的顺序确定，不会每次进页面抖动。
2. 内层时间：`rebuild()`（:293-308）依赖「同一 dayDir 在组内连续」这一前提，用 `while` 扫连续段生成 `Day(day,count)` + 若干 `Item`。该前提由 1 的排序保证；**耦合点**：若有人删掉 `groupByUser` 里的 dayDir 排序，表现是「同一天出现多个日期小节」，不会崩，属可观测退化而非静默错误。
3. 语义字段：`dayCount` 用 `distinct()`（:88）正确；`latestDay = moments.firstOrNull()`（:89）在倒序前提下正确；`videoCount = sumOf{videos.size}`（:90）正确。成员行副标题 `N 天 · M 条 · 最新 …`（:331-333）三处同源、互不矛盾。
4. 折叠只影响展示：`collapsed`（:290）只在 `rebuild()` 里 `continue` 跳过该组的 Day/Item 行（:297）；顶部统计来自 `ScanResult`、成员副标题来自 `UserGroup`，都不读 `rows` ⇒ **折叠不改变任何计数**。
5. `prettyDay`（:155-161）：严格 `length==15 && [10]=='-' && 后4位全数字`，畸形输入原样返回（测试 :285-290）；不会抛异常（无 `substring` 越界路径：`substring(11)` 前已校验长度 15）。
6. 边缘（P3）：同一昵称不同 wxid（`张三(wxid_a)` / `张三(wxid_b)`）会渲染成**两个同名成员标题**且都只显示「张三」，用户无法区分。概率低（需同备注重名），但正好是用户原抱怨「每行重复昵称」的同型观感，建议后续在 displayUser 撞名时退化为显示 `张三(wxid_a)` 之类可区分形态——本轮不做不算缺陷。
7. 需求达成度：`build()` 头部统计多了「N 位好友」（:283），列表结构 = 成员标题 → 日期小节 → 动态条目，与「按成员/时间分类」逐字对应；行内不再重复昵称（标题只剩正文首句，:344-348）。

[DONE V2]

---

## V3 adapter 契约

**结论：契约自洽，三条崩溃级约束都守住了，通过。**

1. `getViewTypeCount()=3`（:316）与 `getItemViewType` 的 `0/1/2`（:317-321）范围一致，且与 `getView` 的三分支一一对应 ⇒ 不会触 `IllegalStateException("viewTypeCount must be >= 1")` / 类型错配。
2. `convertView` 被忽略（每行新建，:326-357）⇒ 结构上排除了「复用错类型 convertView」这一类问题；代价是性能（见 8）。
3. `getItem(): Any` 返回 `RowItem`：本页**没有**注册 `OnItemClickListener`，`getItem` 只可能被框架的 header/footer 逻辑触碰；返回非 null 不会改变任何既有行为（`getItemId` 用 position，`hasStableIds` 未开）。
4. `isEnabled(Day)=false`（:324）：Day 行由 `Rows.section` 生成，**本身没有 onClickListener**，而本页又没设 `OnItemClickListener` ⇒ 即使事件派发到 Day 行也不会产生动作；`isEnabled=false` 只是顺手去掉按下反馈，无副作用。也确认不会带来视觉变化：`Rows.section` 用 `setTextColor(int)` 平面色（Rows.kt:140-147），不是 ColorStateList，禁用态不会变色。
5. **三类型行全部覆盖 `AbsListView.LayoutParams`**（:352-355，在 `when` 之外无条件执行）—— 这一点是本轮最容易漏、且真机必崩的点（`Rows.baseRow` 自带 `LinearLayout.LayoutParams`，`AbsListView.setupChild` 无条件强转）。Member 走 `Rows.link`（带 LinearLayout LP）、Day 走 `Rows.section`（无 LP）、Item 走 `Rows.link`，三者都被覆盖 ⇒ R1 那个 `ClassCastException` 不会复发。
6. `rebuild()` + `notifyDataSetChanged()` 在主线程点击回调内执行；点击 lambda 捕获的是**行对象** `r.group` / `r.m`（:334、:348），不是 `position` ⇒ 折叠后不会出现「点了 A 成员、收起了 B」的错位。
7. `Rows.section` 自带 `setPadding` 在 ListView 里可用：padding 加在 TextView 自身，ListView 未设 item padding/divider 干扰，仅剩 `dividerHeight=1`（UiKit.kt:128）。
8. 观察项（P3，上一轮已记、本轮未改）：`getView` 每行都新建 `Rows.link` 子树（3 个 TextView + `obtainStyledAttributes` 取水波纹），几百条以上滚动会有分配抖动；数据量级（真机 18 txt）下无感。
9. 容器：ListView 仍放在 Panel 的 `ScrollView`（`Panel.kt` BODY_RATIO 0.62）里、固定 0.52 屏高（:311）。这是**上一轮已被用户真机看到过列表**的同一容器，非本轮新增风险；本轮只把 0.48 调到 0.52，留出成员/日期小节的空间。
10. 观感项（P4）：`Rows.titleTv` 是 `setSingleLine(true)` 且无 ellipsize（Rows.kt:58-64），而 `lineTitleOf` 取正文**整行**不截断（:164-167）⇒ 超长首句会被硬裁而不是显示「…」。不影响功能。

[DONE V3]

---

## V4 播放器生命周期（本轮最大运行风险）

**结论：无「必崩」路径；4 条 P3 观察项，其中 1 条建议真机顺手确认。**

1. `setOnShowListener` 里才 `setVideoPath`（:458-474）：**必要谈不上，但方向正确**。`VideoView.openVideo()` 在 `mSurfaceHolder == null` 时直接 return，靠 `surfaceCreated` 回调再进一次 `openVideo()` —— 所以提前调用也不会崩；放在 onShow 保证「dialog 已 attach 之后至少还有一次 openVideo 的机会」，且 listener 顺序是「先 setOnPreparedListener 再 setVideoPath」，正确。
2. `setOnPreparedListener` 里 `vv.start()`（:461-464）：`onPrepared` 语义上就是 MediaPlayer 已 prepared（`prepareAsync` 完成），此时 `VideoView.start()` 内部走 `isInPlaybackState()` 才真正 `start()`，surface 未就绪不会硬崩 —— 最坏是起播延迟到 surface 建立，属可接受。且 `setVideoPath` 在 onShow 内，dialog 已 attach，surface 通常在首帧前建立。
3. `setOnErrorListener` 返回 `true`（:465-469）是**有意为之且正确**：`true` 抑制 VideoView 内置的「Cannot play video」系统弹窗（返回 `false` 会再叠一个系统框，用户看到两个错误）。回调在创建 MediaPlayer 的线程（本处为主线程），里面调 `UiKit.toast` 安全。
4. `setOnDismissListener` 覆盖退出路径（:477-480）：①「关闭」按钮 —— `setPositiveButton("关闭", null)` 传 null 也会 dismiss；② 返回键 —— `Dialog.cancel()` → dismiss；③ 点外部 —— 默认 dialog 主题 `windowCloseOnTouchOutside=true` → `cancel()` → dismiss。三条都到 `onDismiss` ⇒ `stopPlayback()`。另有兜底：Activity 销毁/窗口拆除时 `surfaceDestroyed` 内 VideoView 自己 `release(true)`，所以「退出后仍在响」在本轮代码里没有可复现路径。
5. 「同时多个播放弹窗」：新增 `playingDialog` 单例守卫（:246 / :443 先 dismiss 旧的 / :479-482 置空与接管），且**模态窗口本身**会吃掉对下层「▶ 播放视频」的点击 ⇒ 双保险，音量叠加不可能发生。
6. 「播放中切页 / 被 Panel 栈弹出」：模态弹窗在前，Panel 的返回键监听收不到按键（`Panel` 的 key listener 在它自己的 dialog 上），所以「弹窗开着的同时页面被 pop」这条用户路径不存在；`Panel.pop()` 只能由代码在无弹窗时触发。
7. 残留风险（P3，需产品判断）：**Panel 被外部 `Panel.open()/close()` 关闭时（非用户点击路径，例如从微信菜单重新进入模块），孩子弹窗不会跟着 dismiss**，会留下一个仍在播放的窗口。页面接口没有生命周期钩子（`PanelPage` 只有 `build`），在 `build()` 开头清 `playingDialog` 也救不到「新实例」场景 ⇒ 正解在 Panel 层统一登记/清理，成本高于本轮收益，记账即可。
8. 观感项（P3）：`FrameLayout.LayoutParams(MATCH_PARENT, 220dp)`（:445-448）对竖屏 9:16 视频会留大片黑边（VideoView 保比例居中）。可用，但建议在 `setOnPreparedListener` 里按 `mp.videoWidth/videoHeight` 动态调高（上限 0.5 屏）。
9. 真实但低频的坑（P3）：`VideoView.setVideoPath(path)` 内部是 `Uri.parse(path)`，路径里若含 `#`（昵称如「#1 粉丝」，`MomentsLogic.safeName` 的 `ILLEGAL` 不含 `#`）会被当 fragment 截断 ⇒ 该好友视频点开必然 `onError`（有 toast，不崩）。改 `vv.setVideoURI(Uri.fromFile(f))` 即可（`Uri.fromFile` 会做百分号编码，`getPath()` 能还原）。
10. 内存：详情弹窗按 480px 抽样解码 `m.images`（:372），9 图动态约 8MB 级；大图弹窗 1600px、单张显示（:416-431）。`inSampleSize` 是 2 的幂，1700px 图会降到 850px（略糊但稳），可接受。**建议真机顺手确认大图弹窗不被屏幕裁掉**（`setView(iv)` 未显式给 LayoutParams，靠 FrameLayout 默认 MATCH_PARENT + `adjustViewBounds` 收在屏内）。

[DONE V4]

---

## V5 只读性

**结论：通过（对用户数据的只读性成立）。**

1. 页面文件内**零写操作**：对 `Kv.put/set/remove/edit`、`delete`、`writeText`、`createNewFile`、`mkdirs`、`renameTo`、`sendBroadcast` 全量 grep **无命中**；唯一的 `Kv` 调用是 `Kv.getString(Keys.MOMENTS_EXPORT_PATH)`（:258，`Keys.kt:355` 存在）。
2. 扫描层（`MomentsExportBrowser.scan`，:94-127）只有 `isDirectory` / `listFiles` / `inputStream` 读；`readText` 用 `use{}` 关流、上限 64KB（:223-236）；`decodeThumb` 只 `BitmapFactory.decodeFile`。不含任何 `FileOutputStream` / `delete` / DB 访问 / 索引重建。
3. 不触发导出：页面内没有对 `MomentsExport` / `VidOutcome` / 下载器的调用，点任何行只走 `showDetail` / `showBigImage` / `playVideo` 三个纯展示方法。
4. 唯一写盘：`LogX`（模块级既有设计，非本轮引入）。`LogX` 会 append 到 `/sdcard/Android/data/com.tencent.mm/cache/wxgroup_dbg.txt`（`LogX.kt:24-32`，DEDUP 1s + 5000 行环形上限）。本轮新增 3 条日志（:411 detail / :466 error / :484 play），**不触碰导出目录、不触碰 kv**，与「只读预览」承诺不冲突。
5. 补充：`overridePath` 只用于读，页面不写回 kv（`Rows.kt:339-345` 的注释也明确「全程只读，不写 kv」，代码一致）。

[DONE V5]

---

## V6 单测与变异有效性

**结论：规格锁得住，不是假绿；但「播放」这条链路零自动化覆盖（已写入总判的验收提醒）。**

1. 产物独立核对（只读既有报告，未复跑）：`TEST-com.lx.wxgroup.feature.MomentsExportPreviewTest.xml` → `tests=20 failures=0 errors=0 skipped=0`，生成 23:16:07；全量 71 个类 `1285 / 0 / 0 / 0`，23:16:09。与台账「20/20、1285 例 0/0/0」**逐字一致**。
2. 数量核对（`git diff` 计数）：旧文件 13 个 `@Test`，新增 7 个（`videoFilesAreScannedNotIgnored`、`videoPrefixMustHaveTrailingUnderscore`、`imageAndVideoOfSameIdAreSplit`、`videoExtensionMatchIsCaseInsensitive`、`groupByUserPutsMemberOuterAndDayDesc`、`prettyDayFormatsAndRejectsOddInput`、`summaryHidesBareUrlForMediaOnlyMoment`）⇒ 13+7=20，与台账一致；行数 215→321 也一致。
3. 断言强度抽查（防恒真）：
   - `videoPrefixMustHaveTrailingUnderscore` 在**同一目录**放 4 个候选（`vid_1_0` / `vid_12_0` / `vid_1_` / `vid_1_abc`），断言 `videos.size==1` 且名字等于 `vid_1_0.mp4` ⇒ 任一守卫失效都会改变计数，不是「只断言非空」的弱断言。
   - `groupByUserPutsMemberOuterAndDayDesc` 断言了三层：组数（2）、组间顺序（B 在 A 前）、组内 dayDir 序列、`dayCount`/`latestDay` —— 只改排序方向必红。
   - `summaryHidesBareUrlForMediaOnlyMoment` 用「摘要不含 qpic.cn」**且**「正文仍含 qpic.cn」双向断言，锁的是「只改展示不丢数据」，不会出现「把正文也吞了还绿」。
   - `videoExtensionMatchIsCaseInsensitive` 断 `videos.size==1`，去掉 `lowercase()` 即红。
4. 变异有效性：把视频匹配换成 `filter{ name.startsWith("vid_${id}") }`（去掉结尾下划线 + 去掉序号校验），4 个候选全部命中 ⇒ `expected:<1> but was:<4>`。这个红**有语义**：真机表现就是「snsId=1 的动态里混进别人（snsId=12）的视频」，与用户可见故障同型，不是纯粹为凑覆盖率。（本复核禁止跑 gradle，未复跑，结论由代码推演得出，与台账描述一致。）
5. 上一轮 P2 已修：`bodyStripsRealExportHeader`（:111-145）现在直接调用 `MomentsLogic.renderText(Item(...), ZoneId.of("Asia/Shanghai"))` 造 raw，而不是手抄头部 ⇒ `renderText` 改标记文案/行序时该例会红，假绿通道关闭。这是本轮一个实打实的收口。
6. `mk()` 用 `writeText` 造 `.mp4`（内容是「正文」二字）是否影响结论：**不影响，且是本轮应有的边界**。扫描层只按文件名归属、从不打开媒体；`videos` 是 `List<File>`，播放才读内容。该写法证明的是「识别对了」，不是「能播」——后者 JVM 单测无法证明，属真机职责。
7. 覆盖缺口（明确记账）：**`VideoView` 生命周期、`decodeThumb`、ListView 三类型渲染、折叠交互均无自动化覆盖**（`MomentsExportBrowser` 之外的代码全部裸奔）。因此本轮 GO 的依据是「逻辑层有测试 + UI 层靠读码」，不是「全链路有测试」。
8. 时序错位（P3 记录）：`playingDialog`（:246/:443/:479-482）是 23:17:49 加入的，测试报告 23:16:07 **早于**它；APK `23:18:21` **晚于**它。⇒ 构建覆盖了新代码，单测未覆盖（但该改动只在 UI 类，不在被单测的 `MomentsExportBrowser` 内，不影响 20 例的有效性）。台账「23:16:18 新产物」与实际 APK mtime 不一致，属记录偏差，建议回填修正。

[DONE V6]

---

## V7 分包 / 档位 / 红线

**结论：合规。**

1. 分包下限（`CLAUDE.md:87-98`）：改动面 = **1 个功能文件**（`MomentsExportPreviewPage.kt`）+ 单测 + 台账文档，`MomentsLogic.kt`/`Rows.kt`/`UiKit.kt` 未改 ⇒ 命中「只落在单一功能文件 ⇒ 0 个实现 lane，须在台账备注写明理由」那一行。台账已写明（「1 个独立功能文件 → 0 实现 lane 合法」）⇒ **PASS**，不是「0 lane + diff 非空」那条死路。
2. 档位（`CLAUDE.md:109-117`）：产出物性质 = 按现成导出结构补识别 + 用现成组件（`Rows.link`/`Rows.section`/`UiKit.listView`）拼分组 + 单测 ⇒ **Flash 正确**；无 Hook、无反射、无判据设计（`encKey>0` 判据是 R46 既有，本轮没碰）。
   - 唯一可争议处：本轮引入了 `VideoView` 异步生命周期（`prepareAsync`/`onShow`/`surfaceDestroyed`）。`CLAUDE.md:111` 把「复核 Hook/反射/**异步**/并发级改动」划给 Pro。我的判定：这是**标准 Android UI 生命周期**、无线程间共享状态、无并发推理，Flash 站得住；但若团队把「异步时序」从宽解释为包含 `prepareAsync` 回调，本轮应升 Pro 再复核一次。**建议在台账把这一句判断显式写出来**，避免下一轮被按死文追溯。
3. 复核档位 = 被审改动档位 = **Flash**（本代理按此执行；结论不因档位打折，见 V6 的独立产物核对）。
4. 文件不重叠（`CLAUDE.md:218` ③）：`git status` 只有 2 个源码/测试文件 + 1 个文档，无并发会话改写同一批文件的痕迹。
5. 红线：未装机、未碰 adb、未改开关、未触发导出、未改 diff 外任何源码 —— 本轮（本次复核）同样遵守；本复核只新建 `docs/_moments_preview_r96_review.md` 一个文件。

[DONE V7]

---

## V8 反向判据（真机可证伪）

1. **视频条目整条消失**（好友副标题没有「· N 个视频」、顶部统计 `0 个视频`），而目录里 `find -name 'vid_*'` 有文件 ⇒ **扫描层没认**（`VIDEO_EXTS` 漂移 / 前缀少下划线 / 序号守卫过严）。证伪方式：`adb shell find <导出根> -name 'vid_*' | wc -l` 与页面数字对照，一处不等即为扫描层。
2. **进页面就闪退**（不是点播放才崩）⇒ 行 LayoutParams 未替换成 `AbsListView.LayoutParams`（`ClassCastException`），或 `getItemViewType` 越界。R1 踩过一次；本轮三分支都在 `when` 外统一赋值，若仍闪退说明有分支绕过（例如后续加第 4 种行）。
3. **点「▶ 播放视频」立刻闪退** ⇒ 只可能出自两种错：dialog 未 attach 就 `setVideoPath/start`（我们已放 onShow，若仍崩说明该时序假设不成立），或用了非 Activity Context 建 dialog（`BadTokenException`；`ctx` 来自 `HostContext.activity()`，理论不会）。**若表现为「转圈后提示这个视频无法播放」而不是闪退，则不是预览的锅**，先查文件本身。
4. **点播放有声无画 / 一直黑屏** ⇒ surface 与 220dp 容器尺寸不匹配，或文件是密文（导出侧 `encKey` 判定）。区分法：同一文件用系统播放器放，能放 ⇒ 预览侧；也放不了 ⇒ 导出侧（本轮不该背）。
5. **成员分组错位**（A 的动态挂在 B 标题下，或首组不是最新那位）⇒ `groupByUser` 的 `compareByDescending`/`thenByDescending` 写反，或排序键取错字段。证伪方式：拿两个好友目录名里的 `yyyy-MM-dd-HHmm` 对照首组顺序，一步判定。
6. **关闭弹窗后仍在响** ⇒ 该退出路径没走到 `onDismiss`。当前 `onDismiss` 覆盖「关闭/返回/点外部」三条 + `surfaceDestroyed` 兜底，若真出现，最可能是 V4-7 那条「Panel 被外部关闭、孩子弹窗未 dismiss」。
7. **为什么不是内部计数自嗨**：顶部 `videoCount` 与成员副标题 `videoCount` 来自**同一次 scan**，互相印证等于自己证明自己。真正的判据只有外部观察三条 —— ① 文件系统 mp4 实数 vs 页面数字；② 点播放**是否出画面且出声**；③ 关窗后**是否静音**。单测最多证明「文件名被认出来了」，证明不了「播得出来」，这也是本复核在 V6 里明确标注覆盖缺口的原因。

[DONE V8]

---

## 总判：**GO（可装机验收）**

- **必修项：无。** 未发现「必崩」路径：三条历史崩溃级约束（`AbsListView` 强转 / 短文件名 substring 越界 / 弹出非 Activity Context）当前代码均已规避，且前两条有回归用例。
- **装后可证伪的三条**（按优先级）：① 点开视频能否**出画面 + 出声**，关闭后是否**立即静音**（本轮唯一零自动化覆盖的链路）；② 顶部「N 个视频」与 `find -name 'vid_*'` 实数是否一致；③ 成员标题的分组顺序是否「最新在前」、折叠后计数不变。

**P3 观察项（不阻塞装机，建议下一轮收口）**

| # | 项 | 真机会看到什么 |
|---|---|---|
| 1 | `VIDEO_EXTS` 是跨类复制的私有常量，无共享符号（V1-7） | 将来导出侧加格式 → 视频静默消失，无任何报错 |
| 2 | 同昵称不同 wxid → 两个同名成员标题、都只显示「张三」（V2-6） | 用户又看到「重复昵称」，与本轮修的问题同型观感 |
| 3 | `setVideoPath` 走 `Uri.parse`，路径含 `#` 会被截断（V4-9） | 昵称带 `#` 的好友，视频点开必提示「无法播放」（不崩） |
| 4 | 视频容器固定 220dp（V4-8） | 竖屏视频上下大片黑边，观感差 |
| 5 | Panel 被外部关闭时孩子弹窗不 dismiss（V4-7） | 极端路径下留下一个仍在播放的窗口（用户路径基本触不到） |
| 6 | 每行重建、不复用 `convertView`（V3-8） | 数百条以上滚动略卡 |

**记录偏差（不影响结论，建议回填）**：台账「23:16:18 新产物」与实际 APK mtime `23:18:21` 不符；「6 个 mp4（5 个 `vid_` 目录文件 + 统计 6）」这句自相矛盾，作为「目录里确有视频」的量化证据不够干净，建议改成直接贴 `find` 原始输出。

[DONE ALL]
