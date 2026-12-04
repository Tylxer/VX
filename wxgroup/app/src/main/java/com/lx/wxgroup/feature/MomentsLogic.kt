package com.lx.wxgroup.feature

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 需求 6.4「朋友圈」——定时刷新 / 自动加载 / 自动导出的**纯逻辑**（零 Android 依赖）。
 *
 * 抽出来的理由跟 [SnsTagLogic] 一样：目录名格式、名单命中、下次刷新时刻这些判据
 * 写错了要**上真机跑一轮**（开微信 → 进朋友圈 → 等定时器 → adb pull 看目录）才能发现，
 * 一次就是十几分钟。放在这里可以先跑 JVM 单测锁住。
 *
 * ⚠️ 本文件**禁止 import 任何 android.* / xposed.* / 项目内其它类**，否则单测加载不了。
 *
 * ## 目录结构（需求定死）
 * ```
 * <导出路径>/昵称(wxid)/yyyy-MM-dd-HHmm/
 *      -3447438253133393222.txt    ← text 文本
 *      <原图>                       ← 图片（命名规则已取证 R15，见 Keys.MOMENTS_COPY_IMAGES）
 * ```
 * 昵称在前是为了**人读得懂**，括号里带 wxid 是为了**唯一**（昵称会重名、会改）。
 */
object MomentsLogic {

    // ------------------------------------------------------------------ 常量

    /** 日期文件夹格式（需求定死：`yyyy-MM-dd-HHmm`，例 `2026-06-10-0516`） */
    const val DAY_PATTERN = "yyyy-MM-dd-HHmm"

    const val TEXT_EXT = ".txt"

    /** 文本文件名前缀：纯 snsId，便于回查归档库（与 `sns_archive.sns_id` 同一位模式） */
    const val UNKNOWN_USER = "unknown"

    /** 导出前的可用空间下限：低于它就判定「空间不足」弹窗，不写一字节 */
    const val MIN_FREE_BYTES = 32L * 1024 * 1024

    /**
     * 刷新间隔的合法范围（与 `Prefs.ALL` 里 `moments.refresh_interval_h` 的 min/max 一致）。
     * 这里再钳一次是因为 Kv 读出来的是字符串，可能被人手改成 0 或 999。
     */
    const val MIN_INTERVAL_H = 1
    const val MAX_INTERVAL_H = 24

    /** 到期但环境不满足（没充电 / 没 WiFi）时，隔多久再判一次 */
    const val RETRY_MS = 10 * 60_000L

    // ------------------------------------------------------------------ 自动加载判据

    /**
     * 「距列表末尾还有几条」之内算贴底（onBind 的 [pos] 与 [size] 都来自
     * `WxRecyclerAdapter.onBindViewHolder` + `getData()`，错位也不影响这个判定：
     * 错位一两位仍在窗口内）。
     */
    const val LOAD_NEAR_END = 3

    /** 同一轮浏览里最多自动触发多少次「拉更多」（防失控滚到底） */
    const val LOAD_MAX_PER_SESSION = 30

    /** 两次自动触发之间的最小间隔（毫秒） */
    const val LOAD_MIN_INTERVAL_MS = 1_500L

    /** 导出两轮之间的最小间隔（毫秒） */
    const val EXPORT_MIN_INTERVAL_MS = 10 * 60_000L

    // ------------------------------------------------------------------ sourceType 位定义
    //
    // ⛔ 2026-10-27 R28 修正：`bit7(128)` **不是**广告位（旧结论写错了，已订正）。
    //    字面证据见 `docs/_r28_ad_flag_forensics.md`：
    //      - `SnsInfo.isAd()` 方法体 = `isSourceExist(32)`（`const/16 v2,#int 32`）；
    //      - `AdSnsInfo.convertToSnsInfo()` 显式 `addSourceFlag(2)` + `addSourceFlag(32)`；
    //      - 广告落库 `AdSnsInfoStorageLogic.x.n()` 同样 `|= 32`；
    //      - 新版 `ImproveSnsInfo.isAd()`（另一份独立实现）也用 32。
    //    而 128 是「折叠 / 长文本需要点『全文』」位 —— 实测值 130 = 128|2 是**正常的折叠动态**，
    //    按 128 过滤会把这一类整组误杀。

    /** `bit1(2)`：进时间线（可见）。时间线取数 SQL 一律带 `sourceType & 2 != 0` */
    const val SOURCE_FLAG_TIMELINE = 2

    /** `bit2(4)`：自己私密 */
    const val SOURCE_FLAG_PRIVATE = 4

    /** `bit5(32)`：**广告**。`SnsInfo.isAd()` 判的就是这一位 */
    const val SOURCE_FLAG_AD = 32

    /** `bit7(128)`：折叠（长文本要展开「全文」）。⛔ **不是广告**，别拿它做广告黑名单 */
    const val SOURCE_FLAG_FOLDED = 128

    /** 这条动态是不是广告（[SOURCE_FLAG_AD]）。纯位运算，单测覆盖 */
    fun isAd(sourceType: Int): Boolean = sourceType and SOURCE_FLAG_AD != 0

    private val DAY_FMT = DateTimeFormatter.ofPattern(DAY_PATTERN, Locale.US)
    private val FULL_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    // ------------------------------------------------------------------ 目录 / 文件名

    /**
     * `yyyy-MM-dd-HHmm`。
     *
     * ⚠️ 传 [zone] 而不是默认 systemDefault 是为了单测可复现（CI 机器的时区未必是 Asia/Shanghai）。
     */
    fun dayDir(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        runCatching {
            ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), zone).format(DAY_FMT)
        }.getOrDefault("0000-00-00-0000")

    /** 全量时间（写进 text 文本里给人看） */
    fun fullTime(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        runCatching {
            ZonedDateTime.ofInstant(Instant.ofEpochMilli(millis), zone).format(FULL_FMT)
        }.getOrDefault("未知时间")

    /**
     * 目录名清洗：去掉文件系统不允许 / 跨系统不友好的字符。
     *
     * ⚠️ 微信昵称里真的会出现 `/` `:` `*` 这类字符（实测昵称带 `/` 会让 mkdirs 静默失败，
     * 表现为「导出开关开着但目录里什么都没有」），必须逐个替换而不是只去空格。
     */
    private val ILLEGAL = Regex("""[\\/:*?"<>|\r\n\t]""")
    private val SPACES = Regex("""\s+""")

    fun safeName(raw: String?, max: Int = 32): String {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return ""
        val cleaned = ILLEGAL.replace(s, "_").let { SPACES.replace(it, " ") }
            .trim().trim('.', ' ')
        // 全是下划线/空白（例如 "///"）→ 视为没有名字，让 userDir 落到 UNKNOWN_USER
        if (cleaned.isEmpty() || cleaned.all { it == '_' || it.isWhitespace() }) return ""
        return if (cleaned.length > max) cleaned.substring(0, max).trim('.', ' ') else cleaned
    }

    /** `昵称(wxid)`；缺哪个就用哪个，都没有才落到 [UNKNOWN_USER] */
    fun userDir(nick: String?, wxid: String?): String {
        val n = safeName(nick)
        val w = safeName(wxid, 64)
        return when {
            n.isNotEmpty() && w.isNotEmpty() -> "$n($w)"
            w.isNotEmpty() -> w
            n.isNotEmpty() -> n
            else -> UNKNOWN_USER
        }
    }

    /** 拼路径：自动吃掉多余 `/`，空段跳过。⚠️ 首段的前导 `/` 必须保留（否则变相对路径） */
    fun join(vararg parts: String?): String {
        val sb = StringBuilder()
        for (p in parts) {
            val s = p?.trim().orEmpty()
            if (s.isEmpty()) continue
            val seg = s.trim('/')
            if (seg.isEmpty()) continue
            if (sb.isEmpty()) {
                if (s.startsWith("/")) sb.append('/')
            } else if (!sb.endsWith("/")) sb.append('/')
            sb.append(seg)
        }
        return sb.toString()
    }

    /** 一条动态的完整导出目录：`<root>/昵称(wxid)/yyyy-MM-dd-HHmm` */
    fun exportDir(
        root: String,
        nick: String?,
        wxid: String?,
        millis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = join(root, userDir(nick, wxid), dayDir(millis, zone))

    // ------------------------------------------------- 账户目录：按 wxid 锚定 + 历史合并
    //
    // ## 要解决的问题
    // 目录名是 `昵称(wxid)`。好友改昵称后，下一次导出会 mkdirs 出一个**新名字**的目录，
    // 旧目录原地留着 ⇒ 同一个好友在导出根目录下出现两个文件夹（用户实测反馈）。
    //
    // ## 判据（本节唯一一轮定死的口径，改之前先看单测）
    // 1. **按 wxid 锚定**：root 下只要已有能认出该 wxid 的目录，就复用它 —— **不改名、不新建**，
    //    即使 displayName 已经变了。这样备注名优先、没备注就用「当时的昵称」，之后不再跟着变。
    // 2. **两种历史形态都认**：`昵称(wxid)` 与早期版本留下的纯 `wxid`。
    //    匹配用**精确尾部比对**：`name == wxid || name.endsWith("($wxid)")`。
    //    ⛔ 不许写 `contains(wxid)`：昵称本身带括号（真机有 `张(三)(wxid_a)`），而且
    //    `老王(wxid_a2)` 这种**别人的**目录会被 contains 误认成同一个 wxid ⇒ 把别人的图搬走。
    // 3. **wxid 不可用**（空 / [UNKNOWN_USER]）**不归并、不复用**：不知道是谁，直接把
    //    `userDir(displayName, null)` 当目录。否则所有「未知用户」会被合并到同一个目录里。
    // 4. **选主**：多个同 wxid 目录时，优先「目录名 == 当前 userDir(displayName, wxid)」的那个
    //    （新昵称已经建过目录，说明用户看到的是它）；否则取 `lastModified` 最大的
    //    （最新那份通常文件最全），再按名字升序兜底，保证跨设备/跨次运行结果确定。
    // 5. **合并**：非主目录逐个日期子目录 → 逐个文件 `renameTo` 到主目录同名日期子目录。
    //    **目标已存在 ⇒ 跳过，绝不覆盖**（两份内容可能不同，覆盖就是丢数据）；
    //    只有源目录确实空了（`listFiles()` 为 null 或空）才删它 —— 有跳过项就留着。
    // 6. **幂等 + 不抛**：重复调用不再搬任何东西；`renameTo` 失败只记日志、不删目录；
    //    整个合并 `runCatching` 兜底，导出不能因为整理目录崩掉。
    // 7. **缓存**：导出主循环每条动态都调一次（几千条），不能每条都 `root.listFiles()`。
    //    进程内缓存 `root.path + wxid -> 目录名`（只存名字，File 每次重建），
    //    命中时用一个 `isDirectory` 的 stat 校验目录还在（被用户删了会重新扫描）。

    /** 目录名里日期段的形状（与 [DAY_PATTERN] 一致，用来只搬日期子目录、不碰未知子目录） */
    private val DAY_NAME_RE = Regex("""\d{4}-\d{2}-\d{2}-\d{4}""")

    /** 合并/扫描的互斥锁：导出在后台线程跑，两个好友并发进来时别互相搬文件 */
    private val DIR_LOCK = Any()

    /** `root.path + "\u0000" + wxid -> 目录名`。⚠️ 只缓存名字，不缓存 File/可变状态 */
    private val accountDirCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * 日志出口：默认**反射**调 `com.lx.wxgroup.util.LogX`。
     *
     * 为什么不直接 import：本文件顶部约定「零项目内依赖」，直接 import 会把
     * `android.util.Log` / `XposedBridge` 拖进 JVM 单测的类加载链（LogX 单测下不可用）。
     * 反射只在真机上找得到类；单测里 `Class.forName` 失败 ⇒ 静默无日志，不影响断言。
     * 单测也可以注入 [logSink] 直接断言日志内容（幂等用例就是这么验 moved=0 的）。
     */
    @Volatile
    var logSink: ((level: Char, msg: String) -> Unit)? = null

    private val logXClass by lazy {
        runCatching { Class.forName("com.lx.wxgroup.util.LogX") }.getOrNull()
    }
    private val logXInstance by lazy {
        logXClass?.let { runCatching { it.getField("INSTANCE").get(null) }.getOrNull() }
    }
    private val logIMethod by lazy { logMethod("i") }
    private val logWMethod by lazy { logMethod("w") }

    private fun logMethod(name: String): java.lang.reflect.Method? =
        logXClass?.let { runCatching { it.getMethod(name, String::class.java) }.getOrNull() }

    private fun logI(msg: String) = logAt('i', msg, logIMethod)

    private fun logW(msg: String) = logAt('w', msg, logWMethod)

    private fun logAt(level: Char, msg: String, method: java.lang.reflect.Method?) {
        val sink = logSink
        if (sink != null) {
            runCatching { sink(level, msg) }
            return
        }
        val inst = logXInstance ?: return
        val m = method ?: return
        runCatching { m.invoke(inst, msg) }
    }

    /** 清空账户目录缓存：导出根被用户改掉 / 目录被外部删除 / 单测要测真实扫描时调用 */
    fun clearAccountDirCache() {
        accountDirCache.clear()
    }

    /**
     * 目录名是不是该 wxid 的账户目录（`wxid` 或 `昵称(wxid)`）。
     *
     * 只做**精确尾部**比对，理由见本节判据 2：`contains` 会把 `老王(wxid_a2)` 认成 `wxid_a`。
     */
    fun isAccountDirOf(dirName: String, wxid: String): Boolean {
        val w = safeName(wxid, 64)
        if (w.isEmpty()) return false
        return dirName == w || dirName.endsWith("($w)")
    }

    /**
     * 从**目录名**反解账户键（`昵称(wxid)` 取最后一对括号 / 纯 `wxid` 目录用它自己）。
     *
     * 用途：不依赖导出名单地整理磁盘目录（R100b）—— 用户在文件管理器里看到的就是这些目录名，
     * 不能因为「这个好友不在导出名单里」就让他的目录永远停在一个认不出的旧名字上。
     *
     * ⛔ 括号里必须是**ASCII 账号形状**（`A-Za-z0-9_-`，3~64 位）才算。理由：真机有
     * `张(三)` 这种昵称自带括号的目录，若按字面取「三」，`李(三)` 会被并成同一个人 ——
     * 串台比多一个目录难发现得多。认不出返回 `null`（调用方跳过，什么都不动）。
     */
    fun wxidFromDirName(dirName: String): String? {
        val n = dirName.trim()
        if (n.isEmpty()) return null
        if (!n.endsWith(")")) return if (isWxidShaped(n) && n != UNKNOWN_USER) n else null
        val open = n.lastIndexOf('(')
        if (open <= 0 || open >= n.length - 1) return null
        val inner = n.substring(open + 1, n.length - 1).trim()
        return if (isWxidShaped(inner) && inner != UNKNOWN_USER) inner else null
    }

    /** wxid 的形状：ASCII 标识符（微信 wxid 恒为 `wxid_…`，也可能是自定义微信号） */
    private fun isWxidShaped(s: String): Boolean {
        if (s.length !in 3..64) return false
        if (!s.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }) {
            return false
        }
        // ⛔ 必须含字母（复验 P2-3）：纯数字（`A(2024)` / `B(2024)` 这种按年份建的目录）
        //   会被反解成同一个账号 ⇒ 两个人的目录被并到一起。真 wxid 一定有字母。
        return s.any { it in 'A'..'Z' || it in 'a'..'z' }
    }

    /**
     * 解析清洗轮转起点（语义见 `Keys.MOMENTS_TXT_CLEAN_CURSOR`，格式 `start/total`）。
     *
     * 容错：空串 / 脏值 / `n <= 0` 一律返回 0。
     * ⚠️ 文件总数从 `total` 变了（新增导出 / 删了旧目录）⇒ 按 `start % n` 折算位置，
     *   **不能直接丢掉游标**：丢掉就又回到「永远从 0 开始」的老毛病。
     */
    fun txtCleanStart(saved: String?, n: Int): Int {
        if (n <= 0) return 0
        val s = saved ?: return 0
        val start = s.substringBefore('/').toIntOrNull() ?: return 0
        val total = s.substringAfter('/', "").toIntOrNull() ?: 0
        val pos = if (total == n) start else start % n
        return pos.coerceIn(0, n - 1)
    }

    /** 下一轮游标：本轮从 [start] 扫了 [scanned] 个，总数 [n]（`start + scanned == n` 时回绕到 0） */
    fun nextTxtCleanCursor(start: Int, scanned: Int, n: Int): String {
        if (n <= 0) return ""
        val next = ((start + scanned) % n + n) % n
        return "$next/$n"
    }

    /**
     * 取该好友在 [root] 下的导出目录，并把历史上因昵称变更分裂出的同 wxid 目录并入。
     *
     * @param create `true`（默认，导出主循环用）：目录不存在就建出来。
     *   `false`（图片/视频回填、探针用）：**只定位、不落盘**。
     *   ⛔ 这几个调用点原来是纯字符串拼接、零 IO；如果扫描时也 `mkdirs`，会给
     *   「从没导出过任何动态」的好友造一堆空文件夹，根目录被空壳灌满（R99 复核 P0-1）。
     *   已存在的分裂目录**照样归并、有备注照样改名**（这两个动作只作用于已有目录，不会造新壳）。
     *
     * @param remark 备注原文（没有就传 null/空白）。非空 ⇒ 目录名必须等于 `备注(wxid)`，不同就改名；
     *   为空 ⇒ 沿用既有目录名 —— 用户要的是「昵称改了别另起炉灶」，不是「跟着昵称一直改」。
     *
     * 返回最终使用的目录。**不抛异常**：任何整理失败都退回 `userDir(displayName, wxid)`。
     */
    fun accountDir(
        root: File,
        displayName: String?,
        wxid: String?,
        create: Boolean = true,
        remark: String? = null,
    ): File {
        val w = safeName(wxid, 64)
        // 判据 3：wxid 不可用 ⇒ 不认领、不合并任何已有目录
        if (w.isEmpty() || w == UNKNOWN_USER) {
            val d = File(root, userDir(displayName, null))
            if (create) runCatching { d.mkdirs() }
            return d
        }
        val remarkClean = safeName(remark)
        val wantName = userDir(remarkClean.ifEmpty { displayName }, w)
        val key = root.path + '\u0000' + w

        /** 缓存命中校验；不复用会返回 null 让调用方重扫 */
        fun cachedHit(): File? {
            val name = accountDirCache[key] ?: return null
            val hit = File(root, name)
            if (!hit.isDirectory) {
                accountDirCache.remove(key) // 目录被外部删了：缓存作废，重新扫描
                return null
            }
            // ⛔ 缓存键里没有 remark：同一进程内只要曾经以「没备注」解析过一次
            // （viddl 探针先跑、或首次查库时 remark 还没同步），后面带着备注来也会直接命中旧名
            // ⇒ 整个微信进程都不再改名。有备注且名字对不上就作废重扫（重扫会走到改名）。
            if (remarkClean.isNotEmpty() && hit.name != wantName) {
                accountDirCache.remove(key)
                return null
            }
            return hit
        }

        cachedHit()?.let { return it }
        synchronized(DIR_LOCK) {
            cachedHit()?.let { return it }
            val r = runCatching { resolveAccountDir(root, displayName, w, remark) }
                .getOrElse { Resolved(File(root, userDir(displayName, w)), true) }
            if (create) runCatching { r.dir.mkdirs() }
            // ⛔ create=false 且目录确实不存在时**不能写缓存**：缓存里存一个不存在的名字，
            // 命中校验 `isDirectory` 每次都失败 ⇒ 每行都全量 listFiles（回填 200 行 × 上千目录）。
            // 合并/改名有失败时也不写：留到本进程下次再试，别把失败钉死到进程结束。
            val nameOk = remarkClean.isEmpty() || r.dir.name == wantName
            if ((create || r.dir.isDirectory) && r.mergeOk && nameOk) accountDirCache[key] = r.dir.name
            return r.dir
        }
    }

    /** [resolveAccountDir] 的结果：最终目录 + 这轮目录整理（归并 + 改名）是否全部成功 */
    private class Resolved(val dir: File, val mergeOk: Boolean)

    /** 扫 root → 选主 → 合并 →（有备注时）改名；只在 [accountDir] 的锁内调用 */
    private fun resolveAccountDir(root: File, displayName: String?, w: String, remark: String?): Resolved {
        // 名字来源：备注优先（备注是用户自己起的，稳定且是他认知里的名字）；没备注才用昵称。
        // 只影响「该叫什么」，不影响「复用哪个目录」—— 复用永远按 wxid 找。
        val shown = safeName(remark).ifEmpty { displayName }
        val want = userDir(shown, w)
        val owned = runCatching { root.listFiles() }.getOrNull()
            ?.filter { it.isDirectory && isAccountDirOf(it.name, w) }
            .orEmpty()
        if (owned.isEmpty()) {
            // ⛔ 不在这里 mkdirs：是否落盘由 [accountDir] 按 create 统一决定
            return Resolved(File(root, want), true)
        }
        val keeper = pickKeeper(owned, want)
        var ok = true
        if (owned.size > 1) {
            var moved = 0
            var skipped = 0
            var dropped = 0
            var failed = 0
            for (d in owned) {
                if (d.name == keeper.name) continue
                val st = mergeInto(d, keeper)
                moved += st.moved
                skipped += st.skipped
                failed += st.failed
                if (st.removed) dropped++
            }
            if (failed > 0) ok = false
            // 只打目录名，不打任何正文/昵称以外的用户内容
            logI(
                "DIRMERGE wxid=$w keeper=${keeper.name} moved=$moved skipped=$skipped " +
                    "dropped=$dropped failed=$failed"
            )
        }
        // 改名放在合并**之后**：先保证数据都归到一个目录里，改名只是换块牌子。
        // 没备注就不改名 —— 用户要的是「昵称改了不要另起炉灶」，不是「跟着昵称一直改」。
        val (dir, renamed) = renameToRemarkName(keeper, want, safeName(remark).isNotEmpty())
        return Resolved(dir, ok && renamed)
    }

    /**
     * 有备注 ⇒ 目录名必须等于「备注(wxid)」；没备注 ⇒ 原样返回（沿用既有目录名）。
     *
     * 真机样本：好友 `nickname=11🐰 / conRemark=菟纸姐姐`，磁盘上却叫 `11🐰(wxid…)` 和
     * `菟纸小姐姐🐰(wxid…)` —— 只合并不改名，用户会看到一个自己认不出的文件夹名。
     *
     * @return 最终目录 + 这轮改名是否算成功（false ⇒ 调用方别写缓存，下轮再试）
     *
     * ⚠️ 当前 `Resolved.mergeOk` 只被 [accountDir] 的缓存写入判据读取，而那里另有一条
     * `nameOk`（`dir.name == wantName`）**在本函数失败时必然为 false** ⇒ 这一位对缓存决策
     * 没有额外作用（R101 复核 O-4）。保留它的理由是把「这轮目录整理是否全部成功」收成
     * **单一判据**，不再依赖 `nameOk` 那条按名字反推的旁路；将来若 `nameOk` 调整，
     * 缓存保护仍然成立。
     */
    private fun renameToRemarkName(keeper: File, want: String, hasRemark: Boolean): Pair<File, Boolean> {
        if (!hasRemark || keeper.name == want) return keeper to true
        val target = File(keeper.parentFile, want)
        // 目标名已被占：不算「失败」。选主判据本应选它却选错了，保持旧名、下轮重判；
        // 注意这仍会让 `nameOk=false` ⇒ 本轮不写缓存（与 R101 之前行为一致）。
        if (target.exists()) return keeper to true
        return if (runCatching { keeper.renameTo(target) }.getOrDefault(false)) {
            logI("DIRRENAME ${keeper.name} -> $want")
            target to true
        } else {
            // 改名失败不影响导出：继续用旧名写，下次再试；但要让上层知道这轮没整理干净
            logW("DIRRENAME fail ${keeper.name} -> $want")
            keeper to false
        }
    }

    /**
     * 选主：优先「正好是当前该有的名字」，否则最近修改的，同时间按名字升序（确定性）。
     */
    private fun pickKeeper(dirs: List<File>, want: String): File {
        dirs.firstOrNull { it.name == want }?.let { return it }
        return dirs.sortedWith(
            compareByDescending<File> { it.lastModified() }.thenBy { it.name }
        ).first()
    }

    /** [mergeInto] 的统计：搬成功 / 目标已存在跳过 / 源目录被删 / rename 失败 */
    private class MergeStat(val moved: Int, val skipped: Int, val removed: Boolean, val failed: Int)

    /**
     * 把 [src] 的日期子目录里的文件搬到 [dst]，语义见本节判据 5。
     *
     * ⛔ 目标日期目录**延迟到真要搬文件时才建**：如果两个目录里同名文件全冲突，
     * 先 mkdirs 就会在 keeper 下造一个空日期目录（复核 P1-3）。
     * ⛔ 目标已存在一律跳过，不交给 `renameTo` 去处理 —— Windows 上它对已存在的目标返回 false，
     * Linux/Android 上却会**静默覆盖**，同一个判断在两个平台语义相反。
     */
    private fun mergeInto(src: File, dst: File): MergeStat {
        var moved = 0
        var skipped = 0
        var failed = 0
        val days = runCatching { src.listFiles() }.getOrNull()
            ?.filter { it.isDirectory && DAY_NAME_RE.matches(it.name) }
            .orEmpty()
        for (day in days) {
            val dayTarget = File(dst, day.name)
            var targetDir: File? = null
            val files = runCatching { day.listFiles() }.getOrNull().orEmpty()
            for (f in files) {
                // 只按需求搬日期目录里的文件；未知子目录原样留着，绝不递归瞎搬
                if (f.isDirectory) continue
                if (File(dayTarget, f.name).exists()) {
                    skipped++ // 目标已存在：跳过。覆盖会把两份不同的内容变成一份
                    continue
                }
                val t = targetDir ?: run {
                    if (!dayTarget.isDirectory) runCatching { dayTarget.mkdirs() }
                    targetDir = dayTarget
                    dayTarget
                }
                if (runCatching { f.renameTo(File(t, f.name)) }.getOrDefault(false)) {
                    moved++
                } else {
                    // renameTo 失败（跨挂载点 / 权限）：留日志，文件和目录都不动，下次再试
                    failed++
                    logW("DIRMERGE rename fail ${src.name}/${day.name}/${f.name}")
                }
            }
            // 搬空的日期子目录要收掉，否则源账户目录永远「非空」，后面删不掉
            runCatching { if (day.listFiles().isNullOrEmpty()) day.delete() }
        }
        val empty = runCatching { src.listFiles() }.getOrNull().isNullOrEmpty()
        val removed = if (empty) runCatching { src.delete() }.getOrDefault(false) else false
        return MergeStat(moved, skipped, removed, failed)
    }

    fun textFileName(snsId: Long): String = "$snsId$TEXT_EXT"

    /**
     * 从已导出的文件名反解 snsId（用于「哪些导过了」的去重）。
     *
     * ⚠️ 必须吃下负号：真机的 snsId 是 `-3447438253133393222` 这种有符号 64 位值。
     */
    fun parseExportedId(fileName: String): Long? {
        if (!fileName.endsWith(TEXT_EXT)) return null
        val body = fileName.substring(0, fileName.length - TEXT_EXT.length)
        if (body.isEmpty() || body.length > 20) return null
        var i = 0
        if (body[0] == '-') {
            i = 1
            if (body.length == 1) return null
        }
        while (i < body.length) {
            val c = body[i]
            if (c < '0' || c > '9') return null
            i++
        }
        return runCatching { body.toLong() }.getOrNull()
    }

    /**
     * `SnsInfo.createTime` 是**秒**，但别盲乘 1000 —— 万一哪天存的是毫秒会错成 1970 年，
     * 目录名全落进 `1970-01-xx`，而且没有任何报错。按量级判一次。
     */
    fun millisOf(createTime: Long): Long = when {
        createTime <= 0L -> 0L
        createTime < 100_000_000_000L -> createTime * 1000L
        else -> createTime
    }

    // ------------------------------------------------------------------ BLOB → 文本

    /**
     * 从 `SnsInfo.content` BLOB 里抽**正文**。
     *
     * content 是 protobuf 序列化的 TimeLineObject，正文是里面一段连续的可读串，
     * 前后都是二进制。做法：按「可打印 ASCII / UTF-8 多字节」切出连续段，取最长的一段。
     *
     * ⚠️ 这是**尽力解析**，不是 protobuf 解包（解包要引入 proto 定义，且字段随版本变）。
     * 解不出来时返回空串 —— 导出仍然会落一个只有头信息的 txt，正文为空，
     * 但**内容本身一个字节没丢**（原始 BLOB 已经在 `sns_archive.content` 里）。
     */
    fun extractText(blob: ByteArray?, minLen: Int = 2): String {
        if (blob == null || blob.isEmpty()) return ""
        var best = ""
        var bestIsUrl = true
        val run = ArrayList<Byte>()
        fun flush() {
            if (run.isEmpty()) return
            val s = runCatching { String(run.toByteArray(), Charsets.UTF_8) }.getOrNull()?.trim()
            run.clear()
            if (s == null || s.length < minLen) return
            if (!hasContentChar(s)) return
            val isUrl = s.startsWith("http", ignoreCase = true)
            // URL 是媒体线索、不是人看的正文：**非 URL 一律优先**（不论长度），
            // 找不到非 URL 时才会退到 URL；同为非 URL 才比长度。
            val better = if (bestIsUrl != isUrl) !isUrl
            else s.length > best.length
            if (best.isEmpty() || better) {
                best = s
                bestIsUrl = isUrl
            }
        }
        for (b in blob) {
            val v = b.toInt() and 0xFF
            val keep = (v >= 0x20 && v < 0x7F) || v >= 0x80
            if (keep) run.add(b) else flush()
        }
        flush()
        return best
    }

    /** 至少含一个「有意义的字符」，否则会把纯标点/纯符号段当成正文 */
    private fun hasContentChar(s: String): Boolean {
        for (c in s) {
            if (c.isLetterOrDigit()) return true
            if (c.code in 0x4E00..0x9FFF) return true // CJK
        }
        return false
    }

    /** BLOB 里的 http(s) 链接（媒体线索：原图/视频的 CDN 地址） */
    private val URL_RE = Regex("""https?://[^\s\u0000-\u001f"'<>()\\]+""")

    fun extractUrls(blob: ByteArray?, limit: Int = 20): List<String> {
        if (blob == null || blob.isEmpty()) return emptyList()
        val s = runCatching { String(blob, Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (m in URL_RE.findAll(s)) {
            out.add(m.value.trimEnd(',', ';', '.'))
            if (out.size >= limit) break
        }
        return out.toList()
    }

    // ⛔ 已删于 R20（A8 收敛）：mediaKeys() / md5Hex() / MD5_RE / md5sOf() / imageCandidates() /
    //    pickExisting() —— 旧 md5 路线已三次真机证伪
    //    （R15 分桶 0.68% / R16 全盘 find 零结果 / R19 文件名是 20 位数字串不含 md5）。
    //    正解见 docs/_r19_a4_probe.md。证据见 docs/_r20_a8_del.md。
    //
    //    ---- 迁移保留：原 MD5_RE KDoc 里仍有价值的取证结论（勿再踩） ----
    //    · BLOB 里确实混着 32 位小写 hex（2026-10-18 实测 `6ac4b5b0d7424bc7ba…` 等），
    //      **但不要**认为「它们就是原图在磁盘缓存里的键」—— 已被否证。
    //    · 把 4 个这类 md5 拿到 `/sdcard` + `/data/user/0/com.tencent.mm` 全盘
    //      `find -name '<md5>*'`，**一个都搜不到**（R16）。
    //    · `ls -lt image/` 里最近写入的是两天前的 `reader_-255_<md5>.jpg` —— 那是公众号
    //      文章配图，不是朋友圈。
    //    · R15 真机确证缓存落在 `…/com.tencent.mm/cache/<hash32>/sns/<hex1>/<hex2>/`，
    //      但文件名是 `snsb_`/`snsu_`/`snst_` + mediaId 派生（R19 实测是 20 位数字串），
    //      **不含 md5** ⇒ 「md5 对不上」是**命名规则**问题，仍是必然。
    //    · 现行正解是索引直扫：[mediaIdsFromContent] → [snsNameCandidates] → [matchSnsFileName]。
    // ------------------------------------------------------------------ 图片原图留存

    /**
     * 头像 / 公众号图标不是原图，必须从图片导出里排除。
     *
     * 真机证据：`op=moments sub=img` 的 urls 里第一项常常是
     * `https://wx.qlogo.cn/finderhead/ver_1/...` —— 那是发动态人的头像，
     * 当成动态原图导出会把一堆头像混进用户目录。
     */
    fun isAvatarUrl(u: String): Boolean {
        val l = u.lowercase()
        return l.contains("qlogo.cn") ||
            l.contains("finderhead") ||
            l.contains("/avatar") ||
            l.contains("avatar/")
    }

    /** 原图的扩展名：微信缓存多数不带扩展名，缺省按 jpg 存 */
    fun extOf(path: String): String {
        val name = path.substringAfterLast('/').substringBefore('?')
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return "jpg"
        val ext = name.substring(dot + 1).lowercase()
        // 只认图片扩展名，避免把 `md5.xxx` 这种怪名字的尾巴当扩展名
        return if (ext in IMAGE_EXTS) ext else "jpg"
    }

    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")

    /** 导出图片的文件名：`snsId_序号.ext`（同一动态多张图靠序号区分） */
    fun imageFileName(snsId: Long, index: Int, ext: String): String {
        val e = ext.lowercase().takeIf { it in IMAGE_EXTS } ?: "jpg"
        return "img_${snsId}_${index}.$e"
    }

    /**
     * R26：目标图**是否已经拷好**（回填用的短路判据）。
     *
     * ⛔ 必须要求 `length > 0`：`.tmp` 半成品、上次 rename 失败的 0 字节残留，
     * 在磁盘上都是「exists=true」。只看 `exists()` 会把这些**上次失败**的痕迹
     * 当成已成功 ⇒ 那张图永远补不回来，而且完全没有报错。
     *
     * 反过来，判据放宽成 `>= 0` 就等于把 0 字节残留当成功，是这条唯一的错法。
     */
    fun imgDone(exists: Boolean, length: Long): Boolean = exists && length > 0L

    // ------------------------------------------------- 图片回填的跨轮游标（R27）

    /**
     * 回填游标的**源编号**：0 = 当前 SnsInfo（CURRENT），1 = 归档（ARCHIVE）。
     *
     * ⚠️ 用 Int 而不是 `SnsScanCursor.Src`：本文件禁止 import 项目内其它类（见文件头），
     * 引一个 enum 进来单测就加载不动了。
     */
    const val FILL_SRC_CURRENT = 0
    const val FILL_SRC_ARCHIVE = 1

    /**
     * 回填轮扫到哪儿了 —— **低水位游标**（`MomentsExport.backfillImages` 的跨轮进度记忆）。
     *
     * 语义：下一轮从 `(ct, sid)` **之后**（键集严格更旧）继续扫，扫到底再回绕到最新。
     * 没有它，回填每轮都从最新重扫 ⇒ 最新 `MAX_BACKFILL_PER_RUN` 条
     * 之后的行**永远轮不到**（R26 复核 §8(b)：队头阻塞）。
     */
    data class FillCursor(val src: Int, val ct: Long, val sid: Long)

    /** 落盘格式 `src:ct:sid`，例 `1:1770000000:-3447438253133393222`（人类可读，adb 查库直接看懂） */
    fun encodeFillCursor(c: FillCursor): String = "${c.src}:${c.ct}:${c.sid}"

    /**
     * 解析落盘游标。**任何脏值一律返回 null（= 从最新开始）**：不抛异常、不猜、不静默偏移。
     *
     * ⚠️ `sid` 必须吃下负号：真机 snsId 是 `-3447438253133393222` 这种有符号 64 位值。
     * ⚠️ `ct` 必须 > 0：createTime 恒正，0 / 负只可能来自脏数据或截断。
     */
    fun parseFillCursor(raw: String?): FillCursor? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        val parts = s.split(':')
        if (parts.size != 3) return null
        val src = parts[0].toIntOrNull() ?: return null
        if (src != FILL_SRC_CURRENT && src != FILL_SRC_ARCHIVE) return null
        val ct = parts[1].toLongOrNull() ?: return null
        if (ct <= 0L) return null
        val sid = parts[2].toLongOrNull() ?: return null
        return FillCursor(src, ct, sid)
    }

    /**
     * 一轮回填结束后该落盘的游标（环形轮转的**闭合点**）。
     *
     * @param exhausted `true` = **两个源都扫到底了**（本轮不是被配额截断）⇒ 回绕，
     *   返回 `null`（清空游标，下轮从最新开始）。
     *   ⛔ 不回绕的话，扫到最旧之后每轮都只会拿到空页，回填**永久停摆**且毫无报错。
     * @param last 本轮最后一条**已处理**行的位置；被配额截断时它就是下轮的起点
     *   （键集是严格 `<`，所以不会重复处理它，也不会漏掉下一条）。
     */
    fun fillCursorAfterRound(exhausted: Boolean, last: FillCursor?): FillCursor? =
        if (exhausted) null else last

    // ------------------------------------------------- SNS 磁盘缓存文件名匹配（R15）

    /**
     * 朋友圈图片缓存的三级文件名前缀（`Lbf3/t0` 的 `getSnsBigName` / `getSnsUserName` /
     * `getSnsThumbName` 反汇编确证，见方案 Q3）。
     *
     * 真机样本：`snsb_<id>` 1.1~1.5MB（原图）、`snsu_<id>` 6~42KB（压缩）、
     * `snst_<id>` 20~70KB（缩略）。
     */
    private const val SNS_PREFIX_BIG = "snsb_"
    private const val SNS_PREFIX_MID = "snsu_"
    private const val SNS_PREFIX_THUMB = "snst_"

    /**
     * 必须排除的缓存文件名前缀（方案 Q2b「已确认的补充事实」3/4）：
     * - `snstblur_` 模糊占位图（语义不是内容）
     * - `wxid_` 头像缓存（不是朋友圈图片）
     * - `sight_` 视频（本轮只导图片，视频留后续）
     */
    private val SNS_EXCLUDE_PREFIXES = listOf("snstblur_", "wxid_", "sight_")

    /**
     * 复刻 `Lbf3/t0#s(String)`（fliterPre）—— 文件名里那段数字的真正来源。
     *
     * 反汇编语义：**从下标 0 开始**，跳过所有**前导的**连续 `'0'`，返回从第一个非 `'0'`
     * 处到结尾的子串。
     * 例：`"15038644089917813396"` → 首位非 `'0'`，**原样返回** `"15038644089917813396"`；
     * `"0015038873180398883448"` → 跳前导 0 → `"15038873180398883448"`。
     *
     * ⚠️ 真机 mediaId 长度实测有 20/22/23/24/25/26/27/28 共 8 种，**不要截断到定长**。
     *
     * 证据：DEX 反汇编 `Lbf3/t0;->s` 的 `[19] const/4 v3,#0`（2026-10-24 复核，
     * 见 docs/_r15_sns_cache_plan.md「重大订正」节）。
     */
    fun fliterPre(s: String): String {
        if (s.isEmpty()) return ""
        var i = 0
        while (i < s.length && s[i] == '0') i++
        return if (i >= s.length) "" else s.substring(i)
    }

    /**
     * 候选**文件名**列表（不含目录），按优先级排序：原图 > 压缩 > 缩略。
     *
     * 每个前缀配两种键（方案 Q2b）：`fliterPre(mediaId)` 优先，`mediaId` 原值兜底
     * （防 fliterPre 判断错）。`fliterPre` 为空时只留空键 ⇒ 三个前缀各一项（共 3 项），
     * 这种候选必然匹配不到真机文件（真机 `<前缀>` 后面一定是数字，被
     * [matchSnsFileName] 的边界规则拒掉），所以不会误命中。
     *
     * 最多 6 项：`[snsb_<pre>, snsb_<mid>, snsu_<pre>, snsu_<mid>, snst_<pre>, snst_<mid>]`
     */
    fun snsNameCandidates(mediaId: String): List<String> {
        if (mediaId.isEmpty()) return emptyList()
        val pre = fliterPre(mediaId)
        val keys = LinkedHashSet<String>(2)
        keys.add(pre)
        if (pre.isNotEmpty()) keys.add(mediaId)
        val prefixes = arrayOf(SNS_PREFIX_BIG, SNS_PREFIX_MID, SNS_PREFIX_THUMB)
        val out = ArrayList<String>(prefixes.size * keys.size)
        for (p in prefixes) for (k in keys) out.add(p + k)
        return out
    }

    /**
     * 文件名白名单：只认 `snsb_` / `snsu_` / `snst_`，并排除
     * `snstblur_` / `wxid_` / `sight_`。
     *
     * 这是**外层过滤**（建索引时用），不混进 [fliterPre] / [snsNameCandidates] /
     * [matchSnsFileName] 的字符串匹配里，三者保持纯字符串语义。
     */
    fun isSnsMediaName(name: String): Boolean {
        if (name.isEmpty()) return false
        for (x in SNS_EXCLUDE_PREFIXES) if (name.startsWith(x)) return false
        return name.startsWith(SNS_PREFIX_BIG) ||
            name.startsWith(SNS_PREFIX_MID) ||
            name.startsWith(SNS_PREFIX_THUMB)
    }

    /**
     * 在**文件名索引**里找 [cand] 对应的真实文件名（方案 Q2b 的 `lookup`）。
     *
     * 两级：
     * 1. 精确命中 → 直接返回
     * 2. 前缀兜底（处理 `&enc<n>` / `_V2` 这类尾巴），但要求 `cand` 之后的下一个字符
     *    **不是数字** —— 否则 `snst_150` 会把 `snst_1503...` 误判成同一条动态的图。
     *
     * 多个前缀候选时返回**字典序最小**的那个，保证跨设备/跨次运行结果确定（单测可断言）。
     *
     * @return 命中的文件名（不是路径；路径由调用方的 Map 查），没有则 null
     */
    fun matchSnsFileName(index: Set<String>, cand: String): String? {
        if (index.isEmpty() || cand.isEmpty()) return null
        if (index.contains(cand)) return cand
        var best: String? = null
        for (n in index) {
            // 必须比 cand 长：等长且不等的情况上面精确命中已排除
            if (n.length <= cand.length) continue
            if (!n.startsWith(cand)) continue
            val next = n[cand.length]
            if (next in '0'..'9') continue
            if (best == null || n < best) best = n
        }
        return best
    }

    // --------------------------------------------- protobuf 通用线格式（R15 · Q1 mediaId）

    /**
     * mediaId 链路的三个字段号（方案 Q1，DEX 已闭环）。
     *
     * ⚠️ **只用字段号，不用类名**：`TimeLineObject.ContentObj` / `i40.h` / `vm3.d` 这些
     * 混淆名每次微信升级都可能变（`q54/vm3` 换个包就没了），但**线上协议的字段号是稳定的**。
     * 所以这里按 protobuf 通用线格式手走字节，⛔ 绝不反射调 `vm3.parseFrom`。
     *
     * ## ⛔ R19 真机实测推翻了 R15 的字段号定案（2026-10-25）
     * R15 定的是 `content --6--> ContentObj --8--> 媒体对象 --1--> mediaId`。
     * 但真机 `op=snsg sub=mpath`（递归扫 protobuf、定位「≥18 位纯数字 ASCII 串」叶子）实测：
     * ```
     * MIDPATH snsId=... p=1(20),8>5>1(20),8>5>29(19),8>5>32(19)
     * ```
     * ⇒ 真正的 mediaId 路径是 **8 → 5 → 1**，不是 6 → 8 → 1。
     * 决定性交叉验证（同一批 content，两条路径各解一次去比对设备缓存文件名）：
     * - 顶层字段 1 的 20 位串：在 41 个真实缓存文件名里 **0 命中**；
     * - `8>5>1` 的 20 位串：**命中**（`15039549883662348966` 等 4 个精确命中
     *   `snst_<同名>.<...>` 缓存文件）。
     * 且 `ids=0` 的旧现象与「字段 6 内没有字段 8」完全吻合（`in6` 实测无 8）。
     *
     * **保留旧路径作为回退**：若新路径解空，再试一次 `6 → 8 → 1`。
     * 理由：不同版本/不同形态的动态（归档表 vs 当前表）结构可能有差异，
     * 回退的成本是几次字节扫描，收益是抗版本漂移。
     *
     * ```
     * content(BLOB) --8--> 容器 --5(repeated)--> 媒体对象 --1--> mediaId   ← 主路径（R19 实测）
     * content(BLOB) --6--> ContentObj --8(repeated)--> 媒体对象 --1--> mediaId  ← 回退（R15 旧定案）
     * ```
     */
    private const val PROTO_FIELD_CONTENT_OBJ = 8
    private const val PROTO_FIELD_MEDIA_LIST = 5
    private const val PROTO_FIELD_MEDIA_ID = 1

    /**
     * MediaObject 里视频解密 key 的字段号（f25，varint）。
     *
     * 真机铁证（snsId=-3397026857690197446，content 1547 字节）：
     * ```
     * content --f8--> SnsObject --f5--> MediaObject --f25--> key(1370298124)
     * ```
     * 同一层还有 f1=mediaId、f4=CDN URL、f26=32位hex、f2=subType(视频=6)。
     *
     * 全库统计（24525 条 type=15 视频）：
     * - f25>0（加密）= 22377（91.24%），X-enclen 恒 131072
     * - f25==0（明文）= 2148（8.76%），X-encflag=0，直接是明文 MP4
     * - 解析不出 f8 = 0（24525/24525 全解出，零失败）
     *
     * ⛔ f25 显式存在且值=0 是**合法明文态**，不是「字段缺失」——
     *    两者最终都返回 0（不解密），但语义不同：前者是「服务端说没加密」，
     *    后者是「结构里没这个字段」。返回值统一为 `0 = 无需解密/无法确定`，
     *    调用方一律不解密，宁可存原样也不能拿 0 当错误去 XOR。
     */
    private const val PROTO_FIELD_MEDIA_ENC_KEY = 25
    private const val LEGACY_FIELD_CONTENT_OBJ = 6
    private const val LEGACY_FIELD_MEDIA_LIST = 8

    /**
     * 读一个 protobuf varint 的 **public 转发**（原实现仍为 private）。
     *
     * 为什么要有它：`MomentsExport` 的 `snsprobe` 探针要枚举 content 的**顶层字段号**
     * 来判断 `PROTO_FIELD_*` 是否定错，需要直接扫线格式，而不是取某个已知字段。
     * 只暴露读取能力，**不暴露任何字段语义常量**，业务路径不受影响。
     */
    fun readVarintPublic(b: ByteArray, start: Int): Pair<Long, Int>? = readVarint(b, start)

    /** 读一个 protobuf varint；返回 (值, 下一个下标)；越界 / 超 64 位返回 null */
    private fun readVarint(b: ByteArray, start: Int): Pair<Long, Int>? {
        var value = 0L
        var shift = 0
        var i = start
        while (i < b.size && shift < 64) {
            val x = b[i].toInt() and 0xFF
            value = value or ((x and 0x7F).toLong() shl shift)
            i++
            if (x and 0x80 == 0) return value to i
            shift += 7
        }
        return null
    }

    /**
     * 走 protobuf **通用线格式**，收集指定字段号（wiretype=2）出现的所有 length-delimited 段。
     *
     * 四种 wiretype 都按规范跳字节：0=varint、1=fixed64(+8)、2=length-delimited、
     * 5=fixed32(+4)；3/4=group 不支持（现网朋友圈不用，遇到就整段作废）。
     *
     * @return 各段原始字节；**结构断裂**（字段号 0 / varint 越界 / 长度越界 / 跳字节出界）
     *         时返回**空列表**，不抛异常、不返回半截结果（半截结果比空更危险：会让人以为解析成功）。
     *
     * ⚠️ 这不是「解析微信格式」：它只按 protobuf 规范跳字节，不解释任何字段语义。
     */
    fun protoSegments(b: ByteArray, field: Int): List<ByteArray> {
        if (field <= 0 || b.isEmpty()) return emptyList()
        val out = ArrayList<ByteArray>()
        var i = 0
        while (i < b.size) {
            val t = readVarint(b, i) ?: return emptyList()
            var pos = t.second
            val tag = t.first
            if (tag == 0L) return emptyList() // 字段号 0 非法
            val f = (tag ushr 3).toInt()
            when (tag and 0x07L) {
                0L -> pos = (readVarint(b, pos) ?: return emptyList()).second
                1L -> pos += 8                                    // fixed64
                2L -> {
                    val lv = readVarint(b, pos) ?: return emptyList()
                    pos = lv.second
                    val len = lv.first
                    if (len < 0 || len > (b.size - pos).toLong()) return emptyList()
                    val end = pos + len.toInt()
                    if (f == field) out.add(b.copyOfRange(pos, end))
                    pos = end
                }
                5L -> pos += 4                                    // fixed32
                else -> return emptyList()                        // 3/4 = group，不支持
            }
            if (pos > b.size) return emptyList()
            i = pos
        }
        return out
    }

    /**
     * 取指定字段号（wiretype=2）的**第一个** UTF-8 String。
     *
     * @return 没有该字段 / 段为空 / 结构断裂 ⇒ null。**不抛异常。**
     */
    fun protoString(b: ByteArray, field: Int): String? {
        val seg = protoSegments(b, field).firstOrNull() ?: return null
        if (seg.isEmpty()) return null
        return runCatching { String(seg, Charsets.UTF_8) }.getOrNull()
    }

    /**
     * 取指定字段号（wiretype=0）的**第一个** varint 值。
     *
     * 与 [protoString] 对称：一个取 length-delimited 段转 String，这个取 varint 转 Long。
     * 走同一套线格式扫描（[readVarintPublic]），结构断裂 / 字段缺失 ⇒ 返回 `0L`，不抛异常。
     *
     * ⛔ 返回 `0L`（**非空**）是有意的：对 [snsVideoEncKey] 的 f25 而言，
     *    「字段缺失」与「字段显式为 0」最终都落到「不解密」，语义统一为 0，
     *    调用方 `if (k > 0L)` 直接判，不需要再区分 null。
     */
    fun protoVarint(b: ByteArray, field: Int): Long {
        if (field <= 0 || b.isEmpty()) return 0L
        var i = 0
        while (i < b.size) {
            val t = readVarint(b, i) ?: return 0L
            var pos = t.second
            val tag = t.first
            if (tag == 0L) return 0L // 字段号 0 非法
            val f = (tag ushr 3).toInt()
            when (tag and 0x07L) {
                0L -> {
                    val v = readVarint(b, pos) ?: return 0L
                    if (f == field) return v.first
                    pos = v.second
                }
                1L -> pos += 8                                    // fixed64
                2L -> {
                    val lv = readVarint(b, pos) ?: return 0L
                    pos = lv.second
                    val len = lv.first
                    if (len < 0 || len > (b.size - pos).toLong()) return 0L
                    pos += len.toInt()
                }
                5L -> pos += 4                                    // fixed32
                else -> return 0L                                 // 3/4 = group，不支持
            }
            if (pos > b.size) return 0L
            i = pos
        }
        return 0L
    }

    /**
     * 一步到位：`content` → 容器(8) → 媒体列表(5) → 每个元素的 d(1)。
     *
     * ⛔ **字段号于 2026-10-25（R19）由真机取证改过**：原为 `6 → 8 → 1`，
     * 实测 mediaId 实际在 `8 → 5 → 1`（证据见 [PROTO_FIELD_CONTENT_OBJ] 的 KDoc）。
     * 新路径解空时回退到旧的 `6 → 8 → 1`，抗版本漂移。
     *
     * **契约（V1 钉死）**：返回的是 `vm3.d` **原值**，一个字符都不加工
     * （不砍前缀、不截断、不加 `snsb_`）。下游 [snsNameCandidates] 会同时放
     * `fliterPre(原值)` 和 `原值` 两个候选键，因此「只砍一次」和「已砍过」两种形态都能命中。
     *
     * 顺序 = 字节顺序（= 动态里的图片顺序），slot 序号靠它。
     *
     * `content == null` / 空 / 结构断裂 / 两条路径都取不到 ⇒
     * 返回 `emptyList()`，**绝不抛异常**（上层有四态计数兜底）。
     */
    fun mediaIdsFromContent(content: ByteArray?): List<String> {
        if (content == null || content.isEmpty()) return emptyList()
        // 主路径（R19 真机实测）
        val main = idsByPath(content, PROTO_FIELD_CONTENT_OBJ, PROTO_FIELD_MEDIA_LIST)
        if (main.isNotEmpty()) return main
        // 回退（R15 旧定案）
        return idsByPath(content, LEGACY_FIELD_CONTENT_OBJ, LEGACY_FIELD_MEDIA_LIST)
    }

    /** 按「content → [objField] → [listField] → 1」取 mediaId；任一层取不到返回空表 */
    private fun idsByPath(content: ByteArray, objField: Int, listField: Int): List<String> {
        val obj = protoSegments(content, objField).firstOrNull() ?: return emptyList()
        if (obj.isEmpty()) return emptyList()
        val mediaList = protoSegments(obj, listField)
        if (mediaList.isEmpty()) return emptyList()
        val out = ArrayList<String>(mediaList.size)
        for (m in mediaList) {
            val id = protoString(m, PROTO_FIELD_MEDIA_ID) ?: continue
            if (id.isEmpty()) continue
            out.add(id)
        }
        return out
    }

    // ---------------------------------------------------------------- 原图下载（url 路线）

    /**
     * 媒体种类。**下载后以真实 Content-Type 为准覆盖这里的预判**，
     * 这里只决定「要不要下载」和「兜底扩展名」。
     */
    enum class MediaKind { IMAGE, VIDEO, UNKNOWN }

    /**
     * url 分类判据（**全部来自 2026-10-18 真机 `op=moments sub=imgurl` 的实际输出**，不是猜）：
     *
     * ⛔ R43 订正：下面这条 `stodownload` 是 **type=28 视频号分享**的 url，不是朋友圈视频；
     *   朋友圈**原生视频**（type=15）的 url 是 `…/snsvideodownload`，见 [VIDEO_MARKS]。
     *
     * - `http://wxapp.tc.qq.com/<n>/<n>/stodownload?encfilekey=…&token=…` —— 视频 / 大图。
     *   ✅ **实测可下载**：设备上 curl 返回 HTTP 200、`video/mp4`、2826203 字节；
     *   ✅ 端到端已通：`op=moments sub=imgdl` 真机落盘 `vid_-3412979636140764498_0.mp4`。
     * - `http://shmmsns.qpic.cn/mmsns/<46位>/0` —— 朋友圈**图片**的 url 形态。
     *   ❌ **实测下不来（结论已定死，2026-10-18 23:4x）**：8 个样本（含当场新抓的）**全部 400**，
     *   加 `Referer: http://weixin.qq.com/`、加 iPhone UA、加 `?tp=jpg` **均无效**。
     *    ⇒ 图片 CDN 需要微信侧的鉴权，裸 HTTP 取不到。**别再调这些参数了**。
     * - 噪音：`mp.weixin.qq.com/s?…`（公众号文章正文链接，实测 302）、
     *   `dldir1.qq.com/…/internet_news_media_auth_icon_…`（腾讯资源图标，实测 404）
     *
     * ## 对 6.4「原图留存」的结论
     * 目前只有**视频 / stodownload 类**能存；**图片存不了**。图片要落地只剩两条路
     * （都需再取证，本轮没做）：① hook 微信自己的图片下载器拿带鉴权的请求；
     * ② 触发微信把图缓存到本地（用户点开大图）后走 md5 快速路径。
     */
    private val IMG_MARKS = listOf("mmsns", "qpic.cn")
    /**
     * ⛔ R43 订正：朋友圈**原生视频**的域名特征**不是** `stodownload`，而是 `snsvideodownload`
     * （`szzjwxsns.video.qq.com/102/<n>/snsvideodownload`，见 `docs/_r43_video_probe.md`）。
     * `stodownload` 主要出现在 **type=28 视频号分享**（`wxapp.tc.qq.com`），
     * 两者在 URL 层都是视频，但**朋友圈视频的权威判据是 `type == 15`**（[SNS_TYPE_VIDEO]），
     * 不是这个列表。这里保留两者只是让 [kindOfUrl] 能把两类视频 URL 都归为 VIDEO。
     */
    private val VIDEO_MARKS = listOf("snsvideodownload", "stodownload")
    private val NOISE_MARKS = listOf("dldir1.qq.com", "mp.weixin.qq.com/s", "res.wx.qq.com")

    /** 正文里的文章链接 / 资源图标 —— 都不是动态原图 */
    fun isNoiseUrl(u: String): Boolean {
        val l = u.lowercase()
        return NOISE_MARKS.any { l.contains(it) }
    }

    /** 预判种类；头像素材与噪音都归 UNKNOWN（= 默认不下载） */
    fun kindOfUrl(u: String): MediaKind {
        if (isAvatarUrl(u) || isNoiseUrl(u)) return MediaKind.UNKNOWN
        val l = u.lowercase()
        if (VIDEO_MARKS.any { l.contains(it) }) return MediaKind.VIDEO
        if (IMG_MARKS.any { l.contains(it) }) return MediaKind.IMAGE
        return MediaKind.UNKNOWN
    }

    /**
     * 值得下载的媒体 url（已排头像 + 噪音，去重保序）。
     *
     * @param includeUnknown 认不出的域名也下载。**默认 false** —— 宁可漏，
     *                       也不能把一堆网页 HTML 当成图片存进用户目录。
     */
    fun mediaUrls(urls: List<String>, includeUnknown: Boolean = false): List<String> {
        val out = LinkedHashSet<String>()
        for (u in urls) {
            val k = kindOfUrl(u)
            if (k == MediaKind.UNKNOWN && !includeUnknown) continue
            out.add(u)
        }
        return out.toList()
    }

    // ------------------------------------------------- 朋友圈原生视频（R43）

    /**
     * 朋友圈**原生视频**的 `SnsInfo.type` 值 —— **权威判据**（不是 [kindOfUrl]）。
     *
     * 真机库实测 24517 行 type=15，其中 24513 行含 `snsvideodownload` URL（99.98%）。
     * 判据证据见 `docs/_r43_video_probe.md`。URL 只负责「取哪个地址下载」，
     * 「这条动态有没有朋友圈视频」必须看 `type == 15`，不能靠 URL 猜（
     * `stodownload` 那种 URL 是 type=28 视频号分享，不是朋友圈视频）。
     */
    const val SNS_TYPE_VIDEO = 15

    /** 这条动态是不是朋友圈原生视频（[SNS_TYPE_VIDEO]）。纯值比较，单测覆盖 */
    fun isSnsVideo(type: Int): Boolean = type == SNS_TYPE_VIDEO

    /** 真朋友圈视频的域名特征（`…/snsvideodownload`，见 [VIDEO_MARKS]） */
    private const val VIDEO_DOWNLOAD_MARK = "snsvideodownload"

    /**
     * 从一批 URL 里挑出朋友圈视频的下载候选，**只取主源 `/20202/`**。
     *
     * 一条 type=15 动态的 `snsvideodownload` URL 有两条：
     * - `…/102/20202/snsvideodownload?…&dur=<秒>&…` —— **主源（视频）**，带 `dur`；
     * - `…/102/20250/snsvideodownload?…&ui=1&ut=…` —— **封面图（不是视频）**。
     *
     * ⛔ R43 订正（见 `docs/_r43_video_probe.md` §4.2）：`/20250/` 实测返回
     * `ct=image/jpg`、32KB —— 是**封面**，不是备用视频源。所以这里**只留 20202**，
     * 没有 20202 时返回空，**不退回到 20250**（退回会把封面图当视频存下来）。
     */
    fun videoUrlCandidates(urls: List<String>): List<String> =
        urls.filter { it.lowercase().contains(VIDEO_DOWNLOAD_MARK) && it.contains("/20202/") }
            .distinct()

    /** 一条动态 content 里的朋友圈视频下载候选（[extractUrls] + [videoUrlCandidates] 的组合） */
    fun snsVideoUrls(blob: ByteArray?): List<String> = videoUrlCandidates(extractUrls(blob))

    /**
     * 朋友圈视频解密用的 **ISAAC-64 enc key**（`content --f8--> f5 --> f25`，varint）。
     *
     * 真机确证（snsId=-3397026857690197446，content 1547 字节）：
     * ```
     * TimeLineObject
     * └─ f8 = SnsObject
     *    ├─ f1 = "Sight"（媒体类型）
     *    ├─ f2 = 15（type = SNS_TYPE_VIDEO）
     *    └─ f5 = MediaObject
     *        ├─ f1  = mediaId（"15049717216742806078"）
     *        ├─ f4  = CDN URL（snsvideodownload）
     *        ├─ f25 = 1370298124   ★ 解密 key
     *        └─ f26 = 32位 hex
     * ```
     *
     * ## 返回值语义（钉死）
     * `0` = **无需解密 / 无法确定**，两者对调用方等价：**一律不解密**。
     * - `f25 > 0`（加密）→ 返回该 key；
     * - `f25` 显式存在且值 = 0（明文，全库 8.76%）→ 返回 0；
     * - 解析不出 f8/f5/f25（结构断裂）→ 返回 0。
     * ⛔ 不要把「f25==0」当「解析失败」——前者是服务端声明未加密，返回 0 恰好正确。
     *
     * ## 不做 type 判断
     * 全库统计 f25>0 的 22377 条**全部**落在 type=15；其它类型一条 key 都没有。
     * 所以取到 >0 就一定是该解密的那条，无需先判 `type == 15`（多一层耦合多一个错点）。
     *
     * ## 多 media 遍历
     * 全库 68637 条多 media 动态里 f25 从未出现「第一个 0、后面非 0」（0 例，恒全 0 或全同值）。
     * 但**遍历取第一个 >0** 的成本是几次字节扫描，抗版本漂移，故保留遍历。
     */
    fun snsVideoEncKey(blob: ByteArray?): Long {
        if (blob == null || blob.isEmpty()) return 0L
        val obj = protoSegments(blob, PROTO_FIELD_CONTENT_OBJ).firstOrNull() ?: return 0L
        if (obj.isEmpty()) return 0L
        for (media in protoSegments(obj, PROTO_FIELD_MEDIA_LIST)) {
            if (media.isEmpty()) continue
            val k = protoVarint(media, PROTO_FIELD_MEDIA_ENC_KEY)
            if (k > 0L) return k
        }
        return 0L
    }

    /**
     * R46 · 视频下载回来后**是否要解密**的唯一判据（纯函数，零副作用）。
     *
     * - `encKey > 0`（`f25>0`）⇒ 必须解密：CDN 回来的前 128KB 是密文；
     * - `encKey == 0`（`f25==0`）⇒ **服务端声明的合法明文**，XOR 会毁文件；
     * - 负值 / 0 一律不解密（宁可存密文，也不能写坏文件）。
     *
     * ⛔ `X-encflag` **绝不参与判据**：它是 `f25` 的网络侧同源副本，可能被 CDN /
     * 代理剥离或大小写变异。R45 实证：写成 `encKey > 0 && encFlag != 0` 会在头缺失时
     * 让 22377 条加密视频**静默留成密文**（不报错、COPIED 照记）。
     * ⚠️ 关 `moments.video_decrypt` 开关由上层把 `encKey` 置 0 实现，本函数不感知开关。
     */
    fun shouldDecryptVideo(encKey: Long): Boolean = encKey > 0L

    private val VIDEO_EXTS = setOf("mp4", "mov", "m4v")
    private val CT_EXT = mapOf(
        "image/jpeg" to "jpg", "image/jpg" to "jpg", "image/png" to "png",
        "image/gif" to "gif", "image/webp" to "webp", "image/heic" to "heic",
        "video/mp4" to "mp4", "video/quicktime" to "mov", "video/x-m4v" to "m4v",
    )

    /** 从 Content-Type 取扩展名；认不出返回 `""`（调用方按 [MediaKind] 兜底） */
    fun extFromContentType(ct: String?): String {
        val v = ct?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return CT_EXT[v].orEmpty()
    }

    fun extOfKind(kind: MediaKind): String = if (kind == MediaKind.VIDEO) "mp4" else "jpg"

    /**
     * 落盘文件名。前缀按**最终扩展名**定（不按预判的 kind）——
     * 真机实测过 `stodownload` 返回的是 `video/mp4`，若按 kind=VIDEO 猜还好，
     * 但反过来「预判图片、实际视频」时叫 `img_xxx.mp4` 会误导，所以统一看 ext。
     */
    fun fileNameFor(snsId: Long, index: Int, kind: MediaKind, contentType: String?): String {
        val ext = extFromContentType(contentType).ifEmpty { extOfKind(kind) }
        val prefix = if (ext in VIDEO_EXTS) "vid" else "img"
        return "${prefix}_${snsId}_${index}.$ext"
    }

    /**
     * 图片缓存根目录候选（**2026-10-18 设备实测过目录结构，但命中率未知**）。
     *
     * 实测到的微信朋友圈相关目录（`adb shell ls` 直接看，不是猜）：
     * - `/sdcard/Android/data/com.tencent.mm/MicroMsg/<userHash>/sns/temp` —— **存在但是空**
     * - `/data/user/0/com.tencent.mm/MicroMsg/<userHash>/sns_aff` —— 存在
     * - `/sdcard/Android/data/com.tencent.mm/cache/<hash>/sns` —— 存在
     *
     * ⚠️ **重大结论（2026-10-18 第二轮设备实测，已定死）**：本轮拿真机上取到的 4 个 md5
     * （`6ac4b5b0…` / `9068346614…` / `59cdb4cf…` / `12fde739…`）
     * 在 `/sdcard` + 整个 `/data/user/0/com.tencent.mm` 下**全盘 find 都搜不到**；
     * 且 `image/` 目录最近写入的文件是 **2 天前**的 `reader_-255_<md5>.jpg`
     * （公众号文章配图，与朋友圈无关），近两天 `/sdcard` 下**没有任何图片写入**。
     *
     * ⇒ 判定：**朋友圈的图从未下载到本机**（微信按需拉取，没主动点开大图就只在内存里画缩略）。
     * 所以旧 md5 路线（已于 R20 删除的 `pickExisting`）全返回 null **是必然结果，不是 bug**。
     *
     * ## 对实现方向的结论
     * 「按 md5 找本地缓存」这条路**在未缓存时不成立**，继续调目录规则是白费。
     * 原图留存要改成**从 content 里的完整 CDN url 直接下载**
     * （真机日志已吐出可用地址：
     * `http://wxapp.tc.qq.com/251/20302/stodownload?enc…`、
     * `http://shmmsns.qpic.cn/mmsns/<hash>…`）。
     * 该方案需要联网 + 微信自己的 CDN 鉴权参数，**下一轮单独取证**，本轮不实现。
     *
     * 留着本函数的原因：若某天用户确实点开过大图（本地有缓存），走 md5 命中比下载快，
     * 作为**快速路径**保留；但它不能再被当作主路径。
     *
     * @param externalRoot `/sdcard/Android/data/com.tencent.mm`（可空）
     * @param userHash      MicroMsg 下的 32 位用户哈希目录名（可空）
     */
    fun imageRootCandidates(externalRoot: String?, userHash: String?): List<String> {
        val out = LinkedHashSet<String>()
        val ext = externalRoot?.trim()?.trimEnd('/').orEmpty()
        if (ext.isEmpty()) return emptyList()
        val uh = userHash?.trim()?.trimEnd('/').orEmpty()
        if (uh.isNotEmpty()) {
            // 实测存在的两个位置（`sns` 下有 `temp` 子目录，`temp` 本轮实测为空）
            out.add("$ext/MicroMsg/$uh/sns")
            out.add("$ext/MicroMsg/$uh/sns/temp")
        }
        // 实测存在的另一处：`cache/<hash>/sns`。hash 未知 → 由调用方在 cache 下自扫，
        // 这里只给一个不带 hash 的根，让 exists() 至少能证明「根不存在」
        out.add("$ext/cache")
        return out.toList()
    }

    // ------------------------------------------------------------------ text 文本渲染

    /** 渲染一条动态的 text 文本所需的最小字段集（[com.lx.wxgroup.data.GroupDb.SnsRow] 的投影） */
    data class Item(
        val snsId: Long,
        val wxid: String?,
        val nick: String?,
        val createTime: Long,
        val type: Int,
        val sourceType: Int,
        val localFlag: Int,
        val content: ByteArray?,
    )

    /** 纯图/纯视频动态导出时正文段的占位（代替库里的那条 CDN 链接） */
    const val NO_BODY_TEXT = "(无文字)"

    /**
     * 整段正文是不是**只有一个链接**：含 `://`、无空格、无换行。
     *
     * ⚠️ 语义必须和 `MomentsExportPreviewPage.looksLikeUrlOnly` **逐字一致**（那边后续改成委托这里）。
     * 别在这里加 trim / 大小写 / `\r` 之类的小动作，否则导出侧吃掉正文、预览侧还显示链接。
     */
    fun looksLikeUrlOnly(body: String): Boolean =
        body.contains("://") && !body.contains(' ') && !body.contains('\n')

    /**
     * 微信图/视频 CDN 的域名特征（真机实测到的两种：
     * `http://shmmsns.qpic.cn/mmsns/…`、`http://wxapp.tc.qq.com/251/20302/stodownload?…`）。
     *
     * ⛔ 不能拿「这条有媒体」（`extractUrls` 非空）当判据：正文那条链接**本身**就在
     * `extractUrls` 里，条件恒真（第一版就是这么写的，用例当场红）。
     * ⛔ 也不能「凡裸链接就吃」：用户自己写的外链（`ftp://`、公众号文章 `mp.weixin.qq.com`）
     * 会被一起吃掉。只认微信自己的 CDN 域名。
     */
    /**
     * 微信自家的**非内容**域名：出现在正文里时是机器文案，不是人写的字。
     *
     * - `qpic.cn` / `tc.qq.com`：图片 / 视频 CDN。
     * - `support.weixin.qq.com`：视频动态（type=15）的固定模板
     *   `微信小视频"`https://support.weixin.qq.com/…readtemplate?t=page/common_page__upgrade…`
     *   真机 4 条样本全是这个形态，剥掉后只剩 `微信小视频`。
     */
    private val MEDIA_HOST_HINTS = listOf("qpic.cn", "tc.qq.com", "support.weixin.qq.com")

    /** 整段正文是一条**微信媒体 CDN** 链接 ⇒ 它是媒体地址，不是人写的字 */
    fun looksLikeMediaUrl(body: String): Boolean {
        // ⛔ 不能用「含 :// 且无空格」代表「整段只是链接」：`看http://shmmsns.qpic.cn/x`
        // 一个空格都没有，会把用户写的「看」整段替换掉。必须拿 URL 正则**整串匹配**。
        val s = body.trim()
        if (!URL_RE.matches(s)) return false
        // host 用精确后缀比对：`notqpic.cn` / `qpic.cn.evil.com` 都不算命中
        val host = s.substringAfter("://")
            .substringBefore('/')
            .substringBefore('?')
            .substringAfter('@')
            .substringBefore(':')
            .lowercase()
        return MEDIA_HOST_HINTS.any { host == it || host.endsWith(".$it") }
    }

    /**
     * 落盘用的正文：整段只是**微信媒体 CDN** 链接 ⇒ [NO_BODY_TEXT]。
     *
     * `extractText` 本身已经「非 URL 优先」（有文字就不会返回 URL），所以走到这里还是 URL
     * 就说明这条动态除了媒体地址没有任何文字 —— 正是用户说「文字内容不需要链接」的那种。
     * 其它情况一律原样：文字、文字里夹链接、用户存的外部链接都不能动。
     */
    fun bodyForExport(content: ByteArray?): String {
        val text = extractText(content)
        if (text.isEmpty()) return ""
        val clean = stripInlineMediaUrl(text)
        if (clean.isEmpty()) return NO_BODY_TEXT
        return if (looksLikeMediaUrl(clean)) NO_BODY_TEXT else clean
    }

    /**
     * 正文里**粘着**的微信媒体链接。真机形态（`Documents/WXGroup/moments/.../-3387741741165899098.txt`）：
     *
     * ```
     * 拍摄于加州内华达山脉🏔️"lhttp://shmmsns.qpic.cn/mmsns/4bmz…/0(
     * ```
     *
     * 这种既不是「纯链接正文」（[looksLikeMediaUrl] 要求整串匹配，遇中文直接 false），
     * 也不是「人写的文字夹链接」（没有空格分隔），所以两套既有判据都放过了它 ——
     * 用户看到的就是「一句话后面拖一长串 CDN 链接」。
     *
     * 判据（只认微信 CDN，外链一律不动）：
     * - 找到第一个命中 [looksLikeMediaUrl] 的 URL ⇒ **切掉它及其后一切**；
     * - 它就在开头 ⇒ 整段没文字（返回空串，由调用方换成 `(无文字)`）；
     * - 切完清掉紧邻的 protobuf 结构残留（`tag(引号/括号) + 单字节长度` 这对，如 `"l`）。
     *
     * ⚠️ 取舍：正文写成「文字 + 微信 CDN + 更多文字」时，链接之后的文字会被一起丢掉。
     * 微信自己的动态正文不会这么写（CDN 地址恒在末尾）；外链不受影响。
     */
    fun stripInlineMediaUrl(text: String): String {
        val hit = URL_RE.findAll(text).firstOrNull { looksLikeMediaUrl(it.value) } ?: return text
        if (hit.range.first == 0) return ""
        return trimPbNoise(text.substring(0, hit.range.first))
    }

    /** 切掉 URL 后尾巴常留着 protobuf 的 `tag + 长度字节`（`"l` 这种），成对清掉再收尾 */    private fun trimPbNoise(s: String): String {
        var r = s.trimEnd()
        if (r.length >= 2) {
            val last = r[r.length - 1]
            val prev = r[r.length - 2]
            val tagLike = prev == '"' || prev == '\'' || prev == '(' || prev == '['
            if (tagLike && last.code in 0x20..0x7E) r = r.substring(0, r.length - 2).trimEnd()
        }
        return r
    }

    /** txt 里正文段的分隔标记；`renderText` 与历史清洗共用，避免两处字面量漂移 */
    private const val BODY_MARK = "---- 正文 ----"

    /** 已废弃的媒体段标记：R100 起不再写，但历史文件里还有，清洗时要认出来 */
    private const val MEDIA_MARK_LEGACY = "---- 媒体 ----"

    /**
     * 把**已经写好的** txt 洗成「无链接」形态（历史文件兼容，R100）。
     *
     * 只做两件事，别的一律不动：
     * 1. 砍掉 `---- 媒体 ----` 整段（用户要求「其他链接也取消」）；
     * 2. 正文段整段只是微信 CDN 链接 ⇒ 换成 [NO_BODY_TEXT]。
     *
     * ⛔ 人写的文字、文字里夹的链接、公众号文章链接都不动 —— 那是用户自己的内容。
     * ⛔ 两道护栏，防止误伤手工文件（复核 P1）：
     *   ① 必须**以 `snsId=` 开头**（模块自己写的第一行），否则原样返回；
     *   ② 标记必须出现在**行首**，用户正文里恰好写到这串字不会被当成段头切掉。
     * 已经是干净形态时原样返回，调用方用 `!=` 判断要不要回写。
     */
    fun stripLinksInExportedText(raw: String): String {
        if (!raw.startsWith("snsId=")) return raw
        var s = raw
        val media = indexOfLineStart(s, MEDIA_MARK_LEGACY)
        if (media > 0) s = s.substring(0, media).trimEnd() + "\n"
        // 取**第一个**行首正文标记：模块文件的段头永远在最前，正文里后出现的同名字串不受影响
        val mark = indexOfLineStart(s, BODY_MARK)
        if (mark < 0) return s
        val head = s.substring(0, mark + BODY_MARK.length)
        val body = s.substring(mark + BODY_MARK.length).trim()
        if (body.isEmpty()) return s
        if (looksLikeMediaUrl(body)) return head + "\n" + NO_BODY_TEXT + "\n"
        // 历史文件里的「文字 + 粘连 CDN 链接」也要一起剥（真机主形态，见 [stripInlineMediaUrl]）
        val slim = stripInlineMediaUrl(body)
        if (slim == body) return s
        if (slim.isEmpty()) return head + "\n" + NO_BODY_TEXT + "\n"
        return head + "\n" + slim + "\n"
    }

    /** 只有**行首**出现的才算段标记（`indexOf` 在正文中间命中时继续往右找） */
    private fun indexOfLineStart(raw: String, mark: String): Int {
        var i = raw.indexOf(mark)
        while (i > 0 && raw[i - 1] != '\n') i = raw.indexOf(mark, i + 1)
        return i
    }

    fun renderText(item: Item, zone: ZoneId = ZoneId.systemDefault()): String {
        val sb = StringBuilder()
        sb.append("snsId=").append(item.snsId).append('\n')
        val w = item.wxid?.trim().orEmpty()
        val n = item.nick?.trim().orEmpty()
        sb.append("作者=").append(
            when {
                n.isNotEmpty() && w.isNotEmpty() -> "$n($w)"
                w.isNotEmpty() -> w
                n.isNotEmpty() -> n
                else -> UNKNOWN_USER
            }
        ).append('\n')
        val ms = millisOf(item.createTime)
        sb.append("时间=").append(if (ms == 0L) "未知" else fullTime(ms, zone)).append('\n')
        sb.append("类型=").append(item.type)
            .append(" 来源=").append(item.sourceType)
            .append(" localFlag=").append(item.localFlag).append('\n')
        sb.append(BODY_MARK).append('\n')
        val text = bodyForExport(item.content)
        sb.append(if (text.isEmpty()) "(正文未能解析，原始 BLOB 已存入 wxgroup.db 的 sns_archive.content)" else text)
            .append('\n')
        // ⛔ 不再写 "---- 媒体 ----" 段（用户要求「其他链接也取消」）：
        // 媒体文件已按 img_<snsId>_<i> / vid_<snsId>_<i> 落在同一个日期目录里，
        // txt 只留能读的文字，不再带任何 URL。下载/回填链路走 content BLOB
        // （`extractUrls` / `snsVideoUrls`），不读 txt，所以删这段不影响下载。
        return sb.toString()
    }

    // ------------------------------------------------------------------ 导出名单

    /**
     * 导出名单命中判定。
     *
     * - **空名单 = 全部命中**（不设名单就导出所有已归档的；开关本身默认关，出不了事）
     * - 名单元素可能是 wxid，也可能是「昵称(wxid)」这种人读形态（K3 选择器存什么以接线为准，
     *   两种都认，避免接线换个存法就**静默全不导出**）
     * - wxid 与昵称都拿不到时返回 false：宁可漏，也不把「不知道是谁」的动态导出到错误目录
     */
    fun listHit(list: List<String>, wxid: String?, nick: String?): Boolean {
        if (list.isEmpty()) return true
        val w = wxid?.trim().orEmpty()
        val n = nick?.trim().orEmpty()
        if (w.isEmpty() && n.isEmpty()) return false
        for (raw in list) {
            val e = raw.trim()
            if (e.isEmpty()) continue
            if (w.isNotEmpty() && e.equals(w, ignoreCase = true)) return true
            if (n.isNotEmpty() && e.equals(n, ignoreCase = true)) return true
            val i = e.indexOf('(')
            if (i >= 0) {
                val namePart = e.substring(0, i).trim()
                val idPart = e.substring(i + 1).trimEnd(')').trim()
                if (w.isNotEmpty() && idPart.equals(w, ignoreCase = true)) return true
                if (n.isNotEmpty() && namePart.equals(n, ignoreCase = true)) return true
            }
        }
        return false
    }

    // ------------------------------------------------------------------ 调度

    fun clampHours(h: Int): Int = h.coerceIn(MIN_INTERVAL_H, MAX_INTERVAL_H)

    /** 探针 `n` 参数的钳位上限：广播 `--ei n` 外人可控，img / snsg 对账只需几条 */
    const val MAX_PROBE_N = 50

    /**
     * 探针 `n` 的合法范围。直进 SQL LIMIT 会被 999999 这种值一次性把归档行
     * （含 content/attr_buf/post_buf 三个 BLOB）全捞出来，真机 OOM。
     */
    fun clampProbeN(n: Int): Int = n.coerceIn(1, MAX_PROBE_N)

    /**
     * 环境是否满足「充电中 / WiFi 下」。
     *
     * 需求写的是「充电中 / WiFi 下」，这里按**满足任一即算**处理：要求两个同时满足的话，
     * 白天不充电的用户永远刷不了，功能等于没有。
     */
    fun envOk(
        charging: Boolean,
        wifi: Boolean,
        requireCharging: Boolean = true,
        requireWifi: Boolean = true,
    ): Boolean {
        if (!requireCharging && !requireWifi) return true
        var ok = false
        if (requireCharging && charging) ok = true
        if (requireWifi && wifi) ok = true
        return ok
    }

    /** 下次到点时刻（不考虑环境，仅看间隔）；`lastAt=0` 表示从没刷过 */
    fun dueAt(lastAt: Long, intervalH: Int): Long =
        if (lastAt <= 0L) 0L else lastAt + clampHours(intervalH) * 3_600_000L

    /**
     * 下次判定的时刻。
     *
     * - 从没刷过（`lastAt<=0`）→ 立刻（返回 [now]）
     * - 没到点 → 返回到点时刻 [dueAt]
     * - 已到点 + 环境满足 → 返回 [now]（**现在就刷**）
     * - 已到点 + 环境不满足 → 返回 `now + retryMs`（过会儿再看，环境可能变好）
     *
     * 调用方只需要 `if (now >= nextAt) 干活`，判定逻辑全在这里，单测能全覆盖。
     */
    fun nextRefreshAt(
        lastAt: Long,
        intervalH: Int,
        charging: Boolean,
        wifi: Boolean,
        now: Long,
        requireCharging: Boolean = true,
        requireWifi: Boolean = true,
        retryMs: Long = RETRY_MS,
    ): Long {
        if (lastAt <= 0L) return now
        val due = dueAt(lastAt, intervalH)
        if (now < due) return due
        return if (envOk(charging, wifi, requireCharging, requireWifi)) now else now + retryMs
    }

    // ------------------------------------------------------------------ 自动加载 / 导出节奏

    /**
     * 这一次绑定要不要顺手「拉更多」。
     *
     * 判据拆出来单测的理由：贴底窗口、节流、每轮上限三个条件**任一写错**，
     * 表现分别是「永远不自动加载」「每帧都 fling 把列表甩到底」「一夜之间把全部历史拉完」——
     * 三种都只能上真机才发现，而这里 16 秒就能锁住。
     *
     * @param pos onBindViewHolder 的 position
     * @param size `adapter.getData().size`
     * @param lastTriggerAt 上次自动触发的时刻（elapsedRealtime；0 = 没触发过）
     * @param sessionCount 本轮浏览已触发次数
     */
    fun loadMoreDue(
        pos: Int,
        size: Int,
        lastTriggerAt: Long,
        now: Long,
        sessionCount: Int,
        maxPerSession: Int = LOAD_MAX_PER_SESSION,
        minIntervalMs: Long = LOAD_MIN_INTERVAL_MS,
    ): Boolean {
        if (size <= 0 || pos < 0) return false
        // 贴底：最后 LOAD_NEAR_END 条之内
        if (pos < size - LOAD_NEAR_END) return false
        if (sessionCount >= maxPerSession) return false
        if (lastTriggerAt > 0L && now - lastTriggerAt < minIntervalMs) return false
        return true
    }

    /**
     * 导出是否到点。
     *
     * `lastRunAt<=0`（含从没导出过）→ 立刻跑：用户打开自动导出开关后，
     * 第一轮 tick 就该把已归档的存量导出去，而不是干等一个间隔。
     */
    fun exportDue(lastRunAt: Long, now: Long, minIntervalMs: Long = EXPORT_MIN_INTERVAL_MS): Boolean =
        lastRunAt <= 0L || now - lastRunAt >= minIntervalMs

    // ------------------------------------------------------------------ 路径迁移

    /**
     * 这个配置值是不是**旧的私有目录**（需要迁到公共目录）。
     *
     * ## 为什么必须判，而不能只改默认值
     *
     * `Kv.getString(Keys.MOMENTS_EXPORT_PATH)` 读的是**库里的持久化值**，不是默认值。
     * 老用户装过旧版本 ⇒ kv 表里存着
     * `/storage/emulated/0/Android/data/com.tencent.mm/files/WechatXposed/moments`，
     * 只改 `Prefs.DEFAULT_EXPORT_PATH` 对他们**一点用都没有**：
     * `ifBlank { DEFAULT }` 只在值为空串时兜底，非空旧值照样原样使用，
     * 结果导出继续落在用户看不见的目录里，且没有任何报错。
     *
     * ## 判定口径
     *
     * 只认「命中旧私有根」且**不是用户自己改到别处**：
     * - 空串 → 不是（那是「没配」，走 `ifBlank` 兜底即可）
     * - 恰好等于旧默认值 → **是**
     * - 在旧默认值下面（用户手填了 `.../moments2` 之类）→ **是**
     * - 任何其他路径（含用户自己选的公共目录、SD 卡路径）→ **不是**，尊重用户选择
     *
     * ⚠️ 判据用 `legacy` 前缀而不是硬编码 `Android/data`：
     * 后者会误伤用户**故意**把导出指到别的 app 的 `Android/data` 下的情况。
     *
     * ⚠️ `legacy` **必须由调用方传**（本文件禁止 import 项目内其它类，
     * 见文件头约定），调用方传 `Prefs.LEGACY_EXPORT_PATH`。
     */
    fun isLegacyExportPath(path: String?, legacy: String): Boolean {
        val p = path?.trim().orEmpty().trimEnd('/')
        if (p.isEmpty()) return false
        val l = legacy.trim().trimEnd('/')
        if (l.isEmpty()) return false
        return p == l || p.startsWith("$l/")
    }
}
// [DONE] R45-02
