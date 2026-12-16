package app.locus.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.locus.ui.browser.BrowserScreen
import app.locus.ui.chat.ActivityScreen
import app.locus.ui.chat.ApprovalHost
import app.locus.ui.files.SkillInstallHost
import app.locus.ui.chat.ChatScreen
import app.locus.ui.files.FilesScreen
import app.locus.ui.files.HistoryScreen
import app.locus.ui.files.MemoryScreen
import app.locus.ui.files.OnboardingScreen
import app.locus.ui.files.PermissionsScreen
import app.locus.ui.files.SkillsScreen
import app.locus.ui.files.TaskDetailScreen
import app.locus.ui.models.ModelsScreen
import app.locus.ui.models.PerformanceScreen
import app.locus.ui.models.SettingsScreen
import kotlinx.coroutines.launch

object Routes {
    const val ONBOARDING = "onboarding"
    fun chat(id: Long = -1) = "chat/$id"
    const val ACTIVITY = "activity"
    const val BROWSER = "browser"
    const val FILES = "files"
    const val MODELS = "models"
    const val MEMORY = "memory"
    const val SKILLS = "skills"
    const val PERMISSIONS = "permissions"
    const val HISTORY = "history"
    fun task(id: Long) = "task/$id"
    const val PERFORMANCE = "performance"
    const val SETTINGS = "settings"
}

private data class Dest(val route: String, val label: String, val icon: ImageVector)

private val destinations = listOf(
    Dest(Routes.ACTIVITY, "Activity", Icons.Outlined.AccountTree),
    Dest(Routes.BROWSER, "Browser", Icons.Outlined.Language),
    Dest(Routes.FILES, "Files", Icons.Outlined.Folder),
    Dest(Routes.MODELS, "Models", Icons.Outlined.Psychology),
    Dest(Routes.MEMORY, "Memory", Icons.Outlined.Memory),
    Dest(Routes.SKILLS, "Skills", Icons.Outlined.AutoAwesome),
    Dest(Routes.PERMISSIONS, "Permissions", Icons.Outlined.Shield),
    Dest(Routes.HISTORY, "History", Icons.Outlined.History),
    Dest(Routes.PERFORMANCE, "Performance", Icons.Outlined.Speed),
    Dest(Routes.SETTINGS, "Settings", Icons.Outlined.Settings),
)

@Composable
fun AppScaffold(startOnboarding: Boolean, pendingShare: Boolean) {
    val app = LocalApp.current
    val nav = rememberNavController()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val conversations by app.db.chat().conversations().collectAsStateWithLifecycle(emptyList())
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination?.route
    var deleting by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<app.locus.data.ConversationEntity?>(null) }

    val navigate: (String) -> Unit = { route ->
        scope.launch { drawer.close() }
        nav.navigate(route) { launchSingleTop = true; if (route.startsWith("chat/")) popUpTo(nav.graph.startDestinationId) { inclusive = route != Routes.chat() } }
    }

    LaunchedEffect(pendingShare) { if (pendingShare && !startOnboarding) nav.navigate(Routes.chat()) { launchSingleTop = true } }

    CompositionLocalProvider(LocalOpenDrawer provides { scope.launch { drawer.open() } }, LocalNavigate provides navigate) {
        ModalNavigationDrawer(
            drawerState = drawer,
            gesturesEnabled = current != Routes.ONBOARDING,
            drawerContent = {
                ModalDrawerSheet(drawerContainerColor = C.surface, modifier = Modifier.width(310.dp)) {
                    Text("Locus", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 24.dp, top = 24.dp, bottom = 4.dp))
                    Text("Private, on-device", style = MaterialTheme.typography.bodySmall, color = C.textMuted, modifier = Modifier.padding(start = 24.dp, bottom = 12.dp))
                    DrawerItem("New chat", Icons.Outlined.Add, selected = false) { navigate(Routes.chat()) }
                    destinations.forEach { d -> DrawerItem(d.label, d.icon, current == d.route) { navigate(d.route) } }
                    SectionHeader("Recent")
                    LazyColumn(Modifier.weight(1f)) {
                        items(conversations.take(40), key = { it.id }) { c ->
                            DrawerItem(c.title.ifBlank { "Chat" }, Icons.Outlined.ChatBubbleOutline, backStack?.arguments?.getLong("id") == c.id && current?.startsWith("chat") == true, small = true,
                                onLongClick = { deleting = c }) {
                                navigate(Routes.chat(c.id))
                            }
                        }
                    }
                }
            },
        ) {
            NavHost(nav, startDestination = if (startOnboarding) Routes.ONBOARDING else "chat/{id}") {
                composable(Routes.ONBOARDING) {
                    OnboardingScreen(onDone = { nav.navigate(Routes.chat()) { popUpTo(Routes.ONBOARDING) { inclusive = true } } })
                }
                composable("chat/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType; defaultValue = -1L })) { e ->
                    ChatScreen(conversationId = e.arguments?.getLong("id") ?: -1L)
                }
                composable(Routes.ACTIVITY) { ActivityScreen() }
                composable(Routes.BROWSER) { BrowserScreen() }
                composable(Routes.FILES) { FilesScreen() }
                composable(Routes.MODELS) { ModelsScreen() }
                composable(Routes.MEMORY) { MemoryScreen() }
                composable(Routes.SKILLS) { SkillsScreen() }
                composable(Routes.PERMISSIONS) { PermissionsScreen() }
                composable(Routes.HISTORY) { HistoryScreen() }
                composable("task/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
                    TaskDetailScreen(taskId = e.arguments!!.getLong("id"), onBack = { nav.popBackStack() })
                }
                composable(Routes.PERFORMANCE) { PerformanceScreen() }
                composable(Routes.SETTINGS) { SettingsScreen() }
            }
            deleting?.let { c ->
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { deleting = null },
                    containerColor = C.surfaceHigh,
                    title = { Text("Delete \"${c.title.ifBlank { "Chat" }.take(40)}\"?", style = MaterialTheme.typography.titleMedium) },
                    text = { Text("This chat and its messages are deleted from this phone. Files and History are not affected.", color = C.textMuted) },
                    confirmButton = {
                        androidx.compose.material3.TextButton(onClick = {
                            deleting = null
                            val open = backStack?.arguments?.getLong("id") == c.id
                            scope.launch {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.db.chat().deleteMessages(c.id); app.db.chat().deleteConversation(c.id) }
                                if (open) navigate(Routes.chat())
                            }
                        }) { Text("Delete", color = C.danger) }
                    },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = { deleting = null }) { Text("Cancel") } },
                )
            }
            // Approval requests can arrive while any screen is showing.
            ApprovalHost()
            SkillInstallHost()
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun DrawerItem(label: String, icon: ImageVector, selected: Boolean, small: Boolean = false, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).combinedClickable(onLongClick = onLongClick, onClick = onClick)
            .then(if (selected) Modifier.padding(0.dp) else Modifier)
            .padding(horizontal = 12.dp, vertical = if (small) 9.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (selected) C.accent else C.textMuted, modifier = Modifier.size(if (small) 17.dp else 20.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, style = if (small) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelLarge,
            color = if (selected) C.accent else C.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Suppress("unused")
@Composable
private fun DrawerSpacer() = Column { Spacer(Modifier.height(8.dp)) }
