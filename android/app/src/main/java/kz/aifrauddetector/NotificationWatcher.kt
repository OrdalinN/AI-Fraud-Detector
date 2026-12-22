package kz.aifrauddetector

import android.app.Notification
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Reads the text of incoming notifications from the messaging apps the
 * user selected, scores each new message on the phone, and posts a warning
 * when the risk is above the chosen sensitivity. Nothing leaves the device:
 * the app doesn't even have the INTERNET permission.
 */
class NotificationWatcher : NotificationListenerService() {

    private val cache = Messages.SeenCache()

    override fun onListenerConnected() {
        super.onListenerConnected()
        Scorer.warmUp(this)
        // Phones stop apps in the background, and Android connects us again
        // later. What came in between is still in the notification shade.
        val checked = Store(this).checkedUntil
        val missed = try {
            activeNotifications?.filter { it.postTime > checked }?.sortedBy { it.postTime }
        } catch (e: Exception) {
            Log.w(TAG, "could not read the notification shade", e)
            null
        }
        missed?.forEach { onNotificationPosted(it) }
    }

    private fun hideTest(sbn: StatusBarNotification, at: Long) {
        if (Messages.groupOf(sbn.packageName) == null || sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val system = android.content.res.Resources.getSystem()
        val id = system.getIdentifier("redacted_notification_message", "string", "android")
        val text = candidateTexts(sbn.notification.extras).joinToString("|")
        Log.i("HideTest", "at $at ms hidden=${id != 0 && text == system.getString(id)} id=$id text=${text.take(44)}")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        hideTest(sbn, 0)
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        if (Messages.groupOf(sbn.packageName) != null) for (d in longArrayOf(500, 1500, 3000, 6000, 10000)) h.postDelayed({
            try { getActiveNotifications(arrayOf(sbn.key))?.forEach { hideTest(it, d) } } catch (e: Exception) { Log.i("HideTest", "at $d ms $e") }
        }, d)
        try {
            handle(sbn)
        } catch (e: Exception) {
            Log.w(TAG, "could not check notification", e) // never crash the listener
        }
    }

    private fun handle(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val group = Messages.groupOf(sbn.packageName) ?: return
        val store = Store(this)
        if (!store.isGroupEnabled(group)) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        store.checkedUntil = maxOf(store.checkedUntil, sbn.postTime)

        val texts = Messages.newTexts(sbn.packageName, candidateTexts(n.extras), cache)
        if (texts.isEmpty()) return
        val scorer = Scorer.get(this)
        val sensitivity = store.sensitivity
        for (text in texts) {
            // the user said "not fraud" about this exact message before
            if (store.isMarkedNotFraud(text)) continue
            val r = scorer.analyze(text)
            if (sensitivity.warns(r)) {
                val alert = Store.Alert(
                    id = (sbn.packageName + text).hashCode(),
                    time = System.currentTimeMillis(),
                    app = Alerts.appLabel(this, group),
                    text = text,
                    probability = r.probability,
                    words = r.suspiciousWords,
                    warningLanguage = r.warningLanguage,
                )
                store.addAlert(alert)
                Alerts.show(this, alert)
            }
        }
    }

    /** Message texts carried by a notification. MessagingStyle (WhatsApp,
     *  Telegram, Google Messages) lists every message of the conversation;
     *  others put the text in EXTRA_BIG_TEXT / EXTRA_TEXT / EXTRA_TEXT_LINES. */
    private fun candidateTexts(extras: Bundle): List<CharSequence?> {
        val out = ArrayList<CharSequence?>()
        @Suppress("DEPRECATION")
        val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (messages != null) {
            for (m in messages) (m as? Bundle)?.getCharSequence("text")?.let { out.add(it) }
        }
        if (out.isEmpty()) {
            out.add(extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.let { out.addAll(it) }
        }
        return out
    }

    companion object { private const val TAG = "FraudWatcher" }
}
