package jp.nuits.echomuse.service

import java.text.Normalizer

/**
 * Decides when a call ends after the user said goodbye, or after Muse asked to end it.
 * In voice calls Muse asks the device to end the call, but that can take long. Video calls have no such notice.
 */
internal class CallFarewell {
    private var saidAt: Long? = null
    private var spokeAt = 0L
    private var leftAt: Long? = null
    /** Muse itself wants to end the call, with [MuseEnd.COMMAND]. */
    private var museEnds = false
    /** What the user began to say after that and before Muse answered, [ANY] if the call does not tell. */
    private var newItem: String? = null
    /** When Muse last worked, or the user's new words were awaited, before the end. */
    private var heldAt = 0L

    /** The user said goodbye and the call is about to end. */
    val pending @Synchronized get() = saidAt != null

    /** Muse has answered the goodbye. Only the short silence before the end is left. */
    val answered @Synchronized get() = saidAt.let { it != null && spokeAt >= it }

    /** Whether Muse asked for the end that is pending, or for the last one. */
    val byMuse @Synchronized get() = museEnds

    /** Call for each line of the user. Anything but a goodbye keeps the call open. */
    @Synchronized
    fun heard(text: String, nowMs: Long): Boolean {
        // Without items, the next line is what the user began after Muse asked to end the call.
        if (newItem == ANY) return decide(text)
        // The text of what led to [leave] can arrive after it.
        if (saidAt != null && leftAt.let { it != null && nowMs - it < LATE_TEXT_MS }) return false
        leftAt = null
        if (!isFarewell(text)) clear()
        else {
            if (saidAt == null) museEnds = false
            saidAt = nowMs
        }
        return saidAt != null
    }

    /** Muse says that the user wants to end the call, in words that are no goodbye. With [byMuse], Muse wants to end it itself. */
    @Synchronized
    fun leave(nowMs: Long, byMuse: Boolean = false) {
        clear()
        saidAt = nowMs
        leftAt = nowMs
        museEnds = byMuse
    }

    /** Muse has said its last words in a call in which the user could not talk. Only the short silence before the end is left. */
    @Synchronized
    fun spoke(nowMs: Long) {
        leave(nowMs, byMuse = true)
        spokeAt = nowMs
    }

    /**
     * The user begins to say [item], or something if the call does not tell items. After Muse asked to end the call and before
     * it answered, that holds the end until the text of it, see [said].
     */
    @Synchronized
    fun began(item: String?) {
        val said = saidAt ?: return
        if (museEnds && spokeAt < said) newItem = item ?: ANY
    }

    /** The text of [item] from the call itself. Only what [began] after Muse asked to end the call counts. */
    @Synchronized
    fun said(item: String, text: String) {
        if (newItem == item) decide(text)
    }

    /** What the user began after Muse asked to end the call keeps it open, unless it is a goodbye or nothing. */
    private fun decide(text: String): Boolean {
        newItem = null
        val goodbye = isFarewell(text)
        if (text.isNotBlank() && !goodbye) clear()
        return goodbye && saidAt != null
    }

    private fun clear() {
        saidAt = null
        museEnds = false
        newItem = null
        heldAt = 0L
    }

    /**
     * Call for each sound level of the call. Returns true once, when the call can end.
     * What the microphone hears after the reply does not matter.
     * If Muse asked to end the call, it waits while Muse is [busy], so that no last words are cut off.
     */
    @Synchronized
    fun ended(speaking: Boolean, nowMs: Long, busy: Boolean = false): Boolean {
        if (speaking) spokeAt = nowMs
        val said = saidAt ?: return false
        if (speaking) return false
        if (museEnds && (busy || newItem != null) && nowMs - said < HOLD_MS) {
            heldAt = nowMs
            return false
        }
        val done = if (spokeAt < said) nowMs - maxOf(said, heldAt) >= NO_REPLY_MS
            else nowMs - spokeAt >= LINGER_MS
        if (done) {
            saidAt = null
            newItem = null
        }
        return done
    }

    companion object {
        /**
         * How long the call screen stays after the last word of Muse, however the call ends.
         * Longer than the pauses between the sentences of a reply.
         */
        const val LINGER_MS = 1_500L
        const val NO_REPLY_MS = 8_000L
        const val LATE_TEXT_MS = 3_000L
        /** How long the end that Muse asked for waits for its work and for what the user began to say. */
        const val HOLD_MS = 20_000L
        private const val ANY = ""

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
