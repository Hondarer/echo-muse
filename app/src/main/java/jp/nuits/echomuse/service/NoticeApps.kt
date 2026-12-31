package jp.nuits.echomuse.service

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What to do with the notifications of an app of the iPhone. The names are stored. */
enum class NoticeChoice { READ, SHOW, IGNORE }

/** An app of the iPhone, by its bundle [id]. [name] is empty if the iPhone did not tell it. */
data class NoticeApp(val id: String, val name: String, val choice: NoticeChoice) {
    /** Which apps someone uses must not end up in a log. */
    override fun toString() = "NoticeApp($choice)"
}

/**
 * The apps that have sent notifications, the latest first, and what the user chose for them.
 * The iPhone has no list of its apps to ask for, so they are learned one by one. Nothing of a notification is stored.
 */
internal class NoticeApps(private val load: () -> String?, private val save: (String) -> Unit) {
    private var apps: List<NoticeApp>? = null

    @Synchronized
    fun all(): List<NoticeApp> {
        val known = apps ?: read().also { apps = it }
        // It is there from the beginning, so that its choice can be changed before it sends something.
        return if (known.any { it.id == MUSE }) known else known + NoticeApp(MUSE, "Muse", initial(MUSE))
    }

    fun choice(id: String) = all().firstOrNull { it.id == id }?.choice ?: initial(id)

    /** Remembers the app of a notification that has arrived. */
    @Synchronized
    fun arrived(id: String, name: String) {
        if (id.isEmpty()) return
        val before = all()
        val old = before.firstOrNull { it.id == id }
        val app = NoticeApp(id, name.take(MAX_NAME).ifEmpty { old?.name.orEmpty() }, old?.choice ?: initial(id))
        val others = before.filter { it.id != id }.toMutableList()
        while (others.size >= MAX) {
            // Forgetting those without a choice of the user changes nothing.
            others.removeAt(others.indexOfLast { it.id != MUSE && it.choice == initial(it.id) }.takeIf { it >= 0 } ?: others.indexOfLast { it.id != MUSE })
        }
        store(listOf(app) + others)
    }

    @Synchronized
    fun choose(id: String, choice: NoticeChoice) = store(all().map { if (it.id == id) it.copy(choice = choice) else it })

    /** Forgets the apps together with the choices. */
    @Synchronized
    fun clear() = store(emptyList())

    /** For dumpsys. */
    fun report() = all().groupingBy { it.choice }.eachCount().let { count ->
        "notice apps: " + NoticeChoice.entries.joinToString { "${count[it] ?: 0} ${it.name.lowercase()}" }
    }

    private fun store(new: List<NoticeApp>) {
        if (new == apps) return
        apps = new
        save(JSONArray(new.map { JSONObject().put("id", it.id).put("name", it.name).put("choice", it.choice.name) }).toString())
    }

    private fun read(): List<NoticeApp> = try {
        val saved = JSONArray(load() ?: "[]")
        List(saved.length()) { saved.getJSONObject(it) }.map { app ->
            val id = app.getString("id")
            NoticeApp(id, app.optString("name"), NoticeChoice.entries.firstOrNull { it.name == app.optString("choice") } ?: initial(id))
        }
    } catch (_: JSONException) {
        emptyList()
    }

    companion object {
        /** "Muse from Meta" in the App Store. This device tells most of its notifications itself. */
        const val MUSE = "com.facebook.hatch"
        const val MAX = 100
        private const val MAX_NAME = 100

        private fun initial(id: String) = if (id == MUSE) NoticeChoice.IGNORE else NoticeChoice.READ
    }
}
