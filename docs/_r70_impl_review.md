# R70 payload 变异探针 · 装机前只读交叉复核

> 复核者：r70-impl-review（只读 gate 子代理）
> 复核对象：`wxgroup` 工作区 R70 落码（4 文件）+ `git diff`，规格权威 `docs/_r88_r70_residual_plan.md` §S3 动作 D + §S4 + §S5，
> 参照 `docs/_r88_r70_selfreview.md` / `docs/_r88_r70_residual_review.md` Q3（漏项来源）。
> 档位：Pro（Hook/反射级 + 主动注入副作用 + 三档红线裁决）。
> 三档纪律：进入=未跑 gradle/adb/装机（仅 git status/diff 与只读 Read/Grep）；返回=只交付本文档 + 给 team-lead 发 go/no-go；复位=不改任何既有文件。
> 证据标注：`[实证]`=本轮亲自读源码/git diff；`[转述]`=台账/他处记载、本轮未独立复跑；`[推断]`=逻辑推导、非实证。

## 总判

| 项 | 结论 |
|---|---|
| V1 副作用与安全 | PASS |
| V2 payload 唯一性 | PASS |
| V3 线程与接线 | PASS |
| V4 stat 语义 | PASS |
| V5 单测可信度 | PASS（1 条非阻断观察：M3 文本变异体非可编译 Kotlin，但单测不编译它） |
| V6 改动面与回归 | PASS（文档变动属前序阶段，需知悉不阻断） |
| V7 三档红线 | PASS |

V1~V7 全数 PASS，无 FAIL。R70 落码与规格 §S3 动作 D / §S4 / §S5 一致，未发现偷加 gate、第二份 payload、
业务线程复用、stat 查库、副作用漏锁、越界改动等阻断项。三闸绿为台账转述（本轮未独立复跑，见 V7）。

---

## V1 · 副作用与安全（PASS/FAIL：**PASS**）

- **KDoc 是否明确「非只读/主动注入/会改宿主状态/禁连发」**：PASS。`[实证]` `GconvDeleteProbe.kt:9` 逐字写有
  `⛔ **非只读、主动注入、会改宿主状态、禁连发**`；`:10-14` 进一步写明 `notifyDeleted(payload)` 反射
  `s4.b(5,s4,payload)` 投递事件总线、空串可能触发 `p3.N=true + i3.r(null,1)`、事件不可逆/急停只能拦后续、
  empty 与 missing 各只发一次、重复调用返回 `already fired`。`:16-19` 写明刻意绕过 gate 是设计非 bug。
  规格 §S4「文件头写明非只读、有副作用、禁连发」落实。
- **empty/missing 各只发一次（AtomicBoolean CAS）**：PASS。`[实证]` `GconvDeleteProbe.kt:29-30` 两个独立
  `AtomicBoolean(false)`（emptyFired / missingFired）；`:59-60` `val gate = if (sub == "empty") emptyFired else missingFired`，
  `if (!gate.compareAndSet(false, true)) { return already fired }`；`:63` 仅 CAS 成功后才 `notifyDeleted(payload)`。
  两闸门独立，符合动作 D「第 2 步 missing / 第 3 步空串」两次注入的单变量设计（不是全局只发一次）。
- **重复调用只返回日志不投递**：PASS。`[实证]` CAS 失败分支 `:61` 直接返回 `"$TAG ... already fired (one-shot, 禁连发)"`
  字符串行，由 EntryReceiver 统一 `LogX.i`，不触达 `:63`。`stat` 不消耗闸门（只读），不会误伤一次性语义。
- **notifyDeleted 仍无 isEnabled() gate（刻意绕过、不能偷加）**：PASS。`[实证]` `HostConvDelete.kt:72-82`
  `notifyDeleted` 方法体无 `isEnabled()`；gate 仍在 `install()` `:54-56` 读一次、由生产调用方检查。
  探针直接调它 ⇒ 关开关拦不住，KDoc `:16-18` 与规格 §S4 gate 纠正一致，没有偷偷加 gate。

**V1 小结**：四项全 PASS。唯一需真机前置确认（非本轮源码可证）的是 `HostConvDelete.install` 已调、`hostCl` 非空。
⚠️ **姿势更正（team-lead 自查 + 本复核 `[实证]` 复核确认）**：规格原写「日志有 `GCONV_DELNOTIFY installed`」**不可执行** ——
`[实证]` 全 `app/src/main` 无此成功日志：`HostConvDelete.kt:31` 只有 `TAG = "GCONV_DELNOTIFY"` 常量，
`:74/:78/:81` 仅在失败时打 warn（`no host classLoader` / `s4 单例链 fail` / `s4.b(...) fail`），install 成功不打日志。
正确前置改为（主会话已据此改方案 §S3 动作 D）：先发 `op=gconvdel sub=stat`，读 `installed=true` + `armed=true` +
`fired=false`（三行均由 `GconvDeleteProbe.kt:45-54` 真实回显，见 V4）；`installed=false` 则冷启后再 stat，仍 false 停手；
另过滤日志中的 `no host classLoader` / `GCONV_DELNOTIFY ... fail`。属真机 gate，不影响源码 go/no-go。

[DONE V1]

## V2 · payload 唯一性（PASS/FAIL：**PASS**）

- **payloadFor 三映射**：PASS。`[实证]` `GconvDeleteProbe.kt:36-40`：`"empty" -> ""`（`:37`）、
  `"missing" -> "wxgrp__probe_missing__"`（`:38`）、`else -> null`（`:39`）。与规格 §S4「empty→""、其它→null」
  及动作 D 第三对照（不存在的 username）一致。
- **run 只消费 payloadFor 返回值、无第二份 payload 字面量**：PASS。`[实证]` `run` `:55` `val payload = payloadFor(sub)`、
  `:63` `notifyDeleted(payload)`；run 方法体内未出现 `""` 或 `"wxgrp__probe_missing__"` 字面量，也无
  `notifyDeleted("...")` 直传。单测 `runHasNoDuplicatePayload`（`GconvDeleteProbeTest.kt:249-252`）从文本层锁死这一点。
- **missing 的 username 不可能命中真实会话**：PASS。`[实证]` 真实我方伪会话格式由
  `GroupConvPlan.kt:23-24` `usernameOf` 生成 = `wxgrp_` + `toULong().toString(16).padStart(16,'0')`，
  即 `wxgrp_` 后接**定长 16 位小写 hex**；微X命名空间是 `wx__c_<hex>`（`_r88_r70_residual_plan.md` 动作 C Q1）。
  `wxgrp__probe_missing__` 的 suffix `__probe_missing__` 含下划线与非 hex 字母、长度也不是 16 hex，
  ⇒ 既不可能由 `usernameOf` 产生，也不可能是微X会话名。`[实证]` 且该 payload 仅用于 `event=5` 广播对照，
  即便无匹配行也是设计中的「不删行」对照组。

**V2 小结**：三项全 PASS。payload 决策收敛到单一纯函数 seam，变异 1 具备 JVM 语义（见 V5）。

[DONE V2]

## V3 · 线程与接线（PASS/FAIL：**PASS**）

- **handles(op) 真正参与判定**：PASS。`[实证]` `EntryReceiver.kt:166` `if (com.lx.wxgroup.probe.GconvDeleteProbe.handles(op)) {`
  是 ACTION_PROBE 分支内的真实早退判定（不是仅写在 `when` 里的旁注）；`GconvDeleteProbe.kt:33`
  `fun handles(op: String?): Boolean = op == "gconvdel"`。op 来自 `:163` 非空 `getStringExtra(EXTRA_OP) ?: return`，
  纯比较无副作用。
- **io{} 起线程、无 GroupConvStore.post/postStat**：PASS。`[实证]` `EntryReceiver.kt:168-172` 用 `io { for (l in run(sub)) LogX.i(l) }`；
  `io()` 定义于 `:91-97` = `Thread { runCatching(block)... }.start()`，确为新起线程，与规格 §S4「与 op=gconv 同款 io{}」
  一致。接线分支内 `[实证]`（`:166-174`）无任何 `GroupConvStore` 引用；全文件 `GroupConvStore` 仅出现在 `gcs` 子分支
  `:225-227` 的 `postSync/postClean/postStat`，与探针分支无关。规格禁止复用业务线程落实。
- **return 不误吞其它 op**：PASS。`[实证]` 插入的 `return`（`:173`）仅在 `handles(op)==true`（即 op=="gconvdel"）时执行。
  其它 op（logclear/convtime/xh/gconv/gcs/hcr 等）在 `:175` 的 `when(op)` 中照常分派；`when(op)` 内没有新增
  `gconvdel` 分支 ⇒ 无双重处理/遮蔽。全仓 `[实证]` `gconvdel` 字面量仅出现在探针、测试与 KDoc（grep 结果），
  无其它既有 op 同名。
- **插入点在 ACTION_PROBE 的 when(op) 之前**：PASS。`[实证]` `EntryReceiver.kt:162` `ACTION_PROBE -> {`，
  探针早退块在 `:164-174`，`when(op)` 起于 `:175` —— 插入点正确位于 `when(op)` 之前、且仍在 ACTION_PROBE 分支内部，
  处理链 `onReceive:115 → handle:138 → when(intent.action):139 → ACTION_PROBE:162` 清晰。

**V3 小结**：四项全 PASS。线程模型与接线 seam 均按自审纠正落地，`return` 作用域安全。

[DONE V3]

## V4 · stat 语义（PASS/FAIL：**PASS**）

- **stat 只回显 installed/armed/fired，不查库、不发事件**：PASS。`[实证]` `GconvDeleteProbe.kt:45-54`：
  `if (sub == "stat")` 分支只返回三行 `stat installed=$installed` / `stat armed=$armed` / `stat fired=$fired`，
  `installed = HostConvDelete.hasHostLoader()`、`:47` `fired = emptyFired.get() || missingFired.get()`、
  `:48` `armed = installed && !fired`，全是内存状态读取。**无** `notifyDeleted`、无 `execSQL/rawQuery/GroupConvStore`、
  无 Kv 访问。`[实证]` 单测 `statThreeLinesWithoutDb`（`GconvDeleteProbeTest.kt:100-118`）逐项锁定这三行 +
  禁用 SQL/DB 句柄调用。stat 与 unknown 可区分，满足规格 §S4「stat 必须有语义」。
- **hasHostLoader() 只读且无行为变化**：PASS。`[实证]` `HostConvDelete.kt:62-63` 新增
  `fun hasHostLoader(): Boolean = hostCl != null` —— 仅读 `@Volatile hostCl`，无赋值、无反射、无日志、无开关，
  不改变 `install/isEnabled/notifyDeleted` 任何既有逻辑。`stat` 用它回显 installed 以排除假阴性（KDoc `:18-19`）。

**V4 小结**：两项全 PASS。stat 为纯状态回显；HostConvDelete 的 +3 行是纯只读 accessor（其无副作用性也在 V6 复核）。

[DONE V4]

## V5 · 单测可信度（PASS/FAIL：**PASS**，含 1 条非阻断观察）

- **10 例是否真在断言源码契约而非自说自话**：PASS。`[实证]` `GconvDeleteProbeTest.kt` 全部为纯 JVM/JUnit4，
  通过 `source()`（`:267-279`，向上 6 级找源码、UTF-8 读取）+ `codeLines()`（`:282-285`，滤注释/文档行）
  对真实源码文本做结构断言，不实例化探针、不 mock `XposedHelpers.callMethod`（符合 §S4 seam 要求）。
  断言有实质判定函数而非空喊：`payloadMapping/rhsLiteral`（`:215-230`，正则解析 `"key" -> rhs` 并校验字面量）、
  `handlesOps/handlesGconvdel`（`:233-238`）、`oneShotGateOk`（`:241-246`，计数 2 个 AtomicBoolean + CAS + already fired）、
  `runHasNoDuplicatePayload`（`:249-252`）、`wiringThreadModelOk`（`:255-262`）。KDoc 警示用**原始 src**（含注释）断言，
  避开 `codeLines` 滤注释导致假绿（`:54-57`）。10 例分别锁：签名/警示/无 LogX/无 isEnabled、payload 三映射、
  handles 分派、一次性闸门+无重复 payload、stat 三行无 DB、接线 io{}+LogX.i+无 GroupConvStore、
  hasHostLoader 只读+notifyDeleted 仍无 gate，再加 M1/M2/M3 三条变异元测试。属契约锁，非同义反复。
- **M1（payload）有语义且能判红**：PASS。`[实证]` `mutationM1`（`:153-161`）把 `"empty" -> ""` 替换为
  `"empty" -> "wxgrp_probe_wrong"`（该字面量在源码 `:37` 唯一存在），共用 `emptyPayloadIsEmpty` 判定 ⇒
  rhs 变为具体 username 后 `!= ""`，`emptyPayloadIsEmpty==false`，用例红；同时校验 missing 保留（自变量唯一）。
  语义对应规格「空串改具体 username ⇒ 空串用例红」。
- **M2（handles）有语义且能判红**：PASS。`[实证]` `mutationM2`（`:165-173`）把 `op == "gconvdel"` 改为
  `"gconvdelx"`（源码 `:33` 唯一存在），共用 `handlesGconvdel` ⇒ `handlesOps=={gconvdelx} != {gconvdel}`，
  用例红；并校验 payloadFor 保留（自变量唯一）。语义对应规格「漏 gconvdel 接线 ⇒ 分派用例红」。
- **M3（线程）有语义且能判红**：PASS（结论），附观察。`[实证]` 当前提交测试 `mutationM3`（`:177-199`）
  **按行索引**改源码文本（`lines.mapIndexed` + `start..start+12` 内把 `io {` 换成 `GroupConvStore.post {`），
  显式验证 `mutated != src`、`mutatedBranch` 含 GroupConvStore.post 且无 io{，再用共用的 `wiringThreadModelOk`
  判定 ⇒ `wiringThreadModelOk(mutated)==false`（因为 branch 命中 `GroupConvStore`/`post` 且缺 io{），用例红。
  **关键澄清（回应 team-lead 的告警）**：该变异体是**纯文本变异，单测从不编译它**——`mutationM3` 只做字符串
  替换与文本断言，不调用 javac/kotlinc。因此首版 `GroupConvStore.post{}` 在「把变异应用到真实源码再 assembleDebug」
  时因 `GroupConvStore` 无 `post` 方法（`[实证]` grep：只有 `postSync`/`postClean`/`postStat`，`GroupConvStore.kt:89/111/122`）
  而编译失败，**只影响那种「变异后重编译」的验证手法，不影响本单测的文本级红/绿判定**。主会话改用可编译的
  `kotlin.concurrent.thread{}` 去跑真源码变异得到 2 例红，是另一条验证路径；**未**、也**不需要**替换掉单测里这条
  `GroupConvStore.post {` 文本变异。
  **「禁止 GroupConvStore」这条断言是否失效？否**：`wiringUsesHandlesAndIo`（`:130-131`）与
  `wiringThreadModelOk`（`:258-261`）仍真实存在且有效；若有人把接线**真的**改成会编译的违规写法
  `GroupConvStore.postSync/postStat`（这些真实方法名同时含 `GroupConvStore` 与 `post`，且会移除 `io {`），
  两条断言都会判红。故修正**未掩盖**规格断言的失效。
  - `[转述]` 台账记载三次变异后均从备份逐字节恢复、恢复后定向重跑 BUILD SUCCESSFUL；本轮**未**独立复跑 gradle（V7 红线），
    三闸绿为台账/主会话转述，非本轮实证。
  - `[推断·低风险]` `source()` 依赖 cwd 向上找文件，若 gradle 工作目录层级异常可能 AssertionError；但台账记载三闸 10/10 绿，
    且路径兼容 仓库根/wxgroup/wxgroup/app 三种 cwd（`:270-275`），不构成阻断。

**V5 小结**：10 例结构为契约锁、三条变异均有语义且可判红，M3 文本变异的「不可编译」不影响单测有效性，
禁止 GroupConvStore 的断言仍然有效。非阻断观察 1 条（M3 变异体文本非可编译 Kotlin，但单测不编译它）。

[DONE V5]

## V6 · 改动面与回归（PASS/FAIL：**PASS**，含 1 条需 team-lead 知悉的范围说明）

- **是否只改 4 个约定文件**：PASS（源码/测试面）。`[实证]` `git status --short` + `git diff` 显示 **app 源码/测试侧仅 4 文件**：
  `M app/src/main/.../entry/EntryReceiver.kt`（+11 行接线）、`M app/src/main/.../feature/HostConvDelete.kt`（+3 行只读 accessor）、
  `?? app/src/main/.../probe/GconvDeleteProbe.kt`（新）、`?? app/src/test/.../probe/GconvDeleteProbeTest.kt`（新）。
  未发现其它源码、开关、构建脚本被改。
  - 范围说明（需知悉，非本 lane 越界）：`docs/_r88_r70_residual_plan.md`、`docs/派发审计台账.md` 也被修改，
    且新增 `docs/_r88_r70_selfreview.md`、`docs/_r88_r70_residual_review.md` —— `[实证]` 从 diff 内容看这些属于**前序规格/自审/台账阶段**
    （自审修订 9 项、三件套登记），并非 `r70-impl` lane 的产出；本轮 gate 复核的 4 文件契约未受影响。
    「其它文档一律没动」若按字面理解，则文档有变动，但属授权的前序阶段，与本次落码无关，不构成 no-go。
- **默认零行为变化（无常驻 hook、无 Kv 开关、探针靠广播显式触发）**：PASS。`[实证]` 探针入口只在 `ACTION_PROBE` +
  `op=gconvdel` 时经 `handles(op)` 触发（`:162-174`），无 `install` 期 hook、无新 Kv 键读写、无广播自注册；
  `hasHostLoader()` 只读。不敲 adb 广播时，现网路径与此前完全一致。
- **HostConvDelete.kt +3 行无副作用**：PASS。`[实证]` 所加仅 `:62-63` KDoc + `fun hasHostLoader(): Boolean = hostCl != null`，
  纯字段读取，不改 `install`/`enabled`/`notifyDeleted` 行为，不影响生产 gate 语义（gate 绕过仍成立，见 V1）。

**V6 小结**：源码/测试改动面精确为约定 4 文件，默认零行为变化成立，+3 行无副作用。文档变动属前序阶段，需 team-lead 知悉但不阻断。

[DONE V6]

## V7 · 三档红线（PASS/FAIL：**PASS**）

- **进入=未跑 gradle/adb/装机**：PASS。`[实证]` 本轮仅执行只读 `git status --short` / `git diff` 与 Read/Grep 源码，
  未运行任何 gradle 任务、未执行 adb、未触碰设备或配置、未改开关。
- **返回=只交付复核文档**：PASS。`[实证]` 唯一写入为本文档 `docs/_r70_impl_review.md`（先建骨架、逐项写盘）；
  最终给 team-lead 的回复只含产物路径 + 一句话 go/no-go，正文在文件里。不替用户决定真机动作。
- **复位=不改任何文件**：PASS。`[实证]` 除本文档外未改任何既有源码/单测/文档/开关；设备与配置全程未触碰。
- **只给 go/no-go，不自行装机**：PASS。本轮结论见下，装机/真机动作留给 team-lead 与用户决定。

**V7 小结**：三档红线全部遵守，无越界。

[DONE V7]

---

## go/no-go 结论

**GO（同意进入装机/真机阶段）**。R70 payload 变异探针的 4 文件落码通过装机前只读交叉复核（V1~V7 全 PASS），
可交主会话按既定安排装机；本子代理不自行装机、不替用户决定真机动作。

附带（非本轮 gate 范围、留给真机阶段执行，规格已写明）：空串实验必须最后做、`empty`/`missing` 各只发一次、
进入前用 `op=gconvdel sub=stat` 读 `installed=true`+`armed=true`+`fired=false` 确认装好（原「查 `GCONV_DELNOTIFY installed` 日志」姿势不可执行，见 V1 更正；installed=false 冷启后再 stat，仍 false 停手，并过滤 `no host classLoader`/`GCONV_DELNOTIFY ... fail`）、
命中日志指纹或肉眼跳动即急停、按四件套复位（含人工点开验消息），且三闸绿为台账转述、主会话装机前可自行复跑确认。

[DONE ALL]
