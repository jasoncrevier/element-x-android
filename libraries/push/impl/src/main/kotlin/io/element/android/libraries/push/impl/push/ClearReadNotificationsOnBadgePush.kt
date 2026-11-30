/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.push.impl.push

import io.element.android.libraries.matrix.api.core.SessionId

/**
 * Removes the notifications of rooms which were read on another device, when a badge-only push is received.
 */
fun interface ClearReadNotificationsOnBadgePush {
    /**
     * @param sessionId the session the badge push is for.
     * @param unread the unread count sent by the homeserver, if any.
     */
    suspend operator fun invoke(sessionId: SessionId, unread: Int?)
}
