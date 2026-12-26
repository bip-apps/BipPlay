package app.bipplay.player

/** Main-thread ticket for asynchronous stream resolution. A new media item invalidates old work. */
internal class PlaybackRecoveryGate {
    internal data class Ticket(val generation: Long, val profile: String, val mediaId: String)
    private var generation = 0L
    fun invalidate() { generation++ }
    fun ticket(profile: String, mediaId: String) = Ticket(generation, profile, mediaId)
    fun accepts(ticket: Ticket, profile: String, currentMediaId: String?): Boolean =
        ticket.generation == generation && ticket.profile == profile && ticket.mediaId == currentMediaId
}
