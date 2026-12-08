package com.appdrawer.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val AppJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
}

/** The whole catalog lives in `catalog.json` at the root of the catalog repo. */
@Serializable
data class Catalog(
    val schema: Int = 1,
    val apps: List<CatalogApp> = emptyList(),
)

@Serializable
data class CatalogApp(
    val packageName: String,
    val name: String,
    val description: String = "",
    val category: String = "Other",
    /** Base64 PNG (≈96px) extracted from the APK on upload. */
    val iconPng: String? = null,
    val versions: List<AppVersion> = emptyList(),
) {
    val latest: AppVersion? get() = versions.maxByOrNull { it.versionCode }
}

@Serializable
data class AppVersion(
    val versionName: String,
    val versionCode: Long,
    /** Git tag of the GitHub Release holding the APK. */
    val tag: String,
    val releaseId: Long,
    val assetId: Long,
    val assetName: String,
    val size: Long,
    val sha256: String = "",
    val changelog: String = "",
    val publishedAt: String = "",
)

data class RepoConfig(
    val owner: String = "ofir5nisimi",
    val repo: String = "app-drawer-catalog",
    val branch: String = "main",
    val token: String = "",
) {
    val isConfigured get() = owner.isNotBlank() && repo.isNotBlank()
    val hasToken get() = token.isNotBlank()
    val slug get() = "$owner/$repo"
}

/** Apps whose latest catalog version is newer than what's installed on the device. */
fun computeUpdates(catalog: Catalog?, installed: Map<String, Long>): List<Pair<CatalogApp, AppVersion>> =
    catalog?.apps.orEmpty().mapNotNull { app ->
        val latest = app.latest ?: return@mapNotNull null
        val current = installed[app.packageName] ?: return@mapNotNull null
        if (latest.versionCode > current) app to latest else null
    }
