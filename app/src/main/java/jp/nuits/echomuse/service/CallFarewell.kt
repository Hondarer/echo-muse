package jp.nuits.echomuse.service

import java.text.Normalizer

/**
 * Decides when a call ends after the user said goodbye.
 * In voice calls Muse asks the device to end the call, but that can take long. Video calls have no such notice.
 */
internal class CallFarewell {
    private var saidAt: Long? = null
    private var spokeAt = 0L
    private var leftAt: Long? = null

    /** The user said goodbye and the call is about to end. */
    val pending @Synchronized get() = saidAt != null

    /** Muse has answered the goodbye. Only the short silence before the end is left. */
    val answered @Synchronized get() = saidAt.let { it != null && spokeAt >= it }

    /** Call for each line of the user. Anything but a goodbye keeps the call open. */
    @Synchronized
    fun heard(text: String, nowMs: Long): Boolean {
        // The text of what led to [leave] can arrive after it.
        if (saidAt != null && leftAt.let { it != null && nowMs - it < LATE_TEXT_MS }) return false
        leftAt = null
        saidAt = if (isFarewell(text)) nowMs else null
        return saidAt != null
    }

    /** Muse says that the user wants to end the call, in words that are no goodbye. */
    @Synchronized
    fun leave(nowMs: Long) {
        saidAt = nowMs
        leftAt = nowMs
    }

    /**
     * Call for each sound level of the call. Returns true once, when the call can end.
     * What the microphone hears after the reply does not matter. [complete] tells that the reply has no more sentences.
     */
    @Synchronized
    fun ended(speaking: Boolean, complete: Boolean, nowMs: Long): Boolean {
        if (speaking) spokeAt = nowMs
        val said = saidAt ?: return false
        if (speaking) return false
        val done = if (spokeAt < said) nowMs - said >= NO_REPLY_MS
            else nowMs - spokeAt >= if (complete) LINGER_MS else PAUSE_MS
        if (done) saidAt = null
        return done
    }

    companion object {
        /** How long the call screen stays after the last word of Muse, however the call ends. */
        const val LINGER_MS = 1_000L
        /** Longer than the pauses between the sentences of a reply. */
        const val PAUSE_MS = 1_500L
        const val NO_REPLY_MS = 8_000L
        const val LATE_TEXT_MS = 3_000L

        private val clauseEnd = Regex("""[\p{P}\p{S}\n&&[^'’〜~]]+""")
        private const val NAME = "(もふ[こ子]|みゅう?ず|muse)(ちゃん|さん)?"
        private val name = Regex(NAME)
        /** Clear enough at the end of any sentence. */
        private val atEnd = Regex(
            ".*(ばいばい|さよう?なら|じゃあ?ね|またね|goodbye|byebye|bye|byenow|goodnight)ね?($NAME)?",
        )
        /** Common words that say goodbye only when they stand alone. */
        private val alone = Regex(
            "(ありがとう(ございました)?|もう|それでは|では|それじゃあ?|じゃあ?)*" +
                "(おやすみ(なさい)?|お休みなさい|(では|じゃあ?)また|また(明日|あした|後で|あとで|今度|こんど|来週)|" +
                "(ok|okay|thanks|thankyou)?seeyou(later|soon|tomorrow|again)?)ね?($NAME)?",
        )

        fun isFarewell(text: String): Boolean {
            val normal = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().trim()
            if (normal.endsWith('?')) return false
            val clauses = normal.split(clauseEnd).map(::plain).filter { it.isNotEmpty() }
            val last = clauses.lastOrNull { !name.matches(it) } ?: return false
            return atEnd.matches(last) || alone.matches(last)
        }

        /** Hiragana without spaces and lengthened vowels, so that spellings such as バイバ〜イ are the same. */
        private fun plain(clause: String) = buildString {
            for (ch in clause) when {
                ch == 'ー' || !ch.isLetterOrDigit() -> Unit
                ch in 'ァ'..'ヶ' -> append(ch - 0x60)
                else -> append(ch)
            }
        }
    }
}
