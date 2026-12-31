// Copyright 2026 Blocker
// SPDX-License-Identifier: Apache-2.0

package com.merxury.blocker.core.model.wake

/** Aggregate row operations in the current process. No identifiers, timestamps or event data. */
data class WakeRowCounts(
    val unchanged: Long = 0,
    val written: Long = 0,
    val removed: Long = 0,
) {
    operator fun plus(other: WakeRowCounts) = WakeRowCounts(
        unchanged + other.unchanged,
        written + other.written,
        removed + other.removed,
    )
}
