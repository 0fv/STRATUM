package sky.stratum

import androidx.compose.runtime.*

// Keep observing data separate from device profiles. The empty ID is the original favorites list.
class ObservationBook(app: Sky, legacy: String) {
    private val prefs = app.getSharedPreferences("observations", 0)
    private val favorites = legacy.lineSequence().filter { it.isNotBlank() }.toSet()
    var lists by mutableStateOf(prefs.getStringSet("lists", emptySet()).orEmpty().sorted())
        private set
    var active by mutableStateOf(prefs.getString("active", "").orEmpty().takeIf { it in lists }.orEmpty())
        private set
    var entries by mutableStateOf(load(active))
        private set

    private fun prefix(id: String) = "list.${id.length}.$id."
    fun members(id: String) = prefs.getStringSet(prefix(id) + "names", if (id.isEmpty()) favorites else emptySet()).orEmpty()
    private fun load(id: String): Map<String, Observation> {
        val key = prefix(id)
        val seen = prefs.getStringSet(key + "seen", emptySet()).orEmpty()
        return members(id).associateWith { Observation(prefs.getString(key + "note." + it, "").orEmpty(), it in seen) }
    }

    fun select(id: String) {
        require(id.isEmpty() || id in lists)
        active = id
        entries = load(id)
        prefs.edit().putString("active", id).apply()
    }

    fun create(id: String, initial: Map<String, Observation>) {
        require(id.isNotBlank() && id.length <= 32 && id !in lists)
        lists = (lists + id).sorted()
        active = id
        save(initial)
    }

    fun delete() {
        require(active.isNotEmpty())
        val key = prefix(active)
        lists = lists - active
        val edit = prefs.edit().putStringSet("lists", lists.toSet()).remove("active")
        prefs.all.keys.filter { it.startsWith(key) }.forEach { edit.remove(it) }
        edit.apply()
        select("")
    }

    fun update(name: String, value: Observation?) {
        val next = if (value == null) entries - name else entries + (name to value)
        save(next, setOf(name))
    }

    private fun save(next: Map<String, Observation>, changed: Set<String> = next.keys) {
        val key = prefix(active)
        val edit = prefs.edit().putStringSet("lists", lists.toSet()).putString("active", active)
            .putStringSet(key + "names", next.keys.toSet()).putStringSet(key + "seen", next.filterValues { it.seen }.keys.toSet())
        for (name in changed) edit.putString(key + "note." + name, next[name]?.notes?.ifEmpty { null })
        edit.apply()
        entries = next
    }
}
