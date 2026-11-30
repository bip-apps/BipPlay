// One version for the phone app, the TV app and the home server (see VERSION and CHANGELOG.md).
//   versionName = VERSION (MAJOR.MINOR.PATCH, semantic versioning)
//   versionCode = number of commits on the branch: goes up with every commit, so Android never
//                 takes an older build for a newer one. CI checks out the full history for it.
val bipVersion = rootProject.file("VERSION").readText().trim()
require(Regex("""\d+\.\d+\.\d+""").matches(bipVersion)) { "VERSION must be MAJOR.MINOR.PATCH, got '$bipVersion'" }
val bipBuild: Int = runCatching {
    val p = ProcessBuilder("git", "rev-list", "--count", "HEAD").directory(rootDir).redirectErrorStream(true).start()
    p.inputStream.bufferedReader().readText().trim().toInt().also { p.waitFor() }
}.getOrElse { System.getenv("BIPPLAY_BUILD")?.toIntOrNull() ?: 1 } // no git (e.g. a source copy)
require(bipBuild > 0) { "build number must be positive (got $bipBuild)" }
extra["bipVersion"] = bipVersion
extra["bipBuild"] = bipBuild
