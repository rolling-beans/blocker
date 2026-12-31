// Copyright 2026 Blocker
// SPDX-License-Identifier: Apache-2.0

package com.merxury.blocker.sync.workers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import com.merxury.blocker.core.data.repository.userdata.UserDataRepository
import com.merxury.blocker.core.data.wake.WakeAuthorizationRepository
import com.merxury.blocker.core.data.wake.WakeRunRequester
import com.merxury.blocker.core.di.ApplicationScope
import com.merxury.blocker.core.domain.wake.WakeProtectionManager
import com.merxury.blocker.core.model.preference.WakeCollection
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

private const val USER_CHECK = "wake-user-check"
private const val PERIOD_MINUTES = "wake-period-minutes"

internal fun WakeCollection.allowsCapture(button: Boolean, period: Int, attempt: Int): Boolean = when {
    button -> manualAllowed && (automatic || attempt == 0)
    else -> automatic && (period == 0 || period == intervalMinutes)
}

@HiltWorker
class WakeHistoryWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val protection: WakeProtectionManager,
    private val preferences: UserDataRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (runAttemptCount >= MAX_RETRY_ATTEMPTS) return Result.failure()
        val button = inputData.getBoolean(USER_CHECK, false)
        val interval = inputData.getInt(PERIOD_MINUTES, 0)
        val policy = try {
            preferences.userData.first().wakeCollection
        } catch (e: IOException) {
            Timber.w(e, "Cannot read wake collection settings")
            return retryOrFail()
        }
        // Jobs already queued before an edit (including the old untagged jobs) must
        // never turn a rule change, package install or retry into a manual capture.
        if (button && !policy.manualAllowed) return Result.success()
        if (interval != 0 && (!policy.automatic || interval != policy.intervalMinutes)) return Result.success()
        val success = protection.reconcile {
            val current = preferences.userData.first().wakeCollection
            current.allowsCapture(button, interval, runAttemptCount)
        }
        return when {
            success -> Result.success()
            button && !policy.automatic -> Result.failure()
            else -> retryOrFail()
        }
    }
}

/** Periodic history is optional. Startup, authorization and package events also maintain IFW. */
@Singleton
class WakeWork @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val authorization: WakeAuthorizationRepository,
    private val preferences: UserDataRepository,
    @param:ApplicationScope private val scope: CoroutineScope,
) : WakeRunRequester {
    private val initialized = AtomicBoolean(false)

    private val policies = preferences.userData
        .map { it.wakeCollection }
        .distinctUntilChanged()
        .catch { failure ->
            if (failure !is IOException) throw failure
            Timber.w(failure, "Cannot observe wake collection settings")
        }

    override val isRunning: Flow<Boolean>
        get() = combine(WorkManager.getInstance(context).getWorkInfosFlow(activeOneTimeWork), policies) { workInfos, policy ->
            workInfos.any { info ->
                val visible = policy.automatic || (policy.manualAllowed && USER_CHECK in info.tags)
                visible && (info.state == WorkInfo.State.RUNNING || (info.state == WorkInfo.State.ENQUEUED && info.runAttemptCount == 0))
            }
        }.distinctUntilChanged()

    override fun requestRun(userInitiated: Boolean) {
        if (userInitiated) {
            // Keep the user's request separate from automatic rule edits and their retries.
            val request = OneTimeWorkRequestBuilder<DelegatingWorker>()
                .addTag(USER_CHECK)
                .setInputData(WakeHistoryWorker::class.delegatedData { putBoolean(USER_CHECK, true) })
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(MANUAL_WORK, ExistingWorkPolicy.KEEP, request)
        } else {
            enqueue(context, ExistingWorkPolicy.REPLACE, REQUESTED_WORK)
        }
    }

    private fun schedule(policy: WakeCollection) {
        val work = WorkManager.getInstance(context)
        if (!policy.automatic) {
            work.cancelUniqueWork(PERIODIC_WORK)
            if (!policy.manualAllowed) work.cancelUniqueWork(MANUAL_WORK)
            return
        }
        val minutes = policy.intervalMinutes
        work.enqueueUniquePeriodicWork(
            PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<DelegatingWorker>(minutes.toLong(), TimeUnit.MINUTES)
                .setInitialDelay(minutes.toLong(), TimeUnit.MINUTES)
                .setInputData(WakeHistoryWorker::class.delegatedData { putInt(PERIOD_MINUTES, minutes) })
                .build(),
        )
    }

    fun initialize() {
        if (!initialized.compareAndSet(false, true)) return
        // Android 8+ restricts manifest delivery for other packages' installs and updates.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.registerReceiver(
                context,
                WakePackagesChangedReceiver(),
                IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        enqueue(context)
        scope.launch {
            var previous: WakeCollection? = null
            combine(policies, authorization.readyIdentity) { policy, identity -> policy to identity }
                .collect { (policy, identity) ->
                    if (policy != previous) {
                        schedule(policy)
                        previous = policy
                    } else if (identity != null) {
                        // Never restart a collector that is running or backing off.
                        enqueue(context)
                    }
                }
        }
    }

    companion object {
        private const val PERIODIC_WORK = "wake-history-periodic"
        private const val MANUAL_WORK = "wake-history-manual"
        private const val UPDATE_WORK = "wake-history-update"
        private const val REQUESTED_WORK = "wake-history-requested"
        internal const val PACKAGE_CHANGE_WORK = "wake-history-package-change"
        private val activeOneTimeWork = WorkQuery.Builder
            .fromUniqueWorkNames(listOf(UPDATE_WORK, REQUESTED_WORK, PACKAGE_CHANGE_WORK, MANUAL_WORK))
            .addStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING))
            .build()

        internal fun enqueue(
            context: Context,
            policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP,
            name: String = UPDATE_WORK,
        ) = WorkManager.getInstance(context).enqueueUniqueWork(
            name,
            policy,
            OneTimeWorkRequestBuilder<DelegatingWorker>().setInputData(WakeHistoryWorker::class.delegatedData()).build(),
        )
    }
}

class WakePackagesChangedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_FULLY_REMOVED,
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_MANAGED_PROFILE_ADDED,
            Intent.ACTION_MANAGED_PROFILE_REMOVED, Intent.ACTION_MANAGED_PROFILE_AVAILABLE, Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE,
            -> {
                val pending = goAsync()
                try {
                    // A package update must run even if the regular collector is backing off.
                    WakeWork.enqueue(context, ExistingWorkPolicy.REPLACE, WakeWork.PACKAGE_CHANGE_WORK).result.addListener(pending::finish, Runnable::run)
                } catch (e: RuntimeException) {
                    pending.finish()
                    throw e
                }
            }
        }
    }
}
