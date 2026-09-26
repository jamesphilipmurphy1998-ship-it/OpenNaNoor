package com.example.opennanoor.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Also the source of the home screen's iOS-style notification badges -
 * counting notifications is a much lighter ask of this access than reading
 * their content, and this service already exists (see the class doc below)
 * with that access already granted, so there's no second listener for the
 * user to separately enable.
 */
class MediaListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        refreshCounts()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        refreshCounts()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        refreshCounts()
    }

    /**
     * Ongoing notifications (a running download, a foreground service) and
     * group summaries are excluded - neither represents a distinct thing
     * the user has to go acknowledge, which is what a badge count means.
     */
    private fun refreshCounts() {
        val counts = try {
            activeNotifications
                .filter {
                    !it.isOngoing && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
                }
                .groupingBy { it.packageName }
                .eachCount()
        } catch (e: SecurityException) {
            emptyMap()
        }
        _badgeCounts.value = counts
    }

    companion object {
        private val _badgeCounts = MutableStateFlow<Map<String, Int>>(emptyMap())

        /** Package name to pending notification count, for the home screen's badges. */
        val badgeCounts: StateFlow<Map<String, Int>> = _badgeCounts.asStateFlow()
    }
}
