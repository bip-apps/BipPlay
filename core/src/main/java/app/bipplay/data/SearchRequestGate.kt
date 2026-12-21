package app.bipplay.data

/** UI-thread request generation. Search and pagination results belong to one query/profile. */
class SearchRequestGate(private val profile: String) {
    var current: Long = 0
        private set

    fun invalidate() { current++ }

    fun accepts(request: Long, activeProfile: String): Boolean =
        request == current && activeProfile == profile
}
