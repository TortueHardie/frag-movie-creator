package dev.highlights.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import java.nio.file.Path

/*
 * Boutons et puces de l'application. Mêmes noms et mêmes paramètres que ceux de Material : sans import, un écran du
 * paquet prend ceux-ci, et toute l'application (parcours, dialogues compris) a les mêmes, sans le contour gris ni la
 * forme de pilule de Material.
 */

private val BUTTON_SHAPE = RoundedCornerShape(7.dp)
private val BUTTON_PADDING = PaddingValues(horizontal = 18.dp, vertical = 9.dp)

/** Bouton principal : aplat corail. */
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    contentPadding: PaddingValues = BUTTON_PADDING,
    content: @Composable RowScope.() -> Unit,
) = CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
    // Sans la marge tactile de 48 dp : invisible, elle écartait les boutons empilés et décalait ceux d'une ligne.
    androidx.compose.material3.Button(onClick, modifier, enabled, BUTTON_SHAPE, colors, elevation = null, contentPadding = contentPadding) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)) { content() }
    }
}

/** Bouton secondaire : un aplat discret au lieu d'un contour, lisible sur tous les fonds (translucide). */
@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = BUTTON_PADDING,
    content: @Composable RowScope.() -> Unit,
) = Button(
    onClick, modifier, enabled,
    ButtonDefaults.buttonColors(containerColor = Palette.control, contentColor = Palette.text, disabledContainerColor = Palette.control.copy(alpha = 0.05f)),
    contentPadding, content,
)

/** Puce de choix : choisie, elle prend la couleur du texte (le corail reste aux actions). */
@Composable
fun FilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier.clip(BUTTON_SHAPE).background(if (selected) Palette.text else Palette.control)
            .selectable(selected, enabled = enabled, role = Role.Tab, onClick = onClick).alpha(if (enabled) 1f else 0.4f)
            .padding(horizontal = 13.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (selected) Palette.background else Palette.textMuted) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)) { label() }
        }
    }
}

/** Curseur : le reste de la barre en discret ; celui de Material prenait la couleur du texte, plus voyant que la valeur. */
@Composable
internal fun sliderColors() = SliderDefaults.colors(thumbColor = Palette.accent, activeTrackColor = Palette.accent, inactiveTrackColor = Palette.outline)

/** Lien d'action dans une phrase ou sous une liste. */
@Composable
fun LinkText(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = if (enabled) Palette.accent else Palette.textMuted,
        modifier = modifier.clip(RoundedCornerShape(5.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 3.dp, vertical = 3.dp),
    )
}

/**
 * « 213 kills » avec le nombre en grand et le reste en petit : la phrase vient entière des traductions, où le nombre
 * n'est pas toujours devant.
 */
internal fun bigCount(text: String, small: TextUnit): AnnotatedString = buildAnnotatedString {
    val number = NUMBER.find(text)
    if (number == null) return@buildAnnotatedString append(text)
    val rest = SpanStyle(fontSize = small)
    pushStyle(rest); append(text.substring(0, number.range.first)); pop()
    append(number.value)
    pushStyle(rest); append(text.substring(number.range.last + 1)); pop()
}

private val NUMBER = Regex("""\d+([\u00A0\u202F .,]\d+)*""")

@Composable
fun BigCount(text: String, size: TextUnit, small: TextUnit, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Text(bigCount(text, small), style = display(size), color = color, modifier = modifier, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * Image d'un mur, recadrée pour remplir sa place. Demandée à l'affichage seulement ([UiActions.wantPicture]) : une
 * bibliothèque de cent parties n'en extrait que ce qu'on regarde. [dim] : ternie, pour ce qui n'est pas choisi.
 */
@Composable
fun WallPicture(key: String, pictures: Map<String, Path>, actions: UiActions, modifier: Modifier = Modifier, dim: Boolean = false) {
    LaunchedEffect(key) { actions.wantPicture(key) }
    Box(modifier.background(Palette.surfaceHigh)) {
        rememberImage(pictures[key])?.let {
            Image(it, contentDescription = null, contentScale = ContentScale.Crop, colorFilter = if (dim) DIM else null, modifier = Modifier.fillMaxSize())
        }
    }
}

private val DIM = ColorFilter.colorMatrix(
    ColorMatrix().apply {
        setToSaturation(0.55f)
        timesAssign(ColorMatrix().apply { setToScale(0.72f, 0.72f, 0.72f, 1f) })
    },
)

/** Titre d'un écran, ce qu'on y fait, et ses filtres à droite. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ScreenTitle(title: String, hint: String? = null, modifier: Modifier = Modifier, trailing: (@Composable RowScope.() -> Unit)? = null) {
    Row(modifier, verticalAlignment = Alignment.Bottom, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(20.dp)) {
        Text(title, style = MaterialTheme.typography.headlineLarge, maxLines = 2)
        Text(hint.orEmpty(), style = MaterialTheme.typography.bodyLarge, color = Palette.textMuted, modifier = Modifier.weight(1f).padding(bottom = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        trailing?.invoke(this)
    }
}
