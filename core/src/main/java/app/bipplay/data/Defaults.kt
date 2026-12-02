package app.bipplay.data

/**
 * Build-wide defaults that differ between the family's own BipPlay and the public build.
 *
 * AUTO_COPIES: whether the automatic copies are on before anyone chooses ("Take it with you" on the
 * phone; the server's instant play has the same switch, server/bipplay_server/prefetch.py PREFETCH_DEFAULT).
 * On in the family's build; the public export (tools/export_public.py) turns it off, so public users
 * only get copies once they turn them on (owner decision, 2026-12-02). A choice a user already made
 * is kept: only the default changes.
 */
object Defaults {
    const val AUTO_COPIES = false

    /** Shown under an automatic-copies switch while it is on. */
    const val AUTO_COPIES_NOTE = "Keeps copies for your household only, where your country's law allows private copies."
}
