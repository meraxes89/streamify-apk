package com.streamify.supabase

/**
 * Global Supabase Configuration & Credentials for Streamify Cloud Sync.
 */
object SupabaseConfig {
    const val SUPABASE_URL = "https://dbgtvzgwixerhnwvhtil.supabase.co"
    const val ANON_KEY = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImRiZ3R2emd3aXhlcmhud3ZodGlsIiwicm9sZSI6ImFub24iLCJpYXQiOjE3ODY2OTAwMjgsImV4cCI6MjEwMjI2NjAyOH0.kcYyy_zKN1xlePkbXATgOzafdaCap09cphSuKCOHSas"
    const val GOOGLE_WEB_CLIENT_ID = "868888425624-9dfr5crtahiqph68tiba1acapvicnsug.apps.googleusercontent.com"

    /**
     * Legacy non-identifying sentinel profile retained only for binary/test compatibility.
     * Never use for authenticated sessions or cloud data-access fallbacks.
     */
    @Deprecated("Do not use as an authenticated or data-access fallback; fail closed when signed out.")
    val DEFAULT_USER = UserProfile(
        id = "",
        email = "",
        displayName = "Guest",
        avatarUrl = "",
        bio = "",
        isAdmin = false
    )
}
