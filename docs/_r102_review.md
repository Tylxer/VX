# R102 正式版清理复核结论

> **只读声明**：本轮复核只执行 `git diff` / `git status` / `grep` / `ls` / 只读查看构建产物
> （`apksigner verify` / `aapt2 dump badging` / `unzip -p | grep -a`）。**未改任何文件、未跑 gradle、
> 未碰 adb、未 commit**。工作目录 `wxgroup/`，基线 HEAD（R101 未提交改动仍在工作区）。

## 判定：**GO**

无阻断项。4 条需主会话确认/择优处理的观察项见文末（均不阻断发布）。

## 逐项

### A. 功能入口完整性 — **PASS**

| 检查点 | 依据 |
|---|---|
| 六个 action 常量 | `entry/EntryReceiver.kt:42,46,49,53,60,63`（ACTION / BAR / MODE / FILTER / PANEL / BACKUP）全部保留 |
| 六个 action 动态注册 | `EntryReceiver.kt:86-91`，只删了 `filter.addAction(ACTION_PROBE)` |
| 六个分支行为 | `EntryReceiver.kt:105-131`：BAR→`GroupBar.refreshAll()`、MODE→`setMode`、FILTER→`setGroup`、BACKUP→`backup()`、PANEL→`Panel.open(MainPage)`，与删除前逐行一致（diff 中这些行无 `+/-`） |
| backup 六个 op | `EntryReceiver.kt:170 export / 182 list / 194 restore / 224 plan / 254 selftest / 286 saf`，六个 `when` 分支完整 |
| `withForeground()` / `open()` | `EntryReceiver.kt:144-156` / `378-387`，diff 无任何改动 |
| `EXTRA_SUB2` | `EntryReceiver.kt:72` 定义 + `:291` `saf` 分支实际读取，仍在使用 |
| 产物级验证 | release APK dex 内 `com.lx.wxgroup.action.{OPEN_GROUPS,BAR,MODE,FILTER,BACKUP,PANEL}` 全部命中（2/1/1/1/1/1 次） |

### B. 误删检查 — **PASS**

- `gcs`（`GroupConvStore.postSync/postClean/postStat`）随 PROBE 一起删除，符合预期；`postSync` 另有 8 处业务调用点
  （`ConvFilter.kt:653,1500`、`ConvMenuInject.kt:399`、`GroupBar.kt:1529`、`GroupManagerPage.kt:90,152`、
  `GroupPicker.kt:165`、`GroupRowMenu.kt:146`），**没有正式链路依赖被删的 op**。副作用见观察项 4。
- `kvset` 里的 7 个 `refresh()`：删掉后只失去「adb 改 Kv 后立刻生效」这一调试能力。UI 侧各自有热更新路径
  （`GroupManagerPage.kt:198`、`GroupRowMenu.kt:118,123`、`ExportDirSaf.kt:138` 等）；且 `AntiRevoke`/`AntiRevokeHint`
  的开关本来就在 install 时读一次（`AntiRevoke.kt:250`、`AntiRevokeHint.kt:112`），设置页改完同样要重启。**无功能回退**。
- HookEntry 删除的是 12 处探针挂载（6×`prepare` + 6×`install`：MenuHunt/RevokeHunt/SnsHunt/LabelHunt/MuteSetter/Send
  + ChatOpen/HostCacheRefresh/ImageNetScene/MicroXImageObserve/StockCdn/B6CheckExist），全部是 probe 包。
  正式 install 全部保留：`TextSender/FileSender:116-117`、`ForwardCdnFieldHook:123`、`GroupBar:155`、`ConvMenuInject:165`、
  `ForceForward:174`、`ConvFilter:182`、`NativeConvAvatar:190`、`NativeConvInsert:197`、`HostConvDelete:204`、`GconvPage:212`、
  `PlusMenu:217`、`ScrollDock:222`、`AntiRevoke:229`、`HintBadge:282`、`MomentsAuto:341`、`MomentsExport:353`、`EntryReceiver:358`。
- 未发现非调试逻辑被顺带删除（EntryReceiver 删除的 840 行整块位于 `ACTION_PROBE ->` 之内）。

### C. 残留引用 / 编译完整性 — **PASS**

- `grep "com\.lx\.wxgroup\.probe" app/src/{main,test}` → 0 命中（仅 `build/` 下历史 XML 残留，不参与编译）。
- `grep ACTION_PROBE` → 仅 3 处注释，且都写明「R102 已移除」（`AntiRevoke.kt:933,975`、`PatBlock.kt:48`）。
- 探针类名（GconvDeleteProbe / ChatOpenProbe / HostCacheRefreshProbe / StockCdnProbe / B6CheckExistProbe / …）在
  `app/src/main|test` 的 `.kt` 中 0 命中；`probe/` 目录已不存在。
- `FileSenderB` 两个调用点仍成立：`HookEntry.kt:125 FileSenderB.prepare`、`ForceForward.kt:2857 FileSenderB.probe`（类未删）。
- 产物级验证：`app-release.apk` 的 `classes.dex` 内 `com/lx/wxgroup/probe` = 0、`action.PROBE` = 0。

### D. 测试改动合理性 — **PASS（1 条覆盖损失，见观察项 3）**

- 删掉的 5 个测试（B6CheckExist/GconvDelete/MicroXImageObserve/R86cQ4b/StockCdn）均只锁探针自身；
  R86cQ4b 里对生产判据的断言（`cff4f5a5` / `45522L` / `admitTarget`）仍由 `ForwardCdnFieldHookTest.kt:92,95,101` 锁定。
- `R73ImgLocalIdFixTest` 只删 `inpProbeLogsMaAndQ1B`；**保留** `fileSenderSendSignatureCarriesImgLocalId:59`、
  `fileSenderMaIsNotHardcodedMinusOne:74`、`fileSenderKeepsRestOfFieldSequence:103`、`snapshotDeclaresImgLocalIdDefaultMinusOne:113`、
  `forceForwardFillsImgLocalIdInSnapshot:122`、`forceForwardFeedsBothChains:134`、`noRedLineChanges:156`（后者覆盖
  FileSender/ForceForward/ForwardNativeLogic）。FileSender / ForceForward / ForwardLogic / NativeLogic 四条断言链完好。
- `R76P3WireTest`：删 `entryReceiverOpsLocked` + M3 变异 + `entryOpsOk`，保留 `Keys.FORWARD_P3_BIGIMG` 名/默认值与
  P0-1 回调消费链（`:145-157` 及其后）；`ForwardCdnFieldHookTest`：删 hevc/r86c/stockcdn 广播断言，保留
  `ForwardCdnFieldHook.install` 接线、`FORWARD_TASK_FULLPATH_HEVC` Key、`r0e` 不复现三条（`:170-185`）。

### E. 正式版配置 — **PASS（产物已验）**

- `build.gradle.kts:21` `versionName = "1.0.0"`；`:45` `signingConfig = signingConfigs.getByName("debug")`。
  AGP 8.7.3 下 `signingConfigs` 容器在 DSL 阶段默认已注册 `debug`，`getByName("debug")` 合法，不会签名失败。
- 实测 `app/build/outputs/apk/release/app-release.apk`：`versionName='1.0.0' versionCode='1'`；
  `apksigner verify --print-certs` → `CN=Android Debug`（O=Android），即「release 构建 + debug 密钥」，符合拍板。
- 注意：`versionCode` 仍为 1（未随 1.0.0 递增）。`adb install -r` 允许同 code 覆盖，模块 APK 不上架，**可接受**（观察项 6）。

### F. 已知遗留（`probeEnabled/turnProbe/probeR86c` + `FileSenderB`）— **可接受保留，但建议本轮删 `arm()`**

| 对象 | 现状 | 运行时成本 | 误触发风险 | 结论 |
|---|---|---|---|---|
| `probeEnabled` 判断（`ForwardCdnFieldHook.kt:303`） | 只能由已删的 `op=hevc/r86c` 置 true ⇒ 恒 false | 一次 volatile 读，可忽略 | 无（不可达） | 保留 |
| `turnProbe/status/turn`（`:286-313`） | 零调用 | 0（未调用） | 无 | 保留（`turn` 与 `Keys.FORWARD_TASK_FULLPATH_HEVC` 设置项配合，见下） |
| `probeR86c`（`:320`） | 不可达死代码 | 0 | 无 | 保留 |
| `ForwardCdnFieldHook.arm()`（`:299-310`） | 仍被 `core/FileSender.kt:159-166` 在**每次强制转发**调用；内部 `findClass(d3)+O8+a3(talker,msgSvrId)+LogX.d`，结果不使用 | **有**：每目标 1 次反射 + 1 次宿主查询（批量转发 ×N） | 无（只读） | **建议本轮删**（唯一有实感的开销）；删则需同步改 `ForwardCdnFieldHookTest` 的 2 条 `arm` 断言 |
| `FileSenderB` 整类（`FileSenderB.kt:116`） | 唯一入口 `op=forward sub=fileb` 已删；`prepare` 只存 classLoader，`ready()/probe()` 零调用 | 0（仅 1 次赋值） | 无 | 保留；**须改掉 `HookEntry.kt:125` 过期注释**（"只在 op=forward sub=fileb 手动触发"已不成立） |

补充：`Keys.FORWARD_TASK_FULLPATH_HEVC` 已登记 Prefs（`Keys.kt:564`，默认 false），设置页开关冷启生效，
故 `turn()` 死掉**不影响该功能可配置性**。`SNS_ALBUM_FIX_OFF`（`Keys.kt:407`）刻意不登记 Prefs、只走 `op=kvset`，
删除后该 A/B 反向对照旋钮彻底不可达（默认「补位开启」= 正式行为），属可接受的调试能力损失。

### G. R101 改动共存 — **PASS**

R101 触碰 `Keys.kt / MomentsLogic.kt / MomentsExport.kt / MomentsExportPreviewPage.kt / Panel.kt` + 2 个测试 + 文档；
R102 触碰 `build.gradle.kts / HookEntry / FileSender / EntryReceiver / AntiRevoke / PatBlock / probe/*` + 测试。
唯一交叠文件 `Keys.kt` 中 R101 只新增 `MOMENTS_TXT_CLEAN_CURSOR`（`:444-454`），R102 未改该文件 ⇒ **无冲突、无同段改写**。
`Panel.addCloseHook` / `MomentsPreviewUi.closePlaying` 与 R102 删除项无依赖；`EntryReceiver` 删除的 `Kv/Keys` import
不影响 R101 的 `MomentsExport` 侧 `Kv` 使用（不同文件）。

## 观察项（不阻断）

1. **测试闸本地无证据（建议主会话确认）**：`app/build/test-results/testDebugUnitTest/` 仍是 **2026-11-30 01:44** 的
   1329 例结果，且含已删的 `probe.*Test` XML；release APK 为 12-05 01:41 构建（`assembleRelease` 不跑测试）。
   文档声称「全量 OK 1233」，而当前源码 `@Test` 计数为 **1234**（差 1，可能是计数口径）。若那次 1233 是在别的工作副本跑的，
   请在提交说明里注明；否则建议提交前补跑一次 `testDebugUnitTest`。
2. **注释/日志大面积指向已删 op**（约 20 个文件，如 `GroupConvStore.kt:473` 的「需 op=gcs sub=clean 全删重建」、
   `RevokeRescue.kt:592` 的「必须留手动入口 op=ardel」、`FileSender.kt:75,80` 的 `op=forward sub=fileb/filerdy`、
   `ContactSqlSource.kt:199`、`AutoDndGroup.kt:583`、`DndWindow.kt:68`、`MuteAt.kt:38`、`PatLogic.kt:19` 等）。
   不影响运行，但「正式版」里留着会误导排查。建议 R103 统一清一轮（或本轮顺手把 `GroupConvStore:473`、`RevokeRescue:592` 两处
   改成「已移除，见 R102」）。
3. **一条生产不变量失去覆盖**：`GconvDeleteProbeTest.hostLoaderReadOnlyAndNotifyStillUngated` 不只锁探针，还锁了
   `HostConvDelete.notifyDeleted` 内**不得出现 `isEnabled()`**（补发删除通知必须不受 gconv 开关门控）与
   `hasHostLoader()` 签名。删该测试后 `HostConvDelete` 在本仓**零测试覆盖**。当前实现仍满足该不变量
   （`HostConvDelete.kt:72-82` 无 `isEnabled()`），建议把这三条断言搬进一个小测试（可放 `NativeConvInsertTest` 旁边）。
4. **`postClean/postStat` 变死代码**：`GroupConvStore.kt:111` 无任何调用点；而 `:473` 的降级 WARN 仍指导用户
   「需 op=gcs sub=clean 全删重建」——该指令已失效，且 `postClean` 是「无事务降级留下半行」的唯一全删重建手段。
   建议至少改掉 WARN 文案（指向「删除分组重建」的 UI 路径），或保留一个隐藏入口。
5. **`tools/*.py` 仍有 215 处 `action.PROBE`**（`tools/dev.py`、`_broadcast.py` 等）。不进 APK，不影响正式版；
   但推到 GitHub 后这些开发脚本会对已删广播静默无效，建议在 README/tools 头部标注「R102 起 PROBE 广播已移除」。
6. **`versionCode = 1` 未随 1.0.0 递增**（`build.gradle.kts:19`）。模块场景 `install -r` 可覆盖，可接受；
   若希望版本可区分，建议 `versionCode = 10000`。
7. **文档两处小不准**（`docs/当前状态.md`）：①「HookEntry 删 6 处探针 install」实为 **12 处**（6 `prepare` + 6 `install`）；
   ②「versionName 0.3.7→1.0.0」与 git 实际不符（HEAD 为 `0.3.5`，R101 的 0.3.6/0.3.7 未落 git）。
8. **`RevokeRescue.insertHint` 已成纯桩且无调用方**（原为 `op=arins` 保留签名，`RevokeRescue.kt:495` 注释仍写「arins」）。
   可随观察项 2 一并清理。
