package com.lx.wxgroup.feature

import com.lx.wxgroup.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId

/**
 * [MomentsLogic] 的回归测试。
 *
 * 覆盖的是**需求里写死、改错了要重上真机**的那几件事：
 * 日期目录格式 `yyyy-MM-dd-HHmm`、`昵称(wxid)` 目录名、下次刷新时刻的算法、
 * 导出名单命中判定、BLOB 正文抽取。
 *
 * 用例里的 snsId 用的是真机抓到的那个值（见 SnsGuard 头注释）。
 */
class MomentsLogicTest {

    private val SH = ZoneId.of("Asia/Shanghai")

    /** 真机的 snsId（SnsGuard 头注释里的那条） */
    private val REAL_SNS = -3447438253133393222L

    // ------------------------------------------------------------------ 日期目录

    @Test
    fun dayDirIsRequirementFormat() {
        // 2026-06-10 05:16 (UTC+8) = epoch 1770... 用 ZonedDateTime 反推，避免手算时区
        val ms = java.time.ZonedDateTime.of(2026, 6, 10, 5, 16, 0, 0, SH)
            .toInstant().toEpochMilli()
        assertEquals("2026-06-10-0516", MomentsLogic.dayDir(ms, SH))
    }

    @Test
    fun dayDirPadsAndRollsOverMidnight() {
        val a = java.time.ZonedDateTime.of(2026, 1, 2, 3, 4, 0, 0, SH).toInstant().toEpochMilli()
        assertEquals("2026-01-02-0304", MomentsLogic.dayDir(a, SH))
        val b = java.time.ZonedDateTime.of(2026, 12, 31, 23, 59, 0, 0, SH).toInstant().toEpochMilli()
        assertEquals("2026-12-31-2359", MomentsLogic.dayDir(b, SH))
    }

    @Test
    fun dayDirNeverThrowsOnJunk() {
        // 0 / 负数 / 极大值都不能抛：导出时崩在目录名上，整批都出不来
        assertTrue(MomentsLogic.dayDir(0L, SH).matches(Regex("""\d{4}-\d{2}-\d{2}-\d{4}""")))
        assertTrue(MomentsLogic.dayDir(-1L, SH).isNotEmpty())
        assertTrue(MomentsLogic.dayDir(Long.MAX_VALUE / 2, SH).isNotEmpty())
    }

    // ------------------------------------------------------------------ 用户目录

    @Test
    fun userDirIsNickThenWxid() {
        assertEquals("张三(wxid_abc123)", MomentsLogic.userDir("张三", "wxid_abc123"))
    }

    @Test
    fun userDirCleansIllegalChars() {
        // 昵称里带 '/' ':' 会让 mkdirs 静默失败（真机上表现为导出目录空空如也）
        assertEquals("A_B_C(wxid_x)", MomentsLogic.userDir("A/B:C", "wxid_x"))
        // 制表符在 ILLEGAL 正则里（目录名带 tab 会惹麻烦）→ 归成下划线
        assertEquals("张_三(wxid_x)", MomentsLogic.userDir("张\t三", "wxid_x"))
        // 结尾的点在 Windows/FAT 上会出事
        assertEquals("abc(wxid_x)", MomentsLogic.userDir("abc.", "wxid_x"))
    }

    @Test
    fun userDirFallsBackWhenOneSideMissing() {
        assertEquals("wxid_only", MomentsLogic.userDir(null, "wxid_only"))
        assertEquals("wxid_only", MomentsLogic.userDir("   ", "wxid_only"))
        assertEquals("只有昵称", MomentsLogic.userDir("只有昵称", null))
        assertEquals(MomentsLogic.UNKNOWN_USER, MomentsLogic.userDir(null, null))
        assertEquals(MomentsLogic.UNKNOWN_USER, MomentsLogic.userDir("///", ":::"))
    }

    @Test
    fun userDirTruncatesLongNick() {
        val long = "a".repeat(100)
        val dir = MomentsLogic.userDir(long, "wxid_x")
        assertTrue(dir.startsWith("aaaa"))
        assertTrue(dir.length <= 32 + 1 + 6 + 1)
        assertTrue(dir.endsWith("(wxid_x)"))
    }

    @Test
    fun exportDirJoinsThreeLevels() {
        val ms = java.time.ZonedDateTime.of(2026, 6, 10, 5, 16, 0, 0, SH).toInstant().toEpochMilli()
        assertEquals(
            "/sdcard/moments/张三(wxid_abc)/2026-06-10-0516",
            MomentsLogic.exportDir("/sdcard/moments/", "张三", "wxid_abc", ms, SH)
        )
        // root 带不带尾斜杠都一样
        assertEquals(
            "/sdcard/moments/张三(wxid_abc)/2026-06-10-0516",
            MomentsLogic.exportDir("/sdcard/moments", "张三", "wxid_abc", ms, SH)
        )
    }

    // ------------------------------------------------------------------ 文件名 ↔ snsId

    @Test
    fun textFileNameRoundTrip() {
        val name = MomentsLogic.textFileName(REAL_SNS)
        assertEquals("-3447438253133393222.txt", name)
        assertEquals(REAL_SNS, MomentsLogic.parseExportedId(name))
    }

    @Test
    fun parseExportedIdRejectsJunk() {
        assertNull(MomentsLogic.parseExportedId("IMG_20260610.jpg"))
        assertNull(MomentsLogic.parseExportedId("123456789012345678901.txt")) // 21 位
        assertNull(MomentsLogic.parseExportedId("-"))
        assertNull(MomentsLogic.parseExportedId(""))
        // 无符号写法不认：导出与归档统一用有符号，混用会导致重复导出
        assertNull(MomentsLogic.parseExportedId("15004343040049746612.txt"))
    }

    @Test
    fun createTimeSecondsVsMillis() {
        assertEquals(1_700_000_000_000L, MomentsLogic.millisOf(1_700_000_000L))
        // 已经是毫秒就别再乘
        assertEquals(1_700_000_000_000L, MomentsLogic.millisOf(1_700_000_000_000L))
        assertEquals(0L, MomentsLogic.millisOf(0L))
        assertEquals(0L, MomentsLogic.millisOf(-5L))
    }

    // ------------------------------------------------------------------ BLOB 正文

    @Test
    fun extractTextPicksLongestReadableRun() {
        val blob = (
            byteArrayOf(0x0A, 0x12, 0x00, 0x01) +
                "今天天气不错".toByteArray(Charsets.UTF_8) +
                byteArrayOf(0x00, 0x02, 0x7F) +
                "abc".toByteArray(Charsets.UTF_8) +
                byteArrayOf(0x00)
            )
        assertEquals("今天天气不错", MomentsLogic.extractText(blob))
    }

    @Test
    fun extractTextPrefersNonUrlOnSameLength() {
        val blob = (
            "http://wx.qlogo.cn/a/b".toByteArray(Charsets.UTF_8) +
                byteArrayOf(0x00) +
                "1234567890123456789".toByteArray(Charsets.UTF_8) + // 同长度的非 URL
                byteArrayOf(0x00)
            )
        assertEquals("1234567890123456789", MomentsLogic.extractText(blob))
    }

    @Test
    fun extractTextEmptyWhenNoReadableRun() {
        assertEquals("", MomentsLogic.extractText(null))
        assertEquals("", MomentsLogic.extractText(byteArrayOf()))
        assertEquals("", MomentsLogic.extractText(byteArrayOf(0x00, 0x01, 0x02)))
        // 纯标点不算正文
        assertEquals("", MomentsLogic.extractText("！！！...".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun extractUrlsFromBlob() {
        val blob = (
            "\u0001正文\u0002https://mmbiz.qpic.cn/mmbiz_jpg/abc/640?wx_fmt=jpeg\u0000" +
                "http://wx.qlogo.cn/mmhead/x_y"
            ).toByteArray(Charsets.UTF_8)
        val urls = MomentsLogic.extractUrls(blob)
        assertTrue(urls.any { it.startsWith("https://mmbiz.qpic.cn") })
        assertTrue(urls.any { it.startsWith("http://wx.qlogo.cn") })
        // 结尾标点要被剃掉，否则对不上真实文件名
        assertTrue(urls.none { it.endsWith(",") || it.endsWith(".") })
    }

    // ⛔ 已删于 R20（A8 收敛）：mediaKeysIncludeSignedUnsignedAndUrlTail / md5HexIs32Chars
    //    / md5sOfOnlyKeepsLowercase32Hex / md5sOfRejectsUppercaseAndWrongLength
    //    / md5sOfDedupesAndKeepsEmpty / imageCandidatesProduceBothLayoutsPerRoot
    //    / imageCandidatesIgnoreBadRootsAndBadMd5 / pickExistingReturnsFirstHit
    //    / pickExistingNullWhenNothingExists / pickExistingSwallowsThrowingProbe —— 共 10 条。
    //    它们测的符号（mediaKeys / md5Hex / md5sOf / imageCandidates / pickExisting）
    //    已随旧 md5 路线一起物理删除。判死依据：R15 分桶 0.68% / R16 全盘 find 零结果
    //    / R19 文件名是 20 位数字串不含 md5。正解见 docs/_r19_a4_probe.md，
    //    证据见 docs/_r20_a8_del.md。
    //    ⚠️ `imageRootCandidates*` 那组测试**保留**（函数在、且仍被测）。

    // ------------------------------------------------------------------ text 文本

    @Test
    fun renderTextHasHeaderAndBody() {
        val item = MomentsLogic.Item(
            snsId = REAL_SNS, wxid = "wxid_abc", nick = "张三",
            createTime = 1_700_000_000L, type = 1, sourceType = 0, localFlag = 16,
            content = "\u0000今天天气不错\u0001".toByteArray(Charsets.UTF_8),
        )
        val t = MomentsLogic.renderText(item, SH)
        assertTrue(t.contains("snsId=-3447438253133393222"))
        assertTrue(t.contains("作者=张三(wxid_abc)"))
        assertTrue(t.contains("今天天气不错"))
        assertTrue(t.contains("类型=1"))
        // 1_700_000_000 = 2023-11-14 22:13:20 **UTC** = 2023-11-15 06:13 (UTC+8)。
        // ⚠️ 别把 UTC 时刻当成本地时间 —— 之前这条断言就是这么错的（差 8 小时）。
        // 2023-11-15 06:13 (UTC+8)。⚠️ JUnit4 的 assertTrue 是 (message, condition) 顺序，
        // 写成 assertTrue(x) { msg } 会被解析成 (String, boolean) → 编译不过
        assertTrue("实际文本:\n$t", t.contains("时间=2023-11-15 06:13"))
    }

    @Test
    fun renderTextDegradesWhenBodyUnreadable() {
        val item = MomentsLogic.Item(
            snsId = 1L, wxid = null, nick = null, createTime = 0L,
            type = 0, sourceType = 0, localFlag = 0, content = byteArrayOf(0x00, 0x01),
        )
        val t = MomentsLogic.renderText(item, SH)
        assertTrue(t.contains("作者=unknown"))
        assertTrue(t.contains("时间=未知"))
        assertTrue(t.contains("(正文未能解析"))
    }

    // ------------------------------------------------------------------ 导出名单

    @Test
    fun emptyListMatchesEverything() {
        assertTrue(MomentsLogic.listHit(emptyList(), "wxid_a", "张三"))
        assertTrue(MomentsLogic.listHit(emptyList(), null, null))
    }

    @Test
    fun listHitByWxidAndByNick() {
        val list = listOf("wxid_a", "李四")
        assertTrue(MomentsLogic.listHit(list, "wxid_a", "张三"))
        assertTrue(MomentsLogic.listHit(list, "wxid_z", "李四"))
        assertFalse(MomentsLogic.listHit(list, "wxid_z", "王五"))
    }

    @Test
    fun listHitAcceptsNickParenWxidForm() {
        val list = listOf("李四(wxid_b)")
        assertTrue(MomentsLogic.listHit(list, "wxid_b", null))
        assertTrue(MomentsLogic.listHit(list, null, "李四"))
        assertFalse(MomentsLogic.listHit(list, "wxid_c", "张三"))
    }

    @Test
    fun listHitIsCaseInsensitiveAndTrimmed() {
        assertTrue(MomentsLogic.listHit(listOf(" wxid_A "), "wxid_a", null))
        assertTrue(MomentsLogic.listHit(listOf("WXID_A"), "wxid_a", null))
    }

    @Test
    fun listHitFalseWhenIdentityUnknown() {
        // 作者都拿不到时不能往 unknown 目录里塞，宁可漏
        assertFalse(MomentsLogic.listHit(listOf("wxid_a"), null, null))
        assertFalse(MomentsLogic.listHit(listOf("wxid_a"), "", " "))
    }

    // ------------------------------------------------------------------ 调度

    @Test
    fun clampHoursBounds() {
        assertEquals(1, MomentsLogic.clampHours(0))
        assertEquals(1, MomentsLogic.clampHours(-5))
        assertEquals(24, MomentsLogic.clampHours(999))
        assertEquals(3, MomentsLogic.clampHours(3))
    }

    @Test
    fun clampProbeNBounds() {
        // 广播 --ei n 是外人可控的：0/负数兜底成 1，999999 这种必须钳到 50 防 SQL LIMIT OOM
        assertEquals(1, MomentsLogic.clampProbeN(0))
        assertEquals(1, MomentsLogic.clampProbeN(-7))
        assertEquals(MomentsLogic.MAX_PROBE_N, MomentsLogic.clampProbeN(999_999))
        assertEquals(5, MomentsLogic.clampProbeN(5))
        assertEquals(MomentsLogic.MAX_PROBE_N, MomentsLogic.clampProbeN(MomentsLogic.MAX_PROBE_N))
    }

    @Test
    fun envOkIsOrOfChargingAndWifi() {
        assertTrue(MomentsLogic.envOk(charging = true, wifi = false))
        assertTrue(MomentsLogic.envOk(charging = false, wifi = true))
        assertFalse(MomentsLogic.envOk(charging = false, wifi = false))
    }

    private val NOW = 1_700_000_000_000L
    private val H = 3 * 3_600_000L

    @Test
    fun nextRefreshAtNeverDoneFiresNow() {
        assertEquals(NOW, MomentsLogic.nextRefreshAt(0L, 3, false, false, NOW))
    }

    @Test
    fun nextRefreshAtBeforeDueReturnsDue() {
        val last = NOW - 1_000L
        assertEquals(last + H, MomentsLogic.nextRefreshAt(last, 3, false, false, NOW))
    }

    @Test
    fun nextRefreshAtDueAndEnvOkFiresNow() {
        val last = NOW - H
        assertEquals(NOW, MomentsLogic.nextRefreshAt(last, 3, charging = true, wifi = false, now = NOW))
        assertEquals(NOW, MomentsLogic.nextRefreshAt(last, 3, charging = false, wifi = true, now = NOW))
    }

    @Test
    fun nextRefreshAtDueButEnvBadRetriesLater() {
        val last = NOW - H
        val next = MomentsLogic.nextRefreshAt(last, 3, false, false, NOW)
        assertEquals(NOW + MomentsLogic.RETRY_MS, next)
        // 到期状态不会因为重试而丢失：下一次判定仍然立刻到期
        assertTrue(NOW + MomentsLogic.RETRY_MS >= MomentsLogic.dueAt(last, 3))
    }

    @Test
    fun nextRefreshAtClampsInterval() {
        val last = NOW - 1_000L
        assertEquals(last + 24 * 3_600_000L, MomentsLogic.nextRefreshAt(last, 999, false, false, NOW))
        assertEquals(last + 3_600_000L, MomentsLogic.nextRefreshAt(last, 0, false, false, NOW))
    }

    // ------------------------------------------------------------------ 自动加载 / 导出节奏

    @Test
    fun loadMoreDueOnlyNearEnd() {
        val now = 10_000L
        // 贴底（最后 3 条之内）才触发
        assertTrue(MomentsLogic.loadMoreDue(pos = 27, size = 30, 0L, now, 0))
        assertTrue(MomentsLogic.loadMoreDue(pos = 29, size = 30, 0L, now, 0))
        // 差一条都不行：pos=26 距末尾还有 3 条
        assertFalse(MomentsLogic.loadMoreDue(pos = 26, size = 30, 0L, now, 0))
        assertFalse(MomentsLogic.loadMoreDue(pos = 0, size = 30, 0L, now, 0))
    }

    @Test
    fun loadMoreDueRejectsJunkPositions() {
        assertFalse(MomentsLogic.loadMoreDue(pos = 0, size = 0, 0L, 100L, 0))
        assertFalse(MomentsLogic.loadMoreDue(pos = -1, size = 30, 0L, 100L, 0))
    }

    @Test
    fun loadMoreDueThrottlesAndCapsSession() {
        val now = 10_000L
        // 节流：1.5s 内的第二次不触发
        assertFalse(MomentsLogic.loadMoreDue(29, 30, now - 500, now, 0))
        assertTrue(MomentsLogic.loadMoreDue(29, 30, now - 1_600, now, 0))
        // 每轮上限：达到 30 次后哪怕贴底+过了节流也不再触发
        assertFalse(MomentsLogic.loadMoreDue(29, 30, now - 9_000, now, 30))
        assertTrue(MomentsLogic.loadMoreDue(29, 30, now - 9_000, now, 29))
    }

    @Test
    fun exportDueFirstRunImmediateThenSpaced() {
        val now = 1_000_000L
        // 从没导出过 → 立刻
        assertTrue(MomentsLogic.exportDue(0L, now))
        assertTrue(MomentsLogic.exportDue(-1L, now))
        // 10 分钟内不重复跑
        assertFalse(MomentsLogic.exportDue(now - 60_000L, now))
        // 到点就跑
        assertTrue(MomentsLogic.exportDue(now - MomentsLogic.EXPORT_MIN_INTERVAL_MS, now))
        assertTrue(MomentsLogic.exportDue(now - MomentsLogic.EXPORT_MIN_INTERVAL_MS - 1, now))
    }

    // ------------------------------------------------------------ 旧私有目录迁移
    //
    // 背景：默认值从 `Android/data/com.tencent.mm/files/WechatXposed/moments` 换成
    // `Documents/WXGroup/moments`（2026-10-26 M7 真机，前者用户根本打不开）。
    // ⚠️ 只改默认值**救不了老用户** —— 他们 kv 表里已持久化旧值，`ifBlank` 只兜空串。
    // 所以要有 isLegacyExportPath 判定 + 写回。

    @Test
    fun legacyExportPathDetected() {
        assertTrue("恰好等于旧默认值必须命中", MomentsLogic.isLegacyExportPath(Prefs.LEGACY_EXPORT_PATH, Prefs.LEGACY_EXPORT_PATH))
        // 用户手填了旧目录下面的子目录，一样在用户看不见的地方，必须一起迁
        assertTrue(
            MomentsLogic.isLegacyExportPath(Prefs.LEGACY_EXPORT_PATH + "/sub", Prefs.LEGACY_EXPORT_PATH)
        )
        // 末尾多个斜杠不该影响判定（用户手敲很容易带）
        assertTrue(MomentsLogic.isLegacyExportPath(Prefs.LEGACY_EXPORT_PATH + "/", Prefs.LEGACY_EXPORT_PATH))
    }

    @Test
    fun legacyExportPathNotTriggeredForUserChoice() {
        // 空串 = 没配，走 ifBlank 兜底，不该当迁移
        assertFalse(MomentsLogic.isLegacyExportPath("", Prefs.LEGACY_EXPORT_PATH))
        assertFalse(MomentsLogic.isLegacyExportPath(null, Prefs.LEGACY_EXPORT_PATH))
        assertFalse(MomentsLogic.isLegacyExportPath("   ", Prefs.LEGACY_EXPORT_PATH))

        // 新的公共目录：已经是目标值，再判成 legacy 就会反复写库
        assertFalse(MomentsLogic.isLegacyExportPath(Prefs.DEFAULT_EXPORT_PATH, Prefs.LEGACY_EXPORT_PATH))

        // 用户自己选的别处（SD 卡 / 别的目录）必须尊重
        assertFalse(MomentsLogic.isLegacyExportPath("/storage/emulated/0/MyMoments", Prefs.LEGACY_EXPORT_PATH))
        assertFalse(MomentsLogic.isLegacyExportPath("/storage/1234-5678/moments", Prefs.LEGACY_EXPORT_PATH))

        // ⚠️ 前缀判定不能宽到「任何 Android/data」——
        //    用户可能故意把导出指到**别的 app** 的 Android/data 下，那不是我们要管的
        assertFalse(
            MomentsLogic.isLegacyExportPath(
                "/storage/emulated/0/Android/data/com.other.app/files/moments",
                Prefs.LEGACY_EXPORT_PATH,
            )
        )
        // 仅「旧根的兄弟目录」不算：`.../WechatXposed/moments2` 以 `moments` 为前缀，
        // 但不是旧根的子路径。这条专门防 `startsWith` 少写斜杠。
        assertFalse(
            MomentsLogic.isLegacyExportPath(Prefs.LEGACY_EXPORT_PATH + "2", Prefs.LEGACY_EXPORT_PATH)
        )
    }

    @Test
    fun defaultExportPathIsPublicDir() {
        // 默认值必须落在公共 Documents 下 —— 用户能用系统文件管理器打开
        assertTrue(
            Prefs.DEFAULT_EXPORT_PATH.startsWith("/storage/emulated/0/Documents/")
        )
        // 且不能再指回私有 Android/data（否则 M7 的结论白测）
        assertFalse(Prefs.DEFAULT_EXPORT_PATH.contains("/Android/data/"))
        // 新旧默认值必须真的不同，否则迁移是空操作、单测会假绿
        assertFalse(Prefs.DEFAULT_EXPORT_PATH == Prefs.LEGACY_EXPORT_PATH)
    }

    // ------------------------------------------------------------ 图片原图留存（6.4）
    //
    // ⛔ 已删于 R20（A8 收敛）：原 md5sOf* / imageCandidates* / pickExisting* 共 8 条 @Test。
    //    它们测的符号已随旧 md5 路线一起物理删除。判死依据：R15 分桶 0.68%
    //    / R16 全盘 find 零结果 / R19 文件名是 20 位数字串不含 md5。
    //    正解见 docs/_r19_a4_probe.md，证据见 docs/_r20_a8_del.md。

    @Test
    fun avatarUrlsAreExcluded() {
        // 真机实证：urls[0] 常常是发动态人的头像
        assertTrue(MomentsLogic.isAvatarUrl("https://wx.qlogo.cn/finderhead/ver_1/tOZ7zNOBF9Za71ClJr0q4uGv9m0"))
        assertTrue(MomentsLogic.isAvatarUrl("https://wx.qlogo.cn/mmhead/abc/0"))
        assertTrue(MomentsLogic.isAvatarUrl("https://example.com/avatar/x.jpg"))
        // 原图 CDN 不能被误杀
        assertFalse(MomentsLogic.isAvatarUrl("http://wxapp.tc.qq.com/251/20302/stodownload?encfilekey=rgjNqbib"))
        assertFalse(MomentsLogic.isAvatarUrl("https://mp.weixin.qq.com/s/abc"))
    }

    @Test
    fun extOfHandlesWechatCacheNames() {
        assertEquals("png", MomentsLogic.extOf("/a/b/c.png"))
        assertEquals("webp", MomentsLogic.extOf("/a/b/c.WEBP"))
        // 微信缓存原图多数不带扩展名
        assertEquals("jpg", MomentsLogic.extOf("/a/b/0123456789abcdef0123456789abcdef"))
        // 只有点没有后缀 / 点在开头
        assertEquals("jpg", MomentsLogic.extOf("/a/b/c."))
        assertEquals("jpg", MomentsLogic.extOf("/a/b/.hidden"))
        // 非图片扩展名不能当真（否则会存成 .xxx 用户打不开）
        assertEquals("jpg", MomentsLogic.extOf("/a/b/c.tmp"))
        assertEquals("jpg", MomentsLogic.extOf("/a/b/c.json"))
        // 带 query 的 url 不是路径，重复点也要能处理
        assertEquals("jpg", MomentsLogic.extOf("http://x/a.jpg?q=1"))
    }

    /**
     * R26 回填短路判据：**0 字节残留不算「已拷好」**。
     *
     * 这条防的是一类静默失败：`.tmp` 半成品 / rename 失败的 0 字节文件在磁盘上
     * `exists()` 为真，如果只看 exists()，那张图会被永远当成已完成、再也不会重拷，
     * 而且没有任何报错。
     */
    @Test
    fun imgDoneRequiresNonEmptyFile() {
        // 不存在 ⇒ 当然要拷
        assertFalse(MomentsLogic.imgDone(false, 0L))
        // 存在但 0 字节 ⇒ 上次失败的残留，必须重拷（这条是唯一容易写错的地方）
        assertFalse(MomentsLogic.imgDone(true, 0L))
        // 存在且非空 ⇒ 已完成，跳过
        assertTrue(MomentsLogic.imgDone(true, 1L))
        assertTrue(MomentsLogic.imgDone(true, 292_214L))
        // 负数长度（异常文件系统）一律当没拷好
        assertFalse(MomentsLogic.imgDone(true, -1L))
        // exists=false 时长度再大也不算完成
        assertFalse(MomentsLogic.imgDone(false, 999L))
    }

    @Test
    fun imageFileNameIsStableAndSafe() {
        val n = MomentsLogic.imageFileName(-3412979636140764498L, 0, "png")
        assertEquals("img_-3412979636140764498_0.png", n)
        // 非法扩展名回退 jpg，不许出现路径分隔符
        val n2 = MomentsLogic.imageFileName(1L, 2, "a/b")
        assertEquals("img_1_2.jpg", n2)
        assertFalse(n2.contains('/'))
    }

    @Test
    fun imageRootCandidatesUseExternalMicroMsgLayout() {
        val ext = "/sdcard/Android/data/com.tencent.mm"
        assertTrue(MomentsLogic.imageRootCandidates(null, "bfa6fa81b1f5d01ab4d1bc31903c321f").isEmpty())
        assertTrue(MomentsLogic.imageRootCandidates("", "x").isEmpty())

        val roots = MomentsLogic.imageRootCandidates(ext, "bfa6fa81b1f5d01ab4d1bc31903c321f")
        // 2026-10-18 设备实测存在的目录形态
        assertTrue(roots.contains("$ext/MicroMsg/bfa6fa81b1f5d01ab4d1bc31903c321f/sns"))
        assertTrue(roots.contains("$ext/MicroMsg/bfa6fa81b1f5d01ab4d1bc31903c321f/sns/temp"))
        assertTrue(roots.contains("$ext/cache"))
        // 全部必须落在外部应用目录下（不许跑到 /data 或别的 app 目录）
        assertTrue(roots.all { it.startsWith("$ext/") })

        // 拿不到 hash 时仍要有兜底根，好让探针能明确报「目录不存在」而不是静默空转
        val noHash = MomentsLogic.imageRootCandidates(ext, null)
        assertTrue(noHash.isNotEmpty())
        assertTrue(noHash.none { it.contains("MicroMsg") })
    }

    // ---------------------------------------------------------------- url 路线

    // 下面 4 个样本全部来自 2026-10-18 真机 `op=moments sub=imgurl` 的实际输出
    private val IMG_URL =
        "http://shmmsns.qpic.cn/mmsns/86fxg72NHiaqpsxY1yElCrPz4a50ObkQyOL5IogIBSpzeLTvkP7rwJN5BufXSfCibu3YB1816s5IY/0"
    private val VID_URL =
        "http://wxapp.tc.qq.com/251/20302/stodownload?encfilekey=abc&token=xyz&svrnonce=1"
    private val ARTICLE_URL = "https://mp.weixin.qq.com/s?__biz=MzA5&mid=1&idx=1&sn=abc"
    private val ICON_URL = "http://dldir1.qq.com/weixin/internet_news_media_auth_icon_3x.png"
    private val AVATAR_URL = "https://wx.qlogo.cn/finderhead/ver_1/abcdef/0"

    @Test
    fun kindOfUrlRecognizesRealCdnHosts() {
        assertEquals(MomentsLogic.MediaKind.IMAGE, MomentsLogic.kindOfUrl(IMG_URL))
        assertEquals(MomentsLogic.MediaKind.VIDEO, MomentsLogic.kindOfUrl(VID_URL))
    }

    @Test
    fun kindOfUrlRejectsNoiseAndAvatar() {
        // 文章链接 / 资源图标 / 头像 —— 都不是动态原图
        assertEquals(MomentsLogic.MediaKind.UNKNOWN, MomentsLogic.kindOfUrl(ARTICLE_URL))
        assertEquals(MomentsLogic.MediaKind.UNKNOWN, MomentsLogic.kindOfUrl(ICON_URL))
        assertEquals(MomentsLogic.MediaKind.UNKNOWN, MomentsLogic.kindOfUrl(AVATAR_URL))
    }

    @Test
    fun kindOfUrlUnknownForUnrelatedHost() {
        assertEquals(MomentsLogic.MediaKind.UNKNOWN, MomentsLogic.kindOfUrl("https://example.com/a.jpg"))
        assertEquals(MomentsLogic.MediaKind.UNKNOWN, MomentsLogic.kindOfUrl(""))
    }

    @Test
    fun mediaUrlsKeepsOnlyRealMediaInOrder() {
        val urls = listOf(AVATAR_URL, IMG_URL, ARTICLE_URL, VID_URL, ICON_URL)
        assertEquals(listOf(IMG_URL, VID_URL), MomentsLogic.mediaUrls(urls))
    }

    @Test
    fun mediaUrlsDedupesAndDropsEmpty() {
        val urls = listOf(IMG_URL, IMG_URL, "", VID_URL)
        assertEquals(listOf(IMG_URL, VID_URL), MomentsLogic.mediaUrls(urls))
    }

    @Test
    fun mediaUrlsIncludeUnknownIsOptIn() {
        val urls = listOf("https://example.com/a.jpg", IMG_URL)
        // 默认保守：认不出的不下载（否则会把网页 HTML 存成图片）
        assertEquals(listOf(IMG_URL), MomentsLogic.mediaUrls(urls))
        assertEquals(
            listOf("https://example.com/a.jpg", IMG_URL),
            MomentsLogic.mediaUrls(urls, includeUnknown = true)
        )
    }

    @Test
    fun extFromContentTypeHandlesCharsetAndCase() {
        assertEquals("jpg", MomentsLogic.extFromContentType("image/jpeg"))
        assertEquals("jpg", MomentsLogic.extFromContentType("image/JPEG; charset=utf-8"))
        assertEquals("png", MomentsLogic.extFromContentType("image/png"))
        assertEquals("mp4", MomentsLogic.extFromContentType("video/mp4"))
        assertEquals("mov", MomentsLogic.extFromContentType("video/quicktime"))
    }

    @Test
    fun extFromContentTypeUnknownIsEmpty() {
        assertEquals("", MomentsLogic.extFromContentType(null))
        assertEquals("", MomentsLogic.extFromContentType(""))
        assertEquals("", MomentsLogic.extFromContentType("text/html"))
        assertEquals("", MomentsLogic.extFromContentType("application/octet-stream"))
    }

    @Test
    fun fileNameForPrefersRealContentType() {
        // 真机踩过：stodownload 那条实际返回 video/mp4，名字必须跟着真实类型走
        assertEquals(
            "img_123_0.jpg",
            MomentsLogic.fileNameFor(123L, 0, MomentsLogic.MediaKind.IMAGE, "image/jpeg")
        )
        assertEquals(
            "vid_123_1.mp4",
            MomentsLogic.fileNameFor(123L, 1, MomentsLogic.MediaKind.VIDEO, "video/mp4")
        )
        // 预判是图片、实际是视频 → 前缀也得改，不能叫 img_xxx.mp4
        assertEquals(
            "vid_123_0.mp4",
            MomentsLogic.fileNameFor(123L, 0, MomentsLogic.MediaKind.IMAGE, "video/mp4")
        )
    }

    @Test
    fun fileNameForFallsBackToKindWhenTypeUnknown() {
        assertEquals("img_9_0.jpg", MomentsLogic.fileNameFor(9L, 0, MomentsLogic.MediaKind.IMAGE, null))
        assertEquals("vid_9_2.mp4", MomentsLogic.fileNameFor(9L, 2, MomentsLogic.MediaKind.VIDEO, ""))
        assertEquals("img_9_1.jpg", MomentsLogic.fileNameFor(9L, 1, MomentsLogic.MediaKind.UNKNOWN, null))
    }

    @Test
    fun fileNameForIsSafeWithNegativeSnsId() {
        // 真机 snsId 是负数（如 -3412979636140764498），文件名不能因此出现怪字符
        val n = MomentsLogic.fileNameFor(-3412979636140764498L, 0, MomentsLogic.MediaKind.IMAGE, null)
        assertEquals("img_-3412979636140764498_0.jpg", n)
        assertTrue(n.none { it == '/' || it == '\\' || it == ':' })
    }

    // ---------------------------------------------------------------- R43 朋友圈原生视频

    // 形态来自 docs/_r43_video_probe.md 的完整样本（20202 主源带 dur，20250 是封面图 jpg）
    private val SNS_VIDEO_20202 =
        "http://szzjwxsns.video.qq.com/102/20202/snsvideodownload?encfilekey=abc&token=xyz&idx=1&bizid=1023&dotrans=9&dur=15"
    private val SNS_VIDEO_20250 =
        "http://szzjwxsns.video.qq.com/102/20250/snsvideodownload?encfilekey=abc&token=xyz&idx=1&bizid=1023&dotrans=0&ui=1&ut=1"

    @Test
    fun isSnsVideoOnlyType15() {
        assertTrue(MomentsLogic.isSnsVideo(15))
        assertFalse(MomentsLogic.isSnsVideo(0))
        assertFalse(MomentsLogic.isSnsVideo(28)) // 视频号分享不是朋友圈视频
        assertFalse(MomentsLogic.isSnsVideo(1))
    }

    @Test
    fun kindOfUrlRecognizesSnsVideoDownload() {
        // ⛔ R43 订正：真朋友圈视频域名 snsvideodownload（不含 stodownload 子串），必须归 VIDEO
        assertEquals(MomentsLogic.MediaKind.VIDEO, MomentsLogic.kindOfUrl(SNS_VIDEO_20202))
    }

    @Test
    fun videoUrlCandidatesKeepsOnlyMain20202() {
        val urls = listOf(SNS_VIDEO_20250, SNS_VIDEO_20202, IMG_URL, "https://example.com/a.mp4")
        val got = MomentsLogic.videoUrlCandidates(urls)
        // 只留 /20202/ 主源；20250 是封面 jpg（不是视频），必须被丢弃
        assertEquals(listOf(SNS_VIDEO_20202), got)
    }

    @Test
    fun videoUrlCandidatesEmptyWhenNoSnsVideoDownload() {
        assertEquals(emptyList<String>(), MomentsLogic.videoUrlCandidates(listOf(IMG_URL, ARTICLE_URL)))
        assertEquals(emptyList<String>(), MomentsLogic.videoUrlCandidates(emptyList()))
    }

    @Test
    fun videoUrlCandidatesEmptyWhenOnlyCover() {
        // 20250 是封面图，实测 ct=image/jpg、32KB（见 _r43_video_probe.md §4.2）——只有它时返回空，不退回
        assertEquals(emptyList<String>(), MomentsLogic.videoUrlCandidates(listOf(SNS_VIDEO_20250)))
    }

    @Test
    fun snsVideoUrlsExtractsFromBlob() {
        val blob = "pre$SNS_VIDEO_20250 post $SNS_VIDEO_20202 tail".toByteArray()
        val got = MomentsLogic.snsVideoUrls(blob)
        // 只抽出 20202 主源（20250 封面被丢弃）
        assertEquals(listOf(SNS_VIDEO_20202), got)
    }

    // ------------------------------------------------ 朋友圈视频解密 key（R45）

    /**
     * 构造一份 protobuf 片段，只含本例所需字段，字节级直接写（不依赖真实 950 字节样本）。
     *
     * 结构：`content --8--> SnsObject --5(repeated)--> MediaObject --25--> key`
     */
    private fun hexOf(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /**
     * 用例 1：正常加密视频，`f25 = 1370298124`。
     *
     * 这个 key 是真机 snsId=-3397026857690197446 的实际值，
     * 已被 [SnsVideoDecProbe] 的 `try` 子命令验证能把密文 100% 还原成明文
     * （`hit256=256 firstDiff=-1 allSame=true`）。
     */
    private val ENC_CONTENT_HEX =
        "42462a440a14313530343937313732313637343238303630373810062223687474703a2f2f78" +
            "2f32303230322f736e73766964656f646f776e6c6f61643f613d31c8018caeb48d05"

    /** 用例 2：`f25` **显式存在且值为 0** —— 服务端声明「这条没加密」（全库 8.76%） */
    private val PLAIN_CONTENT_HEX = "420c2a0a0a033131311006c80100"

    /** 用例 3：两个 media，第一个**没有** f25，第二个 `f25 = 777` */
    private val TWO_MEDIA_HEX = "42162a070a0331313110062a0b0a033232321006c8018906"

    /**
     * 用例 3b：两个 media，第一个 `f25` **显式为 0**，第二个 `f25 = 777`。
     *
     * ⛔ 这条是变异验证补出来的：原用例（第一个**没有** f25）在「去掉 `k>0` 过滤」的变异下
     * **仍然全绿**，因为 `protoVarint` 对缺失字段返回 `0L`、`if (k > 0L)` 恰好跳过了。
     * 只有「第一个 media 有 f25 且为 0」才能区分「取第一个值」与「取第一个正值」。
     * 真实库里虽然没出现这种组合（68637 条多 media 全是全 0 或全同值），
     * 但这是遍历逻辑**唯一能被证伪**的入口，必须有用例守着。
     */
    private val FIRST_ZERO_MEDIA_HEX = "42152a080a03313131c801002a090a03323232c8018906"

    @Test
    fun snsVideoEncKeyReturnsKeyWhenEncrypted() {
        assertEquals(1370298124L, MomentsLogic.snsVideoEncKey(hexOf(ENC_CONTENT_HEX)))
    }

    /**
     * ⛔ 这条最重要：`f25 == 0` 必须返回 `0` 而**不是**当成解析失败抛/忽略。
     *
     * 真机已实证（`docs/conclusions/moments_cdn.md` ⑫.9-I-7）：
     * `f25 == 0` 的样本下载回来 `X-encflag: 0`、文件头就是 `ftyp` 明文。
     * 对它做 XOR 会把好文件毁掉。
     */
    @Test
    fun snsVideoEncKeyReturnsZeroWhenExplicitlyPlain() {
        assertEquals(0L, MomentsLogic.snsVideoEncKey(hexOf(PLAIN_CONTENT_HEX)))
    }

    /** 多 media 时取第一个 `> 0` 的 key（第一个没有 f25 不能直接返回 0） */
    @Test
    fun snsVideoEncKeyScansAllMediaObjects() {
        assertEquals(777L, MomentsLogic.snsVideoEncKey(hexOf(TWO_MEDIA_HEX)))
    }

    /**
     * 多 media 且**第一个 media 的 f25 显式为 0** 时，仍要取到第二个的 `777`。
     *
     * ⛔ 这条专门守住「取第一个 **正值**」而不是「取第一个**值**」——
     * 去掉 `if (k > 0L)` 过滤后本用例必须变红（变异验证已确认它能抓到）。
     */
    @Test
    fun snsVideoEncKeySkipsZeroKeyAndTakesNextPositive() {
        assertEquals(777L, MomentsLogic.snsVideoEncKey(hexOf(FIRST_ZERO_MEDIA_HEX)))
    }

    @Test
    fun snsVideoEncKeyReturnsZeroOnBadInput() {
        assertEquals(0L, MomentsLogic.snsVideoEncKey(null))
        assertEquals(0L, MomentsLogic.snsVideoEncKey(ByteArray(0)))
        // 结构断裂（字段号 0 非法）
        assertEquals(0L, MomentsLogic.snsVideoEncKey(hexOf("00")))
        // 有 f8 但没有 f5 媒体列表
        assertEquals(0L, MomentsLogic.snsVideoEncKey(hexOf("42030a0178")))
        // 顶层只有 f6（旧 R15 形态）—— 纯 `8→5→25` 路径下取不到，返回 0（不再回退）
        assertEquals(0L, MomentsLogic.snsVideoEncKey(hexOf("320b42090a03333333c801e707")))
    }

    /**
     * 关键回归：**图片/文字动态不能拿到 key**。
     *
     * 全库实测 `f25 > 0` 的 22377 条**全部**落在 `type=15`（视频），
     * type=1（图文）/2（纯文字）/3（链接）一条 key 都没有。
     * 这条用例保证「给图文动态套用 key 提取」不会误命中。
     */
    @Test
    fun snsVideoEncKeyZeroForImageMomentShape() {
        // f8 里只有 f1(mediaId) + f2(type=1 图文)，没有 f25
        val imageContent = hexOf("420c2a0a0a033939391001")
        assertEquals(0L, MomentsLogic.snsVideoEncKey(imageContent))
    }

    // ================================================================== 账户目录锚定 / 历史合并
    //
    // 背景（用户实测）：目录名是 `昵称(wxid)`，好友改昵称后下一次导出会新建一个目录，
    // 旧目录原地留着 ⇒ 同一个好友出现两个文件夹。判据见 MomentsLogic 里本节的注释。

    @get:Rule
    val tmp = TemporaryFolder()

    private fun dayDirOf(root: File, user: String, day: String): File =
        File(File(root, user), day).apply { assertTrue("mkdirs $path", exists() || mkdirs()) }

    private fun put(root: File, user: String, day: String, name: String, body: String = "x"): File =
        File(dayDirOf(root, user, day), name).apply { writeText(body, Charsets.UTF_8) }

    /** root 下所有一级子目录名 */
    private fun dirNames(root: File): Set<String> =
        root.listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.toSet()

    /**
     * ① 改名后复用旧目录：**不按新昵称新建，也不给旧目录改名**。
     *
     * 这是用户反馈的那个 bug 的最小复现：旧实现每次 userDir 都会得到 `李四(wxid_a)`。
     */
    @Test
    fun accountDirKeepsOldNameWhenNickChanged() {
        val root = tmp.newFolder("moments")
        put(root, "张三(wxid_a)", "2026-06-10-0516", "1.txt", "old")
        MomentsLogic.clearAccountDirCache()

        val got = MomentsLogic.accountDir(root, "李四", "wxid_a")

        assertEquals("张三(wxid_a)", got.name)
        assertTrue(got.isDirectory)
        assertFalse("不能按新昵称另建目录", File(root, "李四(wxid_a)").exists())
        assertEquals(setOf("张三(wxid_a)"), dirNames(root))
        assertTrue(File(got, "2026-06-10-0516/1.txt").isFile)
    }

    /**
     * ② 两个重复目录被合并：文件全在主目录，源目录搬空后消失。
     *
     * 选主在这里**必须**落在 `李四(wxid_a)`（== 当前 want）。为了证明不是「碰巧最近修改」，
     * 故意把 `张三(wxid_a)` 的 mtime 设得更新 —— 只有「want 优先」才可能选李四。
     */
    @Test
    fun accountDirMergesDuplicateDirs() {
        val root = tmp.newFolder("moments")
        put(root, "张三(wxid_a)", "2026-06-10-0516", "1.txt", "old")
        put(root, "李四(wxid_a)", "2026-06-10-0516", "2.txt", "new")
        put(root, "张三(wxid_a)", "2026-06-11-0700", "3.txt", "old2")
        val older = File(root, "张三(wxid_a)")
        assertTrue("设置 mtime 失败，用例前提不成立", older.setLastModified(2_000_000_000_000L))

        MomentsLogic.clearAccountDirCache()
        val got = MomentsLogic.accountDir(root, "李四", "wxid_a")

        assertEquals("李四(wxid_a)", got.name)
        // 同名日期目录里的文件要并到一起，不同日期的目录整体搬过去
        assertTrue(File(got, "2026-06-10-0516/1.txt").isFile)
        assertTrue(File(got, "2026-06-10-0516/2.txt").isFile)
        assertTrue(File(got, "2026-06-11-0700/3.txt").isFile)
        assertEquals("old", File(got, "2026-06-10-0516/1.txt").readText())
        assertEquals("old2", File(got, "2026-06-11-0700/3.txt").readText())
        // 搬空的源目录必须删掉，否则用户还是看到两个文件夹
        assertFalse(File(root, "张三(wxid_a)").exists())
        assertEquals(setOf("李四(wxid_a)"), dirNames(root))
    }

    /**
     * ③ 同名文件冲突：**保留目标、绝不覆盖**，源文件也不许删（跳过 ≠ 丢弃）。
     *
     * 覆盖在真机上就是「用户原来那张图/那段文字凭空变样」，比多一个目录严重得多。
     */
    @Test
    fun accountDirNeverOverwritesOnConflict() {
        val root = tmp.newFolder("moments")
        put(root, "李四(wxid_a)", "2026-06-10-0516", "1.txt", "KEEPER")
        put(root, "张三(wxid_a)", "2026-06-10-0516", "1.txt", "SOURCE")
        MomentsLogic.clearAccountDirCache()

        val got = MomentsLogic.accountDir(root, "李四", "wxid_a")

        assertEquals("KEEPER", File(got, "2026-06-10-0516/1.txt").readText())
        assertEquals("SOURCE", File(root, "张三(wxid_a)/2026-06-10-0516/1.txt").readText())
        assertTrue("还有跳过项时不能删源目录", File(root, "张三(wxid_a)").isDirectory)
    }

    /** ④ 早期版本的纯 wxid 目录也要认（不能因为没括号就当陌生人另建一个） */
    @Test
    fun accountDirRecognizesBareWxidDir() {
        val root = tmp.newFolder("moments")
        put(root, "wxid_a", "2026-06-10-0516", "1.txt")
        MomentsLogic.clearAccountDirCache()

        val got = MomentsLogic.accountDir(root, "张三", "wxid_a")

        assertEquals("wxid_a", got.name)
        assertFalse(File(root, "张三(wxid_a)").exists())
    }

    /** ⑤ wxid 为空 / UNKNOWN_USER：不认领、不归并，直接按昵称落目录（未知用户不能混在一起） */
    @Test
    fun accountDirWithBlankWxidDoesNotMerge() {
        val root = tmp.newFolder("moments")
        put(root, "张三(wxid_a)", "2026-06-10-0516", "1.txt")
        put(root, "someone", "2026-06-10-0516", "2.txt")
        MomentsLogic.clearAccountDirCache()

        val got = MomentsLogic.accountDir(root, "张三", null)

        assertEquals("张三", got.name)
        assertTrue(File(root, "张三").isDirectory)
        // 已有目录一个都不能被动到
        assertTrue(File(root, "张三(wxid_a)/2026-06-10-0516/1.txt").isFile)
        assertTrue(File(root, "someone/2026-06-10-0516/2.txt").isFile)

        val unknown = MomentsLogic.accountDir(root, null, MomentsLogic.UNKNOWN_USER)
        assertEquals(MomentsLogic.UNKNOWN_USER, unknown.name)
    }

    /**
     * ⑥ 昵称含括号：`张(三)(wxid_a)` 要能认出；`老王(wxid_a2)` 是**别人**的目录，不能误认。
     *
     * 后半条是变异守门员：匹配写成 `contains(wxid)` 时，`老王(wxid_a2)` 会被认成 wxid_a，
     * 文件被搬走、目录被删 —— 本用例必须变红。
     */
    @Test
    fun accountDirHandlesNickContainingParens() {
        val root = tmp.newFolder("moments")
        put(root, "张(三)(wxid_a)", "2026-06-10-0516", "1.txt", "mine")
        put(root, "老王(wxid_a2)", "2026-06-10-0516", "2.txt", "others")
        put(root, "赵(三)", "2026-06-10-0516", "3.txt", "third")
        MomentsLogic.clearAccountDirCache()

        val got = MomentsLogic.accountDir(root, "张(三)", "wxid_a")

        assertEquals("张(三)(wxid_a)", got.name)
        assertEquals("mine", File(got, "2026-06-10-0516/1.txt").readText())
        // 别人的目录必须原封不动（名字里只是「包含」wxid_a）
        assertEquals("others", File(root, "老王(wxid_a2)/2026-06-10-0516/2.txt").readText())
        assertTrue(File(root, "赵(三)/2026-06-10-0516/3.txt").isFile)
        assertEquals(setOf("张(三)(wxid_a)", "老王(wxid_a2)", "赵(三)"), dirNames(root))
    }

    /**
     * ⑦ 幂等：第二次调用 `moved=0`，冲突文件仍在原位；命中缓存时连扫描都不做。
     *
     * 这里必须清一次缓存再调，才能测到「真实扫描也不会重复搬」而不是「缓存直接短路了」。
     */
    @Test
    fun accountDirSecondCallMovesNothing() {
        val root = tmp.newFolder("moments")
        put(root, "张三(wxid_a)", "2026-06-10-0516", "1.txt", "SOURCE")   // 冲突
        put(root, "张三(wxid_a)", "2026-06-10-0516", "9.txt", "MOVE")     // 可搬
        put(root, "李四(wxid_a)", "2026-06-10-0516", "1.txt", "KEEPER")
        val logs = ArrayList<String>()
        MomentsLogic.logSink = { _, msg -> logs.add(msg) }
        try {
            MomentsLogic.clearAccountDirCache()
            val first = MomentsLogic.accountDir(root, "李四", "wxid_a")
            val line1 = logs.firstOrNull { it.startsWith("DIRMERGE") }.orEmpty()
            assertEquals(
                "DIRMERGE wxid=wxid_a keeper=李四(wxid_a) moved=1 skipped=1 dropped=0 failed=0", line1
            )
            assertTrue(File(first, "2026-06-10-0516/9.txt").isFile)

            // 缓存命中：不再扫目录、不再打合并日志
            logs.clear()
            MomentsLogic.accountDir(root, "李四", "wxid_a")
            assertTrue("命中缓存时不该重复扫描/合并，实际: $logs", logs.isEmpty())

            // 清缓存 = 走完整真实扫描：只应跳过冲突文件，不再搬任何东西
            logs.clear()
            MomentsLogic.clearAccountDirCache()
            val second = MomentsLogic.accountDir(root, "李四", "wxid_a")
            val line2 = logs.firstOrNull { it.startsWith("DIRMERGE") }.orEmpty()
            assertEquals(first.name, second.name)
            assertTrue("第二次不该再搬文件，实际: $line2", line2.contains("moved=0"))
            assertTrue("冲突文件应被跳过，实际: $line2", line2.contains("skipped=1"))
            assertEquals("SOURCE", File(root, "张三(wxid_a)/2026-06-10-0516/1.txt").readText())
        } finally {
            MomentsLogic.logSink = null
            MomentsLogic.clearAccountDirCache()
        }
    }

    /** 缓存键必须含 root + wxid：同一 root 下不同好友、不同 root 下同一 wxid 都不能串 */
    @Test
    fun accountDirCacheIsPerRootAndPerWxid() {
        val r1 = tmp.newFolder("m1")
        val r2 = tmp.newFolder("m2")
        put(r1, "张三(wxid_a)", "2026-06-10-0516", "1.txt")
        put(r1, "李四(wxid_b)", "2026-06-10-0516", "2.txt")
        put(r2, "老张(wxid_a)", "2026-06-10-0516", "3.txt")
        MomentsLogic.clearAccountDirCache()
        try {
            assertEquals("张三(wxid_a)", MomentsLogic.accountDir(r1, "张三", "wxid_a").name)
            // 同一 root 换好友：串了就会返回 张三(wxid_a)
            assertEquals("李四(wxid_b)", MomentsLogic.accountDir(r1, "李四", "wxid_b").name)
            // 换 root：串了就会返回 张三(wxid_a) 而不是本 root 自己的目录
            assertEquals("老张(wxid_a)", MomentsLogic.accountDir(r2, "张三", "wxid_a").name)
            // 顺带守住「已存在就锚定」：老张这个名字不会被改成 张三(wxid_a)
            assertEquals(setOf("老张(wxid_a)"), dirNames(r2))
        } finally {
            MomentsLogic.clearAccountDirCache()
        }
    }

    // ================================================================== 导出正文（纯链接不写进 txt）

    @Test
    fun looksLikeUrlOnlySemantics() {
        assertTrue(MomentsLogic.looksLikeUrlOnly("http://shmmsns.qpic.cn/mmsns/abc/0"))
        assertTrue(MomentsLogic.looksLikeUrlOnly("ftp://example.com/a"))
        // 有空格 = 人写的文字（哪怕带链接）
        assertFalse(MomentsLogic.looksLikeUrlOnly("看这个 http://a.b/c"))
        // 多行 = 有正文结构
        assertFalse(MomentsLogic.looksLikeUrlOnly("第一行\nhttp://a.b/c"))
        assertFalse(MomentsLogic.looksLikeUrlOnly("普通正文"))
        assertFalse(MomentsLogic.looksLikeUrlOnly(""))
    }

    /**
     * ⑧ 纯图片动态：库里的「正文」就是一条 CDN 链接 ⇒ 正文段写 `(无文字)`。
     *
     * ⑨ 而且整篇 txt 不再出现任何 URL（媒体段已取消），见 [renderTextWritesNoMediaUrlSection]。
     */
    @Test
    fun renderTextReplacesUrlOnlyBodyWhenMediaExists() {
        val url = "http://shmmsns.qpic.cn/mmsns/abc/0"
        val content = (byteArrayOf(0x00) + url.toByteArray(Charsets.UTF_8) + byteArrayOf(0x00))
        val item = MomentsLogic.Item(
            snsId = 1L, wxid = "wxid_a", nick = "张三", createTime = 0L,
            type = 1, sourceType = 0, localFlag = 0, content = content,
        )
        val t = MomentsLogic.renderText(item, SH)
        val body = t.substringAfter("---- 正文 ----\n").substringBefore('\n')
        assertEquals(MomentsLogic.NO_BODY_TEXT, body)
        assertFalse("媒体段已取消，txt 里不该再有它", t.contains("---- 媒体 ----"))
        assertFalse("整篇不该出现 CDN 链接", t.contains("qpic.cn"))
        assertEquals(MomentsLogic.NO_BODY_TEXT, MomentsLogic.bodyForExport(content))
    }

    /**
     * ⑨ 媒体段整体取消（用户原话「其他链接也取消」）。
     *
     * 真机反例：有文字 + 有图片的动态，`---- 媒体 ----` 段会把 CDN 链接整串写进文本文件，
     * 用户要的是「能读的文字」，不是下载清单。
     */
    @Test
    fun renderTextWritesNoMediaUrlSection() {
        val url = "http://shmmsns.qpic.cn/mmsns/abc/0"
        val blob = "今天天气真好".toByteArray(Charsets.UTF_8) +
            byteArrayOf(0x01) + url.toByteArray(Charsets.UTF_8)
        val item = MomentsLogic.Item(
            snsId = 3L, wxid = "wxid_a", nick = "张三", createTime = 0L,
            type = 1, sourceType = 0, localFlag = 0, content = blob,
        )
        val t = MomentsLogic.renderText(item, SH)
        assertTrue("正文要留着", t.contains("今天天气真好"))
        assertFalse("不该再写媒体段", t.contains("---- 媒体 ----"))
        assertFalse("整篇不许出现媒体 URL", t.contains("qpic.cn"))
    }

    /** ⑧b 文字正文不受影响：真正的文字、文字夹链接都不能被吃掉 */
    @Test
    fun renderTextKeepsRealText() {
        val item = MomentsLogic.Item(
            snsId = 2L, wxid = "wxid_a", nick = "张三", createTime = 0L,
            type = 1, sourceType = 0, localFlag = 0,
            content = "\u0000今天天气不错\u0001".toByteArray(Charsets.UTF_8),
        )
        val t = MomentsLogic.renderText(item, SH)
        assertTrue(t.contains("今天天气不错"))
        assertFalse(t.contains(MomentsLogic.NO_BODY_TEXT))

        // 文字里夹链接：有空格 ⇒ 不是纯链接，原样保留
        val mixed = "\u0000看这个 http://a.b/c 很好\u0001".toByteArray(Charsets.UTF_8)
        assertEquals("看这个 http://a.b/c 很好", MomentsLogic.bodyForExport(mixed))
    }

    /**
     * ⑧c 没有媒体的纯链接**不能**被换成 `(无文字)`（否则用户存的链接就没了）。
     *
     * `ftp://` 是一个「像链接但 extractUrls 抽不到」的稳定样本（extractUrls 只认 http(s)）。
     */
    @Test
    fun bodyForExportKeepsLinkWithoutMedia() {
        val ftp = "ftp://example.com/a".toByteArray(Charsets.UTF_8)
        assertEquals("ftp://example.com/a", MomentsLogic.bodyForExport(ftp))
        // 空内容仍然是空串（renderText 走「正文未能解析」分支）
        assertEquals("", MomentsLogic.bodyForExport(null))
        assertEquals("", MomentsLogic.bodyForExport(byteArrayOf(0x00)))
    }

    /**
     * ⑧d 判据必须是「微信 CDN 域名」，不能是「这条有媒体」。
     *
     * 反例来自真机数据：纯图动态的正文段就是一条 `shmmsns.qpic.cn` 链接，
     * 而它同时也会被 `extractUrls` 抽到 ⇒「有媒体」这个条件恒真，判据失效。
     */
    @Test
    fun bodyForExportUsesWechatCdnHostNotMediaPresence() {
        fun blob(s: String) = ("\u0000" + s + "\u0001").toByteArray(Charsets.UTF_8)

        assertEquals(
            MomentsLogic.NO_BODY_TEXT,
            MomentsLogic.bodyForExport(blob("http://shmmsns.qpic.cn/mmsns/abc/0")),
        )
        assertEquals(
            MomentsLogic.NO_BODY_TEXT,
            MomentsLogic.bodyForExport(blob("http://wxapp.tc.qq.com/251/20302/stodownload?enc=x")),
        )
        // 公众号文章不是媒体 CDN：用户存的链接必须留着，别顺手吃掉
        assertEquals(
            "https://mp.weixin.qq.com/s/abcdef",
            MomentsLogic.bodyForExport(blob("https://mp.weixin.qq.com/s/abcdef")),
        )
    }

    /**
     * ⑧e 整串匹配，不能「含 :// 且无空格」就算。
     *
     * `看http://shmmsns.qpic.cn/x` 一个空格都没有，但只要前面还有一个字，
     * 那就不是「整段只是链接」—— 整段替换会把用户写的「看」吃掉。
     */
    @Test
    fun bodyForExportKeepsTextGluedToLink() {
        fun blob(s: String) = ("\u0000" + s + "\u0001").toByteArray(Charsets.UTF_8)

        // 文字粘着链接：R100 起是「留文字、剥链接」。
        // ⛔ 仍然不许整段换成 (无文字) —— 那是把「看」一起吃掉（R99 复核 P1 的原意），
        //   两个要求的交集是「链接不要、文字要」。
        assertEquals("看", MomentsLogic.bodyForExport(blob("看http://shmmsns.qpic.cn/x")))
        // host 必须精确后缀命中：notqpic.cn 不是 qpic.cn ⇒ 不是媒体地址，原样保留
        assertEquals("http://notqpic.cn/x", MomentsLogic.bodyForExport(blob("http://notqpic.cn/x")))
    }

    /**
     * ⑨ `create = false`（图片/视频回填、探针）**只定位、不落盘**。
     *
     * 这几个调用点原来是纯字符串拼接；若也 mkdirs，会给从没导出过的好友造一堆空文件夹，
     * 根目录被空壳灌满（R99 复核 P0-1，反馈用户恰恰开着图/视频导出，必现）。
     */
    @Test
    fun accountDirWithoutCreateDoesNotTouchDisk() {
        val root = tmp.newFolder("nocreate")
        MomentsLogic.clearAccountDirCache()

        val d = MomentsLogic.accountDir(root, "张三", "wxid_new", create = false)

        assertEquals("张三(wxid_new)", d.name)
        assertFalse("create=false 不能建目录", d.exists())
        assertTrue("根目录下不该多出任何东西", root.listFiles().orEmpty().isEmpty())
    }

    /** ⑩ `create = false` 也要照常归并**已存在**的分裂目录（合并只动已有目录） */
    @Test
    fun accountDirWithoutCreateStillMergesExisting() {
        val root = tmp.newFolder("nocreate2")
        put(root, "李四(wxid_a)", "2026-06-10-0516", "1.txt", "KEEPER")
        put(root, "张三(wxid_a)", "2026-06-10-0517", "2.txt", "SOURCE")
        MomentsLogic.clearAccountDirCache()

        val got = MomentsLogic.accountDir(root, "李四", "wxid_a", create = false)

        assertEquals("李四(wxid_a)", got.name)
        assertEquals("搬过来的文件要在", "SOURCE", File(got, "2026-06-10-0517/2.txt").readText())
        assertFalse("源目录搬空后要收掉", File(root, "张三(wxid_a)").exists())
    }

    /**
     * ⑫ 有备注 ⇒ 目录名要改成「备注(wxid)」；没有备注 ⇒ 昵称怎么变都不改名。
     *
     * 真机样本：`nickname=11🐰 / conRemark=菟纸姐姐`，磁盘上是 `11🐰(wxid…)` 和
     * `菟纸小姐姐🐰(wxid…)` —— 只合并不改名，用户会看到一个自己认不出的文件夹。
     */
    @Test
    fun accountDirRenamesToRemarkButNotToNickname() {
        val root = tmp.newFolder("remark")
        put(root, "11🐰(wxid_a)", "2026-11-24-1814", "1.txt", "NEW")
        put(root, "菟纸小姐姐🐰(wxid_a)", "2026-11-15-2317", "2.txt", "OLD")
        MomentsLogic.clearAccountDirCache()

        val got = MomentsLogic.accountDir(root, "11🐰", "wxid_a", remark = "菟纸姐姐")

        assertEquals("有备注时目录名必须等于 备注(wxid)", "菟纸姐姐(wxid_a)", got.name)
        assertTrue(File(got, "2026-11-24-1814/1.txt").isFile)
        assertTrue("另一份历史内容也要在", File(got, "2026-11-15-2317/2.txt").isFile)
        assertFalse("旧名目录不能留着", File(root, "11🐰(wxid_a)").exists())
        assertFalse(File(root, "菟纸小姐姐🐰(wxid_a)").exists())

        // 没有备注（remark=null）⇒ 昵称变了也不改名
        val root2 = tmp.newFolder("remark2")
        put(root2, "旧昵称(wxid_b)", "2026-11-24-1814", "1.txt")
        MomentsLogic.clearAccountDirCache()
        val got2 = MomentsLogic.accountDir(root2, "新昵称", "wxid_b")
        assertEquals("没备注时目录名不跟着昵称变", "旧昵称(wxid_b)", got2.name)
        assertFalse(File(root2, "新昵称(wxid_b)").exists())

        // 备注是空白串/纯非法字符（safeName 清成空）⇒ 等同没备注，也不能改名
        val root3 = tmp.newFolder("remark3")
        put(root3, "旧昵称(wxid_c)", "2026-11-24-1814", "1.txt")
        MomentsLogic.clearAccountDirCache()
        val got3 = MomentsLogic.accountDir(root3, "新昵称", "wxid_c", remark = "   ")
        assertEquals("空白备注不算备注", "旧昵称(wxid_c)", got3.name)
    }

    /**
     * ⑪ 选主的兜底分支：两个目录名都对不上「当前应有的名字」时，取最近修改的那个。
     *
     * 这条以前没有用例（复核 P2），而它决定「往哪个目录写」，选错了以后每次都要白搬一遍。
     */
    @Test
    fun accountDirPicksMostRecentlyModifiedWhenNoNameMatches() {
        val root = tmp.newFolder("keeper")
        put(root, "旧名A(wxid_a)", "2026-06-10-0516", "1.txt", "A")
        put(root, "旧名B(wxid_a)", "2026-06-10-0517", "2.txt", "B")
        val now = System.currentTimeMillis()
        // ⚠️ 较新的那个必须是**名字靠后**的：若较新的正好也是名字最小的，
        // 「按名字升序」这种错实现也能绿，这条用例就白写了（R99 复验 P2 指出）。
        assertTrue(File(root, "旧名B(wxid_a)").setLastModified(now))
        assertTrue(File(root, "旧名A(wxid_a)").setLastModified(now - 600_000))
        MomentsLogic.clearAccountDirCache()

        val got = MomentsLogic.accountDir(root, "新名", "wxid_a")

        assertEquals("最近修改的目录当选（不是名字最小的那个）", "旧名B(wxid_a)", got.name)
        assertEquals("另一份内容要并进来", "A", File(got, "2026-06-10-0516/1.txt").readText())
    }

    /** ⑩ 历史 txt 清洗：旧版本写的 `---- 媒体 ----` 段要砍掉，正文一个字不动 */
    @Test
    fun stripLinksDropsLegacyMediaSection() {
        val raw = "snsId=1\n作者=张三(wxid_a)\n时间=2026-11-28 10:00\n" +
            "类型=1 来源=0 localFlag=0\n---- 正文 ----\n今天天气真好\n" +
            "---- 媒体 ----\nhttp://shmmsns.qpic.cn/mmsns/abc/0\n"
        val slim = MomentsLogic.stripLinksInExportedText(raw)
        assertTrue("正文要留着", slim.contains("今天天气真好"))
        assertFalse("媒体段要砍掉", slim.contains("---- 媒体 ----"))
        assertFalse("不许留任何链接", slim.contains("qpic.cn"))
        // 幂等：洗完再洗必须一字不变，否则每轮导出都会白写一次磁盘
        assertEquals(slim, MomentsLogic.stripLinksInExportedText(slim))
    }

    /** ⑩b 旧 txt 的正文段本身就是一条 CDN 链接 ⇒ 换成占位，和现在新写出的格式一致 */
    @Test
    fun stripLinksReplacesUrlOnlyLegacyBody() {
        val url = "http://shmmsns.qpic.cn/mmsns/abc/0"
        val raw = "snsId=2\n---- 正文 ----\n$url\n---- 媒体 ----\n$url\n"
        assertEquals(
            "snsId=2\n---- 正文 ----\n" + MomentsLogic.NO_BODY_TEXT + "\n",
            MomentsLogic.stripLinksInExportedText(raw),
        )
    }

    /** ⑩c 不是模块写的文件（首行不是 `snsId=`）一个字都不许改 —— 手工文件不归我们管 */
    @Test
    fun stripLinksLeavesPlainTextUntouched() {
        val raw = "随手记：https://mp.weixin.qq.com/s/abc\n"
        assertEquals(raw, MomentsLogic.stripLinksInExportedText(raw))
        // 关键样本：有正文标记、正文也确实是纯 CDN 链接，但**没有 snsId 头** ⇒ 仍然不许动。
        // （只写「正文里提到这四个字」那种样本挡不住去掉首行护栏的变异，属等价变异。）
        val stray = "笔记\n---- 正文 ----\nhttp://shmmsns.qpic.cn/mmsns/abc/0\n"
        assertEquals(stray, MomentsLogic.stripLinksInExportedText(stray))
    }

    /** ⑩d 正文是**外链**（公众号文章）时不许当媒体链接吃掉（复核 P2：只测 qpic 挡不住误吃） */
    @Test
    fun stripLinksKeepsForeignLinkBody() {
        val raw = "snsId=5\n---- 正文 ----\nhttps://mp.weixin.qq.com/s/abc\n" +
            "---- 媒体 ----\nhttp://shmmsns.qpic.cn/mmsns/abc/0\n"
        val slim = MomentsLogic.stripLinksInExportedText(raw)
        assertTrue("公众号链接是用户内容，必须留着", slim.contains("https://mp.weixin.qq.com/s/abc"))
        assertFalse("媒体段照样砍", slim.contains("---- 媒体 ----"))
    }

    /** ⑩e 段标记必须**行首**才算：正文里写到这串字不能被当成段头把内容切掉（复核 P1） */
    @Test
    fun stripLinksIgnoresMarkerInsideBodyLine() {
        val raw = "snsId=6\n---- 正文 ----\n正文里提到 ---- 媒体 ---- 这四个字\n"
        assertEquals(raw, MomentsLogic.stripLinksInExportedText(raw))
    }

    /**
     * ⑪ 真机主形态：正文里**粘着** CDN 链接（无空格无分隔）。
     *
     * 样本逐字来自真机 `-3387741741165899098.txt`：
     * `拍摄于加州内华达山脉🏔️"lhttp://shmmsns.qpic.cn/mmsns/4bmz…/0(`
     * —— 既有两套判据都放行（不是纯链接、也不是「文字夹链接」的松散形态），所以用户看到
     * 「一句话后面拖一长串链接」。这里钉住：文字留下、URL 与 `"l` / `(` 这些结构残留一起清掉。
     */
    @Test
    fun bodyForExportStripsInlineCdnLinkFromRealSample() {
        val text = "拍摄于加州内华达山脉\uD83C\uDFD4\uFE0F"
        val blob = (text + "\"lhttp://shmmsns.qpic.cn/mmsns/abc/0(").toByteArray(Charsets.UTF_8)
        assertEquals(text, MomentsLogic.bodyForExport(blob))
        assertEquals(text, MomentsLogic.stripInlineMediaUrl(text + "\"lhttp://shmmsns.qpic.cn/mmsns/abc/0("))
    }

    /** ⑪b 外链不许被剥：用户存的公众号文章链接是内容，不是媒体地址 */    @Test
    fun bodyForExportKeepsInlineForeignLink() {
        val s = "看这个https://mp.weixin.qq.com/s/abc"
        assertEquals(s, MomentsLogic.stripInlineMediaUrl(s))
        assertEquals(s, MomentsLogic.bodyForExport(s.toByteArray(Charsets.UTF_8)))
    }

    /**
     * ⑪d 视频动态（type=15）的固定模板：`微信小视频"` + 微信帮助页链接。
     *
     * 真机 4 条样本全是这个形态（`落浔张桂凤` 下 4 个 txt），剥完只剩 `微信小视频`。
     */
    @Test
    fun bodyForExportStripsVideoTemplateLink() {
        val raw = "微信小视频\"`https://support.weixin.qq.com/cgi-bin/mmsupport-bin/" +
            "readtemplate?t=page/common_page__upgrade&v=1*"
        val blob = byteArrayOf(0x00) + raw.toByteArray(Charsets.UTF_8) + byteArrayOf(0x01)
        assertEquals("微信小视频", MomentsLogic.bodyForExport(blob))
    }

    /** ⑪c 历史 txt 里的粘连链接也要被洗掉（否则用户翻旧文件仍看到链接） */
    @Test
    fun stripLinksCleansInlineCdnLinkInLegacyBody() {
        val text = "拍摄于加州内华达山脉\uD83C\uDFD4\uFE0F"
        val raw = "snsId=-3387741741165899098\n作者=11🐰(wxid_a)\n时间=2026-11-20 19:09\n" +
            "类型=1 来源=10 localFlag=2\n---- 正文 ----\n" +
            "$text\"lhttp://shmmsns.qpic.cn/mmsns/abc/0(\n"
        val slim = MomentsLogic.stripLinksInExportedText(raw)
        assertTrue("正文要留下", slim.contains(text))
        assertFalse("链接必须没了", slim.contains("qpic.cn"))
        assertFalse("protobuf 残留也清掉", slim.contains("\"l"))
    }

    /**
     * ⑫ 目录整理用的反解：`昵称(wxid)` 取**最后一对**括号，纯 wxid 用它自己。
     *
     * ⛔ 括号里是汉字（`张(三)`）一律认不出 —— 否则 `李(三)` 会被并成同一个人（串台比重名难发现）。
     */
    @Test
    fun wxidFromDirNameTakesLastBracketPair() {
        assertEquals("wxid_a", MomentsLogic.wxidFromDirName("张三(wxid_a)"))
        assertEquals("wxid_a", MomentsLogic.wxidFromDirName("张(三)(wxid_a)"))
        assertEquals("wxid_b", MomentsLogic.wxidFromDirName("wxid_b"))
        assertEquals("abc-123", MomentsLogic.wxidFromDirName("张三(abc-123)"))

        assertNull("括号里是汉字 ⇒ 认不出", MomentsLogic.wxidFromDirName("张(三)"))
        assertNull("纯数字不是账号（否则 A(2024)/B(2024) 会被并成同一人）", MomentsLogic.wxidFromDirName("A(2024)"))
        assertNull("纯中文目录 ⇒ 认不出", MomentsLogic.wxidFromDirName("李四"))
        assertNull("unknown 不参与整理", MomentsLogic.wxidFromDirName("unknown"))
        assertNull("未知用户目录不参与整理", MomentsLogic.wxidFromDirName("未知用户(unknown)"))
        assertNull(MomentsLogic.wxidFromDirName(""))
    }

    // ----------------------------------------- R101 P2-1 清洗轮转游标

    @Test
    fun txtCleanStartHandlesDirtyAndStaleCursor() {
        assertEquals("没有游标 ⇒ 从 0 开始", 0, MomentsLogic.txtCleanStart(null, 100))
        assertEquals("空串 ⇒ 0", 0, MomentsLogic.txtCleanStart("", 100))
        assertEquals("脏值 ⇒ 0", 0, MomentsLogic.txtCleanStart("abc/def", 100))
        assertEquals("n=0 ⇒ 0", 0, MomentsLogic.txtCleanStart("7/0", 0))
        assertEquals("总数一致 ⇒ 原样", 2000, MomentsLogic.txtCleanStart("2000/9000", 9000))
        assertEquals("总数变小 ⇒ 按取模折算，不是归零", 500, MomentsLogic.txtCleanStart("2000/3000", 1500))
        assertEquals("越界 ⇒ 夹到 n-1", 99, MomentsLogic.txtCleanStart("500/100", 100))
    }

    @Test
    fun nextTxtCleanCursorAdvancesAndWraps() {
        assertEquals("正常推进", "4000/9000", MomentsLogic.nextTxtCleanCursor(2000, 2000, 9000))
        assertEquals("扫到底回绕到 0", "0/2000", MomentsLogic.nextTxtCleanCursor(0, 2000, 2000))
        assertEquals("部分扫完不回绕", "1500/2000", MomentsLogic.nextTxtCleanCursor(0, 1500, 2000))
        assertEquals("n=0 不写游标", "", MomentsLogic.nextTxtCleanCursor(0, 0, 0))
    }
}
