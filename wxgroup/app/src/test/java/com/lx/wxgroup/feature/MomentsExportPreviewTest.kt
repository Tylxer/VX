package com.lx.wxgroup.feature

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 朋友圈已导出预览的纯逻辑单测（[MomentsExportBrowser] 只吃 java.io.File，无 Android 依赖）。
 *
 * 每条都用变异视角写：断言指向「如果实现错了，真机会看到什么」，
 * 例如图片前缀匹配少了结尾下划线 ⇒ img_12_0 会被错配到 snsId=1 的动态上。
 */
class MomentsExportPreviewTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun mk(root: File, user: String, day: String, name: String, content: String = "正文"): File {
        val dir = File(File(root, user), day)
        // 同一目录连建多个文件时，mkdirs() 第二次返回 false（已存在），不是失败
        assertTrue("mkdirs $dir", dir.exists() || dir.mkdirs())
        return File(dir, name).apply { writeText(content, Charsets.UTF_8) }
    }

    @Test
    fun scanMissingRootReturnsExistsFalse() {
        val r = MomentsExportBrowser.scan(File(tmp.root, "no-such-dir").path)
        assertFalse(r.exists)
        assertTrue(r.moments.isEmpty())
        assertEquals(0, r.txtCount)
    }

    @Test
    fun scanReadsNestedStructureAndNegativeSnsId() {
        val root = tmp.newFolder("moments")
        mk(root, "张三(wxid_a)", "2026-11-28-2100", "-3447438253133393222.txt", "第一条\n第二行")
        val r = MomentsExportBrowser.scan(root.path)

        assertTrue(r.exists)
        assertEquals(1, r.moments.size)
        assertEquals(1, r.txtCount)
        val m = r.moments[0]
        assertEquals(-3447438253133393222L, m.snsId)
        assertEquals("张三", m.displayUser)
        assertEquals("2026-11-28-2100", m.dayDir)
        assertTrue(m.text.contains("第一条"))
        // title 取正文首行，不把 wxid 摊给用户
        assertTrue(MomentsExportBrowser.titleOf(m).startsWith("张三 · 2026-11-28-2100 · 第一条"))
        assertFalse(MomentsExportBrowser.titleOf(m).contains("wxid"))
    }

    @Test
    fun imagePrefixMustHaveTrailingUnderscore() {
        // snsId=1 的动态，目录里同时有 img_1_0.jpg 和 img_12_0.jpg。
        // 前缀若不带上结尾 '_'，img_12_0 会被错配进来 ⇒ 真机预览会串图。
        val root = tmp.newFolder("moments2")
        mk(root, "u", "2026-11-28-2100", "1.txt")
        mk(root, "u", "2026-11-28-2100", "img_1_0.jpg")
        mk(root, "u", "2026-11-28-2100", "img_12_0.jpg")
        mk(root, "u", "2026-11-28-2100", "img_1_10.png")
        val m = MomentsExportBrowser.scan(root.path).moments.single()

        assertEquals(2, m.images.size)
        assertTrue(m.images.all { it.name.startsWith("img_1_") })
        assertFalse("img_12_0 绝不能配给 snsId=1", m.images.any { it.name == "img_12_0.jpg" })
        assertTrue(m.images.any { it.name == "img_1_10.png" })
        assertTrue(MomentsExportBrowser.summaryOf(m).startsWith("2 张图"))
    }

    @Test
    fun skipsUnrecognizedTxtWithoutCrashing() {
        val root = tmp.newFolder("moments3")
        mk(root, "u", "2026-11-28-2100", "not-an-id.txt", "脏文件")
        mk(root, "u", "2026-11-28-2100", "abc.txt", "另一个")
        mk(root, "u", "2026-11-28-2100", "999.txt", "合法但无图")
        val r = MomentsExportBrowser.scan(root.path)

        assertEquals(1, r.moments.size)
        assertEquals(999L, r.moments[0].snsId)
        assertTrue(MomentsExportBrowser.summaryOf(r.moments[0]).startsWith("无图"))
    }

    @Test
    fun onlyImageExtensionsCount() {
        val root = tmp.newFolder("moments4")
        mk(root, "u", "2026-11-28-2100", "7.txt")
        mk(root, "u", "2026-11-28-2100", "img_7_0.jpg")
        mk(root, "u", "2026-11-28-2100", "img_7_1.tmp") // .tmp 半成品不算
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals(1, m.images.size)
        assertEquals("img_7_0.jpg", m.images[0].name)
    }

    @Test
    fun multipleUsersAndDaysAreAllScanned() {
        val root = tmp.newFolder("moments5")
        mk(root, "A(wxid_1)", "2026-11-27-1000", "11.txt")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "12.txt")
        mk(root, "B(wxid_2)", "2026-11-28-1100", "13.txt")
        val r = MomentsExportBrowser.scan(root.path)
        assertEquals(3, r.moments.size)
        assertEquals(3, r.txtCount)
        assertEquals(0, r.skipped)
    }

    @Test
    fun bodyStripsRealExportHeader() {
        // ⛔ P1 主锁：真实 txt 由 MomentsLogic.renderText 生成（复验 P2：fixture 不能手抄，
        // 否则 renderText 改标记文案时本例会全绿而真机复发 P1）。前 5 行是固定头，
        // 正文在 "---- 正文 ----" 之后、媒体段之前。真机表现=每行显示 "snsId=-34…"、正文不可见。
        val root = tmp.newFolder("momentsHdr")
        val sns = -3447438253133393222L
        val body = "今天天气真好，出去走走"
        // 模拟真实 protobuf：正文与 URL 之间是非打印分隔（0x00），extractText 才会切成两段，
        // URL 进 "---- 媒体 ----" 段，正文不带 URL。
        val blob = body.toByteArray(Charsets.UTF_8) +
            byteArrayOf(0) +
            "https://shmmsns.qpic.cn/mmsns/abc".toByteArray(Charsets.UTF_8)
        val raw = MomentsLogic.renderText(
            MomentsLogic.Item(
                snsId = sns,
                wxid = "wxid_a",
                nick = "张三",
                createTime = 1_800_000_000L, // 秒级，millisOf 会 ×1000
                type = 1,
                sourceType = 2,
                localFlag = 50,
                content = blob,
            ),
            java.time.ZoneId.of("Asia/Shanghai"),
        )
        mk(root, "张三(wxid_a)", "2026-11-28-2100", "$sns.txt", raw)
        val m = MomentsExportBrowser.scan(root.path).moments.single()

        assertEquals("正文必须只含 ---- 正文 ---- 之后的内容", body, m.text)
        assertFalse("标题里不能出现内部字段", MomentsExportBrowser.titleOf(m).contains("snsId"))
        assertFalse("摘要里不能出现内部字段", MomentsExportBrowser.summaryOf(m).contains("snsId"))
        assertTrue(MomentsExportBrowser.titleOf(m).endsWith(body))
        assertTrue(MomentsExportBrowser.summaryOf(m).contains(body))
        assertFalse("媒体 URL 不能混进正文", m.text.contains("qpic.cn"))
    }

    @Test
    fun bodyWithoutMarkerFallsBackToWholeText() {
        // 没有 "---- 正文 ----" 标记（人工放进去的纯文本）⇒ 退回全文，不丢内容
        assertEquals("甲乙丙", MomentsExportBrowser.bodyOf("  甲乙丙  \n"))
    }

    @Test
    fun emptyImageSequenceIsRejected() {
        // img_1_.jpg 序号为空：all{isDigit()} 对空串恒真会误判成一张图，必须显式排除
        val root = tmp.newFolder("momentsSeq")
        mk(root, "u", "2026-11-28-2100", "1.txt")
        mk(root, "u", "2026-11-28-2100", "img_1_.jpg")
        mk(root, "u", "2026-11-28-2100", "img_1_0.jpg")
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals(1, m.images.size)
        assertEquals("img_1_0.jpg", m.images[0].name)
    }

    @Test
    fun nonNumericImageSequenceIsRejected() {
        // 复核建议：序号非数字（img_1_abc.jpg）也必须排除，否则会当成一张解码失败的图
        val root = tmp.newFolder("momentsSeq2")
        mk(root, "u", "2026-11-28-2100", "1.txt")
        mk(root, "u", "2026-11-28-2100", "img_1_abc.jpg")
        mk(root, "u", "2026-11-28-2100", "img_1_0.jpg")
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals(1, m.images.size)
        assertEquals("img_1_0.jpg", m.images[0].name)
    }

    @Test
    fun shortImageNameDoesNotCrashScan() {
        // 回归：`img.name.substring(prefix.length)` 若在判前缀之前执行，
        // 目录里比 "img_<id>_" 更短的图片名（a.jpg）会抛 StringIndexOutOfBoundsException。
        val root = tmp.newFolder("momentsShort")
        mk(root, "u", "2026-11-28-2100", "123.txt")
        mk(root, "u", "2026-11-28-2100", "a.jpg")     // 长度 5 < "img_123_" 长度 8
        mk(root, "u", "2026-11-28-2100", "img_123_0.jpg")
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals(1, m.images.size)
        assertEquals("img_123_0.jpg", m.images[0].name)
    }

    @Test
    fun textReadIsCappedForSafety() {
        val root = tmp.newFolder("moments6")
        val huge = "x".repeat(MomentsExportBrowser.MAX_TEXT_BYTES + 5000)
        mk(root, "u", "2026-11-28-2100", "5.txt", huge)
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals("正文最多只读 MAX_TEXT_BYTES 字节", MomentsExportBrowser.MAX_TEXT_BYTES, m.text.length)
        // 复核建议：只比长度的话，`String(buf)` 式尾部补 \u0000 的实现照样绿 ⇒ 必须显式排除
        assertFalse("截断不能补 \\u0000", m.text.contains('\u0000'))
    }

    // ---------------------------------------------------- 视频（R96：vid_<id>_<i>.mp4）

    @Test
    fun videoFilesAreScannedNotIgnored() {
        // ⛔ 回归锁：导出侧落盘名是 vid_<snsId>_<i>.mp4（MomentsLogic.fileNameFor 按扩展名定前缀），
        // 预览原来只匹配 img_ 前缀 ⇒ 视频整条不显示、真机永远播不了。
        val root = tmp.newFolder("mv1")
        mk(root, "u", "2026-11-28-2100", "123.txt")
        mk(root, "u", "2026-11-28-2100", "vid_123_0.mp4")
        mk(root, "u", "2026-11-28-2100", "vid_123_1.mov")
        val r = MomentsExportBrowser.scan(root.path)
        val m = r.moments.single()

        assertEquals(0, m.images.size)
        assertEquals(2, m.videos.size)
        assertEquals(2, r.videoCount)
        assertTrue(MomentsExportBrowser.summaryOf(m).startsWith("2 个视频"))
    }

    @Test
    fun videoPrefixMustHaveTrailingUnderscore() {
        // 与图片同款串号守卫：snsId=1 绝不能把 vid_12_0.mp4 认成自己的
        val root = tmp.newFolder("mv2")
        mk(root, "u", "2026-11-28-2100", "1.txt")
        mk(root, "u", "2026-11-28-2100", "vid_1_0.mp4")
        mk(root, "u", "2026-11-28-2100", "vid_12_0.mp4")
        mk(root, "u", "2026-11-28-2100", "vid_1_.mp4")   // 空序号
        mk(root, "u", "2026-11-28-2100", "vid_1_abc.mp4") // 非数字序号
        val m = MomentsExportBrowser.scan(root.path).moments.single()

        assertEquals(1, m.videos.size)
        assertEquals("vid_1_0.mp4", m.videos[0].name)
    }

    @Test
    fun imageAndVideoOfSameIdAreSplit() {
        val root = tmp.newFolder("mv3")
        mk(root, "u", "2026-11-28-2100", "7.txt")
        mk(root, "u", "2026-11-28-2100", "img_7_0.jpg")
        mk(root, "u", "2026-11-28-2100", "vid_7_0.mp4")
        val m = MomentsExportBrowser.scan(root.path).moments.single()

        assertEquals(1, m.images.size)
        assertEquals(1, m.videos.size)
        assertTrue(MomentsExportBrowser.summaryOf(m).startsWith("1 张图 · 1 个视频"))
    }

    @Test
    fun videoExtensionMatchIsCaseInsensitive() {
        // 扩展名大小写不敏感（extOf 做了 lowercase）；导出侧前缀固定小写 vid_
        val root = tmp.newFolder("mv4")
        mk(root, "u", "2026-11-28-2100", "8.txt")
        mk(root, "u", "2026-11-28-2100", "vid_8_0.MP4")
        val m = MomentsExportBrowser.scan(root.path).moments.single()
        assertEquals(1, m.videos.size)
    }

    // ---------------------------------------------------- 按成员/时间分组

    @Test
    fun groupByUserPutsMemberOuterAndDayDesc() {
        val root = tmp.newFolder("grp")
        mk(root, "A(wxid_1)", "2026-11-27-1000", "11.txt")
        mk(root, "A(wxid_1)", "2026-11-28-1000", "12.txt")
        mk(root, "B(wxid_2)", "2026-11-28-1100", "13.txt")
        val groups = MomentsExportBrowser.groupByUser(
            MomentsExportBrowser.scan(root.path).moments
        )

        assertEquals("两位成员各一组，不能平铺成 3 行", 2, groups.size)
        // 成员按最新动态倒序：B(11-28-1100) 比 A(11-28-1000) 新
        assertEquals("B(wxid_2)", groups[0].userDir)
        assertEquals("B", groups[0].displayUser)
        assertEquals("A(wxid_1)", groups[1].userDir)
        // 组内日期倒序
        assertEquals(
            listOf("2026-11-28-1000", "2026-11-27-1000"),
            groups[1].moments.map { it.dayDir },
        )
        assertEquals(2, groups[1].dayCount)
        assertEquals("2026-11-28-1000", groups[1].latestDay)
    }

    @Test
    fun sameDisplayNameDifferentWxidAreDisambiguated() {
        // 两个不同好友都叫「张三」：成员标题若都只写「张三」，用户会以为是同一个人 ——
        // 与「按成员分组」的目相反。只有真撞名时才退回带 wxid 的写法。
        val root = tmp.newFolder("clash")
        mk(root, "张三(wxid_a)", "2026-11-28-1000", "1.txt")
        mk(root, "张三(wxid_b)", "2026-11-28-1100", "2.txt")
        mk(root, "李四(wxid_c)", "2026-11-28-1200", "3.txt")
        val groups = MomentsExportBrowser.groupByUser(
            MomentsExportBrowser.scan(root.path).moments
        )

        assertEquals(3, groups.size)
        assertTrue("撞名的必须带 wxid 区分", groups.any { it.displayUser == "张三(wxid_a)" })
        assertTrue("撞名的必须带 wxid 区分", groups.any { it.displayUser == "张三(wxid_b)" })
        assertTrue("不撞名的仍是干净昵称", groups.any { it.displayUser == "李四" })
        assertFalse("不能出现两个一模一样的张三", groups.count { it.displayUser == "张三" } > 1)
    }

    @Test
    fun prettyDayFormatsAndRejectsOddInput() {
        assertEquals("2026-10-24 22:12", MomentsExportBrowser.prettyDay("2026-10-24-2212"))
        // 格式不符原样返回，不猜不乱切
        assertEquals("2026-10-24", MomentsExportBrowser.prettyDay("2026-10-24"))
        assertEquals("2026-10-24-abcd", MomentsExportBrowser.prettyDay("2026-10-24-abcd"))
    }

    @Test
    fun summaryHidesBareUrlForMediaOnlyMoment() {
        // 纯图片/视频动态的正文段真实内容是 CDN URL（真机导出实测），
        // 摊在摘要里是一长串 qpic.cn，对用户零信息量 ⇒ 有媒体时不再当摘要
        val root = tmp.newFolder("urlonly")
        mk(root, "u", "2026-11-28-2100", "9.txt", "2qhttp://shmmsns.qpic.cn/mmsns/abc/1508")
        mk(root, "u", "2026-11-28-2100", "img_9_0.jpg")
        val m = MomentsExportBrowser.scan(root.path).moments.single()

        assertTrue(MomentsExportBrowser.summaryOf(m).startsWith("1 张图"))
        assertFalse(MomentsExportBrowser.summaryOf(m).contains("qpic.cn"))
        // 正文本身不丢：详情里仍能看到原串
        assertTrue(m.text.contains("qpic.cn"))
    }

    @Test
    fun displayUserStripsWxidAndKeepsBracketNick() {
        val root = tmp.newFolder("momentsName")
        mk(root, "张(三)(wxid_a)", "2026-11-28-2100", "1.txt")
        mk(root, "wxid_only", "2026-11-28-2100", "2.txt")
        mk(root, MomentsLogic.UNKNOWN_USER, "2026-11-28-2100", "3.txt")
        val byDir = MomentsExportBrowser.scan(root.path).moments.associateBy { it.userDir }

        // 昵称本身含括号：只剥最后一对 "(wxid)"，不能截成 "张"
        assertEquals("张(三)", byDir.getValue("张(三)(wxid_a)").displayUser)
        // 只有 wxid：不裸报（§〇）
        assertEquals("未知昵称(wxid_only)", byDir.getValue("wxid_only").displayUser)
        assertEquals("未知用户", byDir.getValue(MomentsLogic.UNKNOWN_USER).displayUser)
    }
}
