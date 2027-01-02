package app.astat.android.core

object AppBrand {
    const val NAME = "ASTAT"
    const val RELEASE_VERSION = "7.0.1"
    const val RELEASE_CODENAME = "Prism"
    const val GITHUB_REPO = "TheFunder/ASTAT-Android"
    const val UPDATE_LATEST_URL =
        "https://api.github.com/repos/$GITHUB_REPO/releases/latest"

    fun userAgent(version: String): String = "ASTAT-Android/$version"
}
