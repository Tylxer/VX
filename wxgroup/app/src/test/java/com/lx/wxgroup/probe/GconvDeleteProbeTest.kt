package com.lx.wxgroup.probe

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * R70 动作 D「payload 变异」探针回归锁（JUnit4 / 纯 JVM / 零 Android·Xposed 依赖）。
 *
 * 与 [StockCdnProbeTest] 同款：只读**去注释后的源码文本**做断言，不实例化探针、不 mock
 * `XposedHelpers.callMethod`。`empty` 会经 `s4.b(5,s4,"")` 改宿主状态，故本测试绝不执行它，
 * 只锁纯函数 seam 与接线事实。KDoc 警示本身用原始源码断言（[codeLines] 会滤掉注释）。
 *
 * 锁的层次：
 * 1. [probeContract] —— object / run / payloadFor / handles 签名 + KDoc 非只读警示 + 不直接 LogX；
 * 2. [payloadForMappingMatchesSpec] —— empty→""、missing→确定不存在的 username、其它→null；
 * 3. [handlesOnlyGconvdel] —— op 分派纯函数只认 gconvdel；
 * 4. [oneShotGateAndNoDuplicatePayload] —— 两个 AtomicBoolean + CAS 闸门，run 不复写 payload 字面量；
 * 5. [statThreeLinesWithoutDb] —— stat 三行 installed=/armed=/fired=，无 SQL/查库；
 * 6. [wiringUsesHandlesAndIo] —— EntryReceiver 真调 handles(op)，分支 io{}，无 GroupConvStore.post；
 * 7. [hostLoaderReadOnlyAndNotifyStillUngated] —— 新增只读方法、notifyDeleted 仍无 isEnabled()。
 *
 * 三条**真实源码变异映射**（mutant 与被测用例共用同一判定函数，确保确实会变红）：
 * - M1 [mutationM1EmptyPayloadIsDetected]：`payloadFor("empty")` 改具体 username ⇒ 空串用例红；
 * - M2 [mutationM2HandlesChangedIsDetected]：`handles` 里 `"gconvdel"` 改成别的 ⇒ 接线用例红；
 * - M3 [mutationM3IoReplacedByPostIsDetected]：`io {}` 改成 `GroupConvStore.post` ⇒ 线程模型用例红。
 */
class GconvDeleteProbeTest {

    companion object {
        private const val PROBE = "app/src/main/java/com/lx/wxgroup/probe/GconvDeleteProbe.kt"
        private const val ENTRY_RECEIVER = "app/src/main/java/com/lx/wxgroup/entry/EntryReceiver.kt"
        private const val HOST_CONV_DELETE =
            "app/src/main/java/com/lx/wxgroup/feature/HostConvDelete.kt"

        private const val MISSING_PAYLOAD = "wxgrp__probe_missing__"
        private const val PAYLOAD_FOR_SIG = "fun payloadFor(sub: String?): String? = when (sub) {"
        private const val HANDLES_SIG = "fun handles(op: String?): Boolean"
        private const val RUN_SIG = "fun run(sub: String?): List<String>"
        private const val WIRING_SIG = "if (com.lx.wxgroup.probe.GconvDeleteProbe.handles(op)) {"
    }

    /** object 签名 + 三个函数签名 + 非只读警示；探针自身不直接 LogX。 */
    @Test
    fun probeContract() {
        val src = source(PROBE)
        val code = codeLines(src)
        assertTrue("探针必须是 object 单例", code.any { "object GconvDeleteProbe" in it })
        assertTrue("run 签名须为 run(sub: String?): List<String>", code.any { RUN_SIG in it })
        assertTrue("payloadFor 纯函数须存在", code.any { PAYLOAD_FOR_SIG in it })
        assertTrue("handles 纯函数须存在", code.any { HANDLES_SIG in it })
        assertTrue(
            "KDoc 必须写明『非只读、主动注入、会改宿主状态、禁连发』",
            "非只读、主动注入、会改宿主状态、禁连发" in src
        )
        assertTrue("KDoc 必须写明刻意绕过 gate 是设计、非 bug",
            "刻意绕过生产 gate" in src && "非 bug" in src)
        assertTrue("探针类自身不得直接 LogX（由 EntryReceiver 统一打）",
            code.none { "LogX" in it })
        assertTrue("探针不得调用 isEnabled()——刻意绕过生产 gate",
            code.none { "isEnabled()" in it })
    }

    /** payloadFor 映射：empty→空串、missing→确定不存在的 username、其它→null。 */
    @Test
    fun payloadForMappingMatchesSpec() {
        val code = codeLines(rawBody(source(PROBE), PAYLOAD_FOR_SIG))
        val mapping = payloadMapping(code)
        assertTrue("payloadFor 必须映射 empty（实际 $mapping）", emptyPayloadIsEmpty(code))
        assertTrue("payloadFor 必须映射 missing（实际 $mapping）", missingPayloadIsExpected(code))
        assertTrue("payloadFor 必须 else -> null（实际 $mapping）", unknownPayloadIsNull(code))
        assertTrue("payloadFor 只允许三个分支", mapping.size == 2 && unknownPayloadIsNull(code))
    }

    /** handles 纯函数只认 gconvdel，供 EntryReceiver 判定接线。 */
    @Test
    fun handlesOnlyGconvdel() {
        val code = codeLines(rawBody(source(PROBE), HANDLES_SIG))
        assertTrue("handles 必须只把 gconvdel 判为 true（实际字面量=${handlesOps(code)}）",
            handlesGconvdel(code))
    }

    /** 一次性闸门 + run 不复写 payload 字面量 + unknown 不投递。 */
    @Test
    fun oneShotGateAndNoDuplicatePayload() {
        val probeCode = codeLines(source(PROBE))
        val runCode = codeLines(rawBody(source(PROBE), RUN_SIG))
        assertTrue("必须有两个 AtomicBoolean 一次性闸门", oneShotGateOk(probeCode))
        assertTrue("run 必须只消费 payloadFor 的返回值，不得复写 payload 字面量",
            runHasNoDuplicatePayload(runCode))
        assertTrue("unknown 分支必须在 notifyDeleted 之前 return（不触发事件）",
            runCode.indexOfFirst { "payload == null" in it } >= 0 &&
                runCode.indexOfFirst { "payload == null" in it } <
                runCode.indexOfFirst { "notifyDeleted(payload)" in it })
        assertTrue("run 必须有 unknown 返回行", runCode.any { "unknown (only empty|missing|stat)" in it })
    }

    /** stat 只回显三行探针状态，不查库。 */
    @Test
    fun statThreeLinesWithoutDb() {
        val src = source(PROBE)
        val code = codeLines(src)
        val runCode = codeLines(rawBody(src, RUN_SIG))
        val literals = stringLiterals(runCode.joinToString("\n"))
        for (key in listOf("installed=", "armed=", "fired=")) {
            assertTrue("stat 三行必须含 $key", literals.any { key in it })
        }
        assertTrue("stat 恰好三行", literals.count { " stat " in it } == 3)
        assertTrue("installed 必须来自 HostConvDelete.hasHostLoader()",
            runCode.any { "HostConvDelete.hasHostLoader()" in it })
        assertTrue("stat 不得查库：禁止 SQL/查询/DB 句柄调用",
            code.none {
                Regex("execSQL|rawQuery|SQLiteDatabase|AntiRevoke|GroupConvStore|\\.query\\(")
                    .containsMatchIn(it)
            })
        assertTrue("探针不得打时间戳以外的审计副作用（每行自带 t=）",
            literals.count { "t=" in it } >= 4)
    }

    /** EntryReceiver 真调 handles(op)，分支走 io{} 打 LogX.i，且无 GroupConvStore.post。 */
    @Test
    fun wiringUsesHandlesAndIo() {
        val src = source(ENTRY_RECEIVER)
        assertTrue("EntryReceiver 必须真正调用 GconvDeleteProbe.handles(op)",
            codeLines(src).any { "GconvDeleteProbe.handles(op)" in it })
        assertTrue("接线整体必须满足线程模型判据", wiringThreadModelOk(src))
        val branch = codeLines(rawBody(src, WIRING_SIG))
        assertTrue("分支内必须用 io {}", branch.any { "io {" in it })
        assertTrue("分支内必须用 LogX.i 逐行打探针返回", branch.any { "LogX.i(l)" in it })
        assertTrue("分支内禁止 GroupConvStore.post（gcs 业务线程模型已被规格否决）",
            branch.none { "GroupConvStore" in it && "post" in it })
    }

    /** HostConvDelete 只加只读方法；notifyDeleted 仍无 isEnabled()（刻意绕过 gate 的证据）。 */
    @Test
    fun hostLoaderReadOnlyAndNotifyStillUngated() {
        val src = source(HOST_CONV_DELETE)
        val code = codeLines(src)
        assertTrue("必须新增只读方法 fun hasHostLoader(): Boolean = hostCl != null",
            code.any { "fun hasHostLoader(): Boolean = hostCl != null" in it })
        val notifyBody = codeLines(rawBody(src, "fun notifyDeleted(username: String) {"))
        assertTrue("必须能定位 notifyDeleted 方法体", notifyBody.isNotEmpty())
        assertTrue("notifyDeleted 内仍不得有 isEnabled()（探针刻意绕过 gate）",
            notifyBody.none { "isEnabled()" in it })
        assertTrue("notifyDeleted 仍须原样透传 payload",
            notifyBody.any { "XposedHelpers.callMethod(s4, M_S4_B, EVENT_DELETE, s4, username)" in it })
    }

    // ---------------------------------------------- 三条真实变异（与被测用例共用判定函数）

    /** M1：payloadFor 的 empty 分支改成具体 username ⇒ 空串映射用例必须红。 */
    @Test
    fun mutationM1EmptyPayloadIsDetected() {
        val src = source(PROBE)
        val mutated = src.replace("\"empty\" -> \"\"", "\"empty\" -> \"wxgrp_probe_wrong\"")
        assertTrue("M1 变异必须真正改动源码文本", mutated != src)
        val code = codeLines(rawBody(mutated, PAYLOAD_FOR_SIG))
        assertTrue("M1（empty payload 改具体 username）必须让空串用例变红",
            !emptyPayloadIsEmpty(code))
        assertTrue("M1 变异体须保留 missing 分支（自变量唯一）", missingPayloadIsExpected(code))
    }

    /** M2：handles 里 gconvdel 改成别的 ⇒ op 分派/接线用例必须红。 */
    @Test
    fun mutationM2HandlesChangedIsDetected() {
        val src = source(PROBE)
        val mutated = src.replace("op == \"gconvdel\"", "op == \"gconvdelx\"")
        assertTrue("M2 变异必须真正改动源码文本", mutated != src)
        val code = codeLines(rawBody(mutated, HANDLES_SIG))
        assertTrue("M2（handles 改 op 名）必须让 handles 用例变红", !handlesGconvdel(code))
        assertTrue("M2 变异体须保留 payloadFor（自变量唯一）",
            codeLines(rawBody(src, PAYLOAD_FOR_SIG)).let { emptyPayloadIsEmpty(it) })
    }

    /** M3：把接线分支的 io{} 换成 GroupConvStore.post ⇒ 线程模型用例必须红。 */
    @Test
    fun mutationM3IoReplacedByPostIsDetected() {
        val src = source(ENTRY_RECEIVER)
        val lines = src.lineSequence().toList()
        val start = lines.indexOfFirst { it.trim().startsWith(WIRING_SIG) }
        assertTrue("必须能定位接线分支", start >= 0)
        // ⚠️ 不能整段 src.replace(rawBody(...))：rawBody 用 \n 重拼，运行期若源码为 CRLF
        // 则整段匹配不到、mutated==src（假变异）。按行索引改，且显式验证 io{ 真被替换。
        val hasIo = lines.drop(start).take(12).any { "io {" in it }
        assertTrue("接线分支必须含 io {（否则变异无自变量）", hasIo)
        val mutated = lines.mapIndexed { idx, line ->
            if (idx in start until (start + 12).coerceAtMost(lines.size) && "io {" in line) {
                line.replace("io {", "GroupConvStore.post {")
            } else line
        }.joinToString("\n")
        assertTrue("M3 变异必须真正改动源码文本", mutated != src)
        val mutatedBranch = codeLines(rawBody(mutated, WIRING_SIG))
        assertTrue("M3 变异须把 io{} 换成 GroupConvStore.post",
            mutatedBranch.any { "GroupConvStore.post {" in it } && mutatedBranch.none { "io {" in it })
        assertTrue("M3（io→GroupConvStore.post）必须让线程模型用例变红",
            !wiringThreadModelOk(mutated))
        assertTrue("M3 变异体须仍调用 handles(op)（自变量唯一）",
            codeLines(mutated).any { "GconvDeleteProbe.handles(op)" in it })
    }

    // ---------------------------------------------------------------- 判定函数（用例与变异共用）

    /** empty 分支右侧是否为字面量空串。 */
    private fun emptyPayloadIsEmpty(code: List<String>): Boolean = payloadMapping(code)["empty"] == ""

    /** missing 分支右侧是否为确定不存在的 username。 */
    private fun missingPayloadIsExpected(code: List<String>): Boolean =
        payloadMapping(code)["missing"] == MISSING_PAYLOAD

    /** 其它 sub 必须落到 `else -> null`。 */
    private fun unknownPayloadIsNull(code: List<String>): Boolean =
        code.any { it.trim() == "else -> null" }

    /** 解析 `"key" -> rhs` 形式的分支，rhs 只接受 null / 字符串字面量。 */
    private fun payloadMapping(code: List<String>): Map<String, String?> {
        val out = mutableMapOf<String, String?>()
        val entry = Regex("\"([^\"]+)\"\\s*->\\s*(.*)")
        for (line in code) {
            val m = entry.matchEntire(line.trim()) ?: continue
            out[m.groupValues[1]] = rhsLiteral(m.groupValues[2])
        }
        return out
    }

    private fun rhsLiteral(rhs: String): String? {
        val s = rhs.trim().removeSuffix(",").trim()
        if (s == "null") return null
        val m = Regex("^\"([^\"]*)\"$").matchEntire(s) ?: return "<non-literal:$s>"
        return m.groupValues[1]
    }

    /** handles 方法体里出现的全部字符串字面量。 */
    private fun handlesOps(code: List<String>): Set<String> {
        val literal = Regex("\"([^\"]*)\"")
        return code.flatMap { literal.findAll(it).map { m -> m.groupValues[1] } }.toSet()
    }

    private fun handlesGconvdel(code: List<String>): Boolean = handlesOps(code) == setOf("gconvdel")

    /** 两个 AtomicBoolean + compareAndSet + already fired + notifyDeleted(payload)。 */
    private fun oneShotGateOk(code: List<String>): Boolean =
        code.count { "AtomicBoolean(false)" in it } == 2 &&
            code.any { "compareAndSet(false, true)" in it } &&
            code.any { "already fired" in it } &&
            code.any { "HostConvDelete.notifyDeleted(payload)" in it } &&
            code.none { Regex("notifyDeleted\\(\"").containsMatchIn(it) }

    /** run 只调用 payloadFor(sub)，不在自身复写 payload 字面量。 */
    private fun runHasNoDuplicatePayload(code: List<String>): Boolean =
        code.any { "payloadFor(sub)" in it } &&
            code.none { MISSING_PAYLOAD in it } &&
            code.none { Regex("notifyDeleted\\(\"").containsMatchIn(it) }

    /** 接线整体判据：真调 handles(op) + io{} + LogX.i + 无 GroupConvStore.post。 */
    private fun wiringThreadModelOk(src: String): Boolean {
        val branch = codeLines(rawBody(src, WIRING_SIG))
        if (branch.isEmpty()) return false
        return branch.any { "GconvDeleteProbe.handles(op)" in it } &&
            branch.any { "io {" in it } &&
            branch.any { "LogX.i(l)" in it } &&
            branch.none { "GroupConvStore" in it || "post" in it }
    }

    // ------------------------------------------------------------------------------ 工具

    /** 从若干候选父目录向上找源码文件；兼容 gradle cwd = 仓库根 / wxgroup / wxgroup/app。 */
    private fun source(rel: String): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        val candidates = mutableListOf<File>()
        for (i in 0 until 6) {
            if (dir == null) break
            candidates += File(dir, rel)
            candidates += File(dir, "wxgroup/$rel")
            dir = dir.parentFile
        }
        return candidates.firstOrNull { it.isFile }
            ?.readText(Charsets.UTF_8)
            ?: throw AssertionError("找不到源码：$rel（工作目录=${System.getProperty("user.dir")}）")
    }

    /** 只留代码行（去注释/文档行），避免 KDoc 里的死字符串造成假绿。 */
    private fun codeLines(src: String): List<String> = src.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") }
        .toList()

    /** 取代码行里的全部字符串字面量内容（去外层引号）。 */
    private fun stringLiterals(src: String): List<String> {
        val literal = Regex("\"([^\"]*)\"")
        return codeLines(src).flatMap { line -> literal.findAll(line).map { it.groupValues[1] }.toList() }
    }

    /** 从签名行起、按花括号配平截取原始方法体/分支体（保留原文本，供变异替换）。 */
    private fun rawBody(src: String, signature: String): String {
        val lines = src.lineSequence().toList()
        val start = lines.indexOfFirst { it.trim().startsWith(signature) }
        if (start < 0) return ""
        var depth = 0
        val out = StringBuilder()
        for (i in start until lines.size) {
            val line = lines[i]
            out.append(line).append('\n')
            depth += braces(line)
            if (i > start && depth <= 0) break
        }
        return out.toString()
    }

    /** 去掉字符串字面量与行注释后数花括号，避免日志模板串里的 { } 干扰配平。 */
    private fun braces(line: String): Int {
        val noComment = line.substringBefore("//")
        val noString = noComment.replace(Regex("\"[^\"]*\""), "")
        return noString.count { it == '{' } - noString.count { it == '}' }
    }
}
