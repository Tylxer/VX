package com.lx.wxgroup.data

/**
 * 全模块配置项的**唯一定义处**（K4）。
 *
 * 设计要点：
 * 1. 加一个新开关只需要在 `Prefs.ALL` 里加一行 —— K2 渲染器据此自动画出来、
 *    K5 备份引擎据此自动导出导入，都不用改代码。
 * 2. 命名规范 `<域>.<项>`，全小写 + 下划线。
 * 3. 值一律存字符串：开关 "true"/"false"、数值 "3"、时间 "23:00"、名单 JSON 数组。
 *    存字符串是为了让备份文件人类可读、adb 查库一眼能看懂。
 * 4. 数值范围在 spec 里定死，越界一律**钳制到最近边界**，不弹错误（决策 #6）。
 */

/** 设置项控件的种类，K2 渲染器据此决定画什么 */
enum class PrefKind {
    SWITCH,  // 开关
    NUMBER,  // 数值（带 min/max/unit）
    TIME,    // 时间 HH:mm，精确到分钟（决策 #6）
    TEXT,    // 多行文本
    PATH,    // 路径，点进去选目录
    ENTER    // 点进去进下一级页（名单等）
}

/** 一个设置项的完整定义 */
data class PrefSpec(
    val key: String,
    val kind: PrefKind,
    val def: String,
    val domain: String,
    val title: String,
    val min: Int? = null,
    val max: Int? = null,
    val unit: String? = null,
    /**
     * **登记在表里，但不进设置页**（默认 false = 正常渲染）。
     *
     * 这个标记只影响 UI 一处：`Prefs.visible(domain)` 会把它滤掉，
     * 而 `Prefs.ALL` / `spec()` / `defaultOf()` / `Kv.exportAll()` / `BackupFlow.knownKeys`
     * **全部照旧包含它** —— 所以「已备份的配置不丢」和 `kvget/kvset` 探针都不受影响。
     *
     * 什么时候该用：某项**还没有消费点**（现在改它不会有任何效果），
     * 但**已经可能存在于用户的备份文件里**，删定义会让旧备份导入时被
     * `BackupMerge.knownKeys` 当未知 key 丢掉。这种「保留定义 + 不渲染」是
     * 唯一正确的空壳形态 —— 既不骗用户，也不丢数据。
     *
     * ⚠️ 反例：功能**将来要做**、现在只是没做完 ⇒ 那不该用 hidden，
     * 该把 `Prefs.ALL` 那一行直接删掉，等做完了再加回来。
     */
    val hidden: Boolean = false
)

/** key 常量。业务代码只引用这里，不写字面量 */
object Keys {
    // —— 聊天域 ——
    const val CHAT_GROUP_ROW_ENABLED = "chat.group_row_enabled"

    /**
     * R54：分组行改走「微信主库伪会话」（`wxgrp_<gid>`），由微信原生渲染，
     * 不再插自绘分组行（`GroupRowView`）。
     *
     * ⛔ **默认 false**，且这是回滚开关不是「没做完先关着」：关着时 `ConvFilter.rebuild()`
     * 完全沿用旧的 `groups.isEmpty()` 语义，自绘分组行原样工作；`ConvLayout` /
     * `GroupRowView` / `GroupedAdapter` 一个都没删 ⇒ 回滚只需把这个键置回 false，
     * 再由 `GroupConvStore.clean()` 清掉库里残留的 `wxgrp_` 行，零成本、不用发版。
     *
     * 同开**不会**出现两套分组行：`ConvFilter.rebuild()` 的 `|| gconvEnabled` 已让自绘行
     * 不出现，只有一套微信原生伪会话行（旧注释「两套行同时出现」与实现不符，已更正）。
     * 本轮已用 `effEnabled = enabled && !gconvEnabled` 消掉同开时 light 路径的
     * O(组数×2900) 空跑，故**无需强制关** [CHAT_GROUP_ROW_ENABLED]。
     *
     * ⚠️ 回滚坑：若按旧注释手动关过 [CHAT_GROUP_ROW_ENABLED]，回滚时**必须把它与
     * [GCONV_MODE] 一起复位**（前者开回 true、后者置回 false），否则 `enabled=false`
     * 会让 `rebuild()` 走「零改动」分支 ⇒ 分组行全没，容易被误判成回滚失败。
     *
     * 为什么切换后要冷启微信才生效：微信把会话标题/联系人放在内存缓存里，
     * 纯写库不刷列表、改名不重启也不生效（§10.1 #1/#5）；第一版也不覆盖标题
     * （标题是宿主自绘 View 而非 TextView，`feature/ConvMenuInject.kt:772`），
     * 改名统一走 `GroupConvStore.sync()` 写 `rcontact.nickname`，下次冷启生效。
     */
    const val GCONV_MODE = "chat.gconv_enabled"

    /**
     * 数据层分组行（gconv 路径）的**单人头像**：显示「该组最后发消息的人」的头像。
     *
     * - 只对 `wxgrp_<16hex>` 伪会话生效（`NativeConvAvatar` hook `modelavatar.x.i` 时先判前缀），
     *   真实联系人头像零影响；非四宫格、不合成 Bitmap，直接返回 lastSender 的微信头像。
     * - **兜底**：解不出 lastSender、或头像解码失败时**保持微信默认灰头像**（不设返回、放行原方法），
     *   绝无色块/白洞。
     * - **默认 true**：这是用户当前主路径（gconv=1）的目标视觉效果，不是「没做完先关着」；
     *   关掉只是退回微信默认群头像（灰色人形）。
     * - 运行时 `enabled = 本开关 ∧ [GCONV_MODE]`，二者都在装机时读一次 —— 切 gconv 需冷启，
     *   与本模块既有约定一致；gconv 关着时本 hook 零生效，不残留状态。
     */
    const val GCONV_AVATAR = "chat.gconv_avatar"

    /**
     * R67 b2：新建分组走宿主原生 insert API `s4.I(r4)`（让宿主自己发 `b(2)` 通知），
     * 实现「不冷启即时显示分组行」；关着 = 现状 execSQL 直写 rconversation（冷启才可见）。
     *
     * - 运行时 `enabled = 本开关 ∧ [GCONV_MODE]`；默认 false（实验）。
     * - 只影响 `rconversation` 的 insert；`rcontact`（标题来源）仍 execSQL 直写不变。
     * - 整套混淆名（`vj0.h8`/`vj0.e.v`/`r4` 7 个 setter/`s4.I`）绑 8.0.48/2588，
     *   版本不匹配时 [VersionGate] 已拦、反射失败还会降级回直写（见 NativeConvInsert）。
     */
    const val GCONV_NATIVE_INSERT = "chat.gconv_native_insert"

    /**
     * R70 A′：删除分组时，在 execSQL 删行事务提交后补发宿主删除通知
     * `s4.b(5, s4, "wxgrp_<hex>")`，触发宿主会话列表重查让分组行**不冷启即时消失**。
     *
     * - 运行时 `enabled = 本开关 ∧ [GCONV_MODE]`；默认 false（实验）。
     * - 只补发通知、不写库、不删消息、不调宿主 delete API；删行仍走 `GroupConvPlan.delete*Sql`。
     * - 整套混淆名（`vj0.h8.b` / `vj0.e.v` / `s4.b`）绑 8.0.48/2588，VersionGate 已全局拦；
     *   反射失败只告警、不影响删行（见 `feature/HostConvDelete.kt`）。
     */
    const val GCONV_DELETE_NOTIFY = "chat.gconv_delete_notify"

    /**
     * R89：会话列表查询层隐藏（加入分组的会话不再出现在主列表）。默认关，冷启生效。
     *
     * - 与「数据层分组行」[GCONV_MODE] 相互独立，可单开做正反对照。
     * - 持久化开关由 [Prefs] 里紧随 [GCONV_DELETE_NOTIFY] 的 PrefSpec 登记；
     *   运行时 `op=convsqlhide` 广播是**内存 A/B**，不写 Kv，冷启复位。
     */
    const val GCONV_SQL_HIDE = "chat.gconv_sql_hide"

    /**
     * 长按普通会话时，往**微信自己的菜单**里加「加入分组 / 标记已读」两项。
     *
     * 注入点是微信自己那个菜单 PopupWindow（详见
     * [com.lx.wxgroup.feature.ConvMenuInject]）：微信原生的
     * 标为未读 / 置顶 / 不显示该聊天 / 删除该聊天**全部保留**，我们只是追加在末尾。
     * 关掉则完全不干预长按，交回微信原生行为。
     */
    const val CHAT_CONV_MENU_ENABLED = "chat.conv_menu_enabled"

    /**
     * 诊断开关：开着时每次会话长按会把**菜单的全部内容** dump 到
     * `wxgroup_dbg.txt`（含每项的 groupId / itemId / 标题 / 可见性）。
     *
     * 只在模块加载时读一次，改完要重启微信。取证完记得关掉。
     */
    const val CHAT_MENU_DIAG = "chat.menu_diag"

    /**
     * K7 是否包装会话列表的 `OnItemLongClickListener`。
     *
     * ⚠️ **真机已验证它就是元凶**：包装会介入微信 `conversation.z2` 的调用回环
     * （z2 内部会回头调 `list.getOnItemLongClickListener()`，拿到的就是我们这一层），
     * 微信自己的 4 项菜单（标为未读 / 置顶 / 不显示 / 删除）因此**不再弹出**；
     * 把开关置 false 后菜单立刻恢复。→ 默认 false，长按链路零干预。
     *
     * 分组行（A5）不受影响：它有自己的 `View.OnLongClickListener` 且 return true，
     * 本来就不经过 ListView 的 OnItemLongClickListener。
     */
    const val CHAT_CONV_LONGCLICK_REMAP = "chat.conv_longclick_remap"

    const val CHAT_SHOW_UNREAD = "chat.show_unread"
    const val CHAT_DISABLE_PAT = "chat.disable_pat"
    const val CHAT_MUTE_AT_ENABLED = "chat.mute_at_enabled"
    const val CHAT_MUTE_AT_ALLOW = "chat.mute_at_allow"
    const val CHAT_MUTE_AT_EXCLUDE = "chat.mute_at_exclude"

    /**
     * R56：只防 @全体成员（**默认 true**）。
     *
     * - `true`  ⇒「防止被@」只认 `@所有人` / `@all`（大小写不敏感），用户配置的
     *   「我的昵称」[CHAT_AT_ALIASES] 一律不参与判定 ⇒ **@我的消息照常响铃**；
     * - `false` ⇒ 完全恢复旧行为：@所有人 / @all / @我的昵称 都静音。
     *
     * ⚠️ **只有把本开关关掉（置 false），[CHAT_AT_ALIASES] 才会重新参与判定**。
     */
    const val CHAT_MUTE_AT_ALL_ONLY = "chat.mute_at_all_only"

    /**
     * 原生转发（G1）：让转出去的消息**带「转发」标记**，而不是降级重发成一条普通消息。
     *
     * ⛔ **默认 false**，且这是刻意的，不是「没做完先关着」：
     * 这条链路要往微信自己的 `hl0/q1` 写字段（`q1.h` 子类型）、挂一个 `hl0/m`（ForwardInfo）、
     * 再直接调 `q1.a()/q1.b()` 入队 —— 全是**未经真机验证**的反射写宿主对象。
     * 锚点探测只能证明「类和方法还在」，**不能证明语义对**：子类型号或 ForwardInfo 字段填错时，
     * 轻则消息发出去但没有转发标记（界面上看不出来 = 假成功），重则发出空壳、或让微信抛异常。
     *
     * 关着 = 与引入这条链路之前的行为完全一致，一律走降级重发（已真机验证的通路）。
     *
     * 开法：`kvset chat.forward_native true` 后重启微信。先按 `docs/_r36_forward.md` 的判据验，
     * 验不过就保持关。
     */
    const val FORWARD_NATIVE = "chat.forward_native"

    /**
     * R76 P3 字节落盘：转发图片时预热下载原图，复制到逐目标独立临时大图文件后
     * 作为 `FileSender.send` 第 6 参 `bigImgPath` 覆盖 q1.j（优先级高于原生大图/缩略图）。
     *
     * **默认 true**：P3 是修复（解决降级重发读缩略图/半截图导致对端模糊），
     * 但保留开关供真机反向对照：`kvset chat.forward_p3_bigimg false` 后重启即回到修复前行为。
     */
    const val FORWARD_P3_BIGIMG = "chat.forward_p3_bigimg"

    /**
     * R86c 第4轮最终规格：复用已挂载的 `ok0/m1.e(tj/k)Z` before，从 `task.field_fullpath`
     * 现场枚举唯一 45522B / 内容 MD5 前 8 = cff4f5a5 的 `.jpg_hevc` 字节，只写 task.field_fullpath。
     *
     * **默认 false（关）**：新链未经真机验证，默认关保证行为与现状逐字节一致。
     * 广播 `op=hevc sub=on|off|stat` 运行时翻转（不持久化）；冷启按此默认值复位（静默）。
     * 不经 P3AdmitGate / 不改 FLOOR / 不调 b1.u8 / 不动 q1.j / 不碰 DB。
     */
    const val FORWARD_TASK_FULLPATH_HEVC = "chat.forward_task_fullpath_hevc"

    /**
     * 收到图片消息时**自动把原图下载下来**（不用手点「查看原图」）。
     *
     * 判定「是否已有原图」用 `ImgInfo.t == 1`（微信自己的 `AutoGetBigImgLogic` 用的
     * 就是这一个字段），已有时直接跳过 —— 不重复建下载任务。
     */
    const val CHAT_AUTO_HD_IMG = "chat.auto_hd_img"

    /** 自动加载原图的**允许名单**（空 = 所有会话都生效） */
    const val CHAT_AUTO_HD_ALLOW = "chat.auto_hd_allow"

    /** 自动加载原图的**排除名单**（排除优先于允许） */
    const val CHAT_AUTO_HD_EXCLUDE = "chat.auto_hd_exclude"

    /**
     * 自己的昵称 / 群昵称，用于判断「这条消息是不是 @了我」。
     *
     * 微信把 @ 渲染进通知正文（如 `verity: @V 3`），要认出 `@V` 里的 V 是不是自己，
     * 必须知道自己的昵称。模块目前没有读微信自身昵称的锚点（S8 里「自身 wxid」未定位），
     * 所以这一项由用户填。多个用逗号分隔（各群群昵称不同时可以都写上）。
     * **留空时只认 `@所有人`** —— 宁可漏判也不把 @别人 的消息静音。
     */
    const val CHAT_AT_ALIASES = "chat.at_aliases"
    const val CHAT_DND_ENABLED = "chat.dnd_enabled"
    const val CHAT_DND_START = "chat.dnd_start"
    const val CHAT_DND_END = "chat.dnd_end"
    const val CHAT_AUTO_DND_NEW_GROUP = "chat.auto_dnd_new_group"

    // —— 防撤回域（6 项，v6.3 定：全部默认关闭；+ 2 个辅助开关）——
    const val ANTIREVOKE_MSG = "antirevoke.msg"
    const val ANTIREVOKE_MEDIA_DELETE = "antirevoke.media_delete"

    /**
     * 防止朋友圈动态撤回（R42 起驱动**路线甲：写时拦截**，见 [ANTIREVOKE_SNS_BLOCK]）。
     */
    const val ANTIREVOKE_SNS = "antirevoke.sns"

    /**
     * R42 路线甲实测：**写时拦截**朋友圈「清可见位」。
     *
     * 微信删一条动态时会 `update("SnsInfo", ContentValues{ sourceType = 0, ... })`；
     * 开启后我们在 `updateWithOnConflict` 的 **before** 钩子里把 `sourceType` 这个键
     * 从 ContentValues 摘掉，让「清 bit1」这一步**永远不落地**
     * （机制来源见 `docs/_r42_wechatmagician.md`，WechatMagician 2017 的做法）。
     *
     * ⚠️ 与 [ANTIREVOKE_SNS]（主开关）的关系：
     * - 主开关 [ANTIREVOKE_SNS] 开启即驱动路线甲；本键是**调试覆盖**：
     *   true 强制开、false（默认）= 不覆盖、跟随主开关（`SnsGuard.blockEnabled =
     *   Kv.getBool(ANTIREVOKE_SNS) || Kv.getBool(ANTIREVOKE_SNS_BLOCK)`）。
     * - 两者任一开启即写时拦截生效。
     */
    const val ANTIREVOKE_SNS_BLOCK = "antirevoke.sns_block"

    /**
     * R42 方案 B 的**调试覆盖**：true ⇒ 强制**不拦** execSQL 里的 `sourceType & -9`。
     *
     * 为什么需要它：方案 B 的唯一验收方式是「同一套操作，开/关各跑一遍看位型轨迹」。
     * 主开关 [ANTIREVOKE_SNS] 一关会把**写时拦截（方案 A）**也一起关掉，两次实验的自变量就不止一个了。
     * 本键只关「SQL 改写」这一层，写时拦截照常 ⇒ 才是干净的单变量对照。
     *
     * 实现：`SnsGuard` 里 `sqlBlockEnabled = blockEnabled && !Kv.getBool(本键)`。
     * ⚠️ 它只能**关**不能**开**（默认 false = 跟随主开关）—— 单独开 SQL 改写而写时拦截关闭，
     * 位型根本到不了 `10`，拦它没有意义，允许反而会误导。
     */
    const val ANTIREVOKE_SNS_SQLBLOCK_OFF = "antirevoke.sns_sqlblock_off"
    const val ANTIREVOKE_COMMENT = "antirevoke.comment"
    const val ANTIREVOKE_COMMENT_DELETED_TAG = "antirevoke.comment_deleted_tag"
    const val ANTIREVOKE_SHOW_HINT = "antirevoke.show_hint"

    /**
     * 「恢复默认显示」：开启期间，被防撤回救下的消息**显示成正常撤回**的样子
     * （看起来跟没装模块一样）；关掉后恢复显示原文。
     *
     * ⚠️ 它只是**显示层的伪装**，不是真的撤回：
     * - 防撤回**照常在拦**，消息原文一直躺在库里（存在 `rescued` 表）；
     * - 开关只改「看起来是什么样」，关掉就全回来，**不会丢内容**；
     * - 开启期间新拦下的也一样显示成撤回，关掉后同样恢复。
     */
    const val ANTIREVOKE_RESTORE_VIEW = "antirevoke.restore_view"

    /**
     * 调试开关：连**自己撤回**也一起拦。
     *
     * 正常逻辑只拦他人撤回（需求 6.2 的作用域条款），但「他人撤回」要有小号配合才能验，
     * 平时不方便。开着这个开关就能用自己的撤回验证拦截链路到底通不通。
     * ⚠️ 验证完记得关掉，否则你自己也撤不回消息了。
     */
    const val ANTIREVOKE_DEBUG_SELF = "antirevoke.debug_self"

    // —— 红包域 ——

    /**
     * 6.3-A：领取界面已经弹出之后，自动点一下「拆红包 / 開 / 领取」按钮。
     *
     * 这是 **UI 层**的东西（判据在 `feature/RedPacketLogic`），默认关。
     *
     * ⚠️ **红包域只有这一个开关 + 三个数值/名单项**（2026-10-19 收尾定）。
     * ⛔ 2026-10-20 用户决定：消息层「自动抢红包」永久不做，勿恢复（LuckyLogic/LuckyProbe 已删除）。
     * 曾有一整套「消息层决策引擎」（6 个键 + `LuckyLogic` + `LuckyProbe` + 496 行单测），已整块删除：
     * `decide()` 在生产代码里**零调用点**，是"看起来能自动抢红包、实际什么都不做"的空壳。
     * 需求 6.3 只剩 UI 层：用户手动点开红包后自动点「开」，由 `feature/RedPacketLogic.kt` 实现。
     */
    const val REDPACKET_AUTO_OPEN = "redpacket.auto_open"

    /**
     * 领取界面出现后的**基准**等待时长（ms）。
     *
     * `RedPacket.scanDelays` 按它缩放成四拍扫描（base/3、base*3/4、base*11/8、base+2000）。
     * **下限 200ms**：0ms 秒抢是风控最容易识别的特征，也是用户最容易填出来的手误值。
     */
    const val REDPACKET_DELAY_MS = "redpacket.delay_ms"

    /**
     * 同一个红包最多试图点几次（= 最多派发几次触摸）。
     *
     * `RedPacket.maxAttempts` 读它，钳制在 1~4。默认 3：第一次空响后还给补发机会，
     * 但不会无限连点。
     */
    const val REDPACKET_MAX_ATTEMPTS = "redpacket.max_attempts"

    /**
     * 参与范围（TEXT，**裸文本不是 JSON**，逗号/顿号/空白分隔）。
     * 元素可以是 talker（`wxid_xxx` / `xxx@chatroom`）也可以是群显示名。
     * **留空 = 全部会话**。
     *
     * ⚠️ **当前无消费点**：UI 层（`RedPacket`）只在"用户已经手动点开红包"之后才动手，
     * 那时没有会话筛选的余地 —— 用户点开的红包就是要拆的红包。
     * 这两个键曾留给「消息层」用，但消息层已删除（见 [REDPACKET_AUTO_OPEN] 的注释）。
     *
     * 既然没有消费点，就不能在设置页画输入框（那是「说能做、实际不做」的空壳）。
     * 但它**又必须留在 `Prefs.ALL` 里**：用户旧备份文件里可能带着这两个 key，
     * 删掉定义会让 `BackupFlow.knownKeys` 把它们当未知 key 丢弃。
     * ⇒ 唯一正确的处置是 `hidden = true`：**保留定义、不渲染**。
     */
    const val REDPACKET_ALLOW = "redpacket.allow"

    /** 排除范围（格式同 [REDPACKET_ALLOW]）。⚠️ 同样**无消费点**、`hidden = true`，原因见上 */
    const val REDPACKET_EXCLUDE = "redpacket.exclude"

    // —— 朋友圈域 ——
    const val MOMENTS_AUTO_REFRESH = "moments.auto_refresh"
    const val MOMENTS_AUTO_LOAD = "moments.auto_load"
    const val MOMENTS_REFRESH_INTERVAL_H = "moments.refresh_interval_h"
    const val MOMENTS_AUTO_EXPORT = "moments.auto_export"
    const val MOMENTS_EXPORT_PATH = "moments.export_path"
    const val MOMENTS_EXPORT_LIST = "moments.export_list"

    /**
     * R28：导出时**排除广告**（`sourceType` 的 `bit5(32)`）。
     *
     * ⛔ 判据是位 **32**（`SnsInfo.isAd()`），**不是** 128 ——
     * 128 是「折叠/全文」位，拿它过滤会误杀正常动态。见 `MomentsLogic.SOURCE_FLAG_AD`。
     */
    const val MOMENTS_EXCLUDE_AD = "moments.exclude_ad"

    /**
     * 导出动态时**同时拷图片**（R26 起由编译期常量 `MomentsExport.COPY_IMAGES` 改成配置键）。
     *
     * ⚠️ 名字有讲究：拷的是**微信本地 SNS 缓存**里的图（`cache/<hash32>/sns/…`），
     * 不是从 CDN 下。所以它的能力边界是「只抓得到本机缓存里还在的图」——
     * 已删动态、冷启前的图都取不回。UI 文案必须写清楚，别让用户当图片备份用。
     */
    const val MOMENTS_COPY_IMAGES = "moments.copy_images"

    /**
     * R43：导出动态时**同时下载视频**（朋友圈原生视频，`type == 15`）。
     *
     * ⚠️ 与 [MOMENTS_COPY_IMAGES] 分开：图片是本地 sns 缓存直拷（不联网），视频是
     * 从 content 里的 `snsvideodownload` CDN 地址**联网下载**、体积大（数 MB~数十 MB），
     * 且 token 在有效期外就下不动。不该被图片开关顺带拖起来 ⇒ 独立开关、默认关。
     * 判据与 URL 形态见 `docs/_r43_video_probe.md`。
     */
    const val MOMENTS_COPY_VIDEOS = "moments.copy_videos"

    /**
     * R45：导出视频下载后**原地解密**前 131072 字节（朋友圈视频 CDN 下回来是密文）。
     *
     * 关掉 = 下载的仍是密文，用于反向对照（验证「解密」这一层真的是解密层带来的效果，
     * 而不是下载/落盘本身出了变化）。默认 true。
     *
     * ⚠️ 解密能力（[com.lx.wxgroup.feature.SnsVideoDecProbe.decryptInPlace]）已真机验证，
     * 但 **enc key 的提取**当前未落地（key 在微信磁盘缓存文件名 `sight_<mediaId>&enc<数字>` 里，
     * 不在 content protobuf 里，见 [MomentsLogic.snsVideoEncKey]）。key 提取补齐前，
     * `copyVideosForRow` 里抽到的 key 恒为 0 ⇒ 即便本开关为 true，实际也走「跳过解密」分支。
     */
    const val MOMENTS_VIDEO_DECRYPT = "moments.video_decrypt"

    /**
     * R42 bit3 相册位补位的**反向对照开关**（布尔，`true` = 关补位、降级回纯摘键）。
     *
     * ⛔ 刻意**不登记 PrefSpec**：它只走 `op=kvset` 调试通道翻转，不该出现在设置界面，
     * `PrefsVisibilityTest` 只遍历 [Prefs.ALL]，未登记即不受约束。
     * 关掉它只停「写回补位」，A（写时拦截）/ B（`&-9`→`-1`）两层完全不动 ——
     * 反向对照的自变量必须唯一；用主开关关会一次停掉三层，证明不了「主页出现」是补位带来的。
     * 未设置即 `Kv.getBool=false` ⇒ `!false` ⇒ **补位默认开启**。
     */
    const val SNS_ALBUM_FIX_OFF = "antirevoke.sns_album_fix_off"

    // ⛔ 2026-10-27 已删：`sns.cdn_img` / `sns.cdn_rewrite_path` 两个键。
    //    随整条朋友圈图片 CDN 通路（`SnsCdnImage` 等 4 个源文件）一并物理删除，
    //    朋友圈图片已改道「SNS 缓存索引直扫」（`MomentsExport.buildSnsIndex`）。
    //    ⛔ 勿按 git 历史恢复：CDN 通路实测从不触发（判据见下方原注释）。

    /**
     * 定时刷新 / 自动导出的**内部状态**（epoch millis 字符串，读不到按 0 = 从没做过）。
     *
     * ⚠️ **刻意不进 `Prefs.ALL`**：进了就会显示在设置页、还会被备份引擎带走，
     * 而它只是「上次什么时候刷过」的运行状态，换机重置没有意义。
     * Kv 对未登记的 key 也能正常读写（`defaultOf` 返回空串），只是不出现在 UI/备份里。
     */
    const val MOMENTS_LAST_REFRESH_AT = "moments.last_refresh_at"
    const val MOMENTS_LAST_EXPORT_AT = "moments.last_export_at"

    /**
     * 图片**回填轮的低水位游标**（格式 `src:createTime:snsId`，见 `MomentsLogic.parseFillCursor`）。
     *
     * 语义：本轮扫到哪儿，下轮从那儿继续往更旧扫，扫到底回绕到最新 —— 让回填真轮转，
     * 而不是每轮都把配额花在最新那 200 条上（R26 复核 §8(b)）。
     *
     * ⚠️ 同 [MOMENTS_LAST_EXPORT_AT]：**刻意不进 `Prefs.ALL`** —— 纯运行状态，
     * 换机/清空更有意义，也不该被备份带走。
     */
    const val MOMENTS_FILL_CURSOR = "moments.fill_cursor"

    /**
     * 视频**回填轮的低水位游标**（格式同 [MOMENTS_FILL_CURSOR]，见 `MomentsLogic.parseFillCursor`）。
     *
     * ⚠️ 与图片回填游标**分开存**：视频回填是独立一轮（判据是 `type == 15`，图片是 mediaId），
     * 开关互不影响 —— 开/关 `copy_videos` 不该打乱图片回填的进度，反之亦然。
     * 同 [MOMENTS_LAST_EXPORT_AT]：纯运行状态，**刻意不进 `Prefs.ALL`**。
     */
    const val MOMENTS_VIDEO_FILL_CURSOR = "moments.video_fill_cursor"

    /**
     * 历史 txt 去链接的**轮转游标**（格式 `start/total`，见 `MomentsLogic.txtCleanStart`）。
     *
     * 语义：本轮从第几个文件开始洗，下轮接着往后推，扫到底回绕。原先只存在进程内的
     * `AtomicLong runs` 里，**冷启即归零** ⇒ 微信每次重启都从第 0 个重新洗，
     * 冷启频繁时第 `CLEAN_TXT_PER_RUN` 个之后永远轮不到（R101 P2-1）。
     *
     * ⚠️ 同 [MOMENTS_LAST_EXPORT_AT]：纯运行状态，**刻意不进 `Prefs.ALL`**。
     */
    const val MOMENTS_TXT_CLEAN_CURSOR = "moments.txt_clean_cursor"

    // —— 群发域 ——
    const val BROADCAST_INTERVAL_S = "broadcast.interval_s"
    const val BROADCAST_LAST_TEXT = "broadcast.last_text"
    const val BROADCAST_TARGETS = "broadcast.targets"

    // —— 调试 ——
    const val DEBUG_LOG = "debug.log"

    /**
     * R37 裁决探针：`readSnaps` 的 46ms 到底花在哪。
     *
     * 开着时每次 `rebuild` 的全量读之后会**额外跑 5 段循环**（顺序 `getItem`、
     * `getItem(0)`、`getItem(n-1)`、纯反射、纯分配），**每段最多 500 次**（n 仍会打进日志），
     * 打一条 `K7 snapprobe` 把五段耗时 + 真实 n + 钳后上限 + GC 计数 + 是否在滚动全列出来
     * —— 用来裁决 H1（微信 `getItem` 慢）/ H2（我们反射+装箱）/ H3（GC），顺带判
     * 容器是不是链表（尾部访问显著慢于顺序遍历 ⇒ O(n²) 候选 D）。
     *
     * ⚠️ **默认关**，且只该在取证时开。关着时 `readSnaps` 只多一次 `uptimeMillis` 比较
     * （Kv 读被挡在 30s 节流窗口之后，不会每次 rebuild 都查一次 SQLite）；
     * 开着时每次取数仍是主线程同步的几百毫秒开销，且**滚动帧里不取**（丢到静止窗口）。
     * 开法：`python tools/dev.py probe kvset --key debug.k7_snap_probe --val true`
     * （不用重启微信）。取完证记得关回 false。
     * 判读表见 `docs/_r37_k7_twostage.md` §1.4。
     */
    const val DEBUG_K7_SNAP_PROBE = "debug.k7_snap_probe"

    /**
     * R49 阶段二 · R-C 结构化写事件探针（`SnsWriteProbe`）的**第三个独立开关**。
     *
     * ⛔ 与防撤回域的 `antirevoke.sns` / `antirevoke.sns_block` **零耦合**：
     * 本开关只控制「before 钩子里是否记录结构化写事件账本」，不改 R42 写时拦截 /
     * bit3 写回 / `[已删除]\n` 前缀 / `SnsSqlRewrite` 的 `& -9 → & -1` 改写中的任何行为。
     * ⛔ 临时全放行仍需把上面两个 R42 开关**都关**，与本开关无关。
     *
     * 默认 `false`（`Kv.getBool` 未设置即 false）：关闭时 `SnsGuard`/`SnsBlockProbe`
     * 的 before 里**除一个 boolean 判断外零额外动作**；开启时账本也只是进程内只读结构，
     * 冷启（进程重建）天然清零，`arm` 之前的写事件不追溯记录。
     *
     * ⚠️ **故意不进 `Prefs.ALL`**：避免与防撤回域两个开关在设置页并列造成「耦合」误解；
     * 只由 `op=writeprobe sub=arm|disarm` 写模块自有 KV 控制（⛔ 不写微信库）。
     * 真机开法：`--es op writeprobe --es sub arm`（取完证 `sub=disarm`）。
     */
    const val SNS_WRITE_PROBE = "sns.write_probe"
}

/** 配置项的元数据总表。遍历它就能渲染出全部设置页 */
object Prefs {

    /**
     * 朋友圈导出默认目录 = **公共目录**，用户能用系统文件管理器直接打开。
     *
     * ⛔ 旧值 `Android/data/com.tencent.mm/files/WechatXposed/moments` 已废弃：
     *   Android 11+ 起该目录对第三方应用（含系统文件管理器）不可见，
     *   用户根本进不去 ⇒ 导出等于白导。2026-10-26 真机 M7 定案换成
     *   `Documents/WXGroup/moments`（与备份 `Documents/WXGroup` 同根，用户只找一处）。
     *
     * 已验证可写：设备 Android 16 / 微信 targetSdk=34 下
     * `MOMENT path ... writable=true`，因为 `/sdcard/Documents` 的 owner 就是微信 uid，
     * **不需要 SAF 授权**。见 `docs/_r19_M4M6M7_真机验证.md`。
     *
     * ⚠️ 旧值仍保留在 [LEGACY_EXPORT_PATH] 用于迁移已有配置，别删。
     */
    const val DEFAULT_EXPORT_PATH =
        "/storage/emulated/0/Documents/WXGroup/moments"

    /**
     * 旧默认值。只在**迁移**时用：老用户的 Kv 里已经持久化了这个字符串，
     * 光改默认值对他们无效（`getString` 读到的是库里的旧值）。
     * 见 `MomentsLogic.isLegacyExportPath`。
     */
    const val LEGACY_EXPORT_PATH =
        "/storage/emulated/0/Android/data/com.tencent.mm/files/WechatXposed/moments"

    val ALL: List<PrefSpec> = listOf(
        // 聊天域
        PrefSpec(Keys.CHAT_GROUP_ROW_ENABLED, PrefKind.SWITCH, "true", "聊天", "启用分组行"),
        // R54：数据层伪会话分组行。默认关（回滚零成本）；开它时记得把上面的自绘分组行关掉（互斥）。
        // 切换后冷启微信才生效（微信联系人/会话内存缓存，§10.1）。
        PrefSpec(
            Keys.GCONV_MODE, PrefKind.SWITCH, "false", "聊天",
            "数据层分组行（实验，默认关；切换后冷启微信生效）"
        ),
        PrefSpec(
            Keys.GCONV_AVATAR, PrefKind.SWITCH, "true", "聊天",
            "数据层分组行显示最后发消息人的头像（切换后冷启微信生效）"
        ),
        PrefSpec(
            Keys.GCONV_NATIVE_INSERT, PrefKind.SWITCH, "false", "聊天",
            "数据层分组行：新建走宿主原生插入 API（实验，默认关；切换后冷启微信生效）"
        ),
        PrefSpec(
            Keys.GCONV_DELETE_NOTIFY, PrefKind.SWITCH, "false", "聊天",
            "删组后补发宿主删除通知使分组行即时消失（实验，默认关；冷启生效）"
        ),
        // R89：查询层隐藏（加入分组的会话不再出现在微信主聊天列表，只有进分组页可见）。
        // 切换后冷启微信生效；与「数据层分组行」相互独立，可单开做正反对照。
        PrefSpec(
            Keys.GCONV_SQL_HIDE, PrefKind.SWITCH, "false", "聊天",
            "隐藏已分组会话（查询层，实验）"
        ),
        PrefSpec(
            Keys.FORWARD_NATIVE, PrefKind.SWITCH, "false", "聊天",
            "原生转发（带「转发」标记）—— 未真机验证，默认关；关着走降级重发"
        ),
        PrefSpec(
            Keys.FORWARD_P3_BIGIMG, PrefKind.SWITCH, "true", "聊天",
            "P3 字节落盘：转发图片预热下载原图+独立临时大图（修复，默认开；可关掉做反向对照）"
        ),
        PrefSpec(
            Keys.FORWARD_TASK_FULLPATH_HEVC, PrefKind.SWITCH, "false", "聊天",
            "转发图片清晰度：m1.e before 注入唯一 45522B/cff4f5a5 hevc（实验，默认关；未真机终审）"
        ),
        PrefSpec(
            Keys.CHAT_CONV_MENU_ENABLED, PrefKind.SWITCH, "true", "聊天",
            "长按会话菜单加「加入分组」（追加在微信菜单末尾，不顶掉原生项）"
        ),
        PrefSpec(
            Keys.CHAT_MENU_DIAG, PrefKind.SWITCH, "false", "聊天",
            "调试：dump 会话长按菜单内容到 wxgroup_dbg.txt（重启微信生效）"
        ),
        PrefSpec(
            Keys.CHAT_CONV_LONGCLICK_REMAP, PrefKind.SWITCH, "false", "聊天",
            "包装会话列表长按监听（开着会让微信原生会话菜单消失，别开）"
        ),
        PrefSpec(Keys.CHAT_SHOW_UNREAD, PrefKind.SWITCH, "true", "聊天", "显示未读"),
        PrefSpec(Keys.CHAT_DISABLE_PAT, PrefKind.SWITCH, "false", "聊天", "关闭拍一拍"),
        PrefSpec(Keys.CHAT_MUTE_AT_ENABLED, PrefKind.SWITCH, "false", "聊天", "开启防止被@"),
        // R56：默认开，@我照常响铃、只静音 @全体（见 Keys.CHAT_MUTE_AT_ALL_ONLY）
        PrefSpec(
            Keys.CHAT_MUTE_AT_ALL_ONLY, PrefKind.SWITCH, "true", "聊天",
            "只防@全体成员（@我照常提醒）"
        ),
        PrefSpec(Keys.CHAT_MUTE_AT_ALLOW, PrefKind.ENTER, "[]", "聊天", "设置允许名单"),
        PrefSpec(Keys.CHAT_MUTE_AT_EXCLUDE, PrefKind.ENTER, "[]", "聊天", "设置排除名单"),
        PrefSpec(
            Keys.CHAT_AUTO_HD_IMG, PrefKind.SWITCH, "false", "聊天",
            "自动加载原图（收到图片就后台下原图，不用手点「查看原图」）"
        ),
        PrefSpec(Keys.CHAT_AUTO_HD_ALLOW, PrefKind.ENTER, "[]", "聊天", "原图：设置允许名单"),
        PrefSpec(Keys.CHAT_AUTO_HD_EXCLUDE, PrefKind.ENTER, "[]", "聊天", "原图：设置排除名单"),
        // 判断「@我」用。留空则只认 @所有人（见 Keys.CHAT_AT_ALIASES 的注释）
        // ⚠️ 只在「只防@全体成员」关掉时生效（R56，见 Keys.CHAT_MUTE_AT_ALL_ONLY）
        PrefSpec(Keys.CHAT_AT_ALIASES, PrefKind.TEXT, "", "聊天", "我的昵称（判断@我）"),
        PrefSpec(Keys.CHAT_DND_ENABLED, PrefKind.SWITCH, "false", "聊天", "免打扰"),
        // 起止相等 = 不生效，不是全天（决策 #7）
        PrefSpec(Keys.CHAT_DND_START, PrefKind.TIME, "23:00", "聊天", "开始时间"),
        PrefSpec(Keys.CHAT_DND_END, PrefKind.TIME, "07:00", "聊天", "结束时间"),
        PrefSpec(Keys.CHAT_AUTO_DND_NEW_GROUP, PrefKind.SWITCH, "false", "聊天", "新加群自动免打扰"),

        // 防撤回域：默认全关，由用户自己开（决策 #2）
        PrefSpec(Keys.ANTIREVOKE_MSG, PrefKind.SWITCH, "false", "防撤回", "防止消息撤回"),
        PrefSpec(Keys.ANTIREVOKE_MEDIA_DELETE, PrefKind.SWITCH, "false", "防撤回", "实验：拦截撤回图片/视频媒体表 delete"),
        PrefSpec(Keys.ANTIREVOKE_SNS, PrefKind.SWITCH, "false", "防撤回", "防止朋友圈动态撤回"),
        // R42 路线甲写时拦截的调试覆盖：true 强制开；false（默认）跟随上面的主开关。
        PrefSpec(
            Keys.ANTIREVOKE_SNS_BLOCK, PrefKind.SWITCH, "false", "防撤回",
            "实验：拦截朋友圈删除写库（摘 sourceType，测完关掉）"
        ),
        // R42 方案 B 的 A/B 对照开关：只关「execSQL 的 & -9 改写」这一层，写时拦截照常。
        PrefSpec(
            Keys.ANTIREVOKE_SNS_SQLBLOCK_OFF, PrefKind.SWITCH, "false", "防撤回",
            "实验：不拦 SQL 清相册位（A/B 对照，测完关掉）"
        ),
        PrefSpec(Keys.ANTIREVOKE_COMMENT, PrefKind.SWITCH, "false", "防撤回", "防止评论撤回"),
        PrefSpec(Keys.ANTIREVOKE_COMMENT_DELETED_TAG, PrefKind.SWITCH, "false", "防撤回", "显示评论[已删除]标签"),
        // 📌 R21d 起语义变更：原来是「插入一条独立的提示行」，现在是「在原文气泡上画角标」。
        // 原因见 feature/RevokeRescue.kt 的 insertHint KDoc（负数 msgId 让微信闪退 + 提示行错位）。
        // ⚠️ key 名不改（改名会让老用户的选择丢失），只改展示文案。
        PrefSpec(Keys.ANTIREVOKE_SHOW_HINT, PrefKind.SWITCH, "false", "防撤回", "在原文上标「已阻止撤回」"),
        PrefSpec(Keys.ANTIREVOKE_RESTORE_VIEW, PrefKind.SWITCH, "false", "防撤回", "恢复默认显示"),
        PrefSpec(
            Keys.ANTIREVOKE_DEBUG_SELF, PrefKind.SWITCH, "false", "防撤回",
            "调试：连自己撤回也拦（验证拦截是否生效用，测完关掉）"
        ),

        // 红包域。⚠️ 只有 UI 层 4 项（消息层引擎已删除，见 REDPACKET_AUTO_OPEN 的注释）
        PrefSpec(Keys.REDPACKET_AUTO_OPEN, PrefKind.SWITCH, "false", "红包", "自动点击拆红包"),
        // ⚠️ 200 / 10000 与 RedPacket.scanDelays 的钳制范围一致，刻意不引 feature 包过来
        //    —— data 是 feature 的下层。真正在兜底的是 RedPacket 里的 coerceIn。
        PrefSpec(
            Keys.REDPACKET_DELAY_MS, PrefKind.NUMBER, "800", "红包", "识别后的等待时长",
            min = 200, max = 10_000, unit = "毫秒"
        ),
        PrefSpec(
            Keys.REDPACKET_MAX_ATTEMPTS, PrefKind.NUMBER, "3", "红包", "同一红包最多试图点击几次",
            min = 1, max = 4, unit = "次"
        ),
        PrefSpec(
            Keys.REDPACKET_ALLOW, PrefKind.TEXT, "", "红包",
            "参与范围（逗号分隔 wxid / 群名，留空=全部；当前无消费点）",
            hidden = true
        ),
        PrefSpec(
            Keys.REDPACKET_EXCLUDE, PrefKind.TEXT, "", "红包",
            "排除范围（逗号分隔，优先于参与范围；当前无消费点）",
            hidden = true
        ),

        // 朋友圈域
        PrefSpec(Keys.MOMENTS_AUTO_REFRESH, PrefKind.SWITCH, "false", "朋友圈", "定时刷新朋友圈"),
        PrefSpec(Keys.MOMENTS_AUTO_LOAD, PrefKind.SWITCH, "true", "朋友圈", "自动加载朋友圈动态"),
        PrefSpec(
            Keys.MOMENTS_REFRESH_INTERVAL_H, PrefKind.NUMBER, "3", "朋友圈", "刷新时间间隔",
            min = 1, max = 24, unit = "小时"
        ),
        PrefSpec(Keys.MOMENTS_AUTO_EXPORT, PrefKind.SWITCH, "false", "朋友圈", "自动导出朋友圈动态"),
        PrefSpec(Keys.MOMENTS_EXPORT_PATH, PrefKind.PATH, DEFAULT_EXPORT_PATH, "朋友圈", "路径"),
        PrefSpec(Keys.MOMENTS_EXPORT_LIST, PrefKind.ENTER, "[]", "朋友圈", "设置自动导出名单"),
        // R28 广告黑名单。默认**开**：广告不是「好友的动态」，导出它属于噪音。
        PrefSpec(
            Keys.MOMENTS_EXCLUDE_AD, PrefKind.SWITCH, "true", "朋友圈",
            "排除广告（按 sourceType 的广告位判定）"
        ),
        // R26：图片导出。默认关（真机只验到「链路通」，见 MomentsExport 的 KDoc）。
        // ⚠️ 摘要必须写明「只导缓存里已有的图」——否则用户会以为能当图片备份用。
        PrefSpec(
            Keys.MOMENTS_COPY_IMAGES, PrefKind.SWITCH, "false", "朋友圈",
            "导出图片（仅微信本地缓存里已有的图；历史/已删动态的图取不回）"
        ),
        // R43：视频导出。默认关（snsvideodownload 裸 HTTP 当前 400 未解，见 docs/_r43_video_probe.md）。
        // ⚠️ 摘要必须写明「需联网下载、下不动是常态」—— 别让用户当视频备份用。
        PrefSpec(
            Keys.MOMENTS_COPY_VIDEOS, PrefKind.SWITCH, "false", "朋友圈",
            "导出视频（朋友圈原生视频，需联网下载；token 过期/下不动是常态）"
        ),
        // R45 解密。默认开（关掉 = 下载的仍是密文，用于反向对照验证解密层）。
        // ⚠️ 消费点已接（copyVideosForRow），但 enc key 提取未落地 ⇒ 当前 key 恒 0、恒走跳过分支。
        PrefSpec(
            Keys.MOMENTS_VIDEO_DECRYPT, PrefKind.SWITCH, "true", "朋友圈",
            "导出视频解密（前 131072 字节密文转明文）"
        ),
        // ⛔ 2026-10-27 已删：这里原本登记着 `sns.cdn_img` / `sns.cdn_rewrite_path` 两项
        //    （hidden = true）。随整条 CDN 通路一并物理删除，判死判据保留备查：
        //      - sns.cdn_img：真机定案（docs/取证结论.md ⑫.9，2026-10-24）两条 ——
        //        ① 出参 picCachePath 字段**存在但恒为空**（hitPicE=7 / hitNoField=0）⇒ 拿不到落盘路径；
        //        ② 批量下载请求 `ok0.x0#n` **一次都没被调用**（hitN=0）⇒ 通路根本没发生。
        //      - sns.cdn_rewrite_path：零消费点（只在 refreshCfg() 被写入，全类无读取），从未实现的预留。
        //    ⚠️ 删除定义会让旧备份里的这两个 key 被 BackupMerge 当「未登记 key」丢弃
        //       （`BackupMerge.kt:165`，并计入 settingsDropped 提示）。已确认这是**容错丢弃、不拒绝导入**，
        //        且这两个开关在通路删除后无论真假都无任何效果 ⇒ 丢弃零损失。
        //    ⛔ 勿按 git 历史恢复。

        // 群发域
        PrefSpec(
            Keys.BROADCAST_INTERVAL_S, PrefKind.NUMBER, "30", "群发", "发送间隔",
            min = 1, max = 600, unit = "秒"
        ),
        PrefSpec(Keys.BROADCAST_LAST_TEXT, PrefKind.TEXT, "", "群发", "消息内容"),
        PrefSpec(Keys.BROADCAST_TARGETS, PrefKind.ENTER, "[]", "群发", "选择发送目标"),

        // 调试
        PrefSpec(Keys.DEBUG_LOG, PrefKind.SWITCH, "false", "调试", "调试日志"),
        PrefSpec(
            Keys.DEBUG_K7_SNAP_PROBE, PrefKind.SWITCH, "false", "调试",
            "调试：量会话快照 46ms 花在哪（探针本身很贵，取完证关掉）"
        )
    )

    private val byKey: Map<String, PrefSpec> = ALL.associateBy { it.key }

    fun spec(key: String): PrefSpec? = byKey[key]

    /** 取默认值；未登记过的 key 返回空串，不抛异常 */
    fun defaultOf(key: String): String = byKey[key]?.def ?: ""

    /**
     * 按域取配置，用于渲染某个二级页。
     *
     * ⚠️ **这个函数不过滤 `hidden`**（它答的是「这个域登记了哪些 key」，
     * 备份/统计口径要的是全集）。**渲染一律用 [visible]**。
     */
    fun byDomain(domain: String): List<PrefSpec> = ALL.filter { it.domain == domain }

    /**
     * 按域取**要画出来**的配置 —— 渲染器唯一该用的入口。
     *
     * 比 [byDomain] 多滤掉 `hidden = true` 的项（定义还在、备份还在、探针还在，
     * 只是不给用户看一个改了也没用的输入框）。理由见 [PrefSpec.hidden]。
     */
    fun visible(domain: String): List<PrefSpec> = byDomain(domain).filter { !it.hidden }

    /** 数值钳制到 [min, max]；不是数值型或没有范围则原样返回 */
    fun clamp(key: String, value: Int): Int {
        val s = byKey[key] ?: return value
        val lo = s.min
        val hi = s.max
        return when {
            lo != null && hi != null -> value.coerceIn(lo, hi)
            lo != null -> maxOf(value, lo)
            hi != null -> minOf(value, hi)
            else -> value
        }
    }
}
// [DONE] R45-02
