package app.bipplay.data

/**
 * The phone's first-use tour (owner, 2026-12-01: "is it easy to use the app?"): three short pages on
 * the very first start, then never again ([Settings.tourSeen]). Settings can show it again.
 */
object FirstRun {
    /**
     * Show the tour now? Only on a fresh start:
     *  - not once seen;
     *  - not for someone already using the app ([alreadySetUp]: home server set, a profile chosen, or
     *    the app was updated rather than newly installed);
     *  - not on a kid's phone ([kidPhone]: a kids profile is active, e.g. set up by a kid's invite):
     *    the tour talks to grown-ups;
     *  - not when the app was opened by a link ([openedByLink]: an invite, a pairing code, a shared
     *    video): that goes first.
     */
    fun shouldShow(seen: Boolean, alreadySetUp: Boolean, kidPhone: Boolean, openedByLink: Boolean): Boolean =
        !seen && !alreadySetUp && !kidPhone && !openedByLink

    /** Decides once at start; anything but "show" is remembered as seen, so it never comes later by surprise. */
    fun decide(alreadySetUp: Boolean, kidPhone: Boolean, openedByLink: Boolean): Boolean {
        val seen = Settings.tourSeen
        val show = shouldShow(seen, alreadySetUp, kidPhone, openedByLink)
        if (!show && !seen) Settings.tourSeen = true
        return show
    }
}
