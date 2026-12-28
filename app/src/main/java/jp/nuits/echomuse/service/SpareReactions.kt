package jp.nuits.echomuse.service

/**
 * Emojis that the app itself puts on what the user said when Muse gave none. In a call, Muse rarely calls
 * [MuseReactions.COMMAND]. The words of the user decide, and an emoji from Muse always replaces such a one.
 */
internal object SpareReactions {
    private class Rule(words: String, val emojis: List<String>, val always: Boolean = false) {
        val words = Regex(words, RegexOption.IGNORE_CASE)
    }

    /** Nothing cheerful belongs on these. */
    private val grave = Regex(
        "死|亡くな|悲し|つら|辛い|苦し|痛|病気|入院|事故|怖|地震|津波|警報|避難|火事|救急|\\b(died|dead|death|sad|pain|hurts?|sick|accident|earthquake|tsunami|emergency|scared)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** The first that fits counts. Those with [Rule.always] were asked for by name, the others only take turns. */
    private val rules = listOf(
        Rule("ありがと|サンキュ|助かった|助かる|感謝|自慢|すごいでしょ|えらいでしょ|\\bthank", listOf("🐇", "🐰"), always = true),
        Rule("検索|調べ|ググ|\\b(search|look up|google)\\b", listOf("🔍"), always = true),
        Rule("探し|探す|さがし|見つけて|\\b(find|look for)\\b", listOf("🔦"), always = true),
        Rule("確認|チェック|見て|\\b(check|look at)\\b", listOf("👀"), always = true),
        Rule("おめでと|誕生日|合格|\\b(congrat|birthday)", listOf("🎉")),
        Rule("おはよ|\\bgood morning\\b", listOf("☀️")),
        Rule("おやすみ|\\bgood night\\b", listOf("🌙")),
        Rule("イラスト|描いて|絵を|\\b(draw|paint)", listOf("🎨")),
        Rule("写真|撮って|\\b(photo|picture)", listOf("📷")),
        Rule("音楽|曲|歌|\\b(music|song)", listOf("🎵")),
        Rule("ビール|お酒|乾杯|\\bbeer\\b", listOf("🍻")),
        Rule("ごはん|ご飯|食べ|料理|レシピ|おいし|美味し|\\b(eat|food|dinner|lunch|recipe)\\b", listOf("😋")),
        Rule("天気|気温|\\bweather\\b", listOf("🌤️")),
        Rule("かわいい|可愛い|大好き|\\b(cute|love)\\b", listOf("💕")),
        Rule("疲れ|眠い|\\b(tired|sleepy)\\b", listOf("🍵")),
        Rule("笑|ウケる|面白|おもしろ|\\b(lol|haha|funny)", listOf("😄")),
    )
    private val plain = listOf("😊", "👍", "✨")

    /** [bare] tells that the line before has no emoji, so that about half of them get one. [number] varies the choice. */
    fun pick(text: String, bare: Boolean, number: Int): String? {
        if (grave.containsMatchIn(text)) return null
        val rule = rules.find { it.words.containsMatchIn(text) }
        if (!bare && rule?.always != true) return null
        val emojis = rule?.emojis ?: plain
        return emojis[number % emojis.size]
    }
}
