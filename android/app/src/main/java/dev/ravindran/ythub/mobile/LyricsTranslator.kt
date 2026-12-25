package dev.ravindran.ythub.mobile

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Translates lyrics on the phone. Only the language model is downloaded, once; the words are not uploaded. */
internal object LyricsTranslator {
    private val finished = object : LinkedHashMap<Pair<List<String>, String>, List<String?>>(8, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<List<String>, String>, List<String?>>?) = size > 12
    }

    /** One entry per line, null where there is nothing to translate. [onProgress] receives the lines done so far. */
    suspend fun translate(lines: List<String>, target: String, wifiOnly: Boolean, onProgress: (List<String?>) -> Unit): List<String?> {
        val key = lines to target
        synchronized(finished) { finished[key] }?.let { return it }
        val sources = LyricsLanguage.sources(lines, target)
        val result = arrayOfNulls<String>(lines.size)
        for (source in sources.filterNotNull().distinct()) {
            val client = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build())
            try {
                val conditions = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
                client.downloadModelIfNeeded(conditions).awaitResult()
                val repeated = HashMap<String, String>() // choruses are translated once
                lines.forEachIndexed { index, line ->
                    if (sources[index] != source) return@forEachIndexed
                    result[index] = repeated[line] ?: client.translate(line).awaitResult().also { repeated[line] = it }
                    onProgress(result.toList())
                }
            } finally { client.close() }
        }
        return result.toList().also { synchronized(finished) { finished[key] = it } }
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { waiting ->
        addOnSuccessListener { if (waiting.isActive) waiting.resume(it) }
        addOnFailureListener { if (waiting.isActive) waiting.resumeWithException(it) }
        addOnCanceledListener { waiting.cancel() }
    }
}
