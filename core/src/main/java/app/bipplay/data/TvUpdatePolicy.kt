package app.bipplay.data

/** A TV never installs an arbitrary link, an older build, or an APK signed by a different key. */
object TvUpdatePolicy {
    const val MAX_BYTES = 300L * 1024 * 1024
    private val digest = Regex("^[0-9a-fA-F]{64}$")

    fun usableOffer(offer: AppUpdate.Offer, installed: Long): Boolean =
        offer.build > installed && offer.size in 1..MAX_BYTES &&
            offer.version.isNotBlank() && offer.sha256?.matches(digest) == true

    fun matchesInstalledPackage(installedPackage: String, candidatePackage: String?,
                                installedBuild: Long, candidateBuild: Long,
                                offeredBuild: Long, installedSigners: Set<String>,
                                candidateSigners: Set<String>): Boolean =
        installedPackage == candidatePackage && candidateBuild == offeredBuild &&
            candidateBuild > installedBuild && installedSigners.isNotEmpty() &&
            installedSigners == candidateSigners
}
