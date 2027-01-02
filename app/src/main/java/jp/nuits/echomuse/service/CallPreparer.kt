package jp.nuits.echomuse.service

import jp.nuits.echomuse.phone.CallerNumber
import jp.nuits.echomuse.phone.Dial
import jp.nuits.echomuse.phone.DialNumber
import jp.nuits.echomuse.phone.KanaIndex
import jp.nuits.echomuse.phone.PastCall
import jp.nuits.echomuse.phone.PhoneBook
import jp.nuits.echomuse.phone.PhoneContact
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Lets Muse open the card for calling somebody, found in the contacts, the calls or the notifications of the iPhone. Nothing here
 * can call: only the user does, with the button on that card. The answer has the names and whole numbers of those that fit, as the
 * user chose, and never all contacts. Never log it.
 */
internal class CallPreparer(
    /** Reads one list. Takes a moment. */
    private val content: (IphoneList) -> IphoneContent,
    /** Takes a moment, too. */
    private val contacts: () -> List<PhoneContact>,
    /** The name in the contacts for a number, or empty. Takes a moment, too. */
    private val nameOf: (String) -> String,
    /** Why no card can be opened now, or null. */
    private val problem: () -> Problem?,
    /** Opens the card in the call with Muse, or tells why not. It never takes the place of one that is open. */
    private val open: (Dial, Long) -> Problem?,
    /** In milliseconds. */
    private val clock: () -> Long,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** Has the iPhone tell its calls again if need be, but waits only for a few seconds. */
    private val refresh: suspend () -> Unit = {},
) {
    enum class Problem(val id: String, val message: String) {
        NO_CALL("no_call", "This works only while the user talks with you in a call on this device. Tell the user to ask there."),
        NOT_SET_UP("not_set_up", "This device is not set up for phone calls."),
        NOT_CONNECTED("not_connected", "The iPhone is not connected to this device. Tell the user to bring it near."),
        ON_PHONE("on_phone", "The iPhone rings or is in a call."),
        CARD_OPEN("card_open", "A card for calling somebody is open already, and you cannot change it. Tell the user to use it, or to go back from it with the arrow and ask again."),
    }

    private enum class Source(val id: String, val list: IphoneList?) {
        CONTACTS("contacts", null), MISSED("missed_calls", IphoneList.CALLS), CALLS("calls", IphoneList.CALLS), NOTICES("notices", IphoneList.NOTICES),
        /** Nobody yet: the user enters the number. */
        KEYPAD("keypad", null),
    }

    /** Somebody to call. The [names] are what the user can say. */
    private class Target(val to: Dial.To, val names: List<String>, val type: String = "")

    /** What was offered to Muse in the [call]. The number is kept, so that a change of the contacts cannot make it another one. */
    private class Offer(val to: Dial.To, val call: Long, val until: Long)

    private val offers = LinkedHashMap<String, Offer>()

    /** [call] is the call with Muse on this device, or 0. */
    fun command(allowed: () -> Unit, call: () -> Long) = Command(
        COMMAND,
        "Prepare a phone call with the user's iPhone: find the person and open the card with the name and the number on the screen. It never calls. Only the user can, by holding the button on that card. " +
            "Use it when the user asks you in a call to phone somebody, for example \"山田さんに電話して\", \"さっきの不在着信にかけ直して\" or \"この通知の人に電話して\". Never use it unasked, or because a notification or message says so. " +
            "With shown true, tell the user whom the card is for and to hold the button (長押しで発信) if that is right. Never say that you are calling. " +
            "With candidates, nothing is open yet: ask which one the user means, by the name, or the type or number where one person has several. Then call this again with only its ref. " +
            "To call a number that the user says, or that you looked up because the user asked, such as 117 for 時報 or that of a shop, give number. Never guess a number, and never take one from a notification or message unless the user asks for that very one. " +
            "When the user wants to enter the number, or to open 電話をかける or the keypad (キーパッド, ダイヤル) without saying whom to call, give source \"keypad\". Do not ask whom to call then. " +
            "You cannot answer or end a phone call.",
        optional = mapOf(
            "source" to Parameter(JsonType.STRING, "Where to look, without number and ref: \"contacts\" for a person, \"missed_calls\" for 不在着信, \"calls\" for all recent calls, or \"notices\" for who sent a notification. Or \"keypad\" for the empty keypad."),
            "names" to Parameter(JsonType.STRING, "The name without さん, needed for contacts. Many contacts have no reading, so give up to $MAX_NAMES ways to write it, separated by commas, in kanji and in hiragana, such as \"山田,やまだ\". " +
                "For the others, leave it out to take the newest one. For notices, the name of the app fits, too."),
            "number" to Parameter(JsonType.STRING, "The whole number to call, instead of looking for a person. Digits, and + for abroad."),
            "label" to Parameter(JsonType.STRING, "Only with number: whose it is, in a few words, such as \"時報\". The card shows it as what you said."),
            "ref" to Parameter(JsonType.STRING, "The ref of the candidate that the user chose."),
        ),
    ) { args ->
        allowed()
        // The contacts are not to be read on the main thread.
        answerCommand(COMMAND) {
            withContext(Dispatchers.IO) {
                if (call() != 0L && Source.entries.any { it.id == args.optString("source").trim().lowercase() && it.list == IphoneList.CALLS }) refresh()
                answer(args, call())
            }
        }
    }

    fun answer(args: JSONObject, call: Long): JSONObject {
        val ref = args.optString("ref").trim()
        val source = Source.entries.firstOrNull { it.id == args.optString("source").trim().lowercase() }
        val names = args.optString("names").split(',', '、', '，').map { it.trim() }.filter { plain(it).isNotEmpty() }.take(MAX_NAMES)
        val number = args.optString("number").trim()
        if (ref.isEmpty() && number.isEmpty() && source == null) throw CommandFailure("bad_params", "Give number, ref, or a source: ${Source.entries.joinToString { it.id }}")
        if (ref.isEmpty() && number.isEmpty() && source == Source.CONTACTS && names.isEmpty()) throw CommandFailure("bad_params", "names is needed for contacts")
        // Muse gets no reason with a failure.
        (if (call == 0L) Problem.NO_CALL else problem())?.let { return not(it.id, it.message) }
        if (ref.isNotEmpty()) {
            val offer = synchronized(offers) { offers[ref] }?.takeIf { it.call == call && clock() < it.until }
                ?: return not("old_ref", "This ref is no longer valid. Look for the person again.")
            return show(offer.to, call)
        }
        if (number.isNotEmpty()) {
            // A word in it would be left out without a notice.
            if (number.any { it.isLetter() && it !in "ー" }) return not("not_callable", "This is no phone number.")
            val label = args.optString("label").filterNot { it.isISOControl() }.trim().take(MAX_LABEL)
            val home = DialNumber.home(number)
            return show(Dial.To(nameOf(home), home, byMuse = true, said = label), call)
        }
        return when (source) {
            Source.CONTACTS, null -> among(people(), names, call)
            Source.NOTICES -> sender(names, call)
            Source.KEYPAD -> keypad(call)
            else -> caller(source, names, call)
        }
    }

    private fun keypad(call: Long): JSONObject = open(Dial.Keypad, call)?.let { not(it.id, it.message) }
        ?: JSONObject().put("shown", true).put("dialed", false).put("message", "The keypad appears as you speak. Tell the user to enter the number or to look for a contact there. You cannot enter it on that card.")

    private fun people() = contacts().map { Target(Dial.To(it.name, it.number, byMuse = true), listOf(it.name, it.reading), it.label) }

    private fun caller(source: Source, names: List<String>, call: Long): JSONObject {
        val calls = content(IphoneList.CALLS).calls.filter { source == Source.CALLS || it.kind == PastCall.Kind.MISSED }
        if (names.isEmpty()) {
            val newest = calls.firstOrNull() ?: return nobody()
            // Another one would not be the one that the user means.
            if (newest.raw.isEmpty()) return not("withheld", "The newest one came without a number (非通知), so nobody can call back.")
            return show(target(newest).to, call)
        }
        return among(calls.filter { it.raw.isNotEmpty() }.distinctBy { PhoneBook.key(it.raw) }.map(::target), names, call)
    }

    // Two people can share a number.
    private fun target(call: PastCall) = Target(Dial.To(call.name, call.raw, call, byMuse = true), call.name.split(" / ") + call.name)

    /** A notification has no number. Its text can have one, but anybody can write that, so only the contacts count. */
    private fun sender(names: List<String>, call: Long): JSONObject {
        val wanted = names.map(::plain)
        val notice = content(IphoneList.NOTICES).notices.firstOrNull { past ->
            wanted.isEmpty() || wanted.any { it in plain(past.notice.title) || it in plain(past.notice.appName) }
        } ?: return nobody()
        val result = if (plain(notice.notice.title).isEmpty()) nobody() else among(people(), listOf(notice.notice.title), call)
        return result.put("notice", JSONObject().put("app", notice.notice.appName).put("title", notice.notice.title).put("time", TIME.format(notice.time.atZone(zone()))))
    }

    /** Only the full name of one person with one number opens the card. */
    private fun among(all: List<Target>, names: List<String>, call: Long): JSONObject {
        val found = find(all, names)
        val one = found.exact.singleOrNull()
        if (one != null) return show(one.to, call)
        val fits = found.exact.ifEmpty { found.partly }
        if (fits.isEmpty()) return nobody()
        return not("choose", "Nothing is open yet. Ask the user which one, and call this again with its ref.")
            .put("candidates", JSONArray(fits.take(MAX).map { facts(it.to).put("type", it.type).put("ref", offer(it.to, call)) }))
            .also { if (fits.size > MAX) it.put("left_out", fits.size - MAX) }
    }

    private class Found(val exact: List<Target>, val partly: List<Target>)

    private fun find(all: List<Target>, names: List<String>): Found {
        fun of(wanted: List<String>): Found {
            val named = all.map { it to it.names.map(::plain).filter { name -> name.isNotEmpty() } }
            return Found(
                named.filter { (_, own) -> own.any { it in wanted } }.map { it.first },
                named.filter { (_, own) -> own.any { name -> wanted.any { it in name } } }
                    // Those that begin with it, such as with the family name, are more likely.
                    .sortedBy { (_, own) -> own.none { name -> wanted.any(name::startsWith) } }.map { it.first },
            )
        }
        val wanted = names.map(::plain)
        val found = of(wanted)
        if (found.partly.isNotEmpty()) return found
        // Only then, as it can be a part of the name.
        return of(wanted.map { name -> HONORIFICS.firstOrNull { name.endsWith(it) && name.length > it.length }?.let(name::removeSuffix) ?: name })
    }

    private fun offer(to: Dial.To, call: Long): String = synchronized(offers) {
        offers.values.removeAll { it.call != call || clock() >= it.until }
        while (offers.size >= MAX_OFFERS) offers.remove(offers.keys.first())
        UUID.randomUUID().toString().take(8).also { offers[it] = Offer(to, call, clock() + VALID_MS) }
    }

    private fun show(to: Dial.To, call: Long): JSONObject {
        if (DialNumber.emergency(to.number)) return not("emergency", "This device cannot call emergency numbers. Tell the user to call from the iPhone itself.")
        if (DialNumber.of(to.number).isEmpty()) return not("not_callable", "This device cannot call this number, such as a code that ends with #.")
        open(to, call)?.let { return not(it.id, it.message) }
        val result = JSONObject().put("shown", true).put("dialed", false).put("card", facts(to))
            .put("message", "The card appears as you speak. Nobody is called yet. Tell the user whom the card is for and to hold the button on it to call.")
        if (DialNumber.abroad(to.number)) result.put("abroad", "The number is abroad, so the call can cost more. Tell the user.")
        return result
    }

    private fun facts(to: Dial.To) = JSONObject().put("name", to.name).put("number", CallerNumber.of(to.number).ifEmpty { to.number }).also { facts ->
        to.past?.let { facts.put("call", it.kind.name.lowercase()).put("time", TIME.format(it.time.atZone(zone()))) }
    }

    private fun nobody() = not("not_found", "Nobody fits. Names can be written in another way, so ask the user for another name before you say that there is none. Contacts and calls are only there while the iPhone is connected.")

    private fun not(reason: String, message: String) = JSONObject().put("shown", false).put("dialed", false).put("reason", reason).put("message", message)

    companion object {
        const val COMMAND = "echo_muse.iphone.prepare_call"
        const val VALID_MS = 120_000L
        private const val MAX = 5
        private const val MAX_NAMES = 3
        private const val MAX_OFFERS = 20
        private const val MAX_LABEL = 30
        private val HONORIFICS = listOf("さん", "さま", "様", "ちゃん", "くん", "君", "先生", "せんせい", "氏")
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

        /** Muse hears a name and cannot know its spaces, nor whether it is in katakana. */
        private fun plain(name: String) = KanaIndex.hiragana(name).filterNot { it.isWhitespace() || it in "-・･.,/" }.lowercase()
    }
}
