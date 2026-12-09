package io.github.lamka02sk.deadlock.app

import io.github.lamka02sk.deadlock.remote.ErrorCode
import io.github.lamka02sk.deadlock.remote.EventProps
import io.github.lamka02sk.deadlock.remote.KindInfo
import io.github.lamka02sk.deadlock.remote.MatViewProps
import io.github.lamka02sk.deadlock.remote.ObjectApplied
import io.github.lamka02sk.deadlock.remote.ObjectChange
import io.github.lamka02sk.deadlock.remote.ObjectDefinition
import io.github.lamka02sk.deadlock.remote.ObjectDraft
import io.github.lamka02sk.deadlock.remote.ObjectError
import io.github.lamka02sk.deadlock.remote.ObjectRef
import io.github.lamka02sk.deadlock.remote.Properties
import io.github.lamka02sk.deadlock.remote.RemoteException
import io.github.lamka02sk.deadlock.remote.RoutineProps
import io.github.lamka02sk.deadlock.remote.SourceProps
import io.github.lamka02sk.deadlock.remote.TriggerProps
import io.github.lamka02sk.deadlock.remote.ViewProps

// The object editors (views, routines, triggers, events, sequences, synonyms, packages, types): pure logic.

/** The tree group each kind is listed in, as the desktop's `ObjectKind::group` names it. */
val ObjectGroups = mapOf(
    "Views" to "view", "Materialized views" to "materialized_view", "Procedures" to "procedure", "Functions" to "function",
    "Packages" to "package", "Triggers" to "trigger", "Events" to "event", "Sequences" to "sequence", "Synonyms" to "synonym",
    "Types" to "type",
)

/** The object a browser row stands for (by the group it is in, a trigger under its table too), or null. */
fun objectKind(item: TreeItem): String? =
    if (item.node.kind == "table" || item.node.kind == "column" || item.expandable) null
    else ObjectGroups[item.path.getOrNull(item.path.size - 2)]

/** A search hit's kind (`materialized view`, `package body`) as an object kind, or null for tables (foreign ones too) and columns. */
fun hitKind(kind: String): String? =
    kind.removeSuffix(" body").replace(' ', '_').takeIf { it in ObjectGroups.values }

/** Rename from the actions sheet works for this kind on the session's engine (`object.kinds`). */
fun canRename(kinds: List<KindInfo>, kind: String) = kinds.any { it.kind == kind && it.can_rename }

/** Apply's change: the draft against the loaded object, or a create; null when nothing differs from the loaded one. */
fun saveChange(loaded: ObjectDefinition?, draft: ObjectDraft): ObjectChange? =
    if (loaded != null && loaded.draft() == draft) null else ObjectChange("save", old = loaded?.`object`, draft = draft)

/** The tab's amber dot: the draft differs from what the database has. A new object has no dot. */
fun unapplied(loaded: ObjectDefinition?, draft: ObjectDraft?) = loaded != null && draft != null && loaded.draft() != draft

/** Outcome states in which the edits did not (all) reach the database: the draft stays for another try. */
private val kept = setOf("unchanged", "partial", "restored", "missing")

/**
 * After `object.apply`: the definition that comes back is the loaded one (none when the object is gone, so the
 * next Apply creates it), and the draft follows it unless the state says the edits were not applied.
 */
fun afterApply(draft: ObjectDraft, r: ObjectApplied): Pair<ObjectDefinition?, ObjectDraft> {
    val d = r.definition
    return d to if (d == null || r.outcome.state.kind in kept) draft else d.draft()
}

/**
 * Routines' Call…: a statement for a new query tab, not run. Parameters are `?` with their names as comments;
 * a function is selected (from `dual` on Oracle).
 */
fun callStatement(o: ObjectRef, r: RoutineProps, oracle: Boolean): String {
    val args = r.params.joinToString(", ") { "? /* ${it.name} */" }
    val target = "${o.schema}.${o.name}($args)"
    return if (o.kind == "function") "select $target" + if (oracle) " from dual" else "" else "call $target"
}

/**
 * PostgreSQL's Call…: routines are named with their argument types, `add(integer, integer)`; each becomes a `?`
 * with its type as the comment. A function is selected, a procedure called.
 */
fun postgresCall(o: ObjectRef): String {
    val args = routineArgs(o.name).joinToString(", ") { "? /* $it */" }
    val target = "${o.schema}.${bareName(o.kind, o.name)}($args)"
    return if (o.kind == "function") "select $target" else "call $target"
}

/** The argument types in `add(integer, numeric(10,2))`, split at the top-level commas. */
fun routineArgs(name: String): List<String> {
    val open = name.indexOf('(')
    if (open < 0 || !name.endsWith(")")) return emptyList()
    val out = mutableListOf<String>()
    var depth = 0
    val part = StringBuilder()
    for (ch in name.substring(open + 1, name.length - 1)) {
        when {
            ch == ',' && depth == 0 -> { out += part.toString().trim(); part.clear(); continue }
            ch == '(' -> depth++
            ch == ')' -> depth--
        }
        part.append(ch)
    }
    part.toString().trim().takeIf { it.isNotEmpty() }?.let { out += it }
    return out
}

/**
 * A PostgreSQL name as typed: a trigger's without its ` on table`, a routine's without its argument types. The
 * desktop puts them back on a rename and composes a new trigger's from its table.
 */
fun bareName(kind: String, name: String): String = when (kind) {
    "trigger" -> name.substringBeforeLast(" on ")
    "function", "procedure" -> if (name.endsWith(")")) name.substringBefore('(') else name
    else -> name
}

/** [typed] as a trigger's name: the ` on table` part of [full] stays. */
fun triggerNamed(full: String, typed: String): String =
    if (" on " in full) "$typed on ${full.substringAfterLast(" on ")}" else typed

/** The editor's tabs. */
enum class ObjectPage { Summary, Data, Properties, Source, Spec, Body, Errors }

/**
 * The tabs of [kind] as its artboard draws them; compiled Oracle kinds have Errors. The artboards' Dependencies
 * tab is left out: the wire carries no dependencies. PostgreSQL's source objects (functions, procedures, types,
 * constraint triggers) are one Source page: no body part, nothing compiles.
 */
fun pages(kind: String, props: Properties, oracle: Boolean, postgres: Boolean = false): List<ObjectPage> = when {
    postgres && props is SourceProps -> listOf(ObjectPage.Source)
    props is SourceProps -> listOfNotNull(ObjectPage.Summary.takeIf { kind == "type" }, ObjectPage.Spec, ObjectPage.Body, ObjectPage.Errors)
    props is ViewProps || props is MatViewProps -> listOf(ObjectPage.Data, ObjectPage.Properties, ObjectPage.Source)
    oracle && (props is RoutineProps || props is TriggerProps) -> listOf(ObjectPage.Properties, ObjectPage.Source, ObjectPage.Errors)
    else -> listOf(ObjectPage.Properties, ObjectPage.Source)
}

/**
 * `object.plan`'s "nothing to apply": the footer's "No changes", not a validation message. Any other
 * `bad_value` (or other wording) is shown as the desktop's message.
 */
// shortcut: matched by the desktop's wording, as the error has no code of its own; give it one if this grows.
fun noChanges(e: Throwable) = e is RemoteException && e.code == ErrorCode.BadValue && e.message == "No changes"


/** The tab an object opens on: Properties, else the first (a type's Summary, a package's Spec). */
fun firstPage(p: List<ObjectPage>) = if (ObjectPage.Properties in p) ObjectPage.Properties else p.first()

/** A text the SQL editor edits: a view's query, a body, an Oracle source's spec. */
enum class Code { Query, Body, Spec }

/**
 * The text [page] edits, where its artboard puts it: a view's query and a MySQL or PostgreSQL trigger's or an
 * event's body on Properties; a routine's and an Oracle trigger's body on Source; a package's or type's spec and
 * body on theirs. PostgreSQL: a source object's whole text on Source, a materialized view's query on Properties.
 */
fun codeOn(page: ObjectPage, props: Properties, oracle: Boolean, postgres: Boolean = false): Code? = when (props) {
    is SourceProps -> when (page) {
        ObjectPage.Spec -> Code.Spec
        ObjectPage.Body -> Code.Body
        ObjectPage.Source -> Code.Spec.takeIf { postgres }
        else -> null
    }
    is ViewProps -> Code.Query.takeIf { page == ObjectPage.Properties }
    is MatViewProps -> Code.Query.takeIf { postgres && page == ObjectPage.Properties }
    is TriggerProps -> Code.Body.takeIf { page == if (oracle) ObjectPage.Source else ObjectPage.Properties }
    is EventProps -> Code.Body.takeIf { page == ObjectPage.Properties }
    is RoutineProps -> Code.Body.takeIf { page == ObjectPage.Source }
    else -> null
}

fun Properties.code(c: Code): String = when (this) {
    is ViewProps -> query
    is MatViewProps -> query
    is RoutineProps -> body
    is TriggerProps -> body
    is EventProps -> body
    is SourceProps -> if (c == Code.Spec) spec else body
    else -> ""
}

fun Properties.withCode(c: Code, text: String): Properties = when (this) {
    is ViewProps -> copy(query = text)
    is MatViewProps -> copy(query = text)
    is RoutineProps -> copy(body = text)
    is TriggerProps -> copy(body = text)
    is EventProps -> copy(body = text)
    is SourceProps -> if (c == Code.Spec) copy(spec = text) else copy(body = text)
    else -> this
}

/** Where an error points: the code it is in (a package spec's errors in Spec) and its 1-based line there. */
fun errorAt(e: ObjectError, props: Properties): Pair<Code, Int>? {
    val line = e.body_line.value ?: e.line.value ?: return null
    // A PostgreSQL source has no parts: its errors are in its one text.
    val spec = props is SourceProps && !e.part.uppercase().endsWith("BODY") && (e.part.isNotEmpty() || props.body.isEmpty())
    return (if (spec) Code.Spec else Code.Body) to line
}

/** The UTF-16 index where 1-based [line] of [text] starts (the end when it has fewer lines). */
fun lineStart(text: String, line: Int): Int {
    var at = 0
    repeat(line - 1) {
        val n = text.indexOf('\n', at)
        if (n < 0) return text.length
        at = n + 1
    }
    return at
}

/** Oracle: whether every part is valid; null on MySQL, which has no status. */
fun ObjectDefinition.valid(): Boolean? = status.takeIf { it.isNotEmpty() }?.all { it.valid }

/** A trigger's order as the form shows it: "follows", "precedes" or null. */
fun TriggerProps.orderKind() = order.value?.getOrNull(0)

fun TriggerProps.orderOther() = order.value?.getOrNull(1).orEmpty()

/** The browser's or an object editor's Drop or Rename dialog: [kind] is `drop` or `rename`, [to] the new name as typed. */
data class ObjectAsk(val connection: String, val session: Long, val ref: ObjectRef, val kind: String, val to: String = "")
