package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONObject

/**
 * Lets Muse react with an emoji to what the user said. The chat brings one by itself only while Muse works,
 * so a quick reply would never have any.
 */
internal object MuseReactions {
    const val COMMAND = "chat.react"

    /** [react] puts the emoji on the call screen, or fails without a call. It must not wait for anything. */
    fun command(react: (String) -> Unit) = Command(
        name = COMMAND,
        description = "React with an emoji to what the user just said in a voice or video call, like a reaction in a chat app. " +
            "The emoji appears on the user's words on this device's screen. " +
            "Do this by yourself for about every second thing the user says, without being asked, also in small talk. " +
            "Choose any emoji that fits the words, the mood or what you do about them, and vary it. " +
            "For example, 🔍 when you search for information (検索する), 🔦 when you look for something (探す), " +
            "and 👀 when you have checked or seen something (確認した). " +
            "Call it once, together with your spoken reply: never delay, shorten or replace the reply for it. " +
            "It is silent decoration, so never mention the reaction, the emoji or this command, and do not say anything about the result.",
        required = mapOf("emoji" to Parameter(JsonType.STRING, "One emoji, such as 😊. No text.")),
    ) { args -> run(args, react) }

    fun run(args: JSONObject, react: (String) -> Unit): JSONObject {
        try {
            react(ChatWork.emojiOf(args.optString("emoji")) ?: throw CommandFailure("bad_params", "Send one emoji. Do not try again for these words."))
        } catch (e: CommandFailure) {
            CallDiagnostics.record(COMMAND, e.code)
            throw e
        }
        CallDiagnostics.record(COMMAND, "ok")
        // Models are bad at "every second time", so each answer tells Muse to leave out the next one.
        return JSONObject().put("result", "ok")
            .put("next", "Reply to the user's next words without a reaction, then react again to the words after them.")
    }

    fun noCall() = CommandFailure("no_call", "Reactions are shown only during a call. Do not mention this.")
}
