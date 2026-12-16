package dev.ravindran.ythub.mobile

import android.content.ClipboardManager
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow

/** Opt-in. Looks only when HERTIX comes to the front, and keeps nothing but a matching link. */
internal object ClipboardLinks {
    val offer = MutableStateFlow<String?>(null)
    private val link = Regex("https://(?:www\\.|m\\.|music\\.)?(?:youtube\\.com/(?:watch\\?|playlist\\?|shorts/)|youtu\\.be/)[^\\s]+")

    fun find(text: String): String? = link.find(text)?.value

    fun check(context: Context) {
        if (!MusicRepository.ready.value || !MusicRepository.state.value.settings.clipboardLinks) return
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() ?: return
        val found = find(text.take(2_000)) ?: return
        // Remember what was already offered so the same link is asked about only once.
        val prefs = context.getSharedPreferences("clipboard", Context.MODE_PRIVATE)
        if (prefs.getInt("seen", 0) == found.hashCode()) return
        prefs.edit().putInt("seen", found.hashCode()).apply()
        offer.value = found
    }
}
