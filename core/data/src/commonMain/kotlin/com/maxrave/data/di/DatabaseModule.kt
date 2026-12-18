package com.maxrave.data.di

import DatabaseDao
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.maxrave.data.dataStore.DataStoreManagerImpl
import com.maxrave.data.dataStore.createDataStoreInstance
import com.maxrave.data.db.Converters
import com.maxrave.data.db.MusicDatabase
import com.maxrave.data.db.SyncDao
import com.maxrave.data.librarysync.SyncChangeRecorder
import com.maxrave.data.librarysync.SyncPrefs
import com.maxrave.data.librarysync.createLibrarySyncDataStore
import com.maxrave.data.db.datasource.AnalyticsDatasource
import com.maxrave.data.db.datasource.LocalDataSource
import com.maxrave.data.db.getDatabaseBuilder
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.spotify.Spotify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import org.koin.dsl.module
import org.simpmusic.aiservice.AiClient
import org.simpmusic.lyrics.SimpMusicLyricsClient
import kotlin.time.ExperimentalTime
import org.simpmusic.autoeq.AutoEq

@OptIn(ExperimentalTime::class)
val databaseModule =
    module {
        single {
            Converters()
        }
        // Database
        single {
            getDatabaseBuilder(
                get<Converters>()
            )
                .addCallback(
                    object : RoomDatabase.Callback() {
                        override fun onOpen(connection: SQLiteConnection) {
                            super.onOpen(connection)
                            // Index hot columns to eliminate full table scans (Review Item 7)
                            connection.execSQL("CREATE INDEX IF NOT EXISTS idx_song_albumId ON song(albumId)")
                            connection.execSQL("CREATE INDEX IF NOT EXISTS idx_song_liked ON song(liked)")
                            connection.execSQL("CREATE INDEX IF NOT EXISTS idx_song_inLibrary ON song(inLibrary)")
                            connection.execSQL("CREATE INDEX IF NOT EXISTS idx_song_downloadState ON song(downloadState)")
                            connection.execSQL("CREATE INDEX IF NOT EXISTS idx_song_totalPlayTime ON song(totalPlayTime)")
                            connection.execSQL("CREATE INDEX IF NOT EXISTS idx_playback_event_videoId ON playback_event(videoId)")
                            connection.execSQL("CREATE INDEX IF NOT EXISTS idx_playback_event_timestamp ON playback_event(timestamp)")
                            connection.execSQL("CREATE INDEX IF NOT EXISTS idx_album_inLibrary ON album(inLibrary)")
                            connection.execSQL("CREATE INDEX IF NOT EXISTS idx_playlist_inLibrary ON playlist(inLibrary)")
                            connection.execSQL("CREATE INDEX IF NOT EXISTS idx_artist_inLibrary ON artist(inLibrary)")
                        }
                    }
                )
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .build()
        }
        // DatabaseDao
        single {
            get<MusicDatabase>().getDatabaseDao()
        }
        // Library sync (#2663): its own small preferences file, its DAO, and the recorder every
        // write to a synced item goes through.
        single {
            get<MusicDatabase>().getSyncDao()
        }
        single {
            get<MusicDatabase>().getPlaylistCollabDao()
        }
        single {
            SyncPrefs(createLibrarySyncDataStore())
        }
        single {
            SyncChangeRecorder(get<SyncDao>(), get<SyncPrefs>())
        }
        // LocalDataSource
        single {
            LocalDataSource(get<DatabaseDao>(), get<MusicDatabase>(), get<SyncChangeRecorder>())
        }
        // AnalyticsDatasource
        single {
            AnalyticsDatasource(get<DatabaseDao>(), get<SyncChangeRecorder>())
        }
        // Datastore
        single {
            createDataStoreInstance()
        }
        // DatastoreManager
        single<DataStoreManager> {
            DataStoreManagerImpl(get<DataStore<Preferences>>())
        }

        // Move YouTube from Singleton to Koin DI
        single {
            YouTube()
        }

        single {
            Spotify()
        }

        single {
            AiClient()
        }

        single {
            SimpMusicLyricsClient()
        }

        // Not created at start, unlike the rest: nothing needs it until someone opens the AutoEq
        // picker, and it holds an HTTP client the vast majority of sessions never use.
        single {
            AutoEq()
        }
    }