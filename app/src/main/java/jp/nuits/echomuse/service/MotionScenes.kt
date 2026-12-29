package jp.nuits.echomuse.service

import kotlin.random.Random

/**
 * Rolls what the avatar does in a new standby clip. Left to itself, Muse tends to come back to the same few ideas.
 * The lists hold ideas for the pose, the mood and what the avatar holds. Its look always comes from the avatar.
 */
internal class MotionScenes(
    /** Gestures without anything in the hands. */
    private val gestures: List<String>,
    private val postures: List<String>,
    /** Things to hold, and what to do with them. */
    private val props: List<String>,
    private val moods: List<String>,
    private val sleeping: List<String>,
    private val bedding: List<String>,
    /** Ways to enjoy music, without and with something to hold. */
    private val musicGestures: List<String>,
    private val musicProps: List<String>,
    /** Headphones and earphones, and their colors. */
    private val earwear: List<String>,
    private val earwearColors: List<String>,
) {
    /** [key] stands for the main idea of the scene and is saved with the clip. */
    data class Scene(
        val key: String, val pose: String, val prop: String? = null, val mood: String? = null,
        /** What the avatar wears on its ears. */
        val earwear: Earwear? = null,
    )

    data class Earwear(val type: String, val color: String)

    companion object {
        /** How many of the clips with music show headphones or earphones, in percent. */
        const val EARWEAR_PERCENT = 80

        /** An idea in the words of the user. Null if there are none. Muse chooses a pose that is not named. */
        fun custom(pose: String?, prop: String?, mood: String?, anyPose: String): Scene? {
            val (first, second, third) = listOf(pose, prop, mood).map { it?.trim()?.ifEmpty { null } }
            if (first == null && second == null && third == null) return null
            return Scene("", first ?: anyPose, second, third)
        }
    }

    /** Adds headphones or earphones to most scenes with music. A prop that the user named stays the only one. */
    fun complete(kind: Motion.Kind, custom: Scene, random: Random = Random): Scene =
        if (kind == Motion.Kind.MUSIC && custom.prop == null) custom.copy(earwear = rollEarwear(random)) else custom

    private fun rollEarwear(random: Random): Earwear? =
        if (random.nextInt(100) < EARWEAR_PERCENT) Earwear(earwear.random(random), earwearColors.random(random)) else null

    /** Avoids the main ideas in [used] as long as there are others. */
    fun roll(kind: Motion.Kind, used: Set<String>, random: Random = Random): Scene {
        fun pick(name: String, list: List<String>): Pair<String, String> {
            val all = list.mapIndexed { i, text -> "$name:$i" to text }
            return all.filter { it.first !in used }.ifEmpty { all }.random(random)
        }
        if (kind == Motion.Kind.ASLEEP) {
            val (key, pose) = pick("sleep", sleeping)
            return Scene(key, pose, if (random.nextBoolean()) bedding.random(random) else null)
        }
        val music = kind == Motion.Kind.MUSIC
        val mood = moods.random(random)
        val worn = if (music) rollEarwear(random) else null
        if (random.nextBoolean()) {
            val (key, prop) = if (music) pick("music-prop", musicProps) else pick("prop", props)
            return Scene(key, postures.random(random), prop, mood, worn)
        }
        val (key, pose) = if (music) pick("music", musicGestures) else pick("gesture", gestures)
        return Scene(key, pose, mood = mood, earwear = worn)
    }
}
