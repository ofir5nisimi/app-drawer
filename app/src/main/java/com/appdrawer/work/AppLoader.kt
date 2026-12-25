package com.appdrawer.work

import android.content.Context
import com.appdrawer.data.AppJson
import com.appdrawer.data.Catalog
import com.appdrawer.data.CatalogApp
import com.appdrawer.data.GitHubApi
import com.appdrawer.data.RepoConfig
import com.appdrawer.data.RepoScanner
import com.appdrawer.install.ApkProbe
import com.appdrawer.install.MetaCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.IOException

/** Outcome of loading both sources. A null list means that source failed (keep the previous copy). */
data class LoadResult(
    val catalog: Catalog?,
    val discovered: List<CatalogApp>?,
    val catalogError: String? = null,
    val scanError: String? = null,
    /** Repos that couldn't be read; the rest of the scan still counts. */
    val repoErrors: List<String> = emptyList(),
    val reposScanned: Int = 0,
    /** True when every failure was a network problem (worth retrying later). */
    val offline: Boolean = false,
)

/** Loads the catalog repo and scans the owner's repositories, both in parallel, with on-disk caches. */
object AppLoader {
    private fun catalogCache(ctx: Context) = File(ctx.filesDir, "catalog-cache.json")
    private fun discoveredCache(ctx: Context) = File(ctx.filesDir, "discovered-cache.json")
    private fun metaCache(ctx: Context) = MetaCache(File(ctx.filesDir, "apk-meta-cache.json"))

    fun cachedCatalog(ctx: Context): Catalog? =
        runCatching { AppJson.decodeFromString<Catalog>(catalogCache(ctx).readText()) }.getOrNull()

    fun cachedDiscovered(ctx: Context): List<CatalogApp> =
        runCatching { AppJson.decodeFromString<List<CatalogApp>>(discoveredCache(ctx).readText()) }.getOrDefault(emptyList())

    suspend fun load(ctx: Context, config: RepoConfig, api: GitHubApi): LoadResult = coroutineScope {
        val catalogJob = async {
            if (!config.isConfigured) return@async Triple<Catalog?, String?, Boolean>(null, null, false)
            try {
                val c = api.fetchCatalog().catalog
                runCatching { catalogCache(ctx).writeText(AppJson.encodeToString(c)) }
                Triple(c, null, false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Triple(null, "Catalog: ${e.message ?: e}", e is IOException)
            }
        }
        val scanJob = async {
            if (!config.scanRepos || config.owner.isBlank()) return@async ScanOutcome(emptyList())
            val cacheStore = metaCache(ctx)
            val cache = cacheStore.load()
            try {
                val r = RepoScanner(api, cache, ApkProbe.prober(ctx, api)).scan(config.owner, setOf(config.slug))
                // A repo that failed this time (e.g. a timeout) keeps what it had last time instead of vanishing.
                val kept = cachedDiscovered(ctx).filter { it.repo in r.failedRepos && r.apps.none { a -> a.packageName == it.packageName } }
                val apps = r.apps + kept
                runCatching { discoveredCache(ctx).writeText(AppJson.encodeToString(apps)) }
                ScanOutcome(apps, repoErrors = r.errors, reposScanned = r.reposScanned)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ScanOutcome(null, error = "GitHub repositories: ${e.message ?: e}", offline = e is IOException)
            } finally {
                cacheStore.save(cache) // keep what was learned even if the scan failed half-way
            }
        }
        val (catalog, catalogError, catalogOffline) = catalogJob.await()
        val scan = scanJob.await()
        LoadResult(
            catalog = catalog,
            discovered = scan.apps,
            catalogError = catalogError,
            scanError = scan.error,
            repoErrors = scan.repoErrors,
            reposScanned = scan.reposScanned,
            offline = (catalogError != null || scan.error != null) &&
                (catalogError == null || catalogOffline) && (scan.error == null || scan.offline),
        )
    }

    private data class ScanOutcome(
        val apps: List<CatalogApp>?,
        val error: String? = null,
        val repoErrors: List<String> = emptyList(),
        val reposScanned: Int = 0,
        val offline: Boolean = false,
    )
}
