package com.maxrave.simpmusic.ui.navigation.graph

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.toRoute
import com.maxrave.simpmusic.ui.navigation.destination.home.AdminDashboardDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.AdminListenerDetailDestination
import com.streamify.navigation.streamifyComposable
import com.maxrave.simpmusic.ui.navigation.destination.home.AppLogDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.CreditDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.ListenTogetherDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.ListenTogetherSettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.MoodDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.NotificationDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.SettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.TasteCalibrationDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.AnnouncementInboxDestination
import com.maxrave.simpmusic.ui.screen.home.ListenTogetherScreen
import com.maxrave.simpmusic.ui.screen.home.ListenTogetherSettingsScreen
import com.maxrave.simpmusic.ui.screen.home.MoodScreen
import com.maxrave.simpmusic.ui.screen.home.NotificationScreen
import com.maxrave.simpmusic.ui.screen.home.SettingScreen
import com.maxrave.simpmusic.ui.screen.home.TasteCalibrationScreen
import com.maxrave.simpmusic.ui.screen.other.AdminDashboardScreen
import com.maxrave.simpmusic.ui.screen.other.AdminListenerProfileScreen
import com.maxrave.simpmusic.ui.screen.other.AppLogScreen
import com.maxrave.simpmusic.ui.screen.other.CreditScreen

fun NavGraphBuilder.homeScreenGraph(
    navController: NavController,
) {
    streamifyComposable<AdminDashboardDestination> {
        AdminDashboardScreen(
            paddingValues = LocalNavInnerPadding.current,
            navController = navController,
        )
    }
    streamifyComposable<AdminListenerDetailDestination> { entry ->
        AdminListenerProfileScreen(
            paddingValues = LocalNavInnerPadding.current,
            navController = navController,
            userId = entry.toRoute<AdminListenerDetailDestination>().userId,
        )
    }
    streamifyComposable<CreditDestination> {
        CreditScreen(
            paddingValues = LocalNavInnerPadding.current,
            navController = navController,
        )
    }
    streamifyComposable<AnnouncementInboxDestination> {
        com.streamify.announcements.ui.AnnouncementInboxScreen(
            navController = navController
        )
    }
    streamifyComposable<AppLogDestination> {
        AppLogScreen(
            paddingValues = LocalNavInnerPadding.current,
            navController = navController,
        )
    }
    streamifyComposable<MoodDestination> { entry ->
        val params = entry.toRoute<MoodDestination>().params
        MoodScreen(
            navController = navController,
            params = params,
        )
    }
    streamifyComposable<ListenTogetherDestination> {
        ListenTogetherScreen(
            navController = navController,
            innerPadding = LocalNavInnerPadding.current,
        )
    }
    streamifyComposable<ListenTogetherSettingsDestination> {
        ListenTogetherSettingsScreen(
            navController = navController,
            innerPadding = LocalNavInnerPadding.current,
        )
    }
    streamifyComposable<NotificationDestination> {
        NotificationScreen(
            navController = navController,
        )
    }
    streamifyComposable<SettingsDestination> {
        SettingScreen(
            navController = navController,
            innerPadding = LocalNavInnerPadding.current,
        )
    }
    streamifyComposable<TasteCalibrationDestination> { entry ->
        val isEditMode = entry.toRoute<TasteCalibrationDestination>().isEditMode
        com.maxrave.simpmusic.ui.theme.ForceDarkContent {
            TasteCalibrationScreen(
                isEditMode = isEditMode,
                onCompleted = { navController.navigateUp() },
                onDismiss = { navController.navigateUp() },
            )
        }
    }
}
