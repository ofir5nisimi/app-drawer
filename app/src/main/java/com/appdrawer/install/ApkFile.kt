package com.appdrawer.install

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.graphics.drawable.toBitmap
import java.io.ByteArrayOutputStream
import java.io.File

/** An APK file copied into App Drawer, with what it says about itself. */
class ApkFile(
    val file: File,
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val icon: ByteArray?,
    val size: Long,
) {
    companion object {
        /** Copies [uri] to [dest] and reads it there, so what is shown is exactly what gets installed or published. */
        fun read(ctx: Context, uri: Uri, dest: File): ApkFile {
            dest.parentFile?.mkdirs()
            ctx.contentResolver.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }
                ?: error("Couldn't open the selected file")
            val pm = ctx.packageManager
            val info = pm.getPackageArchiveInfo(dest.absolutePath, 0)
                ?: error("That doesn't look like a valid APK (split APKs/bundles aren't supported yet)")
            val ai = info.applicationInfo ?: error("APK has no application info")
            ai.sourceDir = dest.absolutePath
            ai.publicSourceDir = dest.absolutePath
            val icon = runCatching {
                val bmp = ai.loadIcon(pm).toBitmap(192, 192)
                ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            }.getOrNull()
            return ApkFile(
                file = dest,
                packageName = info.packageName,
                label = ai.loadLabel(pm).toString(),
                versionName = info.versionName ?: PackageInfoCompat.getLongVersionCode(info).toString(),
                versionCode = PackageInfoCompat.getLongVersionCode(info),
                icon = icon,
                size = dest.length(),
            )
        }
    }
}
