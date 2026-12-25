package com.wangzan101.mika.core.shell

/** 从系统配对窗口上读到的配对码和端口;没读到或有歧义时为 null。 */
data class PairingScreenReading(val code: String?, val port: Int?)

/** 用读到的码去配对;[port] 为空时用找到的配对端口。 */
data class PairingAttempt(val code: String, val port: Int?)

/**
 * 从一个窗口的全部文字里认出配对码和「IP:端口」。只看文字的样子,不靠控件 id、界面语言或某种布局:
 * 配对码是整段文字恰好 6 位数字(中间可以有空格);端口取「IPv4:端口」或「[IPv6]:端口」里冒号后的数字。
 *
 * 窗口里同时有「配对码」这种标题时按标题定位:标题下面第一个六位数是码,码后面第一个「IP:端口」是配对端口。
 * 这一步是为了扛住系统把配对弹窗和它下面那页(也有一个「IP 地址和端口」,是连接端口)放进同一棵树里读的情况:
 * 那时整窗口有两个端口,按老规矩会判成「有歧义」而白等。
 *
 * 没有标题可依时仍是老规矩:同一窗口里出现两个不同的码或端口就当没读到,宁可退回让用户手动填。
 */
object PairingScreen {
    private val CODE = Regex("""\d{6}""")
    private val IPV4_PORT = Regex("""(?<![\w.:])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3}):(\d{1,5})(?![\w.:])""")
    private val IPV6_PORT = Regex("""\[[0-9A-Fa-f]*:[0-9A-Fa-f:.]*(?:%[\w.]+)?]:(\d{1,5})(?![\w.:])""")

    /** 「Wi-Fi pairing code」「WLAN 配对码」「Pairing code」这类标题。 */
    private val LABEL = Regex("""(?i)(pairing\s*code|配对码)""")

    fun read(texts: List<String>): PairingScreenReading =
        readLabeled(texts) ?: readStrict(texts)

    /** 这扇窗口看起来是不是配对弹窗(有「配对码」这类标题)。给读不到码时去别的进程找窗口用。 */
    fun looksLikePairing(texts: List<String>): Boolean = texts.any { LABEL.containsMatchIn(it) }

    /** 有「配对码」标题时按标题定位,标题和码凑不齐就返回 null 让上层退回老规矩。 */
    private fun readLabeled(texts: List<String>): PairingScreenReading? {
        val label = texts.indexOfFirst { LABEL.containsMatchIn(it) }
        if (label < 0) return null
        val codeAt = (label + 1 until texts.size).firstOrNull { codeOf(texts[it]) != null } ?: return null
        val code = codeOf(texts[codeAt]) ?: return null
        // 码后面先找:对话框里「IP 地址和端口」就在码下面
        val after = (codeAt + 1 until texts.size).asSequence().flatMap { ports(texts[it]).asSequence() }.firstOrNull()
        // 再往标题和码之间找
        val between = (label until codeAt).reversed().asSequence()
            .flatMap { ports(texts[it]).asSequence() }.firstOrNull()
        // 最后才看标题上面的:个别机型把「IP 地址和端口」放在标题前面
        val above = (0 until label).reversed().asSequence()
            .flatMap { ports(texts[it]).asSequence() }.firstOrNull()
        return PairingScreenReading(code, after ?: between ?: above)
    }

    private fun readStrict(texts: List<String>): PairingScreenReading {
        val codes = texts.mapNotNull(::codeOf).toSet()
        val ports = texts.flatMap(::ports).toSet()
        return PairingScreenReading(codes.singleOrNull(), ports.singleOrNull())
    }

    private fun codeOf(text: String): String? =
        text.filterNot { it.isWhitespace() }.takeIf { CODE.matches(it) }

    private fun ports(text: String): List<Int> {
        val v4 = IPV4_PORT.findAll(text)
            .filter { m -> (1..4).all { m.groupValues[it].toInt() <= 255 } }
            .map { it.groupValues[5] }
        val v6 = IPV6_PORT.findAll(text).map { it.groupValues[1] }
        return (v4 + v6).mapNotNull { p -> p.toIntOrNull()?.takeIf { it in 1..65535 } }.toList()
    }

    /**
     * 该不该拿读到的码去配对:有码、有端口(屏上读到,或已找到配对窗口)、这个码没试过,
     * 而且助手正等着配对(不在配对中、没有已经好了)。码不对时同一个码不会再试,等配对窗口换新码。
     */
    fun attempt(reading: PairingScreenReading, portFound: Boolean, status: BuiltinShellStatus, tried: Set<String>): PairingAttempt? {
        val code = reading.code ?: return null
        if (code in tried) return null
        if (reading.port == null && !portFound) return null
        val waiting = when (status) {
            BuiltinShellStatus.NotPaired, BuiltinShellStatus.WirelessDebuggingOff -> true
            // 电脑/USB 启动的助手停了以后，用户明确打开配对弹窗时也允许配对，
            // 否则会一直卡在 RunUsbCommand，永远起不来无线调试助手。
            is BuiltinShellStatus.Failed -> status.reason.duringPairing ||
                status.fix == BuiltinShellFix.RePair || status.fix == BuiltinShellFix.RunUsbCommand
            BuiltinShellStatus.Connecting, BuiltinShellStatus.Running -> false
        }
        return if (waiting) PairingAttempt(code, reading.port) else null
    }
}
