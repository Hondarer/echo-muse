package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.echomuse.phone.Dial
import jp.nuits.echomuse.phone.PastCall
import jp.nuits.echomuse.phone.PastNotice
import jp.nuits.echomuse.phone.PhoneMessage
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONObject
import java.time.Duration
import java.time.Instant

/** What the iPhone passed on, each newest first. Never log it. Muse gets it only through [IphoneHistory]. */
internal class IphoneContent(
    val connected: Boolean, val notices: List<PastNotice>, val calls: List<PastCall>, val messages: List<PhoneMessage>, val now: Instant = Instant.now(),
    /** This device can make calls with the iPhone. */
    val calling: Boolean = false,
    /** What is known about the number of a call without a name, for its row. */
    val about: (PastCall) -> String = { "" },
    /** Only for the screen. */
    val icons: AppIconSet = AppIconSet(),
    /** When the iPhone told the calls, or null if that is unknown. */
    val callsAt: Instant? = null,
) {
    /** The missed calls of the last day. */
    val missed get() = calls.filter { it.kind == PastCall.Kind.MISSED && it.time > now.minus(Duration.ofDays(1)) }
    val empty get() = IphoneList.entries.all { items(it).isEmpty() }

    fun items(list: IphoneList): List<Any> = when (list) {
        IphoneList.NOTICES -> notices
        IphoneList.CALLS -> calls
        IphoneList.MESSAGES -> messages
    }
}

/** What a card about the iPhone shows. */
internal sealed interface IphoneView {
    /** The only list that it needs, or null for all. */
    val list: IphoneList?

    data object Summary : IphoneView {
        override val list = null
    }

    /** The list, scrolled down by [offset] pixels. */
    data class Page(override val list: IphoneList, val offset: Int) : IphoneView

    /** The whole text of the item [at] the time in milliseconds, opened from the list at [offset]. */
    data class Item(override val list: IphoneList, val offset: Int, val at: Long) : IphoneView
}

/** A card about the iPhone that is on the screen. */
internal interface IphoneCard {
    /** What it shows, scrolled as it is now. */
    val view: IphoneView
    /** The calls that it was drawn with. */
    val calls: List<PastCall>
    /** The finger has let the list go, but it still moves. */
    val moving: Boolean
}

/** The pages. The [id] is part of the names of the views, so it has no underscore. */
internal enum class IphoneList(val id: String, val card: CardKind) {
    NOTICES("notices", CardKind.IPHONE_NOTICES), CALLS("calls", CardKind.IPHONE_CALLS), MESSAGES("messages", CardKind.IPHONE_MESSAGES),
}

/** The iPhone: a summary without any text of a message, and pages for the notifications, the calls and the messages. */
internal class IphoneCards(
    /** What one list needs, or everything for null. Not on the main thread. */
    private val content: (IphoneList?) -> IphoneContent,
    private val clearNotices: () -> Unit,
    /** Opens the card for calling somebody. */
    private val dial: (Dial) -> Unit = {},
    private val draw: (IphoneView, IphoneContent) -> Drawable,
) : CardGroup {
    override val kinds = setOf(CardKind.IPHONE) + IphoneList.entries.map { it.card }

    override fun cards(wanted: Set<CardKind>): List<StandbyCard> {
        if (kinds.none { it in wanted }) return emptyList()
        val content = content(null)
        val summary = if (CardKind.IPHONE in wanted && !content.empty) listOf(StandbyCard(CardKind.IPHONE) { draw(IphoneView.Summary, content) }) else emptyList()
        return summary + IphoneList.entries.filter { it.card in wanted && content.items(it).isNotEmpty() }.map { StandbyCard(it.card) { draw(IphoneView.Page(it, 0), content) } }
    }

    /** The summary, which leads to all the others. Not on the main thread. */
    fun summary(): Drawable = draw(IphoneView.Summary, content(null))

    override fun has(view: String) = view.startsWith(VIEW)

    override suspend fun browse(view: String, show: (Drawable) -> Boolean) {
        if (view == DIAL) return dial(Dial.Keypad)
        if (view.startsWith(CALL)) {
            val at = view.removePrefix(CALL).toLongOrNull()
            content(IphoneList.CALLS).calls.firstOrNull { it.time.toEpochMilli() == at }?.let { dial(Dial.To(it.name, it.raw, it)) }
            return
        }
        if (view == CLEAR) clearNotices()
        val wanted = if (view == CLEAR) IphoneView.Page(IphoneList.NOTICES, 0) else parse(view) ?: return
        show(draw(wanted, content(wanted.list)))
    }

    private fun parse(view: String): IphoneView? {
        if (view == SUMMARY) return IphoneView.Summary
        val parts = view.removePrefix(VIEW).split('_')
        val list = IphoneList.entries.firstOrNull { it.id == parts[0] } ?: return null
        val offset = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val at = parts.getOrNull(2) ?: return IphoneView.Page(list, offset)
        return IphoneView.Item(list, offset, at.toLongOrNull() ?: return null)
    }

    fun command(allowed: () -> Unit, show: (Drawable) -> Boolean) = Command(
        COMMAND,
        "Only show on the screen of this device what the user's iPhone passed on: its notifications of the last 24 hours (通知の履歴), its recent calls (通話の履歴) and its messages (メッセージ). " +
            "Call it when the user wants to look at them, for example \"iPhone ポータルを出して\", \"通知の履歴を見せて\" or \"show my messages\". The name need not match exactly: show it also for the まとめ or 一覧 of the iPhone. " +
            "It returns only whether the card is shown. To answer a question about them, such as \"さっきの通知は何?\" or \"不在着信はある?\", call ${IphoneHistory.COMMAND} instead, and never guess what they say. For the keypad (電話をかける), call ${CallPreparer.COMMAND}.",
        optional = mapOf("view" to Parameter(JsonType.STRING, "\"portal\" (default), ${IphoneList.entries.joinToString { "\"${it.id}\"" }}")),
    ) { args ->
        allowed()
        answerCommand(COMMAND) {
            val name = args.optString("view").trim().lowercase().ifEmpty { "portal" }
            val view = if (name == "portal") IphoneView.Summary else IphoneView.Page(
                IphoneList.entries.firstOrNull { it.id == name } ?: throw CommandFailure("bad_params", "view must be one of portal, ${IphoneList.entries.joinToString { it.id }}"), 0)
            JSONObject().put("shown", show(draw(view, content(view.list))))
        }
    }

    companion object {
        const val COMMAND = "echo_muse.iphone.show"
        /** The start of the names of the views. */
        const val VIEW = "iphone_"
        const val SUMMARY = VIEW + "portal"
        const val CLEAR = VIEW + "clear"
        const val DIAL = VIEW + "dial"
        private const val CALL = VIEW + "call_"

        fun name(call: PastCall) = "$CALL${call.time.toEpochMilli()}"
        fun name(list: IphoneList, offset: Int = 0) = "$VIEW${list.id}_$offset"
        fun name(list: IphoneList, offset: Int, at: Instant) = "${name(list, offset)}_${at.toEpochMilli()}"
    }
}
