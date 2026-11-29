package com.lx.wxgroup.probe

import com.lx.wxgroup.feature.HostConvDelete
import java.util.concurrent.atomic.AtomicBoolean

/**
 * R70 动作 D：payload 变异探针（`--es op gconvdel --es sub empty|missing|stat`）。
 *
 * ⛔ **非只读、主动注入、会改宿主状态、禁连发**：本模块自身不写库，但 `notifyDeleted(payload)`
 * 会反射 `s4.b(5, s4, payload)` 投递宿主事件总线，`empty` 的空串可能触发宿主
 * `p3.N=true + i3.r(null,1)` 全清分支（UI 缓存全量重置 / 置顶重排）。事件投递不可逆，急停只能
 * 拦后续发送。因此 empty 与 missing 各自**只发一次**，重复调用返回 `already fired` 行，
 * 绝不第二次投递；每次调用返回带时间戳的 `GCONV_DEL ...` 行，由 EntryReceiver 统一 `LogX.i`
 * （本类不直接 LogX，与 GroupConvProbe 同款，一行一个事实）。
 *
 * ⛔ **刻意绕过生产 gate，这是设计、非 bug**：生产开关 `chat.gconv_delete_notify && chat.gconv_enabled`
 * 只在调用方 `GroupConvStore` 处检查，`HostConvDelete.notifyDeleted` 本身没有 `isEnabled()`；
 * 本探针直接调它，关开关拦不住本探针事件。`stat` 的 `installed` 回显
 * `HostConvDelete.hasHostLoader()`，用于排除 `hostCl == null` 时「无副作用其实是没发出去」的假阴性。
 *
 * 纯函数 [payloadFor] / [handles] 是 JVM 单测 seam：不实例化 Xposed 类即可锁定 payload 映射与
 * op 分派；[run] 只消费 [payloadFor] 的返回值，不在别处复写 payload 字面量。
 */
object GconvDeleteProbe {

    private const val TAG = "GCONV_DEL"

    /** 两个独立的一次性闸门：compareAndSet(false, true) 成功才投递，重复调用一律拒绝。 */
    private val emptyFired = AtomicBoolean(false)
    private val missingFired = AtomicBoolean(false)

    /** op 分派纯函数：仅 `gconvdel` 命中，供 EntryReceiver 早退接线判定。 */
    fun handles(op: String?): Boolean = op == "gconvdel"

    /** payload 纯函数：empty → 空串；missing → 确定不存在的 username；其它 → null。 */
    fun payloadFor(sub: String?): String? = when (sub) {
        "empty" -> ""
        "missing" -> "wxgrp__probe_missing__"
        else -> null
    }

    /** 返回给 EntryReceiver 逐行 LogX.i 的事实行（自带 GCONV_DEL 前缀 + 时间戳）。 */
    fun run(sub: String?): List<String> {
        val t = System.currentTimeMillis()
        if (sub == "stat") {
            val installed = HostConvDelete.hasHostLoader()
            val fired = emptyFired.get() || missingFired.get()
            val armed = installed && !fired
            return listOf(
                "$TAG t=$t stat installed=$installed",
                "$TAG t=$t stat armed=$armed",
                "$TAG t=$t stat fired=$fired"
            )
        }
        val payload = payloadFor(sub)
        if (payload == null) {
            return listOf("$TAG t=$t sub=$sub unknown (only empty|missing|stat)")
        }
        val gate = if (sub == "empty") emptyFired else missingFired
        if (!gate.compareAndSet(false, true)) {
            return listOf("$TAG t=$t sub=$sub already fired (one-shot, 禁连发)")
        }
        HostConvDelete.notifyDeleted(payload)
        return listOf("$TAG t=$t sub=$sub FIRED payloadLen=${payload.length} (主动注入 event=5, 禁连发)")
    }
}
