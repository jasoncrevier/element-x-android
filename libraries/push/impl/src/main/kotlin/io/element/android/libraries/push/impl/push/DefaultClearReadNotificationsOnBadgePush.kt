/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.push.impl.push

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.core.coroutine.CoroutineDispatchers
import io.element.android.libraries.matrix.api.MatrixClientProvider
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.room.RoomInfo
import io.element.android.libraries.push.api.notifications.NotificationCleaner
import io.element.android.libraries.push.impl.notifications.ActiveNotificationsProvider
import io.element.android.libraries.push.impl.notifications.factories.NotificationCreator
import io.element.android.services.appnavstate.api.AppForegroundStateService
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import kotlin.jvm.optionals.getOrNull
import kotlin.time.Duration.Companion.seconds

private val BADGE_SYNC_TIMEOUT = 10.seconds

/**
 * Removes the notifications of rooms which were read on another device, when a badge-only push is received.
 *
 * The homeserver sends such a push when a read receipt changes the badge count. It says nothing about which room was read,
 * so the app syncs the rooms it currently shows a notification for, then lets
 * [NotificationCleaner.clearReadRoomsNotifications] remove the ones which are now read.
 *
 * To keep the battery cost low, nothing is synced when no notification is displayed, which is the common case,
 * and only one such sync runs at a time.
 */
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class DefaultClearReadNotificationsOnBadgePush(
    private val matrixClientProvider: MatrixClientProvider,
    private val activeNotificationsProvider: ActiveNotificationsProvider,
    private val notificationCleaner: NotificationCleaner,
    private val appForegroundStateService: AppForegroundStateService,
    private val dispatchers: CoroutineDispatchers,
) : ClearReadNotificationsOnBadgePush {
    private val syncMutex = Mutex()

    override suspend operator fun invoke(sessionId: SessionId, unread: Int?) = withContext(dispatchers.io) {
        val notifiedRoomIds = activeNotificationsProvider.getNotificationsForSession(sessionId)
            .mapNotNull { it.tag?.let(NotificationCreator::getMessageNotificationRoomId) }
            .toSet()
        if (notifiedRoomIds.isEmpty()) {
            Timber.d("Badge push: no message notification displayed for $sessionId, nothing to do")
            return@withContext
        }

        if (unread == 0) {
            // Nothing is unread anymore for this account: no need to sync to know which rooms were read.
            Timber.d("Badge push: unread count is 0, clearing all message notifications for $sessionId")
            notificationCleaner.clearAllMessagesEvents(sessionId)
            return@withContext
        }

        if (appForegroundStateService.isInForeground.value) {
            // The sync service is already running, and LoggedInEventProcessor clears read rooms on every unread count change.
            return@withContext
        }

        // Badge pushes come in bursts (one per pusher, and Synapse also sends one per receipt): one sync is enough.
        if (!syncMutex.tryLock()) {
            Timber.d("Badge push: a sync is already running, skipping")
            return@withContext
        }
        try {
            // Keeps the sync service running while the app is in background, like the opportunistic sync done for message pushes.
            appForegroundStateService.updateIsSyncingNotificationEvent(true)
            syncNotifiedRooms(sessionId, notifiedRoomIds)
        } finally {
            appForegroundStateService.updateIsSyncingNotificationEvent(false)
            syncMutex.unlock()
        }
    }

    /**
     * @return true if at least one of the notified rooms became read during the sync.
     */
    private suspend fun syncNotifiedRooms(sessionId: SessionId, notifiedRoomIds: Set<RoomId>): Boolean {
        val client = matrixClientProvider.getOrRestore(sessionId).getOrNull() ?: return false
        // Tracking the rooms is enough: the OpportunisticSyncTracker flag keeps the sync service running meanwhile.
        client.roomListService.subscribeToVisibleRooms(notifiedRoomIds.toList())

        val readRoomsFlow = combine(notifiedRoomIds.map { roomId -> client.getRoomInfoFlow(roomId) }) { roomInfos ->
            notifiedRoomIds.zip(roomInfos.toList())
                .filter { (_, roomInfo) -> roomInfo.getOrNull()?.isRead() ?: true }
                .map { (roomId, _) -> roomId }
                .toSet()
        }
        val initiallyReadRooms = readRoomsFlow.first()
        // Stop as soon as one more room is read, or give up after the timeout (for instance if the read room had no notification).
        val newlyReadRooms = withTimeoutOrNull(BADGE_SYNC_TIMEOUT) {
            readRoomsFlow.first { it != initiallyReadRooms } - initiallyReadRooms
        }
        Timber.d("Badge push: rooms read since the last sync: ${newlyReadRooms ?: "none before timeout"}")

        // Clear whatever is read now, even after a timeout: rooms read before this push may still have a notification.
        notificationCleaner.clearReadRoomsNotifications(sessionId)
        return !newlyReadRooms.isNullOrEmpty()
    }

    private fun RoomInfo.isRead() = numUnreadNotifications == 0L && numUnreadMessages == 0L && numUnreadMentions == 0L
}
