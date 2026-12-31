// Copyright 2026 Blocker
// SPDX-License-Identifier: Apache-2.0

package com.merxury.blocker.core.data.wake

import com.merxury.blocker.core.model.wake.WakeRowCounts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** Only committed attribution and daily result changes, kept in RAM until process death. */
@Singleton
class WakeWriteCounters @Inject constructor() {
    private val current = MutableStateFlow(WakeRowCounts())
    val counts = current.asStateFlow()

    internal fun record(delta: WakeRowCounts) = current.update { it + delta }
}
