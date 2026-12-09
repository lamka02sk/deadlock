package io.github.lamka02sk.deadlock.app

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.lamka02sk.deadlock.R
import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.FileEntry
import io.github.lamka02sk.deadlock.remote.RemoteException

// The Files root and file tabs: the state their screens read, and the pure logic around it.

fun nameOf(path: String) = path.substringAfterLast('/')

/** The folder [path] is in; "" for the project's root. */
fun parentOf(path: String) = path.substringBeforeLast('/', "")

/** A file name as typed, with `.sql` added when it is missing (the desktop does not add it). */
fun sqlName(name: String) = name.trim().let { if (it.endsWith(".sql", ignoreCase = true)) it else "$it.sql" }

/** The folders [path] is in, innermost first. */
fun ancestors(path: String) = generateSequence(parentOf(path).takeIf { it.isNotEmpty() }) { p -> parentOf(p).takeIf { it.isNotEmpty() } }

/** A row of the Files tree: [count] is a folder's children shown, [open] whether they are shown. */
data class FileRow(val entry: FileEntry, val name: String, val depth: Int, val count: Int, val open: Boolean)

/**
 * The flat, depth-first list as the tree shows it, indented by path depth. Children of a [collapsed] folder
 * are left out; a [filter] keeps the files whose name has it, with their folders, all of them open.
 */
fun fileRows(entries: List<FileEntry>, collapsed: Set<String>, filter: String): List<FileRow> {
    val f = filter.trim()
    val shown = if (f.isEmpty()) entries else {
        val keep = buildSet {
            for (e in entries) if (!e.dir && nameOf(e.path).contains(f, ignoreCase = true)) {
                add(e.path)
                addAll(ancestors(e.path))
            }
        }
        entries.filter { it.path in keep }
    }
    val counts = shown.groupingBy { parentOf(it.path) }.eachCount()
    val hidden = if (f.isEmpty()) collapsed else emptySet()
    return shown
        .filter { e -> ancestors(e.path).none { it in hidden } }
        .map { FileRow(it, nameOf(it.path), it.path.count { c -> c == '/' }, counts[it.path] ?: 0, it.dir && it.path !in hidden) }
}

/**
 * A name being typed: the inline rename of the entry at [path], or the New file / New folder dialog that
 * creates in folder [path] ("" is the root). [error] is the desktop's refusal in plain words.
 */
data class NameEdit(val path: String, val dir: Boolean, val text: String, val error: String? = null, val busy: Boolean = false)

/** A refused create or rename in plain words. */
fun nameError(e: Throwable, failure: (Throwable) -> String, str: (Int) -> String) = when ((e as? RemoteException)?.code) {
    ErrorCode.Exists -> str(R.string.name_taken)
    ErrorCode.BadParams -> str(R.string.name_refused)
    else -> failure(e)
}

/** What the Files root shows. [filter] is null while the filter field is closed. */
data class FilesState(
    val entries: List<FileEntry>? = null,
    val capped: Boolean = false,
    val error: String? = null,
    val collapsed: Set<String> = emptySet(),
    val filter: String? = null,
    val menu: FileEntry? = null,
    val rename: NameEdit? = null,
    val delete: FileEntry? = null,
    val create: NameEdit? = null,
)

/** The path a rename gives [path]: same folder, the new name (`.sql` kept for a file). */
fun renamed(path: String, dir: Boolean, text: String): String {
    val name = if (dir) text.trim() else sqlName(text)
    return parentOf(path).let { if (it.isEmpty()) name else "$it/$name" }
}

/** [path] after [from] was renamed to [to]: itself, or a path inside the folder that moved. */
fun movedPath(path: String, from: String, to: String): String? = when {
    path == from -> to
    path.startsWith("$from/") -> to + path.removePrefix(from)
    else -> null
}

/**
 * What a file tab keeps on the phone: while the text differs from [base] (what was read or last saved) both
 * are kept, so closing the app loses nothing; once they agree neither is, and the next show reads the file.
 */
fun OpenTab.fileState(text: String, base: String, modified: Long?, unsavedLabel: String) =
    if (text == base) copy(text = "", base = null, modified = modified, dirty = null)
    else copy(text = text, base = base, modified = modified, dirty = unsavedLabel)

/** A file tab with changes not written to the computer yet. */
val OpenTab.unsaved get() = kind == TabKind.File && base != null && text != base

/** [v] with [range] replaced by [text] as one edit; the caret goes to [caret], or after the new text. */
fun replaced(v: TextFieldValue, range: IntRange, text: String, caret: Int? = null): TextFieldValue {
    val start = range.first.coerceIn(0, v.text.length)
    val end = (range.last + 1).coerceIn(start, v.text.length)
    val next = v.text.substring(0, start) + text + v.text.substring(end)
    return TextFieldValue(next, TextRange((caret ?: (start + text.length)).coerceIn(0, next.length)))
}

/** What Format sends: the selection, else the whole buffer. */
fun formatRange(v: TextFieldValue): IntRange =
    if (v.selection.collapsed) 0 until v.text.length else v.selection.min until v.selection.max

/** Format's answer in place: a selection ends with the caret after it; the whole buffer keeps the caret where it was. */
fun formatted(v: TextFieldValue, range: IntRange, text: String): TextFieldValue =
    replaced(v, range, text, caret = if (v.selection.collapsed) v.selection.start else null)

/** Insert at caret: [text] replaces the selection, the caret after it. */
fun inserted(v: TextFieldValue, text: String) = replaced(v, v.selection.min until v.selection.max, text)
