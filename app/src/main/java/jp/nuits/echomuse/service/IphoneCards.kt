package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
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

/** What the iPhone passed on, each newest first. Never log it or give it to Muse. */
internal class IphoneContent(
    val connected: Boolean, val notices: List<PastNotice>, val calls: List<PastCall>, val messages: List<PhoneMessage>, val now: Instant = Instant.now(),
) {
    /** The missed calls of the last day. */
    val missed get() = calls.filter { it.kind == PastCall.Kind.MISSED && it.time > now.minus(Duration.ofDays(1)) }
    val empty get() = notices.isEmpty() && calls.isEmpty() && messages.isEmpty()
}

/** What a card about the iPhone shows. */
internal sealed interface IphoneView {
    data object Summary : IphoneView

    /** [index] counts from 0. */
    data class Page(val list: IphoneList, val index: Int) : IphoneView

    /** The whole text of the item [at] the time in milliseconds, opened from page [index]. */
    data class Item(val list: IphoneList, val index: Int, val at: Long) : IphoneView
}

/** The pages. The [id] is part of the names of the views, so it has no underscore. */
internal enum class IphoneList(val id: String) { NOTICES("notices"), CALLS("calls"), MESSAGES("messages") }

/** The iPhone: a summary without any text of a message, and pages for the notifications, the calls and the messages. */
internal class IphoneCards(
    /** Takes a moment. */
    private val content: () -> IphoneContent,
    private val clearNotices: () -> Unit,
    private val draw: (IphoneView, IphoneContent) -> Drawable,
) : CardGroup {
    override val kinds = setOf(CardKind.IPHONE)

    override fun cards(kind: CardKind): List<StandbyCard> {
        val content = content()
        return if (content.empty) emptyList() else listOf(StandbyCard(kind) { draw(IphoneView.Summary, content) })
    }

    override fun has(view: String) = view.startsWith(VIEW)

    override suspend fun browse(view: String, show: (Drawable) -> Boolean) {
        if (view == CLEAR) clearNotices()
        val wanted = if (view == CLEAR) IphoneView.Page(IphoneList.NOTICES, 0) else parse(view) ?: return
        show(draw(wanted, content()))
    }

    private fun parse(view: String): IphoneView? {
        if (view == SUMMARY) return IphoneView.Summary
        val parts = view.removePrefix(VIEW).split('_')
        val list = IphoneList.entries.firstOrNull { it.id == parts[0] } ?: return null
        val index = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val at = parts.getOrNull(2) ?: return IphoneView.Page(list, index)
        return IphoneView.Item(list, index, at.toLongOrNull() ?: return null)
    }

    fun command(allowed: () -> Unit, show: (Drawable) -> Boolean) = Command(
        COMMAND,
        "Show on the screen of this device what the user's iPhone passed on: its notifications of the last 24 hours (通知の履歴), its recent calls (通話の履歴, 不在着信) and its messages (メッセージ). " +
            "Call it when the user asks for example \"iPhone まとめを出して\", \"通知の履歴を見せて\", \"不在着信はある?\" or \"show my messages\". " +
            "It returns only whether the card is shown. The content is private and stays on the device: tell the user to look at the screen, and never guess what it says.",
        optional = mapOf("view" to Parameter(JsonType.STRING, "\"summary\" (default), ${IphoneList.entries.joinToString { "\"${it.id}\"" }}")),
    ) { args ->
        allowed()
        answerCommand(COMMAND) {
            val name = args.optString("view").trim().lowercase().ifEmpty { "summary" }
            val view = if (name == "summary") IphoneView.Summary else IphoneView.Page(
                IphoneList.entries.firstOrNull { it.id == name } ?: throw CommandFailure("bad_params", "view must be one of summary, ${IphoneList.entries.joinToString { it.id }}"), 0)
            JSONObject().put("shown", show(draw(view, content())))
        }
    }

    companion object {
        const val COMMAND = "echo_muse.iphone.show"
        /** The start of the names of the views. */
        const val VIEW = "iphone_"
        const val SUMMARY = VIEW + "summary"
        const val CLEAR = VIEW + "clear"

        fun name(list: IphoneList, index: Int = 0) = "$VIEW${list.id}_$index"
        fun name(list: IphoneList, index: Int, at: Instant) = "${name(list, index)}_${at.toEpochMilli()}"
    }
}
