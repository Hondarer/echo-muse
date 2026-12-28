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
) {
    /** [key] stands for the main idea of the scene and is saved with the clip. */
    data class Scene(val key: String, val pose: String, val prop: String? = null, val mood: String? = null)

    /** Avoids the main ideas in [used] as long as there are others. */
    fun roll(asleep: Boolean, used: Set<String>, random: Random = Random): Scene {
        fun pick(kind: String, list: List<String>): Pair<String, String> {
            val all = list.mapIndexed { i, text -> "$kind:$i" to text }
            return all.filter { it.first !in used }.ifEmpty { all }.random(random)
        }
        if (asleep) {
            val (key, pose) = pick("sleep", sleeping)
            return Scene(key, pose, if (random.nextBoolean()) bedding.random(random) else null)
        }
        val mood = moods.random(random)
        if (random.nextBoolean()) {
            val (key, prop) = pick("prop", props)
            return Scene(key, postures.random(random), prop, mood)
        }
        val (key, pose) = pick("gesture", gestures)
        return Scene(key, pose, mood = mood)
    }
}
