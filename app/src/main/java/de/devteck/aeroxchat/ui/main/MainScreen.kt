@file:Suppress("UNUSED_IMPORT", "DestructuringDeclarationWithTooManyEntries", "BooleanLiteralAsNotNullableReceiver", "RedundantQualifierName", "SimplifyBooleanWithConstants")

package de.devteck.aeroxchat.ui.main

import de.devteck.aeroxchat.ui.security.SecurityInfoScreen
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import de.devteck.aeroxchat.ui.theme.AppBorder
import de.devteck.aeroxchat.ui.theme.AppNavBar
import kotlinx.coroutines.withContext
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.ui.chat.ChatScreen
import de.devteck.aeroxchat.ui.contacts.ContactsScreen
import de.devteck.aeroxchat.ui.onboarding.OnboardingViewModel
import de.devteck.aeroxchat.ui.profile.ProfileScreen
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppTextMuted
import de.devteck.aeroxchat.util.LocalStorageManager

@Composable
fun MainScreen(
    viewModel: OnboardingViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    val chatListState = androidx.compose.foundation.lazy.rememberLazyListState()
    var selectedContact by remember { mutableStateOf<Contact?>(null) }
    // Aus der Suche über alle Chats: Nachricht, zu der der Chat springt, und der Suchbegriff
    var jumpMessageId by remember { mutableStateOf<String?>(null) }
    var jumpQuery by remember { mutableStateOf("") }
    var showSecurityInfo by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }

    // Aus einer anderen App geteilte Einladung: zur Kontaktliste wechseln, dort wird sie gelesen.
    val sharedInvite by de.devteck.aeroxchat.SharedInvite.state.collectAsState()
    LaunchedEffect(sharedInvite) {
        if (sharedInvite != null) {
            showSecurityInfo = false
            selectedContact = null
            jumpMessageId = null
            jumpQuery = ""
            selectedTab = 0
        }
    }

    var mayAskBattery by remember { mutableStateOf(false) }
    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { _ -> mayAskBattery = true }
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else mayAskBattery = true
    }
    if (mayAskBattery && !de.devteck.aeroxchat.util.AppSettings.values.batteryAsked && !de.devteck.aeroxchat.service.Wake.isExempt(context)) {
        fun asked() = de.devteck.aeroxchat.util.AppSettings.update(context) { it.copy(batteryAsked = true) }
        AlertDialog(
            onDismissRequest = ::asked,
            containerColor = de.devteck.aeroxchat.ui.theme.AppSurface,
            title = { Text("Nachrichten pünktlich empfangen?") },
            text = { Text("AeroxChat nutzt keinen Push-Dienst von Google und hält die Verbindung selbst. Spart Android bei der App Akku, kommen Nachrichten manchmal später oder erst, wenn du sie öffnest.\n\nMit der Ausnahme verbraucht die App etwas mehr Akku. Ändern kannst du das jederzeit in den Einstellungen.", color = AppTextMuted) },
            confirmButton = {
                TextButton(onClick = {
                    asked()
                    try { context.startActivity(de.devteck.aeroxchat.service.Wake.exemptionIntent(context)) } catch (_: Exception) {}
                }) { Text("Erlauben", color = AppAccent) }
            },
            dismissButton = { TextButton(onClick = ::asked) { Text("Nicht jetzt", color = AppTextMuted) } }
        )
    } else if (mayAskBattery && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        !de.devteck.aeroxchat.util.AppSettings.values.lockedCallAsked && !de.devteck.aeroxchat.call.CallNotifications.fullScreenAllowed(context)
    ) {
        // Nur wenn Android das Recht nicht von selbst gegeben hat.
        fun asked() = de.devteck.aeroxchat.util.AppSettings.update(context) { it.copy(lockedCallAsked = true) }
        AlertDialog(
            onDismissRequest = ::asked,
            containerColor = de.devteck.aeroxchat.ui.theme.AppSurface,
            title = { Text("Anrufe bei gesperrtem Handy?") },
            text = { Text("Ist dein Handy gesperrt, zeigt Android einen Anruf gerade nur als kleine Benachrichtigung. Mit der Erlaubnis erscheint dann der ganze Bildschirm mit Annehmen und Ablehnen.\n\nÄndern kannst du das jederzeit in den Einstellungen.", color = AppTextMuted) },
            confirmButton = {
                TextButton(onClick = {
                    asked()
                    try {
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.net.Uri.parse("package:" + context.packageName)))
                    } catch (_: Exception) {}
                }) { Text("Erlauben", color = AppAccent) }
            },
            dismissButton = { TextButton(onClick = ::asked) { Text("Nicht jetzt", color = AppTextMuted) } }
        )
    }

    LaunchedEffect(selectedContact) {
        LocalStorageManager.activeChatId = selectedContact?.trivorId
    }

    // Ist die App im Hintergrund, gilt kein Chat als geöffnet. Sonst unterdrückt der Dienst die Benachrichtigung
    // für den zuletzt offenen Chat, obwohl niemand ihn sieht.
    val currentSelected by rememberUpdatedState(selectedContact)
    DisposableEffect(context) {
        val owner = context as? androidx.lifecycle.LifecycleOwner
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> LocalStorageManager.activeChatId = null
                androidx.lifecycle.Lifecycle.Event.ON_START -> LocalStorageManager.activeChatId = currentSelected?.trivorId
                else -> {}
            }
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }

    // Total unread messages for the badge on the "Chats" tab
    var unreadTotal by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        LocalStorageManager.changes.collect {
            val total = withContext(kotlinx.coroutines.Dispatchers.IO) {
                LocalStorageManager.getContacts(context).sumOf { it.unreadCount }
            }
            if (total != unreadTotal) unreadTotal = total
        }
    }

    // Start background foreground service for continuous background message polling
    LaunchedEffect(uiState.trivorId) {
        if (uiState.trivorId.isNotBlank()) {
            val serviceIntent = android.content.Intent(context, de.devteck.aeroxchat.service.TrivorBackgroundService::class.java).apply {
                putExtra(de.devteck.aeroxchat.service.TrivorBackgroundService.EXTRA_TRIVOR_ID, uiState.trivorId)
            }
            context.startForegroundService(serviceIntent)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (selectedContact == null && !showSecurityInfo && !settingsOpen) {
                // Telegram-style floating rounded bottom pill navigation bar (lifted higher above navigation insets)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = AppNavBar,
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, AppBorder),
                        shadowElevation = 12.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(62.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceAround
                        ) {
                            AppNavItem(
                                label = "Chats",
                                icon = Icons.Default.People,
                                selected = selectedTab == 0,
                                badgeCount = unreadTotal,
                                onClick = { selectedTab = 0 }
                            )
                            AppNavItem(
                                label = "Profil",
                                icon = Icons.Default.Person,
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 }
                            )
                        }
                    }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = paddingValues.calculateBottomPadding())
        ) {
        Box(
            modifier = Modifier.fillMaxSize()
        ) {
            if (showSecurityInfo) {
                SecurityInfoScreen(
                    onBack = { showSecurityInfo = false }
                )
            } else if (selectedContact != null) {
                ChatScreen(
                    contact = selectedContact!!,
                    viewModel = viewModel,
                    initialSearch = jumpQuery,
                    jumpToMessageId = jumpMessageId,
                    onBack = { selectedContact = null; jumpMessageId = null; jumpQuery = "" }
                )
            } else {
                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = {
                        if (targetState > initialState) {
                            (slideInHorizontally { width -> width } + fadeIn()).togetherWith(
                                slideOutHorizontally { width -> -width } + fadeOut()
                            )
                        } else {
                            (slideInHorizontally { width -> -width } + fadeIn()).togetherWith(
                                slideOutHorizontally { width -> width } + fadeOut()
                            )
                        }.using(SizeTransform(clip = false))
                    },
                    label = "TabSwitch"
                ) { tab ->
                    when (tab) {
                        0 -> ContactsScreen(
                            viewModel = viewModel,
                            listState = chatListState,
                            onContactClick = { clickedContact ->
                                if (!clickedContact.isPending) {
                                    jumpMessageId = null
                                    jumpQuery = ""
                                    selectedContact = clickedContact
                                } else {
                                    android.widget.Toast.makeText(context, "Bitte bestätigen Sie die Anfrage zuerst oder warten Sie auf Bestätigung.", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            },
                            onMessageClick = { hitContact, messageId, query ->
                                if (!hitContact.isPending) {
                                    jumpMessageId = messageId
                                    jumpQuery = query
                                    selectedContact = hitContact
                                }
                            }
                        )
                        1 -> ProfileScreen(
                            viewModel = viewModel,
                            onOpenSecurityInfo = { showSecurityInfo = true },
                            onSettingsVisibleChange = { settingsOpen = it }
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
fun AppNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    badgeCount: Int = 0
) {
    val bgIndicator by animateColorAsState(
        targetValue = if (selected) AppAccent.copy(alpha = 0.22f) else Color.Transparent,
        label = "bgIndicator"
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) AppAccent else AppTextMuted,
        label = "contentColor"
    )
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1.12f else 1.0f,
        label = "iconScale"
    )

    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(bgIndicator)
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        BadgedBox(
            badge = {
                if (badgeCount > 0) {
                    Badge(containerColor = de.devteck.aeroxchat.ui.theme.AppAccentFill, contentColor = de.devteck.aeroxchat.ui.theme.AppOnAccent) {
                        Text(if (badgeCount > 99) "99+" else badgeCount.toString())
                    }
                }
            }
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier
                    .size(22.dp)
                    .scale(iconScale)
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            color = contentColor,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}
