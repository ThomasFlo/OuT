package com.homestock.ui.screens.onboarding

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.WineBar
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.homestock.MainActivity
import com.homestock.R
import com.homestock.ui.feedback.LocalUiMessages

private class IntroPage(val icon: ImageVector, val title: String, val text: String)

private val PAGES = listOf(
    IntroPage(
        Icons.Filled.Inventory2,
        "Rangez",
        "Décrivez votre maison en zones (garage, cuisine…) et en emplacements " +
            "(étagère, tiroir…), puis ajoutez vos objets avec une photo. " +
            "Photographiez aussi l'emplacement : vous le reconnaîtrez du premier coup d'œil.",
    ),
    IntroPage(
        Icons.Filled.Mic,
        "Retrouvez",
        "Cherchez un objet par son nom, ou touchez « Où est… ? » et demandez " +
            "simplement : « Où est le tournevis ? ». oùT vous répond à voix haute " +
            "et ouvre sa fiche.",
    ),
    IntroPage(
        Icons.Filled.WineBar,
        "Votre cave",
        "Suivez vos bouteilles, même celles gardées chez vos parents. " +
            "Importez-en plusieurs d'un coup depuis une photo de l'étagère, " +
            "et « Déboucher » tient le compte à jour.",
    ),
)

/**
 * The 3 intro screens shown once after the first setup (and again from
 * Réglages › « Revoir la présentation »): « Rangez », « Retrouvez »,
 * « Votre cave ». « Passer » on every screen; the last one offers to pin
 * « Où est… ? » on the home screen. Back goes to the previous page, and
 * from the first one counts as « Passer ».
 *
 * @param onFinish called once, by « Passer », « Commencer » or back.
 */
@Composable
fun OnboardingScreen(onFinish: () -> Unit) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    val last = PAGES.lastIndex
    val context = LocalContext.current
    val uiMessages = LocalUiMessages.current
    val canPin = remember(context) { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }
    var pinRequested by rememberSaveable { mutableStateOf(false) }

    BackHandler { if (page > 0) page-- else onFinish() }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PageDots(current = page, count = PAGES.size, modifier = Modifier.weight(1f))
            TextButton(onClick = onFinish) { Text("Passer") }
        }

        val current = PAGES[page]
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                Modifier
                    .size(128.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    current.icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(64.dp),
                )
            }
            Spacer(Modifier.height(32.dp))
            Text(
                current.title,
                style = MaterialTheme.typography.headlineLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(16.dp))
            Text(
                current.text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (page == last && canPin) {
                Spacer(Modifier.height(32.dp))
                OutlinedButton(
                    onClick = {
                        if (requestPinVoiceShortcut(context)) {
                            pinRequested = true
                        } else {
                            uiMessages.show("Votre écran d'accueil ne permet pas d'épingler ce raccourci.")
                        }
                    },
                    enabled = !pinRequested,
                ) {
                    Icon(Icons.Filled.PushPin, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (pinRequested) "Raccourci « Où est… ? » demandé"
                        else "Épingler « Où est… ? » sur l'écran d'accueil",
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        Button(
            onClick = { if (page < last) page++ else onFinish() },
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp),
        ) {
            Text(if (page < last) "Suivant" else "Commencer")
        }
    }
}

/** « ● ○ ○ », read « Page 1 sur 3 » by TalkBack. */
@Composable
private fun PageDots(current: Int, count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier.semantics { contentDescription = "Page ${current + 1} sur $count" },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { index ->
            Box(
                Modifier
                    .size(if (index == current) 10.dp else 8.dp)
                    .background(
                        if (index == current) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant,
                        CircleShape,
                    ),
            )
        }
    }
}

/**
 * Asks the launcher to pin the « Où est… ? » shortcut (same id as the
 * static one of res/xml/shortcuts.xml, so no duplicate). Android shows its
 * own confirmation. Returns false when the launcher cannot pin shortcuts.
 */
private fun requestPinVoiceShortcut(context: Context): Boolean {
    if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
    val intent = Intent(context, MainActivity::class.java)
        .setAction(MainActivity.ACTION_VOICE_SEARCH)
    val info = ShortcutInfoCompat.Builder(context, MainActivity.SHORTCUT_VOICE_SEARCH_ID)
        .setShortLabel(context.getString(R.string.shortcut_voice_search_short))
        .setLongLabel(context.getString(R.string.shortcut_voice_search_long))
        .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_voice))
        .setIntent(intent)
        .build()
    return runCatching { ShortcutManagerCompat.requestPinShortcut(context, info, null) }
        .getOrDefault(false)
}
