package com.mango.messenger

import android.os.Bundle
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.compose.rememberNavController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mango.core.datastore.SettingsStore
import com.mango.core.datastore.ThemeMode
import com.mango.core.datastore.UserSettings
import com.mango.core.designsystem.component.FullScreenLoading
import com.mango.core.designsystem.theme.MangoTheme
import com.mango.messenger.navigation.Routes
import com.mango.messenger.navigation.topLevelDestinations
import com.mango.messenger.ui.auth.AuthScreen
import com.mango.messenger.ui.chats.ChatsScreen
import com.mango.messenger.ui.conversation.ConversationScreen
import com.mango.messenger.ui.misc.ContactsScreen
import com.mango.messenger.ui.misc.NotificationsScreen
import com.mango.messenger.ui.settings.SettingsScreen
import com.mango.messenger.ui.stub.NotImplementedScreen
import com.mango.messenger.ui.tasks.TasksScreen
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var settingsStore: SettingsStore

    /** Куда перейти после нажатия на уведомление. */
    private val deepLink = androidx.compose.runtime.mutableStateOf<DeepLink?>(null)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        deepLink.value = DeepLink.from(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ChatDevicePrivacy.expireCopy(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        ChatDevicePrivacy.hideRecents(this)
        if (savedInstanceState == null) deepLink.value = DeepLink.from(intent)

        setContent {
            // Настройки темы читаются из DataStore, поэтому выбор пользователя
            // применяется сразу и переживает перезапуск. Подписка привязана
            // к жизненному циклу: в фоне чтение DataStore останавливается.
            val settings by settingsStore.settings
                .collectAsStateWithLifecycle(initialValue = UserSettings())

            val mainViewModel: MainViewModel = hiltViewModel()
            val appState by mainViewModel.appState.collectAsStateWithLifecycle()

            val darkTheme = when (settings.themeMode) {
                ThemeMode.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }
            MangoTheme(
                darkTheme = darkTheme,
                dynamicColor = settings.dynamicColorEnabled,
            ) {
                androidx.compose.runtime.CompositionLocalProvider(com.mango.messenger.ui.conversation.LocalChatAppearance provides settings) {
                Surface(Modifier.fillMaxSize()) {
                    when (appState) {
                        // Пока сессия восстанавливается, экран входа
                        // показывать нельзя: он мелькал бы при каждом
                        // запуске у вошедшего пользователя.
                        AppState.Loading -> FullScreenLoading()

                        AppState.SignedOut -> AuthScreen(
                            onAuthenticated = mainViewModel::onSignedIn,
                        )

                        AppState.SignedIn -> MangoApp(
                            onSignOut = mainViewModel::signOut,
                            deepLink = deepLink.value,
                            onDeepLinkHandled = { deepLink.value = null },
                        )
                    }
                }
                }
            }
        }
    }

    companion object {
        const val EXTRA_CONVERSATION_ID = "open_conversation"
        const val EXTRA_OPEN_TASKS = "open_tasks"
    }
}

/** Переход из уведомления. */
sealed interface DeepLink {
    data class Conversation(val id: String) : DeepLink
    data object Tasks : DeepLink

    companion object {
        fun from(intent: android.content.Intent?): DeepLink? = when {
            intent == null -> null
            intent.hasExtra(MainActivity.EXTRA_CONVERSATION_ID) ->
                intent.getStringExtra(MainActivity.EXTRA_CONVERSATION_ID)?.let(::Conversation)
            intent.hasExtra(MainActivity.EXTRA_OPEN_TASKS) -> Tasks
            else -> null
        }
    }
}

/**
 * Запрос разрешения на уведомления (Android 13+).
 *
 * Один раз после входа, а не при первом запуске: до входа уведомлять
 * не о чем, и запрос без контекста пользователи чаще отклоняют.
 */
@Composable
private fun RequestNotificationPermission() {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return
    val context = androidx.compose.ui.platform.LocalContext.current
    var asked by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.POST_NOTIFICATIONS,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted && !asked) {
            asked = true
            launcher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun MangoApp(
    onSignOut: () -> Unit,
    deepLink: DeepLink?,
    onDeepLinkHandled: () -> Unit,
) {
    val navController = rememberNavController()
    var settingsOpenRequest by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    RequestNotificationPermission()
    com.mango.messenger.ui.conversation.IncomingCallPrompt()

    androidx.compose.runtime.LaunchedEffect(deepLink) {
        when (deepLink) {
            is DeepLink.Conversation -> navController.navigate(Routes.conversation(deepLink.id)) {
                launchSingleTop = true
            }
            DeepLink.Tasks -> navController.navigateToTopLevel(Routes.TASKS)
            null -> return@LaunchedEffect
        }
        onDeepLinkHandled()
    }

    Scaffold(
        contentWindowInsets=androidx.compose.foundation.layout.WindowInsets(0,0,0,0),
        bottomBar = {
            // Нижняя навигация скрывается на вложенных экранах:
            // в переписке и карточке задачи нужен весь экран.
            val isTopLevel = topLevelDestinations.any { destination ->
                currentDestination?.hierarchy?.any { it.route == destination.route } == true
            }
            if (isTopLevel || currentDestination?.route in listOf(Routes.CONTACTS,Routes.NOTIFICATIONS)) {
                NavigationBar(containerColor=androidx.compose.material3.MaterialTheme.colorScheme.surface,tonalElevation=0.dp) {
                    topLevelDestinations.forEach { destination ->
                        val selected = currentDestination?.hierarchy
                            ?.any { it.route == destination.route } == true
                        NavigationBarItem(
                            colors=androidx.compose.material3.NavigationBarItemDefaults.colors(
                                selectedIconColor=androidx.compose.material3.MaterialTheme.colorScheme.primary,
                                selectedTextColor=androidx.compose.material3.MaterialTheme.colorScheme.primary,
                                indicatorColor=androidx.compose.ui.graphics.Color.Transparent,
                            ),
                            selected = selected,
                            onClick = {
                                if (destination.route == Routes.SETTINGS) settingsOpenRequest++
                                navController.navigateToTopLevel(destination.route)
                            },
                            icon = {
                                Icon(
                                    imageVector = if (selected) {
                                        destination.selectedIcon
                                    } else {
                                        destination.unselectedIcon
                                    },
                                    contentDescription = androidx.compose.ui.res.stringResource(destination.label),
                                )
                            },
                            label = { Text(androidx.compose.ui.res.stringResource(destination.label),
                                style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Routes.CHATS,
            modifier = Modifier.fillMaxSize(),
        ) {
            composable(Routes.CHATS) {
                ChatsScreen(
                    onWelcome = { navController.navigate(Routes.TASKS) },
                    onNotifications = { navController.navigate(Routes.NOTIFICATIONS) },
                    onConversationClick = { conversation ->
                        navController.navigate(Routes.conversation(conversation.id.value))
                    },
                    onOpenConversationById = { id ->
                        navController.navigate(Routes.conversation(id))
                    },
                    modifier = Modifier.padding(padding),
                )
            }
            composable(Routes.TASKS) {
                TasksScreen(
                    onBoards = { navController.navigate(Routes.BOARDS) },
                    onProfile = { navController.navigate(Routes.SETTINGS) },
                    onNewChat = { navController.navigate("welcome-chat") },
                    onTaskClick = { taskId ->
                        navController.navigate(Routes.taskDetails(taskId.value))
                    },
                    modifier = Modifier.padding(padding),
                )
            }
            composable("welcome-chat") {
                ChatsScreen(
                    onConversationClick = { navController.navigate(Routes.conversation(it.id.value)) },
                    onOpenConversationById = { navController.navigate(Routes.conversation(it)) },
                    onWelcome = { navController.navigate(Routes.TASKS) },
                    startNewChat = true,
                    modifier = Modifier.padding(padding),
                )
            }
            composable(Routes.BOARDS) {
                com.mango.messenger.ui.tasks.BoardsScreen(
                    onBack = { navController.popBackStack() },
                    onTask = { navController.navigate(Routes.taskDetails(it)) },
                    onMembers = { navController.navigate(Routes.groupInfo(it)) },
                    modifier = Modifier.padding(padding),
                )
            }
            composable(Routes.CONTACTS) {
                ContactsScreen(modifier = Modifier.padding(padding))
            }
            composable(Routes.NOTIFICATIONS) {
                NotificationsScreen(
                    onBack = { navController.popBackStack() },
                    onConversation = { navController.navigate(Routes.conversation(it)) },
                    onTask = { navController.navigate(Routes.taskDetails(it)) },
                    modifier = Modifier.padding(padding),
                )
            }
            composable(Routes.SETTINGS) {
                SettingsScreen(onStickers={navController.navigate("sticker-chats")},onSignOut = onSignOut, onContacts={navController.navigate(Routes.CONTACTS)}, onNotifications={navController.navigate(Routes.NOTIFICATIONS)}, onNearby={navController.navigate(Routes.NEARBY)}, openRootRequest=settingsOpenRequest, modifier = Modifier.padding(padding))
            }
            composable(Routes.NEARBY) {
                com.mango.messenger.ui.nearby.NearbyScreen(onBack={navController.popBackStack()},
                    onConversation={navController.navigate(Routes.conversation(it))},modifier=Modifier.padding(padding))
            }

            composable("sticker-chats") {
                ChatsScreen(onConversationClick={navController.navigate("sticker-conversation/"+it.id.value)},
                    onOpenConversationById={navController.navigate("sticker-conversation/"+it)},
                    onWelcome={navController.navigate(Routes.TASKS)},modifier=Modifier.padding(padding))
            }
            composable("sticker-conversation/{conversationId}") {
                ConversationScreen(onNavigateBack=navController::popBackStack,
                    onOpenInfo={navController.navigate(Routes.groupInfo(it))},
                    onOpenTask={navController.navigate(Routes.taskDetails(it))},startWithStickers=true)
            }
            composable(Routes.CONVERSATION) {
                ConversationScreen(
                    onNavigateBack = navController::popBackStack,
                    onOpenInfo = { id -> navController.navigate(Routes.groupInfo(id)) },
                    onOpenTask = { id -> navController.navigate(Routes.taskDetails(id)) },
                )
            }
            composable(Routes.GROUP_INFO) {
                com.mango.messenger.ui.group.GroupInfoScreen(
                    onNavigateBack = navController::popBackStack,
                    // После выхода из группы её переписки больше нет —
                    // возврат идёт сразу к списку чатов, минуя её экран.
                    onLeft = { navController.popBackStack(Routes.CHATS, inclusive = false) },
                )
            }
            composable(Routes.TASK_DETAILS) {
                com.mango.messenger.ui.tasks.TaskDetailsScreen(
                    onNavigateBack = navController::popBackStack,
                )
            }
        }
    }
}

/**
 * Переход между корневыми разделами.
 *
 * `launchSingleTop` и возврат к start-destination не дают стеку расти при
 * многократном переключении табов, а `saveState`/`restoreState` сохраняют
 * позицию скролла каждого раздела.
 */
private fun NavHostController.navigateToTopLevel(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
