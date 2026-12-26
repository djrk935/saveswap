package dev.saveswap.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.theme.Corner
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusRing

/** The running app: the rail, the top bar and the current screen of the selected section. */
@Composable
fun AppShell(app: AppContext) {
    val nav = app.nav
    val dest = nav.current
    // While the screen holds Back (a write runs), B is taken and does nothing: it must not leave the screen or the app.
    BackHandler(enabled = nav.canGoBack || dest.holdsBack) { if (!dest.holdsBack) nav.back() }
    val onBack: (() -> Unit)? = if (nav.depth > 1) { { nav.pop() } } else null
    ShellFrame(
        title = dest.title,
        subtitle = dest.subtitle,
        selected = nav.selected,
        onSelect = nav::select,
        onBack = onBack,
        snackbar = app.snackbar,
        actions = { dest.Actions() },
        backEnabled = !dest.holdsBack,
    ) {
        // Material fade-through. The system's animation scale applies, so Remove animations makes it a cut.
        AnimatedContent(
            targetState = dest,
            transitionSpec = { fadeIn(tween(210, delayMillis = 90)) togetherWith fadeOut(tween(90)) },
            label = "screen",
        ) { it.Content() }
    }
}

/**
 * The app's frame without the app behind it: the navigation rail (Emulators, Backups, Settings), the top bar
 * with [title], an optional [subtitle] and a back button when [onBack] is set (dimmed while not [backEnabled]),
 * and [content] below. [AppShell] runs it; screenshot tests render screens inside it with sample data.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShellFrame(
    title: String,
    subtitle: String?,
    selected: Section,
    onSelect: (Section) -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState? = null,
    actions: @Composable RowScope.() -> Unit = {},
    backEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Surface(modifier.fillMaxSize(), color = Palette.Ground, contentColor = Palette.Ink) {
        Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxSize()) {
                NavigationRail(containerColor = Palette.Surface1, contentColor = Palette.Ink2, windowInsets = WindowInsets(0)) {
                    Spacer(Modifier.height(8.dp))
                    Section.entries.forEach { section ->
                        NavigationRailItem(
                            selected = section == selected,
                            onClick = { onSelect(section) },
                            icon = { Icon(painterResource(section.icon), contentDescription = null) },
                            label = { Text(section.label) },
                            // Inside the item: the rail clips anything drawn past its edges.
                            modifier = Modifier.focusRing(gap = (-5).dp),
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = Palette.StockInk,
                                selectedTextColor = Palette.Ink,
                                indicatorColor = Palette.Marigold,
                                unselectedIconColor = Palette.Ink2,
                                unselectedTextColor = Palette.Ink2,
                            ),
                        )
                    }
                }
                VerticalDivider(color = Palette.HairlineSoft)
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    TopAppBar(
                        title = {
                            Column {
                                Text(title, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (subtitle != null) {
                                    Text(
                                        subtitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Palette.Ink2,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        },
                        navigationIcon = {
                            if (onBack != null) {
                                IconButton(onClick = onBack, enabled = backEnabled, modifier = Modifier.focusRing(CircleShape, gap = 0.dp)) {
                                    Icon(painterResource(Ic.back), contentDescription = "Back")
                                }
                            }
                        },
                        actions = actions,
                        windowInsets = WindowInsets(0),
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Palette.Ground,
                            scrolledContainerColor = Palette.Ground,
                            titleContentColor = Palette.Ink,
                            navigationIconContentColor = Palette.Ink,
                            actionIconContentColor = Palette.Ink,
                        ),
                    )
                    Box(Modifier.weight(1f).fillMaxWidth()) { content() }
                }
            }
            if (snackbar != null) {
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp)) { data ->
                    Snackbar(data, shape = Corner, containerColor = Palette.Surface3, contentColor = Palette.Ink, actionColor = Palette.Marigold)
                }
            }
        }
    }
}
