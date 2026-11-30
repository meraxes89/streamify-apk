package com.streamify.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest

object AndroidNotificationDispatcher {
    private const val CHANNEL_PREFIX = "streamify_notif_"
    private const val MAX_IMAGE_BYTES = 262_144
    private const val MAX_IMAGE_DIMENSION = 1024
    private const val METERED_IMAGE_THRESHOLD_BYTES = 65_536
    private const val IMAGE_TIMEOUT_MS = 3_000L

    private val knownChannels = mapOf(
        "releases" to ("App Releases" to NotificationManager.IMPORTANCE_DEFAULT),
        "alerts" to ("Security & Service Alerts" to NotificationManager.IMPORTANCE_HIGH),
        "recommendations" to ("Music & Mixes" to NotificationManager.IMPORTANCE_LOW),
        "updates" to ("Updates" to NotificationManager.IMPORTANCE_DEFAULT),
    )

    fun ensureChannels(context: Context) {
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        for ((key, meta) in knownChannels) {
            val channel = NotificationChannel("$CHANNEL_PREFIX$key", meta.first, meta.second)
            mgr.createNotificationChannel(channel)
        }
    }

    fun areNotificationsEnabled(context: Context): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            if (granted != PackageManager.PERMISSION_GRANTED) return false
        }
        return true
    }

    internal fun resolveChannelKey(channel: String): String =
        if (channel in knownChannels) channel else "updates"

    fun isChannelMuted(context: Context, channel: String): Boolean {
        val ch = NotificationManagerCompat.from(context)
            .getNotificationChannel("$CHANNEL_PREFIX${resolveChannelKey(channel)}")
        return ch != null && ch.importance == NotificationManager.IMPORTANCE_NONE
    }

    fun getMutedChannels(context: Context): Set<String> =
        knownChannels.keys.filter { key -> isChannelMuted(context, key) }.toSet()

    @SuppressLint("MissingPermission")
    suspend fun post(
        context: Context,
        item: NotificationItem,
        locale: String,
        httpClient: HttpClient,
        smallIconResId: Int = android.R.drawable.ic_dialog_info,
    ): Boolean {
        if (!areNotificationsEnabled(context)) return false
        ensureChannels(context)
        if (isChannelMuted(context, item.channel)) return false

        val localized = NotificationEvaluator.resolveContent(item.content, locale) ?: return false
        val channelId = "$CHANNEL_PREFIX${resolveChannelKey(item.channel)}"

        val intent = buildTapIntent(context, item.action) ?: return false
        val pendingIntent = PendingIntent.getActivity(
            context,
            item.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(smallIconResId)
            .setContentTitle(localized.title)
            .setContentText(localized.body)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(if (item.priority >= 500) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)

        val bitmap = localized.image?.let { loadSafeBitmap(context, it, httpClient) }
        if (bitmap != null) {
            builder.setLargeIcon(bitmap)
            builder.setStyle(
                NotificationCompat.BigPictureStyle()
                    .bigPicture(bitmap)
                    .bigLargeIcon(null as Bitmap?)
                    .setSummaryText(localized.body),
            )
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(localized.body))
        }

        NotificationManagerCompat.from(context).notify(item.id, 0, builder.build())
        return true
    }

    fun retract(context: Context, ids: Set<String>) {
        val mgr = NotificationManagerCompat.from(context)
        for (id in ids) {
            mgr.cancel(id, 0)
        }
    }

    private fun buildTapIntent(context: Context, action: NotificationAction): Intent? {
        val deepLinkUrl = action.url?.takeIf { action.type == "DeepLink" && it.isNotBlank() }
        val candidate =
            if (deepLinkUrl != null) {
                Intent(Intent.ACTION_VIEW, Uri.parse(deepLinkUrl)).setPackage(context.packageName)
            } else {
                context.packageManager.getLaunchIntentForPackage(context.packageName)
            }
        // Build a new explicit intent from the resolved activity: the destination
        // component must be set on the exact Intent handed to the PendingIntent
        // (CodeQL: use of implicit PendingIntents).
        val activity = candidate?.resolveActivityInfo(context.packageManager, 0) ?: return null
        val explicit = Intent()
        explicit.setClassName(activity.packageName, activity.name)
        if (deepLinkUrl != null) explicit.data = Uri.parse(deepLinkUrl)
        explicit.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return explicit
    }

    private suspend fun loadSafeBitmap(
        context: Context,
        image: NotificationImage,
        httpClient: HttpClient,
    ): Bitmap? {
        val cappedMaxBytes = image.maxBytes.coerceIn(1, MAX_IMAGE_BYTES)
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm?.isActiveNetworkMetered == true && cappedMaxBytes > METERED_IMAGE_THRESHOLD_BYTES) {
            return null
        }

        return withTimeoutOrNull(IMAGE_TIMEOUT_MS) {
            runCatching {
                val resp = httpClient.get(image.url)
                if (resp.status != HttpStatusCode.OK) return@runCatching null
                val bytes = resp.readBoundedBytes(cappedMaxBytes) ?: return@runCatching null
                if (bytes.isEmpty()) return@runCatching null
                if (!verifySha256IfPresent(bytes, image.sha256)) return@runCatching null
                decodeBoundedBitmap(bytes)
            }.getOrNull()
        }
    }

    internal fun verifySha256IfPresent(bytes: ByteArray, expectedHex: String?): Boolean {
        if (expectedHex == null) return true
        val normalized = expectedHex.trim().lowercase()
        if (normalized.length != 64) return false
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val actualHex = digest.joinToString("") { "%02x".format(it) }
        return MessageDigest.isEqual(actualHex.toByteArray(), normalized.toByteArray())
    }

    private fun decodeBoundedBitmap(bytes: ByteArray): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var sampleSize = 1
        while (
            (boundsOpts.outWidth / sampleSize) > MAX_IMAGE_DIMENSION ||
            (boundsOpts.outHeight / sampleSize) > MAX_IMAGE_DIMENSION
        ) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }
}
