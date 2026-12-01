package com.wangzan101.mika.voice

/** 把流式吐出的文字切成可以立刻合成的句子(纯函数,可单测)。 */
object SentenceSplitter {
    private const val ENDS = "。！？!?；;…\n"

    /**
     * 从 [text] 里取出完整句子,返回 (完整句子列表, 剩下的残句)。
     * 太短的残句(只有一两个字)也留着,等下一段再拼,避免每两个字合成一次。
     */
    fun split(text: String, minLength: Int = 4): Pair<List<String>, String> {
        val done = ArrayList<String>()
        var start = 0
        for (i in text.indices) {
            if (ENDS.indexOf(text[i]) >= 0) {
                val sentence = text.substring(start, i + 1).trim()
                if (sentence.isNotEmpty()) done.add(sentence)
                start = i + 1
            }
        }
        var rest = text.substring(start)
        // 残句太长(没有标点)也先合成,免得一直不出声
        if (rest.length >= 40) {
            val cut = rest.lastIndexOfAny(charArrayOf('，', ',', ' '))
            if (cut > 0) {
                done.add(rest.substring(0, cut).trim())
                rest = rest.substring(cut + 1)
            } else {
                done.add(rest.trim())
                rest = ""
            }
        }
        if (done.size > 1 && done.last().length < minLength) {
            rest = done.removeAt(done.size - 1) + rest
        }
        return done to rest
    }
}
