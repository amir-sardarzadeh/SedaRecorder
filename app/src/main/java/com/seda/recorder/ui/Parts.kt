package com.seda.recorder.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seda.recorder.R

val CARD = RoundedCornerShape(24.dp)

/** On a tablet, settings don't get wider than this, or they would be hard to read. */
val WIDEST = 640.dp

/** Rows that belong together, on one card. The rows are kept apart by a thin gap. */
@Composable
fun Group(title: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(modifier.fillMaxWidth()) {
    if (title != null) GroupTitle(title)
    Column(Modifier.fillMaxWidth().clip(CARD), Arrangement.spacedBy(2.dp), content = content)
}

@Composable
fun GroupTitle(title: String, modifier: Modifier = Modifier) = Text(
    title, modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** The space of one row in a [Group]. */
@Composable
fun Modifier.cell() = fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)

private val INSIDE = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)

@Composable
fun Cell(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.cell().then(INSIDE), Arrangement.spacedBy(8.dp), content = content)

/** Two or three alternatives side by side. The mark glides to the chosen one. */
@Composable
fun <T> Choice(options: List<Pair<T, String>>, selected: T, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    val at by animateFloatAsState(options.indexOfFirst { it.first == selected }.coerceAtLeast(0).toFloat(), label = "choice")
    val mark = MaterialTheme.colorScheme.primary
    Row(
        modifier.fillMaxWidth().clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(4.dp).drawBehind {
            val width = size.width / options.size
            val x = (if (layoutDirection == LayoutDirection.Ltr) at else options.size - 1 - at) * width
            drawRoundRect(mark, Offset(x, 0f), Size(width, size.height), CornerRadius(size.height / 2))
        }.selectableGroup(),
    ) {
        for ((value, label) in options) {
            Box(
                Modifier.weight(1f).clip(CircleShape).selectable(value == selected, role = Role.RadioButton) { onSelect(value) }.heightIn(min = 40.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                Alignment.Center,
            ) {
                Text(
                    label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge,
                    color = if (value == selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** A rounded button that can stay on. [onPage] is for the ones that don't lie on a card. */
@Composable
fun Pill(selected: Boolean, label: String, modifier: Modifier = Modifier, icon: Int? = null, onPage: Boolean = false, enabled: Boolean = true, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    FilterChip(
        selected, onClick, { Text(label) }, modifier, enabled, icon?.let { { SmallIcon(it) } }, trailing, CircleShape,
        FilterChipDefaults.filterChipColors(
            containerColor = if (onPage) colors.surfaceContainerLow else colors.secondaryContainer, labelColor = colors.onSurface, iconColor = colors.onSurfaceVariant,
            selectedContainerColor = colors.primary, selectedLabelColor = colors.onPrimary, selectedLeadingIconColor = colors.onPrimary, selectedTrailingIconColor = colors.onPrimary,
            disabledContainerColor = (if (onPage) colors.surfaceContainerLow else colors.secondaryContainer).copy(alpha = 0.5f),
        ),
        border = null,
    )
}

/** More alternatives than fit side by side. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Chips(title: String?, options: List<Pair<T, String>>, selected: T, note: String? = null, onSelect: (T) -> Unit) {
    Column(Modifier.cell().then(INSIDE)) {
        if (title != null) Text(title, Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, label) in options) Pill(value == selected, label) { onSelect(value) }
        }
        if (note != null) Note(note)
    }
}

/** An icon on a soft patch, at the start of a row. */
@Composable
fun Badge(icon: Int, back: Color = MaterialTheme.colorScheme.primaryContainer, front: Color = MaterialTheme.colorScheme.onPrimaryContainer) =
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(back), Alignment.Center) { Icon(painterResource(icon), null, Modifier.size(22.dp), front) }

@Composable
private fun RowLine(modifier: Modifier, content: @Composable RowScope.() -> Unit) =
    Row(Modifier.cell().then(modifier).heightIn(min = 56.dp).then(INSIDE), Arrangement.spacedBy(16.dp), Alignment.CenterVertically, content)

@Composable
fun SwitchRow(title: String, note: String?, checked: Boolean, enabled: Boolean = true, icon: Int? = null, onChange: (Boolean) -> Unit) =
    RowLine(Modifier.toggleable(checked, enabled, Role.Switch, onValueChange = onChange)) {
        if (icon != null) Badge(icon)
        TitleAndNote(title, note, Modifier.weight(1f).graphicsLayer { alpha = if (enabled) 1f else 0.5f })
        Switch(checked, null, enabled = enabled)
    }

@Composable
fun RadioRow(title: String, note: String?, selected: Boolean, onSelect: () -> Unit) =
    RowLine(Modifier.selectable(selected, role = Role.RadioButton, onClick = onSelect)) {
        RadioButton(selected, null)
        TitleAndNote(title, note, Modifier.weight(1f))
    }

/** Leads somewhere else. Without [onClick] it only tells something. */
@Composable
fun LinkRow(title: String, note: String?, icon: Int? = null, onClick: (() -> Unit)? = null) =
    RowLine(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)) {
        if (icon != null) Badge(icon)
        TitleAndNote(title, note, Modifier.weight(1f))
        if (onClick != null) Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(20.dp), MaterialTheme.colorScheme.outline)
    }

@Composable
private fun TitleAndNote(title: String, note: String?, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(2.dp)) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    if (note != null) Note(note)
}

/** A row with a slider or something else below its title. */
@Composable
fun Labelled(title: String, value: String, content: @Composable () -> Unit) = Column(Modifier.cell().then(INSIDE)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Text(value, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.primary)
    }
    content()
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun SmallIcon(icon: Int) = Icon(painterResource(icon), null, Modifier.size(18.dp))

/** The dark panel that shows sound, with its name above the picture. */
@Composable
fun Modifier.display(): Modifier = LocalSoundColors.current.let { clip(CARD).background(it.box).border(1.dp, it.edge, CARD) }

/** The name of one of the main pages, with its buttons. */
@Composable
fun MainTitle(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) =
    Row(modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }

/** What a page says when there is nothing on it yet. */
@Composable
fun Empty(icon: Int, text: String, modifier: Modifier = Modifier) =
    Column(modifier.fillMaxWidth().padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Box(Modifier.size(88.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), Alignment.Center) {
            Icon(painterResource(icon), null, Modifier.size(40.dp), MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(title, Modifier.padding(horizontal = 8.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}, toBottom: Boolean = false, content: @Composable (Modifier) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge) },
                navigationIcon = { IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) } },
                actions = { actions() },
            )
        },
    ) { padding ->
        // With [toBottom], the page itself keeps its content clear of Android's buttons.
        content(if (toBottom) Modifier.padding(padding.calculateStartPadding(LocalLayoutDirection.current), padding.calculateTopPadding(), padding.calculateEndPadding(LocalLayoutDirection.current)) else Modifier.padding(padding))
    }
}

/** The content of a page of settings: groups below each other. On a tablet they don't get too wide to read. */
@Composable
fun Groups(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = WIDEST).fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 24.dp), Arrangement.spacedBy(20.dp), content = content)
    }

/** The button at the end of a sheet. */
@Composable
fun BigButton(label: Int, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled) { Text(stringResource(label), style = MaterialTheme.typography.titleMedium) }

/** One line that gets smaller letters rather than being cut off. */
@Composable
fun FitText(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) =
    Text(text, modifier, color, TextAutoSize.StepBased(6.sp, style.fontSize, 0.5.sp), softWrap = false, maxLines = 1, style = style)
