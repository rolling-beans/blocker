// Copyright 2026 Blocker
// SPDX-License-Identifier: Apache-2.0

package com.merxury.blocker.core.database.wake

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
) {
    val old = previous.associateByTo(HashMap(), key)
    val changed = current.associateBy(key).values.filter { old.remove(key(it)) != it }
    if (old.isNotEmpty()) remove(old.values.toList())
    if (changed.isNotEmpty()) put(changed)
}
