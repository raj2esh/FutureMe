package app.futureme.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import app.futureme.data.prefs.Settings
import app.futureme.ui.components.*
import app.futureme.ui.screens.*
import app.futureme.ui.theme.FutureMeBackground

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("home", "Home", Icons.Default.Home),
    Tab("write", "Write", Icons.Default.Create),
    Tab("capsules", "Capsules", Icons.Default.DateRange),
    Tab("reflections", "Reflections", Icons.Default.Favorite),
    Tab("profile", "Profile", Icons.Default.Person),
)

@Composable
fun AppRoot(settings: Settings, keysLost: Boolean, locked: Boolean, onUnlockRequest: () -> Unit, pendingCapsule: String?, onPendingConsumed: () -> Unit) {
    FutureMeBackground {
        when {
            locked -> LockScreen(onUnlockRequest)
            keysLost -> KeyLostScreen()
            else -> MainNav(settings, pendingCapsule, onPendingConsumed)
        }
    }
}

@Composable
private fun MainNav(settings: Settings, pendingCapsule: String?, onPendingConsumed: () -> Unit) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination
    val showBar = tabs.any { t -> current?.hierarchy?.any { it.route == t.route } == true }

    LaunchedEffect(pendingCapsule) {
        if (pendingCapsule != null) { nav.navigate("open/$pendingCapsule"); onPendingConsumed() }
    }

    fun goTab(route: String) = nav.navigate(route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true; restoreState = true
    }

    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            if (showBar) NavigationBar(containerColor = Color.Transparent) {
                tabs.forEach { t ->
                    NavigationBarItem(
                        selected = current?.hierarchy?.any { it.route == t.route } == true,
                        onClick = { goTab(t.route) }, icon = { Icon(t.icon, null) }, label = { Text(t.label) },
                    )
                }
            }
        },
    ) { pad ->
        NavHost(nav, startDestination = "home", modifier = Modifier.padding(bottom = pad.calculateBottomPadding())) {
            composable("home") {
                HomeScreen(
                    onWrite = { id -> nav.navigate("editor/$id") }, onCapsule = { nav.navigate("capsule/$it") },
                    onOpen = { nav.navigate("open/$it") }, onTimeline = { nav.navigate("timeline") },
                    onThoughts = { nav.navigate("thoughts") }, onAi = { nav.navigate("ai") },
                )
            }
            composable("write") { WriteScreen(onEdit = { nav.navigate("editor/$it") }, onThoughts = { nav.navigate("thoughts") }) }
            composable("capsules") { CapsulesScreen(onCapsule = { c -> nav.navigate(if (c.status == app.futureme.domain.CapsuleStatus.DRAFT) "editor/${c.id}" else "capsule/${c.id}") }, onWrite = { nav.navigate("write") }) }
            composable("reflections") { ReflectionsScreen(onCapsule = { nav.navigate("capsule/$it") }, onReflect = { nav.navigate("reflect/$it") }, onCompare = { nav.navigate("compare/$it") }, onTimeline = { nav.navigate("timeline") }) }
            composable("profile") { ProfileScreen(onNav = { nav.navigate(it) }) }

            composable("editor/{id}", listOf(navArgument("id") { type = NavType.StringType })) { e ->
                EditorScreen(e.arguments!!.getString("id")!!, onBack = { nav.popBackStack() }, onSeal = { id -> nav.navigate("seal/$id") })
            }
            composable("seal/{id}") { e ->
                SealScreen(e.arguments!!.getString("id")!!, onBack = { nav.popBackStack() }, onDone = { id -> nav.popBackStack("home", false); nav.navigate("capsule/$id") })
            }
            composable("capsule/{id}") { e ->
                val id = e.arguments!!.getString("id")!!
                CapsuleDetailScreen(id, onBack = { nav.popBackStack() }, onOpen = { nav.navigate("open/$id") }, onEdit = { nav.navigate("editor/$id") },
                    onReflect = { nav.navigate("reflect/$id") }, onCompare = { nav.navigate("compare/$id") }, onAi = { nav.navigate("ai?capsule=$id") }, onBackup = { nav.navigate("backup") })
            }
            composable("open/{id}") { e ->
                val id = e.arguments!!.getString("id")!!
                OpenScreen(id, onClose = { nav.popBackStack() }, onReflect = { nav.navigate("reflect/$id") })
            }
            composable("reflect/{id}") { e -> ReflectScreen(e.arguments!!.getString("id")!!, onBack = { nav.popBackStack() }) }
            composable("compare/{id}") { e -> CompareScreen(e.arguments!!.getString("id")!!, onBack = { nav.popBackStack() }, onReflect = { nav.navigate("reflect/$it") }) }
            composable("timeline") { TimelineScreen(onBack = { nav.popBackStack() }, onCapsule = { nav.navigate("capsule/$it") }) }
            composable("thoughts") { ThoughtsScreen(onBack = { nav.popBackStack() }) }
            composable("ai?capsule={capsule}", listOf(navArgument("capsule") { type = NavType.StringType; nullable = true; defaultValue = null })) { e ->
                AiScreen(e.arguments?.getString("capsule"), onBack = { nav.popBackStack() })
            }
            composable("backup") { BackupScreen(onBack = { nav.popBackStack() }) }
            composable("security") { SecurityScreen(onBack = { nav.popBackStack() }) }
            composable("deletedata") { DeleteDataScreen(onBack = { nav.popBackStack() }) }
            composable("about") { AboutScreen(onBack = { nav.popBackStack() }) }
        }
    }
}

@Composable
fun LockScreen(onUnlock: () -> Unit) {
    LaunchedEffect(Unit) { onUnlock() }
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        CapsuleGlyph(Modifier.size(96.dp), 0.3f)
        Spacer(Modifier.height(20.dp))
        Text("Future Me is locked", style = MaterialTheme.typography.headlineSmall)
        Muted("Your letters stay private until you unlock.")
        Spacer(Modifier.height(24.dp))
        PrimaryButton("Unlock", onUnlock)
    }
}

@Composable
fun TopBarBack(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.Default.ArrowBack, "Back") }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1)
        actions()
    }
}
