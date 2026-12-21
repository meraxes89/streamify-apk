package com.maxrave.kotlinytmusicscraper.models

import kotlinx.serialization.Serializable

@Serializable
data class YouTubeClient(
    val clientName: String,
    val clientVersion: String,
    val api_key: String,
    val userAgent: String,
    val apiHost: String = HOST_YOUTUBE_MUSIC,
    val origin: String? = null,
    val osVersion: String? = null,
    val referer: String? = null,
    val supportsLogin: Boolean = true,
    val requiresPoToken: Boolean = false,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val timeZone: String? = null,
    val utcOffsetMinutes: Int? = null,
    val xClientName: Int? = null,
) {
    fun toContext(
        locale: YouTubeLocale,
        visitorData: String?,
    ) = Context(
        client =
            Context.Client(
                clientName = clientName,
                clientVersion = clientVersion,
                osVersion = osVersion,
                gl = locale.gl,
                hl = locale.hl,
                visitorData = visitorData,
                userAgent = userAgent,
                deviceMake = deviceMake,
                deviceModel = deviceModel,
                osName = osName,
                timeZone = timeZone,
                utcOffsetMinutes = utcOffsetMinutes,
            ),
    )

    companion object {
        const val HOST_YOUTUBE = "www.youtube.com"
        const val HOST_YOUTUBE_MUSIC = "music.youtube.com"
        private const val ORIGIN_YOUTUBE = "https://www.youtube.com"
        private const val ORIGIN_YOUTUBE_MUSIC = "https://music.youtube.com"
        private const val REFERER_YOUTUBE = "https://www.youtube.com/"
        private const val REFERER_YOUTUBE_MUSIC = "https://music.youtube.com/"

        const val USER_AGENT_WEB =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
        private const val USER_AGENT_ANDROID =
            "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 11) gzip"
        private const val USER_AGENT_ANDROID_VR =
            "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        private const val USER_AGENT_IOS =
            "com.google.ios.youtube/21.29.1 (iPhone16,2; U; CPU iOS 18_5 like Mac OS X;)"
        private const val USER_AGENT_MWEB =
            "Mozilla/5.0 (iPad; CPU OS 16_7_10 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1,gzip(gfe)"

        val ANDROID_MUSIC =
            YouTubeClient(
                clientName = "ANDROID_MUSIC",
                clientVersion = "7.27.52",
                api_key = "AIzaSyAOghZGza2MQSZkY_zfZ370N-PUdXEo8AI",
                userAgent = USER_AGENT_ANDROID,
                apiHost = HOST_YOUTUBE_MUSIC,
                origin = null,
                referer = null,
                supportsLogin = true,
                osName = "Android",
                osVersion = "11",
                xClientName = 21,
            )

        /**
         * Oculus Quest VR client — serves direct un-ciphered adaptive MP4/WebM video URLs
         * without requiring a JS cipher or PoToken. Must not send browser Origin/Referer or cookies.
         */
        val ANDROID_VR =
            YouTubeClient(
                clientName = "ANDROID_VR",
                clientVersion = "1.65.10",
                api_key = "AIzaSyA8eiZmM1FaDVjRy-df2KTyQ_vz_yYM39w",
                userAgent = USER_AGENT_ANDROID_VR,
                apiHost = HOST_YOUTUBE,
                origin = null,
                referer = null,
                supportsLogin = false,
                requiresPoToken = false,
                deviceMake = "Oculus",
                deviceModel = "Quest 3",
                osName = "Android",
                osVersion = "12L",
                xClientName = 28,
            )

        /**
         * The YouTube Android app — used for live broadcasts and native video fallback.
         */
        val ANDROID =
            YouTubeClient(
                clientName = "ANDROID",
                clientVersion = "21.26.364",
                api_key = "AIzaSyA8eiZmM1FaDVjRy-df2KTyQ_vz_yYM39w",
                userAgent =
                    "com.google.android.youtube/21.26.364 " +
                        "(Linux; U; Android 15; en_US; Pixel 9 Pro; Build/AP4A.250205.002; Cronet/132.0.6834.79) gzip",
                apiHost = HOST_YOUTUBE,
                origin = null,
                referer = null,
                supportsLogin = false,
                osName = "Android",
                osVersion = "15",
                xClientName = 3,
            )

        val WEB =
            YouTubeClient(
                clientName = "WEB",
                clientVersion = "2.20260708.00.00",
                api_key = "AIzaSyC9XL3ZjWddXya6X74dJoCTL-WEYFDNX3",
                userAgent = USER_AGENT_WEB,
                apiHost = HOST_YOUTUBE,
                origin = ORIGIN_YOUTUBE,
                referer = REFERER_YOUTUBE,
                supportsLogin = true,
                requiresPoToken = true,
                xClientName = 1,
            )

        val WEB_REMIX =
            YouTubeClient(
                clientName = "WEB_REMIX",
                clientVersion = "1.20260707.12.00",
                api_key = "AIzaSyC9XL3ZjWddXya6X74dJoCTL-WEYFDNX30",
                userAgent = USER_AGENT_WEB,
                apiHost = HOST_YOUTUBE_MUSIC,
                origin = ORIGIN_YOUTUBE_MUSIC,
                referer = REFERER_YOUTUBE_MUSIC,
                supportsLogin = true,
                requiresPoToken = true,
                xClientName = 67,
            )

        val WEB_EMBEDDED =
            YouTubeClient(
                clientName = "WEB_EMBEDDED_PLAYER",
                clientVersion = "1.20250310.01.00",
                api_key = "AIzaSyC9XL3ZjWddXya6X74dJoCTL-WEYFDNX30",
                userAgent = USER_AGENT_WEB,
                apiHost = HOST_YOUTUBE,
                origin = ORIGIN_YOUTUBE,
                referer = REFERER_YOUTUBE,
                supportsLogin = true,
                xClientName = 56,
            )

        val TVHTML5_SIMPLY =
            YouTubeClient(
                clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                clientVersion = "2.0",
                api_key = "AIzaSyDCU8hByM-4DrUqRUYnGn-3llEO78bcxq8",
                userAgent = "Mozilla/5.0 (PlayStation; PlayStation 4/12.00) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.4 Safari/605.1.15",
                apiHost = HOST_YOUTUBE,
                origin = ORIGIN_YOUTUBE,
                referer = REFERER_YOUTUBE,
                supportsLogin = false,
                xClientName = 85,
            )

        val TVHTML5 =
            YouTubeClient(
                clientName = "TVHTML5",
                clientVersion = "7.20260707.07.00",
                api_key = "AIzaSyDCU8hByM-4DrUqRUYnGn-3llEO78bcxq8",
                userAgent =
                    "Mozilla/5.0(SMART-TV; Linux; Tizen 4.0.0.2) AppleWebkit/605.1.15 " +
                        "(KHTML, like Gecko) SamsungBrowser/9.2 TV Safari/605.1.15",
                apiHost = HOST_YOUTUBE,
                origin = ORIGIN_YOUTUBE,
                referer = REFERER_YOUTUBE,
                supportsLogin = true,
                xClientName = 7,
            )

        val IOS =
            YouTubeClient(
                clientName = "IOS",
                clientVersion = "21.29.1",
                deviceMake = "Apple",
                deviceModel = "iPhone16,2",
                userAgent = USER_AGENT_IOS,
                api_key = "AIzaSyB-63vPrdThhKuerbB2N_l7Kwwcxj6yUAc",
                apiHost = HOST_YOUTUBE,
                origin = null,
                referer = null,
                supportsLogin = false,
                requiresPoToken = false,
                osName = "iPhone",
                osVersion = "18.5.0.22F76",
                timeZone = "UTC",
                utcOffsetMinutes = 0,
                xClientName = 5,
            )

        val MWEB =
            YouTubeClient(
                clientName = "MWEB",
                clientVersion = "2.20241202.07.00",
                api_key = "AIzaSyC9XL3ZjWddXya6X74dJoCTL-WEYFDNX3",
                userAgent = USER_AGENT_MWEB,
                apiHost = HOST_YOUTUBE,
                origin = ORIGIN_YOUTUBE,
                referer = REFERER_YOUTUBE,
                supportsLogin = true,
                timeZone = "UTC",
                utcOffsetMinutes = 0,
                xClientName = 2,
            )
    }
}