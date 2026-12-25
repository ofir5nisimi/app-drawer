package com.appdrawer.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

class GitHubException(message: String, val code: Int = 0) : Exception(message)
class ConflictException(message: String) : Exception(message)

data class CatalogFile(val catalog: Catalog, val sha: String?)
data class RepoInfo(val canPush: Boolean, val defaultBranch: String)
data class ReleaseRef(val id: Long, val tag: String)
data class AssetRef(val id: Long, val name: String, val size: Long)

private fun java.io.InputStream.readNBytesCompat(limit: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (total < limit) {
        val n = read(buf, 0, minOf(buf.size.toLong(), limit - total).toInt())
        if (n < 0) break
        out.write(buf, 0, n)
        total += n
    }
    return out.toByteArray()
}

/**
 * Talks to the GitHub REST API. The catalog repo holds `catalog.json` (metadata) and one GitHub
 * Release per app version (the APK is the release asset), so versions are tracked by git tags.
 * Works with private repos when a token with Contents read/write access is configured.
 */
class GitHubApi(
    private val config: () -> RepoConfig,
    private val apiBase: String = "https://api.github.com",
    private val uploadsBase: String = "https://uploads.github.com",
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.MINUTES)
        .build()

    private val cfg get() = config()
    private val base get() = "$apiBase/repos/${cfg.owner}/${cfg.repo}"
    private val jsonType: MediaType = "application/json".toMediaType()

    private fun request(
        url: String,
        accept: String = "application/vnd.github+json",
        token: String = cfg.token,
    ): Request.Builder =
        Request.Builder().url(url)
            .header("Accept", accept)
            .header("X-GitHub-Api-Version", "2022-11-28")
            .apply { if (token.isNotBlank()) header("Authorization", "Bearer ${token.trim()}") }

    private fun failure(r: Response): GitHubException {
        val msg = runCatching {
            AppJson.parseToJsonElement(r.body?.string().orEmpty()).jsonObject["message"]?.jsonPrimitive?.content
        }.getOrNull()
        val text = when (r.code) {
            401 -> "GitHub rejected the token (401). Check it in Settings."
            403 -> "Access denied (403): ${msg ?: "the token lacks permission, or the rate limit was hit"}"
            404 -> "Not found (404). Check the repository name and that the token can access it."
            else -> "GitHub error ${r.code}: ${msg ?: r.message}"
        }
        return GitHubException(text, r.code)
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun JsonObject.long(key: String) = getValue(key).jsonPrimitive.long

    // ---- repo -----------------------------------------------------------------------------

    suspend fun repoInfo(): RepoInfo = io {
        client.newCall(request(base).build()).execute().use { r ->
            if (!r.isSuccessful) throw failure(r)
            val o = AppJson.parseToJsonElement(r.body!!.string()).jsonObject
            val perms = o["permissions"]?.jsonObject
            RepoInfo(
                canPush = perms?.get("push")?.jsonPrimitive?.boolean ?: false,
                defaultBranch = o["default_branch"]?.jsonPrimitive?.content ?: "main",
            )
        }
    }

    // ---- catalog.json ---------------------------------------------------------------------

    suspend fun fetchCatalog(): CatalogFile = io {
        val url = "$base/contents/catalog.json?ref=${cfg.branch}"
        client.newCall(request(url).build()).execute().use { r ->
            when {
                r.code == 404 -> null
                !r.isSuccessful -> throw failure(r)
                else -> {
                    val o = AppJson.parseToJsonElement(r.body!!.string()).jsonObject
                    val sha = o.getValue("sha").jsonPrimitive.content
                    val raw = o["content"]?.jsonPrimitive?.content.orEmpty()
                    val text = if (raw.isNotBlank()) {
                        String(Base64.getMimeDecoder().decode(raw), Charsets.UTF_8)
                    } else {
                        // Files over 1 MB come back without inline content; ask for the raw bytes instead (up to 100 MB).
                        client.newCall(request(url, "application/vnd.github.raw+json").build()).execute().use { rr ->
                            if (!rr.isSuccessful) throw failure(rr)
                            rr.body!!.string()
                        }
                    }
                    CatalogFile(AppJson.decodeFromString<Catalog>(text), sha)
                }
            }
        } ?: run {
            // 404 = no catalog.json yet, OR the repo is missing / inaccessible. Tell them apart.
            repoInfoBlocking()
            CatalogFile(Catalog(), null)
        }
    }

    private fun repoInfoBlocking() {
        client.newCall(request(base).build()).execute().use { r ->
            if (!r.isSuccessful) throw failure(r)
        }
    }

    /** Commits catalog.json. Throws [ConflictException] if [sha] is stale (someone else wrote first). */
    suspend fun putCatalog(catalog: Catalog, sha: String?, message: String) = io {
        val content = Base64.getEncoder().encodeToString(AppJson.encodeToString(catalog).toByteArray(Charsets.UTF_8))
        val body = buildJsonObject {
            put("message", message)
            put("content", content)
            put("branch", cfg.branch)
            if (sha != null) put("sha", sha)
        }
        val req = request("$base/contents/catalog.json").put(body.toString().toRequestBody(jsonType)).build()
        client.newCall(req).execute().use { r ->
            if (r.code == 409 || r.code == 422) throw ConflictException("catalog.json changed while saving")
            if (!r.isSuccessful) throw failure(r)
        }
    }

    /** Read-modify-write with a few retries when another writer races us. */
    suspend fun updateCatalog(message: String, transform: (Catalog) -> Catalog): Catalog {
        repeat(3) {
            val file = fetchCatalog()
            val updated = transform(file.catalog)
            try {
                putCatalog(updated, file.sha, message)
                return updated
            } catch (_: ConflictException) {
                // refetch and retry
            }
        }
        throw GitHubException("The catalog kept changing while saving. Please try again.")
    }

    // ---- releases -------------------------------------------------------------------------

    suspend fun createRelease(tag: String, name: String, notes: String): ReleaseRef = io {
        val body = buildJsonObject {
            put("tag_name", tag)
            put("target_commitish", cfg.branch)
            put("name", name)
            put("body", notes)
            put("draft", false)
            put("prerelease", false)
        }
        val req = request("$base/releases").post(body.toString().toRequestBody(jsonType)).build()
        client.newCall(req).execute().use { r ->
            if (r.code == 422) throw GitHubException("A release/tag named \"$tag\" already exists.", 422)
            if (!r.isSuccessful) throw failure(r)
            val o = AppJson.parseToJsonElement(r.body!!.string()).jsonObject
            ReleaseRef(o.long("id"), tag)
        }
    }

    suspend fun uploadAsset(releaseId: Long, fileName: String, file: File, onProgress: (Float) -> Unit): AssetRef = io {
        val url = "$uploadsBase/repos/${cfg.owner}/${cfg.repo}/releases/$releaseId/assets".toHttpUrl()
            .newBuilder().addQueryParameter("name", fileName).build()
        val body = ProgressBody(file, "application/vnd.android.package-archive".toMediaType(), onProgress)
        val req = request(url.toString()).post(body).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw failure(r)
            val o = AppJson.parseToJsonElement(r.body!!.string()).jsonObject
            AssetRef(o.long("id"), fileName, o.long("size"))
        }
    }

    suspend fun deleteRelease(releaseId: Long, tag: String) = io {
        client.newCall(request("$base/releases/$releaseId").delete().build()).execute().use { r ->
            if (!r.isSuccessful && r.code != 404) throw failure(r)
        }
        // Deleting a release leaves its git tag behind; remove it so the version name can be reused.
        client.newCall(request("$base/git/refs/tags/$tag").delete().build()).execute().use { /* best effort */ }
    }

    /** Downloads a release asset. [repo] is "owner/name"; empty means the catalog repository. */
    suspend fun downloadAsset(repo: String, assetId: Long, dest: File, onProgress: (Float) -> Unit) = io {
        dest.parentFile?.mkdirs()
        // The API answers with a redirect to a pre-signed URL; OkHttp drops the Authorization
        // header on that cross-host redirect, which is exactly what the storage backend needs.
        val req = assetRequest(repo, assetId).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw failure(r)
            val body = r.body ?: throw GitHubException("Empty download response")
            val total = body.contentLength()
            dest.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        if (total > 0) {
                            val pct = (read * 100 / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct / 100f)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun assetRequest(repo: String, assetId: Long): Request.Builder =
        if (repo.isEmpty()) request("$base/releases/assets/$assetId", "application/octet-stream")
        else request("$apiBase/repos/$repo/releases/assets/$assetId", "application/octet-stream", cfg.effectiveScanToken)

    /** Small text asset (e.g. app-drawer.json) from a release; capped so a mislabeled big file can't hurt. */
    suspend fun downloadText(repo: String, assetId: Long, maxBytes: Long = 2_000_000): String = io {
        client.newCall(assetRequest(repo, assetId).build()).execute().use { r ->
            if (!r.isSuccessful) throw failure(r)
            val body = r.body ?: throw GitHubException("Empty download response")
            val bytes = body.byteStream().use { it.readNBytesCompat(maxBytes + 1) }
            if (bytes.size > maxBytes) throw GitHubException("Metadata file too large")
            String(bytes, Charsets.UTF_8)
        }
    }

    // ---- discovery ------------------------------------------------------------------------

    /**
     * Repositories to scan. With a token: every repo the token can see that [owner] owns (private ones included).
     * Without one: [owner]'s public repos.
     */
    suspend fun listOwnerRepos(owner: String): List<RepoSummary> = io {
        val token = cfg.effectiveScanToken
        val out = mutableListOf<RepoSummary>()
        var page = 1
        while (page <= 10) {
            val url = if (token.isNotBlank()) "$apiBase/user/repos?affiliation=owner&per_page=100&page=$page"
            else "$apiBase/users/$owner/repos?type=owner&per_page=100&page=$page"
            val batch = client.newCall(request(url, token = token).build()).execute().use { r ->
                if (!r.isSuccessful) throw failure(r)
                parseRepos(r.body!!.string())
            }
            out += batch.filter { it.fullName.substringBefore('/').equals(owner, ignoreCase = true) }
            if (batch.size < 100) break
            page++
        }
        out
    }

    /** The newest releases of a repo (drafts included in the API only for writers; filtered by the caller). */
    suspend fun listReleases(repo: String, perPage: Int = 15): List<ReleaseInfo> = io {
        val url = "$apiBase/repos/$repo/releases?per_page=$perPage"
        client.newCall(request(url, token = cfg.effectiveScanToken).build()).execute().use { r ->
            if (r.code == 404) return@use emptyList()
            if (!r.isSuccessful) throw failure(r)
            parseReleases(r.body!!.string())
        }
    }

    private class ProgressBody(
        private val file: File,
        private val type: MediaType,
        private val onProgress: (Float) -> Unit,
    ) : RequestBody() {
        override fun contentType() = type
        override fun contentLength() = file.length()
        override fun writeTo(sink: BufferedSink) {
            val total = file.length().coerceAtLeast(1)
            var written = 0L
            var lastPct = -1
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    sink.write(buf, 0, n)
                    written += n
                    val pct = (written * 100 / total).toInt()
                    if (pct != lastPct) {
                        lastPct = pct
                        onProgress(pct / 100f)
                    }
                }
            }
        }
    }
}
