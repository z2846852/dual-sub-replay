package com.kienhoang.dualsubreplay.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * A small download that turns the installed APK into the new one (owner pick 2026-11-08,
 * docs/specs/2026-11-08-smaller-app-updates.md): about 3 MB instead of the whole 40 MB, because the
 * native libraries and data files keep their bytes between versions. `tools/apk_patch.py` makes it.
 * The rebuilt APK must still have the release's SHA-256, so a patch can never make anything else.
 */
internal data class UpdatePatch(
    val downloadUrl: String,
    /** Lowercase hex of the patch file itself. */
    val sha256: String,
    val sizeBytes: Long,
    val fromSha256: String? = null,
)

/** One `patches` entry of `update-info.json`: the patch from the release with [fromVersionCode]. */
internal data class UpdateInfoPatch(
    val fromVersionCode: Long,
    val name: String,
    val sha256: String,
    val sizeBytes: Long,
    val fromSha256: String? = null,
)

private val PATCH_NAME = Regex("""^update-from-v\d{1,4}\.\d{1,4}\.\d{1,4}\.patch$""")
private val HEX_SHA256 = Regex("^[0-9a-f]{64}$")

/** The well-formed `patches` entries; anything odd is left out, and the whole APK is downloaded instead. */
internal fun parseUpdateInfoPatches(patches: JSONArray?): List<UpdateInfoPatch> =
    (0 until (patches?.length() ?: 0)).mapNotNull { index ->
        val entry = patches?.optJSONObject(index) ?: return@mapNotNull null
        UpdateInfoPatch(
            fromVersionCode = entry.optLong("from_version_code").takeIf { it > 0 } ?: return@mapNotNull null,
            name = entry.optString("name").takeIf(PATCH_NAME::matches) ?: return@mapNotNull null,
            sha256 = entry.optString("sha256").lowercase().takeIf(HEX_SHA256::matches) ?: return@mapNotNull null,
            sizeBytes = entry.optLong("size").takeIf { it in 1..MAX_UPDATE_BYTES } ?: return@mapNotNull null,
            fromSha256 = entry.optString("from_sha256").lowercase().takeIf(HEX_SHA256::matches),
        )
    }

/** The patch of release [versionName] that starts from [installedVersionCode], if it has one. */
internal fun officialPatchFor(
    versionName: String,
    patches: List<UpdateInfoPatch>,
    installedVersionCode: Long,
): UpdatePatch? =
    patches.firstOrNull { it.fromVersionCode == installedVersionCode }?.let {
        UpdatePatch("$UPDATE_RELEASES_PAGE_URL/download/v$versionName/${it.name}", it.sha256, it.sizeBytes, it.fromSha256)
    }

private val PREVIEW_PATCH = Regex("""^DualSub-Replay-PR(\d+)-build(\d+)-from-build(\d+)\.patch$""")

/** The preview release's patch from build [fromBuild] to build [toBuild] of pull request [pullRequest]. */
internal fun previewPatchFor(
    assets: List<JSONObject>,
    pullRequest: Int,
    fromBuild: Int,
    toBuild: Int,
): UpdatePatch? =
    assets.firstNotNullOfOrNull { asset ->
        val match = PREVIEW_PATCH.find(asset.optString("name")) ?: return@firstNotNullOfOrNull null
        val (pr, to, from) = match.destructured
        if (pr.toInt() != pullRequest || to.toInt() != toBuild || from.toInt() != fromBuild) return@firstNotNullOfOrNull null
        val sha256 = sha256Digest(asset.optString("digest")) ?: return@firstNotNullOfOrNull null
        val size = asset.optLong("size").takeIf { it in 1..MAX_UPDATE_BYTES } ?: return@firstNotNullOfOrNull null
        UpdatePatch(
            asset.optString("browser_download_url").takeIf { it.startsWith("https://") } ?: return@firstNotNullOfOrNull null,
            sha256,
            size,
        )
    }

/** The patch does not fit the installed APK, or is damaged; the whole APK is downloaded instead. */
internal class UpdatePatchException(
    message: String,
) : IOException(message)

/** Keep the Replay API while using the centrally maintained protocol decoder. */
internal fun applyUpdatePatch(old: File, patch: File, output: File): String =
    try {
        com.z2846852.mykit.applyDsrPatch(old, patch, output, MAX_UPDATE_BYTES.toLong())
    } catch (e: com.z2846852.mykit.DsrPatchException) {
        throw UpdatePatchException(e.message ?: "Damaged patch")
    }
