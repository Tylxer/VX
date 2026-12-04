package com.lx.wxgroup.feature

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * R102 收口：补回 [HostConvDelete] 失去的覆盖（JUnit4 / 纯 JVM / 零 Android·Xposed 依赖）。
 *
 * 背景：R102 删除 `probe/` 包时一并删掉了 `GconvDeleteProbeTest.hostLoaderReadOnlyAndNotifyStillUngated`，
 * 那条用例除了锁探针，还顺带锁了 [HostConvDelete] 的两条生产不变量。删探针不该连带丢生产锁，
 * 故在此以源码快照方式补回（只读源码字符串，不实例化、不依赖运行时类）：
 *
 * 1. `notifyDeleted` **不得**出现 `isEnabled()` —— 补发删除通知是「分组已从库里删掉」之后的收尾动作，
 *    必须无条件执行；一旦被 gconv 开关门控，关开关时删组会出现「库里没了但会话列表还挂着」的残留行。
 * 2. `hasHostLoader()` 签名在（install 期装载宿主 CL 的只读回显）。
 * 3. `notifyDeleted` 仍真的调宿主通知链（`XposedHelpers.callMethod(s4, "b", 5, s4, username)`），
 *    防「把整个方法体改成空壳」这种假绿。
 *
 * 变异映射（每处生产变异都须让本文件变红）：
 * - 在 `notifyDeleted` 里加 `if (!isEnabled()) return` ⇒ [notifyDeletedHasNoGconvGate] 红；
 * - 改/删 `fun hasHostLoader()` 签名 ⇒ [hasHostLoaderSignatureIntact] 红；
 * - 把 `XposedHelpers.callMethod(s4, M_S4_B, EVENT_DELETE, s4, username)` 删成空体 ⇒
 *   [notifyDeletedStillCallsPlatformNotify] 红。
 */
class HostConvDeleteInvariantTest {

    private companion object {
        const val HOST_CONV_DELETE = "app/src/main/java/com/lx/wxgroup/feature/HostConvDelete.kt"
    }

    /** 补发删除通知必须不受 gconv 开关门控（开关只决定「要不要补发」，不决定「补发时要不要跳过」）。 */
    @Test
    fun notifyDeletedHasNoGconvGate() {
        val body = functionBody("fun notifyDeleted(username: String)")
        assertTrue("notifyDeleted 方法体必须非空（取块失败会误判）", body.contains("hostCl"))
        assertTrue("notifyDeleted 内不得出现 isEnabled() 门控", "isEnabled()" !in body)
    }

    /** 宿主 CL 只读回显签名必须保留（探针 stat / 诊断依赖）。 */
    @Test
    fun hasHostLoaderSignatureIntact() {
        val code = codeLines(source())
        assertTrue("必须保留 fun hasHostLoader()", code.any { "fun hasHostLoader()" in it })
    }

    /** 补发通知仍须真的调宿主 `s4.b(5, s4, username)`（防方法体被掏空成假绿）。 */
    @Test
    fun notifyDeletedStillCallsPlatformNotify() {
        val body = functionBody("fun notifyDeleted(username: String)")
        assertTrue("必须仍调 XposedHelpers.callMethod(s4, M_S4_B, EVENT_DELETE, s4, username)",
            "XposedHelpers.callMethod(s4, M_S4_B, EVENT_DELETE, s4, username)" in body)
        // 事件码 5 = delete、第二参传 s4 自己：与宿主 s4.k 删单行同款，不得改成别的码/空串。
        val code = codeLines(source())
        assertTrue("EVENT_DELETE 必须 = 5", code.any { "EVENT_DELETE = 5" in it })
    }

    // ------------------------------------------------------ 工具（零 Android 依赖）

    private fun source(): String {
        val candidates = mutableListOf<File>()
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        for (i in 0 until 7) {
            if (dir == null) break
            candidates += File(dir, HOST_CONV_DELETE)
            candidates += File(dir, "wxgroup/$HOST_CONV_DELETE")
            dir = dir.parentFile
        }
        return candidates.firstOrNull { it.isFile }
            ?.readText(Charsets.UTF_8)
            ?: throw AssertionError("找不到源码：$HOST_CONV_DELETE（user.dir=${System.getProperty("user.dir")}）")
    }

    /** 只留代码行（去掉注释/文档行），避免 KDoc 里引用的字符串造成假绿。 */
    private fun codeLines(src: String): List<String> = src.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") }
        .toList()

    /**
     * 取以 [signature] 开头的函数块：含声明行，直到大括号配平，以 120 行兜底防跑飞。
     * 起点是 `fun` 行 ⇒ 上方 KDoc 不计入块内（避免注释里的字符串造成假绿）。
     */
    private fun functionBody(signature: String): String {
        val lines = source().lineSequence().toList()
        val start = lines.indexOfFirst { it.trimStart().startsWith(signature) }
        assertTrue("未找到函数：$signature", start >= 0)
        val sb = StringBuilder()
        var depth = 0
        var sawBrace = false
        var count = 0
        for (i in start until lines.size) {
            if (count++ >= 120) break
            val line = lines[i]
            sb.append(line).append('\n')
            for (c in line) {
                if (c == '{') {
                    depth++
                    sawBrace = true
                } else if (c == '}') {
                    depth--
                }
            }
            if (sawBrace && depth <= 0) break
        }
        return sb.toString()
    }
}
