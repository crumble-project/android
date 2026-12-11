package dev.crumble.android.model

import dev.crumble.android.generated.SkillPackage

const val SKILLS_ALL = "all"
const val SKILLS_SHARED = "shared"
const val SKILLS_DEFAULT = "default"

fun skillGlimpse(instructions: String): String =
    instructions.lines().map { it.trimStart('#').trim() }.firstOrNull { it.isNotEmpty() } ?: "No instructions."

fun skillSummary(description: String?, instructions: String): String = description?.nilIfEmpty ?: skillGlimpse(instructions)

internal fun SkillPackage.asShared() = SharedSkill(id, name, instructions, description = description)

/** `current` with the records in `ids` back at their place in `original`. */
internal fun <T> restoring(current: List<T>, original: List<T>, ids: Set<String>, idOf: (T) -> String): List<T> {
    val list = current.toMutableList()
    original.forEachIndexed { index, item ->
        if (idOf(item) in ids && list.none { idOf(it) == idOf(item) }) list.add(minOf(index, list.size), item)
    }
    return list
}

/** `current` with one record as it was in `original`, or without it if it wasn't there. Other records stay. */
internal fun <T> recordRestored(current: List<T>, original: List<T>, id: String, idOf: (T) -> String): List<T> {
    val old = original.firstOrNull { idOf(it) == id } ?: return current.filterNot { idOf(it) == id }
    return if (current.any { idOf(it) == id }) current.map { if (idOf(it) == id) old else it } else restoring(current, original, setOf(id), idOf)
}

/**
 * `current` with one record replaced, added, or removed when `item` is null. A read can bring a created
 * record's real row before its save answers, so swapping in the saved record also drops that row.
 */
internal fun <T> upserted(current: List<T>, id: String, item: T?, idOf: (T) -> String): List<T> = when {
    item == null -> current.filterNot { idOf(it) == id }
    current.any { idOf(it) == id } -> current
        .filterNot { idOf(it) == idOf(item) && idOf(it) != id }
        .map { if (idOf(it) == id) item else it }
    else -> current + item
}