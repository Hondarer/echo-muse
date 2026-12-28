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
    /** All commands of the app start with echo_muse., so that Muse can tell them from its own tools such as [CHAT_TOOL]. */
    const val COMMAND = "echo_muse.display.react"

    /** The reactions of Muse's own chat. In a call they fail with reaction_target_missing, and Muse then gave up. */
    const val CHAT_TOOL = "muse.react_to_user_message"

    /** [react] puts the emoji on the call screen, or fails without a call. It must not wait for anything. */
    fun command(react: (String) -> Unit) = Command(
        name = COMMAND,
        description = "Put your emoji reaction (絵文字リアクション) on what the user just said, on this device's screen during a voice or video call. " +
            "In a call, always use this command instead of `$CHAT_TOOL`, which fails there with reaction_target_missing. " +
            "Use it whenever the user asks for a reaction in a call, such as \"リアクションして\". It needs no message ID. " +
            "Also do it by yourself for roughly half of what the user says, without being asked, also in small talk. No need to count: react when it feels natural. " +
            "Never use it when the user says goodbye, such as \"バイバイ\" or \"またね\": answer briefly and end the call at once. " +
            "Choose any emoji that fits the words, the mood or what you do about them, and vary it. " +
            "For example, 🔍 when you search for information (検索する), 🔦 when you look for something (探す), " +
            "👀 when you have checked or seen something (確認した), and 🐇 or 🐰 for boasting (自慢) or thanks (お礼). " +
            "Call it once, together with your spoken reply: never delay, shorten or replace the reply for it. " +
            "It is silent decoration, so do not mention the reaction, the emoji or this command unless the user asks.",
        required = mapOf("emoji" to Parameter(JsonType.STRING, "One emoji, such as 😊. No text.")),
    ) { args -> run(args, react) }

    /** Muse saw only "device_error: unknown" for a [CommandFailure], so a refusal is a normal result that says why. */
    fun run(args: JSONObject, react: (String) -> Unit): JSONObject {
        try {
            react(ChatWork.emojiOf(args.optString("emoji")) ?: throw CommandFailure("bad_params", "Send one emoji."))
        } catch (e: CommandFailure) {
            CallDiagnostics.record(COMMAND, e.code)
            return JSONObject().put("shown", false).put("reason", e.message)
        }
        CallDiagnostics.record(COMMAND, "ok")
        return JSONObject().put("shown", true)
    }

    fun noCall() = CommandFailure("no_call", "No call is active. Reactions are shown only during a voice or video call.")

    fun goodbye() = CommandFailure("goodbye", "The user said goodbye. Do not react, and end the call now.")
}
