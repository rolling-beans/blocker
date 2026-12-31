// Copyright 2026 Blocker
// SPDX-License-Identifier: Apache-2.0

package com.merxury.blocker.core.model.preference

enum class WakeCollectionMode { AUTOMATIC, MANUAL, OFF }

/** The interval is kept even while automatic checks are paused. */
data class WakeCollection(
    val mode: WakeCollectionMode = WakeCollectionMode.AUTOMATIC,
    val intervalMinutes: Int = DEFAULT_INTERVAL,
    val recordLimit: Int = DEFAULT_RECORD_LIMIT,
) {
    val automatic get() = mode == WakeCollectionMode.AUTOMATIC
    val manualAllowed get() = mode != WakeCollectionMode.OFF

    init {
        require(intervalMinutes in intervals)
        require(recordLimit in recordLimits)
    }

    companion object {
        const val DEFAULT_INTERVAL = 30
        const val DEFAULT_RECORD_LIMIT = 50_000
        val recordLimits = listOf(5_000, 10_000, 25_000, DEFAULT_RECORD_LIMIT)
        val intervals = listOf(DEFAULT_INTERVAL, 60, 180, 360, 720, 1440)
    }
}
