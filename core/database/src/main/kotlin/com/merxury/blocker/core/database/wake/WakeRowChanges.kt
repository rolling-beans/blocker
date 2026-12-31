// Copyright 2026 Blocker
// SPDX-License-Identifier: Apache-2.0

package com.merxury.blocker.core.database.wake

import com.merxury.blocker.core.model.wake.WakeRowCounts

/**
 * Apply one authoritative snapshot inside the caller's Room transaction. The primary key decides
 * membership, all persisted fields decide equality. As with INSERT OR REPLACE, the last input wins.
 * Avoid an empty DAO call: Room would still create a write statement and dispatch invalidations.
 */
internal suspend fun <T : Any, K> applyWakeChanges(
    previous: List<T>,
    current: List<T>,
    key: (T) -> K,
    remove: suspend (List<T>) -> Unit,
    put: suspend (List<T>) -> Unit,
    update: (suspend (T) -> Unit)? = null,
): WakeRowCounts {
    val old = previous.associateByTo(HashMap<K, T>(), key)
    var unchanged = 0L
    val changed = mutableListOf<T>()
    val replacements = current.associateBy(key)
    for (row in replacements.values) {
        val existing = old.remove(key(row))
        if (existing == row) {
            unchanged++
            continue
        }
        if (existing != null && update != null) {
            update(row)
        } else {
            changed += row
        }
    }
    if (old.isNotEmpty()) remove(old.values.toList())
    if (changed.isNotEmpty()) put(changed)
    return WakeRowCounts(unchanged, replacements.size - unchanged, old.size.toLong())
}
