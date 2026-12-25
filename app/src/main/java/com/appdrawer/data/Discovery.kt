package com.appdrawer.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/*
 * Auto-discovery: every repository of the owner whose GitHub Releases carry an .apk is an app.
 * The package name and versionCode come from an optional `app-drawer.json` asset in the release
 * (written by the release action), or else from the APK itself, downloaded once and cached by asset id.
 */

data class RepoSummary(val fullName: String, val description: String, val fork: Boolean, val archived: Boolean)

data class ReleaseInfo(
    val id: Long,
    val tag: String,
    val name: String,
    val body: String,
    val publishedAt: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val assets: List<AssetRef>,
)

/** What App Drawer needs to know about one APK. Also the format of a release's `app-drawer.json`. */
@Serializable
data class ApkMeta(
    val packageName: String,
    val versionCode: Long,
    val versionName: String = "",
    val label: String = "",
    val iconPng: String? = null,
    val sha256: String = "",
    /** In app-drawer.json: the APK asset this metadata describes. */
    val apk: String = "",
) {
    /** Cached marker for an asset that turned out not to be a readable APK (so it isn't downloaded again). */
    val isInvalid get() = packageName.isEmpty()

    companion object {
        val INVALID = ApkMeta(packageName = "", versionCode = 0)
    }
}

const val META_ASSET_NAME = "app-drawer.json"

internal fun parseRepos(json: String): List<RepoSummary> =
    AppJson.parseToJsonElement(json).jsonArray.map { e ->
        val o = e.jsonObject
        RepoSummary(
            fullName = o.str("full_name"),
            description = o.str("description"),
            fork = o["fork"]?.jsonPrimitive?.booleanOrNull ?: false,
            archived = o["archived"]?.jsonPrimitive?.booleanOrNull ?: false,
        )
    }

internal fun parseReleases(json: String): List<ReleaseInfo> =
    AppJson.parseToJsonElement(json).jsonArray.map { e ->
        val o = e.jsonObject
        ReleaseInfo(
            id = o["id"]?.jsonPrimitive?.longOrNull ?: 0,
            tag = o.str("tag_name"),
            name = o.str("name"),
            body = o.str("body"),
            publishedAt = o.str("published_at").ifEmpty { o.str("created_at") },
            draft = o["draft"]?.jsonPrimitive?.booleanOrNull ?: false,
            prerelease = o["prerelease"]?.jsonPrimitive?.booleanOrNull ?: false,
            assets = o["assets"]?.jsonArray.orEmpty().map { a ->
                val ao = a.jsonObject
                AssetRef(ao["id"]?.jsonPrimitive?.longOrNull ?: 0, ao.str("name"), ao["size"]?.jsonPrimitive?.longOrNull ?: 0)
            },
        )
    }

private fun JsonObject.str(key: String): String =
    this[key]?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.jsonPrimitive?.content.orEmpty()

/**
 * The APK to install from a release. Prefers the asset named in app-drawer.json, then a non-debug,
 * non-unsigned build. Returns null when the release has no APK, or several equally good candidates
 * (e.g. per-ABI splits) — guessing could install the wrong one.
 */
fun pickApkAsset(assets: List<AssetRef>, preferredName: String = ""): AssetRef? {
    val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
    if (apks.isEmpty()) return null
    if (preferredName.isNotEmpty()) apks.find { it.name == preferredName }?.let { return it }
    if (apks.size == 1) return apks[0]
    val bad = Regex("debug|unsigned|test", RegexOption.IGNORE_CASE)
    val good = apks.filterNot { bad.containsMatchIn(it.name) }
    if (good.size == 1) return good[0]
    val universal = good.filter { it.name.contains("universal", ignoreCase = true) }
    return universal.singleOrNull()
}

/** Result of a scan; [errors] are per-repo failures that didn't stop the rest. */
data class ScanResult(
    val apps: List<CatalogApp>,
    val reposScanned: Int,
    val errors: List<String>,
    val failedRepos: Set<String> = emptySet(),
)

/**
 * Scans repositories for releases with APKs.
 *
 * @param cache asset key ("owner/repo#assetId") -> metadata, persisted by the caller. Asset ids are immutable,
 *   so an entry never goes stale. The scanner adds new entries to it.
 * @param probe reads an APK asset (downloads + parses it). Called at most once per repo per scan, only for the
 *   newest release that has no app-drawer.json; returns [ApkMeta.INVALID] for files that aren't APKs.
 */
class RepoScanner(
    private val api: GitHubApi,
    private val cache: MutableMap<String, ApkMeta>,
    private val probe: suspend (repo: String, asset: AssetRef) -> ApkMeta,
) {
    suspend fun scan(owner: String, excludeRepos: Set<String>): ScanResult = coroutineScope {
        val repos = api.listOwnerRepos(owner).filter { r ->
            !r.fork && !r.archived && excludeRepos.none { it.equals(r.fullName, ignoreCase = true) }
        }
        val gate = Semaphore(6)
        val results: List<Pair<String, Result<List<CatalogApp>>>> = repos.map { repo ->
            async {
                gate.withPermit {
                    repo.fullName to try {
                        Result.success(scanRepo(repo))
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure<List<CatalogApp>>(Exception("${repo.fullName}: ${e.message ?: e}"))
                    }
                }
            }
        }.awaitAll()
        ScanResult(
            apps = mergeApps(results.flatMap { it.second.getOrNull().orEmpty() }),
            reposScanned = repos.size,
            errors = results.mapNotNull { it.second.exceptionOrNull()?.message },
            failedRepos = results.filter { it.second.isFailure }.map { it.first }.toSet(),
        )
    }

    private val lock = kotlinx.coroutines.sync.Mutex()

    private suspend fun scanRepo(repo: RepoSummary): List<CatalogApp> {
        val releases = api.listReleases(repo.fullName).filter { !it.draft && !it.prerelease }
        var newestApk = true // only the newest APK release may be downloaded for probing
        val found = mutableListOf<Pair<ApkMeta, AppVersion>>()
        // Newest first, as the API returns them; older releases without metadata are only used if already cached.
        for (rel in releases) {
            val metaAsset = rel.assets.find { it.name == META_ASSET_NAME }
            var meta: ApkMeta? = null
            var apk = pickApkAsset(rel.assets)
            if (metaAsset != null) {
                val key = key(repo.fullName, metaAsset.id)
                meta = lock.withLock { cache[key] } ?: runCatching {
                    AppJson.decodeFromString<ApkMeta>(api.downloadText(repo.fullName, metaAsset.id))
                }.getOrNull()?.also { m -> lock.withLock { cache[key] = m } }
                if (meta != null) apk = pickApkAsset(rel.assets, meta.apk)
            }
            if (apk == null) continue
            val mayProbe = newestApk
            newestApk = false
            if (meta == null || meta.packageName.isEmpty()) {
                val key = key(repo.fullName, apk.id)
                meta = lock.withLock { cache[key] }
                if (meta == null && mayProbe) {
                    meta = probe(repo.fullName, apk)
                    lock.withLock { cache[key] = meta }
                }
            }
            if (meta == null || meta.isInvalid) continue
            found += meta to AppVersion(
                versionName = meta.versionName.ifEmpty { rel.tag.removePrefix("v") },
                versionCode = meta.versionCode,
                tag = rel.tag,
                releaseId = rel.id,
                assetId = apk.id,
                assetName = apk.name,
                size = apk.size,
                sha256 = meta.sha256,
                changelog = rel.body.trim().take(4000),
                publishedAt = rel.publishedAt,
                repo = repo.fullName,
            )
        }
        // One repo may ship several apps (or rename a package over time): group by package.
        return found.groupBy { it.first.packageName }.map { (pkg, list) ->
            val newest = list.maxBy { it.second.versionCode }.first
            CatalogApp(
                packageName = pkg,
                name = newest.label.ifBlank { repo.fullName.substringAfter('/') },
                description = repo.description,
                category = "Other",
                iconPng = list.sortedByDescending { it.second.versionCode }.firstNotNullOfOrNull { it.first.iconPng },
                versions = list.map { it.second }.distinctBy { it.versionCode }.sortedByDescending { it.versionCode },
                repo = repo.fullName,
            )
        }
    }

    companion object {
        fun key(repo: String, assetId: Long) = "$repo#$assetId"
    }
}

private suspend inline fun <T> kotlinx.coroutines.sync.Mutex.withLock(block: () -> T): T {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}

/** Joins apps that share a package name (e.g. found in two repos). Versions are de-duplicated by versionCode. */
internal fun mergeApps(apps: List<CatalogApp>): List<CatalogApp> =
    apps.groupBy { it.packageName }.map { (_, group) ->
        if (group.size == 1) group[0]
        else {
            val primary = group.maxBy { it.latest?.versionCode ?: -1 }
            primary.copy(
                versions = group.flatMap { it.versions }.distinctBy { it.versionCode }.sortedByDescending { it.versionCode },
                iconPng = primary.iconPng ?: group.firstNotNullOfOrNull { it.iconPng },
            )
        }
    }

/**
 * The list the user sees: catalog apps plus discovered ones, matched by package name.
 * The catalog's name/description/category/icon win (they were set by hand); versions are united,
 * and for the same versionCode the catalog copy is kept. Hidden packages are left out.
 */
fun combineSources(catalog: Catalog?, discovered: List<CatalogApp>, hidden: Set<String> = emptySet()): Catalog {
    val byPkg = LinkedHashMap<String, CatalogApp>()
    catalog?.apps.orEmpty().forEach { byPkg[it.packageName] = it }
    for (d in discovered) {
        val c = byPkg[d.packageName]
        byPkg[d.packageName] = if (c == null) d else c.copy(
            versions = (c.versions + d.versions).distinctBy { it.versionCode }.sortedByDescending { it.versionCode },
            iconPng = c.iconPng ?: d.iconPng,
            description = c.description.ifBlank { d.description },
            repo = c.repo.ifEmpty { d.repo },
        )
    }
    return Catalog(
        schema = catalog?.schema ?: 1,
        apps = byPkg.values.filter { it.packageName !in hidden }.sortedBy { it.name.lowercase() },
    )
}
