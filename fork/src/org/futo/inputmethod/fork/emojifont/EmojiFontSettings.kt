package org.futo.inputmethod.fork.emojifont

import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.uix.actions.PersistentEmojiState
import org.futo.inputmethod.latin.uix.settings.NavigationItem
import org.futo.inputmethod.latin.uix.settings.NavigationItemStyle
import org.futo.inputmethod.latin.uix.settings.SettingToggleRaw
import org.futo.inputmethod.latin.uix.settings.UserSettingsMenu
import org.futo.inputmethod.latin.uix.settings.userSettingDecorationOnly
import org.futo.inputmethod.latin.uix.settings.userSettingNavigationItem

private const val NAV_PATH = "forkEmojiFont"
private val PreviewEmoji = listOf("😀", "😂", "🥰", "👍🏽", "❤️", "👩‍💻", "🐱", "🍕", "🇮🇳")

/** Entry shown in upstream's Keyboard settings menu. */
val EmojiFontSettingItem = userSettingNavigationItem(
    title = R.string.fork_emoji_font_title,
    subtitle = R.string.fork_emoji_font_subtitle,
    style = NavigationItemStyle.Misc,
    navigateTo = NAV_PATH,
    icon = R.drawable.smile
)

val EmojiFontSettingsMenu = UserSettingsMenu(
    title = R.string.fork_emoji_font_title,
    navPath = NAV_PATH,
    registerNavPath = true,
    settings = listOf(userSettingDecorationOnly { EmojiFontSettings() })
)

@Composable
private fun EmojiFontSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision = EmojiFont.revision

    val name = remember(revision) { EmojiFont.fontName(context) }
    val enabled = remember(revision) { EmojiFont.isEnabled(context) }
    val family = remember(revision) { EmojiFont.typeface(context)?.let { FontFamily(it) } }

    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun change(block: () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                EmojiFont.notifyChanged()
                // The emoji list only holds emoji which were drawable when it was loaded
                if (PersistentEmojiState.emojis.value != null) {
                    PersistentEmojiState.loadEmojis(context)
                }
            } catch (e: Exception) {
                Log.e("EmojiFont", "Could not change the emoji font", e)
                error = e.message ?: e.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }

    // Any type, as few file providers report a font MIME type for .ttf files
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) change { EmojiFont.importFont(context, uri) }
    }

    Text(
        PreviewEmoji.joinToString(" ") { EmojiFont.display(it) },
        fontFamily = family,
        fontSize = 28.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(16.dp)
    )

    NavigationItem(
        title = stringResource(R.string.fork_emoji_font_choose),
        subtitle = when {
            busy -> stringResource(R.string.fork_emoji_font_loading)
            name != null -> name
            else -> stringResource(R.string.fork_emoji_font_choose_subtitle)
        },
        style = NavigationItemStyle.Misc,
        navigate = { if (!busy) picker.launch(arrayOf("*/*")) }
    )

    error?.let {
        Text(
            stringResource(R.string.fork_emoji_font_error, it),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(16.dp, 8.dp)
        )
    }

    if (name != null) {
        SettingToggleRaw(
            title = stringResource(R.string.fork_emoji_font_enable),
            subtitle = stringResource(R.string.fork_emoji_font_enable_subtitle),
            enabled = enabled,
            setValue = { value -> change { EmojiFont.setEnabled(context, value) } },
            disabled = busy
        )
        NavigationItem(
            title = stringResource(R.string.fork_emoji_font_remove),
            style = NavigationItemStyle.MiscNoArrow,
            navigate = { change { EmojiFont.remove(context) } }
        )
    }

    Text(
        stringResource(R.string.fork_emoji_font_scope_note),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp, 8.dp)
    )
}
