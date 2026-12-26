package com.seda.recorder.ui

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.format.DateUtils
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seda.recorder.R
import com.seda.recorder.app
import com.seda.recorder.library.Edit
import com.seda.recorder.library.Library
import com.seda.recorder.library.Part
import com.seda.recorder.library.Recording
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

/** How the list can be sorted. */
private enum class Order(val label: Int) { NEWEST(R.string.sort_newest), OLDEST(R.string.sort_oldest), NAME(R.string.sort_name), LONGEST(R.string.sort_longest) }

private enum class Sort(val label: Int, val holds: (Recording) -> Boolean) {
    ALL(R.string.filter_all, { true }), SOUND(R.string.filter_sound, { !it.video && !it.details.call }),
    CALLS(R.string.calls, { it.details.call }), VIDEOS(R.string.filter_videos, { it.video }),
}

@Composable
fun LibraryScreen(onOpen: (Long) -> Unit, onTrash: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val library = context.app.library
    val scope = context.app.scope
    val recordings by library.recordings.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf<String?>(null) }
    var order by rememberSaveable { mutableStateOf(Order.NEWEST) }
    var favorites by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf(Sort.ALL) }
    var menu by remember { mutableStateOf(false) }
    var chosen by rememberSaveable { mutableStateOf(emptyList<Long>()) }
    var joining by remember { mutableStateOf<Edit?>(null) }
    var deleting by remember { mutableStateOf(emptyList<Recording>()) }
    val change = rememberWriteAccess()

    LifecycleResumeEffect(Unit) {
        library.refresh()
        onPauseOrDispose {}
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { importAll(context, it) }
    val readAll = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { library.refresh() }
    BackHandler(search != null) { search = null }
    BackHandler(chosen.isNotEmpty()) { chosen = emptyList() }

    val all = recordings.orEmpty()
    val sorts = Sort.entries.filter { it == Sort.ALL || all.any(it.holds) }
    // The last video may just have been deleted.
    val only = sort.takeIf { it in sorts } ?: Sort.ALL
    val shown = all.filter { only.holds(it) && (!favorites || it.details.favorite) && it.name.contains(search.orEmpty().trim(), ignoreCase = true) }.let { list ->
        when (order) {
            Order.NEWEST -> list
            Order.OLDEST -> list.reversed()
            Order.NAME -> list.sortedBy { it.name.lowercase() }
            Order.LONGEST -> list.sortedByDescending { it.seconds }
        }
    }
    val picked = all.filter { it.id in chosen }

    // A list normally stays where it is, which would leave a new recording just out of sight above it.
    val list = rememberLazyListState()
    var newest by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(all.firstOrNull()?.id) {
        val first = all.firstOrNull()?.id ?: return@LaunchedEffect
        if (newest != null && newest != first && order == Order.NEWEST) list.requestScrollToItem(0)
        newest = first
    }

    Column(modifier.fillMaxSize()) {
        when {
            picked.isNotEmpty() -> Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton({ chosen = emptyList() }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.cancel)) }
                Text(pluralStringResource(R.plurals.chosen, picked.size, picked.size), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (picked.size > 1 && picked.none { it.video }) TextButton({ joining = join(context, picked) }) { Text(stringResource(R.string.join)) }
                IconButton({ share(context, picked) }) { Icon(painterResource(R.drawable.ic_share), stringResource(R.string.share)) }
                IconButton({ deleting = picked }) { Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete)) }
            }
            search != null -> SearchField(search.orEmpty(), { search = it }) { search = null }
            else -> MainTitle(stringResource(R.string.recordings)) {
                IconButton({ search = "" }) { Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search)) }
                Box {
                    IconButton({ menu = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more)) }
                    DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.medium) {
                        for (entry in Order.entries) {
                            DropdownMenuItem(
                                { Text(stringResource(entry.label)) }, { order = entry; menu = false; list.requestScrollToItem(0) },
                                trailingIcon = { if (entry == order) Icon(painterResource(R.drawable.ic_check), stringResource(R.string.chosen_now), tint = MaterialTheme.colorScheme.primary) },
                            )
                        }
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        DropdownMenuItem({ Text(stringResource(R.string.import_files)) }, { menu = false; import.launch(arrayOf("audio/*", "video/*")) }, leadingIcon = { SmallIcon(R.drawable.ic_download) })
                        if (Library.CAN_UNDO) {
                            DropdownMenuItem({ Text(stringResource(R.string.trash)) }, { menu = false; onTrash() }, leadingIcon = { SmallIcon(R.drawable.ic_delete) })
                        }
                        DropdownMenuItem(
                            { Text(stringResource(R.string.find_older)) },
                            {
                                menu = false
                                readAll.launch(
                                    if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO)
                                    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE),
                                )
                            },
                            leadingIcon = { SmallIcon(R.drawable.ic_search) },
                        )
                    }
                }
            }
        }
        if (all.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                // "All" means all: it also ends the choice of favourites.
                if (sorts.size > 2) for (entry in sorts) Pill(entry == only && (entry != Sort.ALL || !favorites), stringResource(entry.label), onPage = true) {
                    sort = entry
                    if (entry == Sort.ALL) favorites = false
                    list.requestScrollToItem(0)
                }
                Pill(favorites, stringResource(R.string.favorites), icon = if (favorites) R.drawable.ic_star else R.drawable.ic_star_off, onPage = true) {
                    favorites = !favorites
                    list.requestScrollToItem(0)
                }
            }
        }
        if (recordings != null && shown.isEmpty()) {
            Empty(if (all.isEmpty()) R.drawable.ic_wave else R.drawable.ic_search, stringResource(if (all.isEmpty()) R.string.no_recordings else R.string.nothing_found), Modifier.fillMaxSize())
        }
        // Sorted by time, the list has a title for every day or month.
        val byTime = order == Order.NEWEST || order == Order.OLDEST
        val parts = remember(shown, byTime) { if (byTime) shown.groupBy { period(context, it.made) }.toList() else listOf("" to shown) }
        LazyColumn(state = list, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp)) {
            for ((title, part) in parts) {
                item("title $title") { if (title.isEmpty()) Spacer(Modifier.height(12.dp)) else GroupTitle(title, Modifier.padding(top = 16.dp)) }
                itemsIndexed(part, { _, it -> it.id }) { index, recording ->
                    RecordingRow(
                        recording, recording.id in chosen, index, part.size,
                        onClick = { if (chosen.isEmpty()) onOpen(recording.id) else chosen = chosen.toggle(recording.id) },
                        onLongClick = { chosen = chosen.toggle(recording.id) },
                        onFavorite = { scope.launch { library.changeDetails(recording.id) { it.copy(favorite = !it.favorite) } } },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }

    if (deleting.isNotEmpty()) DeleteDialog(deleting, { deleting = emptyList() }) {
        change(deleting) { library.moveToTrash(it) }
        deleting = emptyList()
        chosen = emptyList()
    }
    joining?.let { ExportSheet(it, stringResource(R.string.join), { joining = null }) { id -> joining = null; chosen = emptyList(); onOpen(id) } }
}

@Composable
private fun SearchField(text: String, onText: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val clear = Color.Transparent
    TextField(
        text, onText, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).focusRequester(focus), singleLine = true, shape = CircleShape,
        placeholder = { Text(stringResource(R.string.search)) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
        trailingIcon = { IconButton(onClose) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close)) } },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            focusedIndicatorColor = clear, unfocusedIndicatorColor = clear,
        ),
    )
}

/** Today, yesterday, or the month. */
private fun period(context: Context, time: Long): String {
    val day = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    return when {
        day >= today -> context.getString(R.string.today)
        day == today.minusDays(1) -> context.getString(R.string.yesterday)
        else -> DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_MONTH_DAY)
    }
}

private fun List<Long>.toggle(id: Long) = if (id in this) this - id else this + id

private fun join(context: Context, recordings: List<Recording>): Edit {
    val inOrder = recordings.sortedBy { it.made }
    return Edit(
        context.getString(R.string.joined_name, inOrder.first().name), inOrder.map { Part(it.uri, 0f, it.seconds, it.details.markers) },
        context.app.options.options.value.format,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecordingRow(
    recording: Recording, chosen: Boolean, index: Int, count: Int, onClick: () -> Unit, onLongClick: () -> Unit, onFavorite: (() -> Unit)?, modifier: Modifier = Modifier, end: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val back by animateColorAsState(if (chosen) colors.primaryContainer else colors.surfaceContainerLow, label = "row")
    // Together the rows of a day look like one card.
    val top = if (index == 0) 24.dp else 4.dp
    val bottom = if (index == count - 1) 24.dp else 4.dp
    Row(
        modifier.padding(bottom = 2.dp).fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom)).background(back)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick).semantics { selected = chosen }.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumb(recording, chosen)
        Column(Modifier.weight(1f).padding(start = 14.dp, end = if (onFavorite == null) 12.dp else 0.dp), Arrangement.spacedBy(2.dp)) {
            Text(recording.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text(
                "${clock(recording.seconds)} · ${shortDay(context, recording.made)} · ${recording.extension.uppercase()} · ${megabytes(recording.bytes)}",
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            )
        }
        if (onFavorite != null) IconButton(onFavorite) {
            Icon(
                painterResource(if (recording.details.favorite) R.drawable.ic_star else R.drawable.ic_star_off),
                stringResource(if (recording.details.favorite) R.string.remove_favorite else R.string.favorite), Modifier.size(22.dp),
                tint = if (recording.details.favorite) colors.primary else colors.outline.copy(alpha = 0.7f),
            )
        }
        end()
    }
}

@Composable
fun TrashScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val library = context.app.library
    val scope = context.app.scope
    val trash by library.trash.collectAsStateWithLifecycle()
    var asked by remember { mutableStateOf<Recording?>(null) }
    var emptying by remember { mutableStateOf(false) }
    Page(stringResource(R.string.trash), onBack, actions = {
        if (trash.isNotEmpty()) TextButton({ emptying = true }) { Text(stringResource(R.string.empty_trash)) }
    }) { modifier ->
        if (trash.isEmpty()) Empty(R.drawable.ic_delete, stringResource(R.string.trash_empty), modifier.fillMaxSize())
        else LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 12.dp)) {
            item { Note(stringResource(R.string.trash_note), Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) }
            itemsIndexed(trash, { _, it -> it.id }) { index, recording -> 
                RecordingRow(recording, false, index, trash.size, { asked = recording }, {}, null) {
                    TextButton({ scope.launch { library.restore(listOf(recording)) } }) { Text(stringResource(R.string.restore)) }
                }
            }
        }
    }
    asked?.let { recording ->
        AlertDialog(
            onDismissRequest = { asked = null },
            title = { Text(recording.name) },
            confirmButton = { TextButton({ scope.launch { library.restore(listOf(recording)) }; asked = null }) { Text(stringResource(R.string.restore)) } },
            dismissButton = { TextButton({ scope.launch { library.deleteForever(listOf(recording)) }; asked = null }) { Text(stringResource(R.string.delete_forever)) } },
        )
    }
    if (emptying) {
        AlertDialog(
            onDismissRequest = { emptying = false },
            title = { Text(stringResource(R.string.empty_trash)) },
            text = { Text(pluralStringResource(R.plurals.delete_forever_text, trash.size, trash.size)) },
            confirmButton = { TextButton({ scope.launch { library.deleteForever(trash) }; emptying = false }) { Text(stringResource(R.string.delete_forever)) } },
            dismissButton = { TextButton({ emptying = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
fun DeleteDialog(recordings: List<Recording>, onClose: () -> Unit, onDelete: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(pluralStringResource(R.plurals.delete_title, recordings.size, recordings.size)) },
    text = {
        Text(if (Library.CAN_UNDO) stringResource(R.string.delete_text) else pluralStringResource(R.plurals.delete_forever_text, recordings.size, recordings.size))
    },
    confirmButton = { TextButton(onDelete) { Text(stringResource(R.string.delete)) } },
    dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
)

@Composable
fun RenameDialog(recording: Recording, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val change = rememberWriteAccess()
    // The old name is selected, so typing replaces it and a tap keeps it.
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(recording.name, TextRange(0, recording.name.length))) }
    var taken by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val save = {
        if (name.text.isNotBlank()) change(listOf(recording)) { list ->
            val done = context.app.library.rename(list.first(), name.text)
            scope.launch { if (done) onClose() else taken = true }
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.rename)) },
        text = {
            OutlinedTextField(
                name, { if (it.text != name.text) taken = false; name = it }, Modifier.focusRequester(focus), label = { Text(stringResource(R.string.name)) }, singleLine = true, isError = taken,
                supportingText = { if (taken) Text(stringResource(R.string.name_taken)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { save() },
            )
        },
        confirmButton = {
            TextButton(save, enabled = name.text.isNotBlank()) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Android lets an app change only its own files. For recordings from an earlier installation, the
 * returned function first shows Android's question to the user.
 */
@Composable
fun rememberWriteAccess(): (List<Recording>, suspend (List<Recording>) -> Unit) -> Unit {
    val context = LocalContext.current
    var waiting by remember { mutableStateOf<(suspend () -> Unit)?>(null) }
    fun run(action: suspend () -> Unit) {
        context.app.scope.launch {
            try {
                action()
            } catch (e: SecurityException) {
                Log.w("Library", "Not allowed", e)
                Toast.makeText(context, R.string.not_allowed, Toast.LENGTH_LONG).show()
            }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) waiting?.let(::run)
        waiting = null
    }
    return { recordings, action ->
        val foreign = recordings.filter { !it.own }
        if (foreign.isEmpty() || Build.VERSION.SDK_INT < 30) run { action(recordings) } else {
            waiting = { action(recordings) }
            launcher.launch(IntentSenderRequest.Builder(MediaStore.createWriteRequest(context.contentResolver, foreign.map { it.uri }).intentSender).build())
        }
    }
}

fun share(context: Context, recordings: List<Recording>) {
    val uris = ArrayList(recordings.map { it.uri })
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]).setType(recordings[0].mimeType)
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .setType(if (recordings.all { it.video }) "video/*" else if (recordings.none { it.video }) "audio/*" else "*/*")
    }
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    intent.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    chooseApp(context, intent)
}

fun importAll(context: Context, sources: List<Uri>) {
    val app = context.app
    app.scope.launch {
        val done = mutableListOf<Long>()
        for (source in sources) {
            try {
                done += app.library.import(source)
            } catch (e: Exception) {
                Log.w("Library", "Cannot import", e)
            }
        }
        val failed = sources.size - done.size
        app.imported.value = done
        if (done.isNotEmpty()) Toast.makeText(app, app.resources.getQuantityString(R.plurals.imported, done.size, done.size), Toast.LENGTH_SHORT).show()
        if (failed > 0) Toast.makeText(app, app.resources.getQuantityString(R.plurals.import_failed, failed, failed), Toast.LENGTH_LONG).show()
    }
}
