package com.maxrave.simpmusic.ui.navigation.graph

import androidx.compose.foundation.layout.PaddingValues
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import com.maxrave.simpmusic.ui.navigation.destination.login.DiscordLoginDestination
import com.streamify.navigation.streamifyComposable
import com.maxrave.simpmusic.ui.navigation.destination.login.LastfmLoginDestination
import com.maxrave.simpmusic.ui.navigation.destination.login.LoginDestination
import com.maxrave.simpmusic.ui.navigation.destination.login.SpotifyLoginDestination
import com.maxrave.simpmusic.ui.screen.login.DiscordLoginScreen
import com.maxrave.simpmusic.ui.screen.login.DiscordOAuthLoginScreen
import com.maxrave.simpmusic.ui.screen.login.LastfmLoginScreen
import com.maxrave.simpmusic.ui.screen.login.LoginScreen
import com.maxrave.simpmusic.ui.screen.login.SpotifyLoginScreen
import org.simpmusic.discord.isDiscordOAuthAvailable

fun NavGraphBuilder.loginScreenGraph(
    navController: NavController,
) {
    streamifyComposable<LoginDestination> {
        LoginScreen(
            innerPadding = LocalNavInnerPadding.current,
            navController = navController,
        )
    }

    streamifyComposable<SpotifyLoginDestination> {
        SpotifyLoginScreen(
            innerPadding = LocalNavInnerPadding.current,
            navController = navController,
        )
    }

    streamifyComposable<DiscordLoginDestination> {
        // A Full build carries a Discord application and logs in through Discord's own page; a FOSS
        // build keeps the WebView login whose token kizzy uses.
        if (isDiscordOAuthAvailable()) {
            DiscordOAuthLoginScreen(
                innerPadding = LocalNavInnerPadding.current,
                navController = navController,
            )
        } else {
            DiscordLoginScreen(
                innerPadding = LocalNavInnerPadding.current,
                navController = navController,
            )
        }
    }

    streamifyComposable<LastfmLoginDestination> {
        LastfmLoginScreen(
            innerPadding = LocalNavInnerPadding.current,
            navController = navController,
        )
    }
}
