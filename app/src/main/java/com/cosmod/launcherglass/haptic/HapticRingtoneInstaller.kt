package com.cosmod.launcherglass.haptic

import android.content.ContentValues
import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.webkit.MimeTypeMap

/** MediaStore and Telecom may use different volume aliases and canonical query strings. */
internal object RingtoneIdentity {
    private val media = Regex("""content://(?:0@)?media/(external_primary|external|internal|[a-fA-F0-9-]+)/audio/media/([0-9]+)""")

    fun same(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        if (a == b) return true
        fun key(value: String): Pair<String, String>? {
            val match = media.matchEntire(value.substringBefore('?').substringBefore('#')) ?: return null
            return match.groupValues[1].removeSuffix("_primary") to match.groupValues[2]
        }
        val left = key(a) ?: return false
        return left == key(b)
    }
}

internal object HapticRingtoneInstaller {
    private const val TYPE = RingtoneManager.TYPE_RINGTONE

    fun install(context: Context, pattern: HapticPattern, waveform: HapticWaveform) {
        check(Settings.System.canWrite(context))
        require(waveform.levels.any { it > 0 } && waveform.times.size in 1..7500)
        val source = Uri.parse(requireNotNull(pattern.audio))
        require(source.scheme == "content")
        val previous = RingtoneManager.getActualDefaultRingtoneUri(context, TYPE)
        val previousSource = HapticRingStore.installedSource(context, previous)
        val reuse = previous != null && (RingtoneIdentity.same(source.toString(), previous.toString()) ||
            (previousSource == source.toString() && sameAudio(context, source, previous)))
        val created = if (reuse || isRingtone(context, source)) null else publish(context, source, pattern.name)
        val target = if (reuse) requireNotNull(previous) else created ?: source
        try {
            if (!reuse) RingtoneManager.setActualDefaultRingtoneUri(context, TYPE, target)
            val actual = requireNotNull(RingtoneManager.getActualDefaultRingtoneUri(context, TYPE))
            check(RingtoneIdentity.same(actual.toString(), target.toString()))
            HapticRingStore.put(context, "default", pattern.copy(audio = actual.toString()), waveform,
                appliedSource = source.toString())
        } catch (failure: Exception) {
            // Do not remove a tone still selected by Android, or roll back a concurrent user change.
            if (!reuse) runCatching {
                val current = RingtoneManager.getActualDefaultRingtoneUri(context, TYPE)
                if (RingtoneIdentity.same(current?.toString(), target.toString())) {
                    RingtoneManager.setActualDefaultRingtoneUri(context, TYPE, previous)
                }
                val selected = RingtoneManager.getActualDefaultRingtoneUri(context, TYPE)
                if (created != null && !RingtoneIdentity.same(selected?.toString(), created.toString())) {
                    context.contentResolver.delete(created, null, null)
                }
            }
            throw failure
        }
    }

    private fun isRingtone(context: Context, uri: Uri): Boolean {
        if (uri.authority != MediaStore.AUTHORITY || !uri.path.orEmpty().contains("/audio/media/")) return false
        return runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.IS_RINGTONE), null, null, null)
                ?.use { it.moveToFirst() && it.getInt(0) == 1 } == true
        }.getOrDefault(false)
    }

    private fun sameAudio(context: Context, source: Uri, current: Uri): Boolean = runCatching {
        fun digest(uri: Uri): ByteArray {
            val hash = java.security.MessageDigest.getInstance("SHA-256")
            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    hash.update(buffer, 0, count)
                }
            }
            return hash.digest()
        }
        digest(source).contentEquals(digest(current))
    }.getOrDefault(false)

    private fun publish(context: Context, source: Uri, name: String): Uri {
        val resolver = context.contentResolver
        val types = MimeTypeMap.getSingleton()
        val mime = resolver.getType(source)?.substringBefore(';')?.lowercase()
            ?.takeIf { it.startsWith("audio/") } ?: run {
                val extension = resolver.query(source, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0)?.substringAfterLast('.', "") else null }
                requireNotNull(types.getMimeTypeFromExtension(extension?.lowercase())?.takeIf { it.startsWith("audio/") })
            }
        val suffix = when (mime) {
            "audio/mpeg" -> "mp3"
            "audio/mp4", "audio/x-m4a" -> "m4a"
            "audio/x-wav", "audio/wav" -> "wav"
            else -> requireNotNull(types.getExtensionFromMimeType(mime))
        }
        val title = name.replace(Regex("""[^\p{L}\p{N} _.-]"""), "_").trim(' ', '.').ifBlank { "OFlow" }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$title.$suffix")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_RINGTONES + "/OFlow")
            put(MediaStore.Audio.Media.IS_RINGTONE, 1)
            put(MediaStore.Audio.Media.IS_MUSIC, 0)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val item = requireNotNull(resolver.insert(collection, values))
        try {
            requireNotNull(resolver.openInputStream(source)).use { input ->
                requireNotNull(resolver.openOutputStream(item, "w")).use { output ->
                    check(input.copyTo(output, 65536) > 0)
                }
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            check(resolver.update(item, values, null, null) == 1)
            return item
        } catch (failure: Exception) {
            runCatching { resolver.delete(item, null, null) }
            throw failure
        }
    }
}
