package com.appdrawer.install

import android.content.Context
import android.graphics.Bitmap
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.graphics.drawable.toBitmap
import com.appdrawer.data.ApkMeta
import com.appdrawer.data.AppJson
import com.appdrawer.data.AssetRef
import com.appdrawer.data.GitHubApi
import com.appdrawer.data.RepoScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/** Reads package name, version, label and icon from an APK file. */
object ApkProbe {
    /** Biggest APK we download just to learn what it is (bigger ones need an app-drawer.json). */
    private const val MAX_PROBE_BYTES = 200L * 1024 * 1024

    fun read(ctx: Context, file: File): ApkMeta? {
        val pm = ctx.packageManager
        val info = pm.getPackageArchiveInfo(file.absolutePath, 0) ?: return null
        val ai = info.applicationInfo ?: return null
        ai.sourceDir = file.absolutePath
        ai.publicSourceDir = file.absolutePath
        val icon = runCatching {
            val bmp = ai.loadIcon(pm).toBitmap(192, 192)
            val png = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            Base64.getEncoder().encodeToString(png)
        }.getOrNull()
        val code = PackageInfoCompat.getLongVersionCode(info)
        return ApkMeta(
            packageName = info.packageName,
            versionCode = code,
            versionName = info.versionName ?: code.toString(),
            label = ai.loadLabel(pm).toString(),
            iconPng = icon,
            sha256 = sha256(file),
        )
    }

    /** A [RepoScanner] probe: downloads the asset to the cache, reads it, deletes it. */
    fun prober(ctx: Context, api: GitHubApi): suspend (String, AssetRef) -> ApkMeta = { repo, asset ->
        if (asset.size > MAX_PROBE_BYTES) {
            ApkMeta.INVALID
        } else {
            val file = File(ctx.cacheDir, "probe/${asset.id}.apk")
            try {
                api.downloadAsset(repo, asset.id, file) { }
                withContext(Dispatchers.IO) { read(ctx, file) } ?: ApkMeta.INVALID
            } finally {
                file.delete()
            }
        }
    }

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Persists the scanner's per-asset metadata so each APK is downloaded for probing at most once. */
class MetaCache(private val file: File) {
    fun load(): MutableMap<String, ApkMeta> =
        runCatching { AppJson.decodeFromString<Map<String, ApkMeta>>(file.readText()).toMutableMap() }
            .getOrDefault(mutableMapOf())

    fun save(map: Map<String, ApkMeta>) {
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(AppJson.encodeToString(map))
            tmp.renameTo(file)
        }
    }
}
