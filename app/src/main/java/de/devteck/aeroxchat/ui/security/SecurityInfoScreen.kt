package de.devteck.aeroxchat.ui.security

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhonelinkLock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.devteck.aeroxchat.ui.theme.AppBorder
import de.devteck.aeroxchat.ui.theme.AppAccentContainer
import de.devteck.aeroxchat.ui.theme.AppAccent
import de.devteck.aeroxchat.ui.theme.AppSuccess
import de.devteck.aeroxchat.ui.theme.AppSuccessContainer
import de.devteck.aeroxchat.ui.theme.AppSurface
import de.devteck.aeroxchat.ui.theme.AppSurfaceVariant
import de.devteck.aeroxchat.ui.theme.AppTextMuted

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecurityInfoScreen(
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Sicherheit & Architektur",
                        fontWeight = FontWeight.Bold,
                        fontSize = 19.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Zurück",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header Banner Card
            Surface(
                color = AppSuccessContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, AppSuccess.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = AppSurfaceVariant,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.size(52.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = "Shield",
                                tint = AppSuccess,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "AeroxChat Security",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Ehrlicher Überblick: was heute geschützt ist und was noch fehlt.",
                            fontSize = 12.5.sp,
                            color = AppTextMuted,
                            lineHeight = 16.sp
                        )
                    }
                }
            }

            SectionHeader(title = "Heute aktiv")

            SecurityFeatureCard(
                icon = Icons.Default.Security,
                title = "Screenshot- und App-Wechsler-Schutz",
                subtitle = "Android FLAG_SECURE",
                description = "Standardmäßig sind Screenshots und Bildschirmaufnahmen blockiert, und AeroxChat erscheint nicht in der Übersicht der zuletzt genutzten Apps. Im Profil lässt sich das ausschalten."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Lock,
                title = "App-Sperre mit PIN",
                subtitle = "Gehasht, Wartezeiten, Auto-Löschen",
                description = "Die PIN wird nur als Hash mit Salt gespeichert, gebunden an einen Schlüssel im Android-Keystore. Eine Kopie der Datei reicht deshalb nicht, um sie zu erraten. Die App sperrt sich nach einstellbarer Zeit im Hintergrund erneut. Ab dem dritten Fehlversuch gibt es Wartezeiten, beim siebten Fehlversuch werden alle Chats, Kontakte, Medien, Schlüssel und deine Aerox-ID unwiderruflich gelöscht."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Key,
                title = "Identität im Android-Keystore",
                subtitle = "secp256r1, ohne Telefonnummer oder E-Mail",
                description = "Dein Schlüssel wird vom Android-Keystore verwaltet und kann nicht ausgelesen werden (je nach Gerät hardwaregestützt). Deine Aerox ID wird daraus abgeleitet."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Storage,
                title = "Keine Backups",
                subtitle = "Cloud-Backup und Geräteübertragung ausgeschlossen",
                description = "Chats und Einstellungen werden weder in die Cloud gesichert noch auf ein neues Gerät übertragen. Ein Gerätewechsel bedeutet eine neue Identität."
            )

            SecurityFeatureCard(
                icon = Icons.Default.PhonelinkLock,
                title = "Diskrete Benachrichtigungen",
                subtitle = "Kein Name auf dem Sperrbildschirm",
                description = "Bei gesperrtem Bildschirm zeigt AeroxChat nur \"Neue Nachricht\" an, ohne den Namen des Absenders. Ausnahme sind Anrufe: Damit du siehst, wer anruft, steht der Name auf dem Anruf-Bildschirm. Mit \"Absender verbergen\" (Einstellungen) steht auch dort keiner."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Call,
                title = "Anrufe",
                subtitle = "Verschlüsselt von Handy zu Handy",
                description = "Das Gespräch ist Ende-zu-Ende verschlüsselt, mit neuen Schlüsseln für jeden Anruf, und läuft ab Werk durch das Tor-Netz direkt zum anderen Handy. Über unseren Server geht dabei nur das verschlüsselte Klingeln, und ihr seht gegenseitig keine IP-Adressen. Es werden immer gleich viele, gleich große Pakete verschickt, egal ob jemand spricht. Nichts wird aufgenommen. Was bleibt: Dein Internetanbieter sieht, dass du Tor benutzt, und kann am gleichmäßigen Datenstrom vermuten, dass du telefonierst. Ein Gespräch braucht etwa 2 MB je Minute, und wegen der Umwege kommt der Ton etwas verzögert an."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Dns,
                title = "Anrufe über den Server",
                subtitle = "Ab Werk aus, nur wenn ihr es beide wollt",
                description = "Schaltet ihr es beide ein (Einstellungen, Tor & Bridges), reicht unser Server die verschlüsselten Pakete zwischen euren Handys weiter, statt dass sie durch Tor gehen. Mithören kann er nicht, die Schlüssel haben nur eure Handys. Er sieht aber eure beiden IP-Adressen, wann ihr telefoniert und wie lange, und kann daran erkennen, wer mit wem spricht. Gespeichert wird davon nichts. Hast nur du es eingeschaltet, läuft das Gespräch über Tor, der Server sieht aber deine IP-Adresse, wenn du anrufst. Schaltest du Tor aus, ist dieser Weg mit eingeschaltet. Von selbst wechselt die App nie dorthin. Auf dem Anruf-Bildschirm steht immer, welchen Weg ein Gespräch nimmt."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Speed,
                title = "Empfang ohne Google",
                subtitle = "Kein Push-Dienst eines Drittanbieters",
                description = "AeroxChat hält die Verbindung zum Server selbst offen. Deshalb erfährt kein Push-Dienst, wann du Nachrichten bekommst. Nach dem Einschalten des Handys und nach einem Update startet der Empfang von selbst, und im Ruhezustand prüft die App die Verbindung etwa alle zehn Minuten. Pünktlich klappt das nur, wenn Android bei AeroxChat keinen Akku spart (Einstellungen, Empfang). Beendest du die App in den Android-Einstellungen mit „Stopp erzwingen“, kommt nichts mehr an, bis du sie öffnest."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Dns,
                title = "Nur verschlüsselte Verbindung (HTTPS)",
                subtitle = "Unverschlüsselter Datenverkehr ist verboten",
                description = "Direkte Verbindungen zum Server laufen über HTTPS und WSS, Verbindungen über Tor sind bis zum Server durch Tor verschlüsselt. Für HTTPS und WSS ist in der App festgelegt, über welche Zertifikatswurzeln (Let's Encrypt) der Server erreicht werden darf (Pinning)."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Shield,
                title = "Ende-zu-Ende-Verschlüsselung",
                subtitle = "Signal-Protokoll, neuer Schlüssel je Nachricht",
                description = "Jede Nachricht wird auf deinem Gerät mit einem eigenen Schlüssel verschlüsselt, der danach gelöscht wird. Dafür nutzt AeroxChat die Bibliothek libsignal (AGPL-3.0). Der Schlüsselaustausch ist zusätzlich gegen künftige Quantencomputer geschützt (ML-KEM). Der Server sieht nur verschlüsselte Daten. Größen sieht er nur noch in groben Stufen, ob es Text, ein Bild oder eine Sprachnachricht ist, steht nicht mehr lesbar dabei. Das neue Verfahren beginnt von selbst, sobald ihr beide mindestens Version 2.0.0 habt und euch geschrieben habt. Die Unterschrift mit deiner Aerox-Identität schützt den Schlüsselaustausch."
            )

            SecurityFeatureCard(
                icon = Icons.Default.VisibilityOff,
                title = "Verborgener Absender",
                subtitle = "Nachrichten ohne lesbare Absenderangabe",
                description = "Sobald ihr beide mindestens Version 2.1.0 habt, steht dein Absender nur noch verschlüsselt in jeder Nachricht. Statt dich anzumelden, zeigt deine App dem Server einen Zustellausweis deines Kontakts. Den haben alle seine Kontakte, der Server kann daran also nicht ablesen, wer schreibt. Entfernst du jemanden, bekommen alle anderen einen neuen Ausweis und der alte wird gesperrt. Das beginnt von selbst. Bei Kontakten ab Version 2.2.0, die du über ihren QR-Code hinzufügst, gilt es schon für die Anfrage, die Annahme und die Ablehnung."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Shield,
                title = "Senden über Tor",
                subtitle = "Der Server sieht dabei deine IP-Adresse nicht",
                description = "Nachrichten mit verborgenem Absender gehen über das Tor-Netz zum Server, jede auf einem eigenen Weg über mehrere unabhängige Stationen. So kann der Server sie nicht über die IP-Adresse deiner angemeldeten Verbindung zuordnen. Ist Tor nicht erreichbar, wartet die Nachricht. Ohne Tor sendet die App nur, wenn du zustimmst oder Tor in den Einstellungen ausschaltest. Tor läuft getrennt von der App und ihren Schlüsseln."
            )

            SecurityFeatureCard(
                icon = Icons.Default.VpnKey,
                title = "Tor-Sperren umgehen",
                subtitle = "Bridges, wenn ein Netz Tor blockiert",
                description = "Kommt Tor nicht durch, versucht die App es von selbst über Bridges: Zugänge zum Tor-Netz, die schwerer zu erkennen und zu sperren sind (obfs4 und Snowflake, das wie ein Videoanruf aussieht). In den Einstellungen kannst du sie immer benutzen oder eine eigene eintragen. Eine Bridge sieht deine IP-Adresse, wie sonst der erste Tor-Knoten, aber nicht, mit wem du schreibst oder sprichst. Bei Snowflake sehen sie auch Vermittlungsdienste und der Helfer, über den du verbunden bist. Eine Garantie gibt es nicht: Ein Netz kann auch Bridges sperren oder das Internet ganz abschalten. Bei „Automatisch“ versucht es die App zuerst direkt, dein Anbieter kann Tor dann erkennen. Klingeln und Empfang laufen nur mit „Über Tor empfangen“ über diesen Weg."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Shield,
                title = "Empfangen über Tor",
                subtitle = "Ab Werk aus, einschaltbar in den Einstellungen",
                description = "Schaltest du es ein (Einstellungen, Tor & Bridges), laufen auch Anmelden und Empfangen über das Tor-Netz. Dann sieht der Server deine IP-Adresse nur noch, wenn du einer Nachricht das Senden ohne Tor erlaubst. Deine Aerox-ID und wann du verbunden bist, sieht er weiterhin. Verborgene Nachrichten nehmen einen anderen Weg durch Tor als deine angemeldete Verbindung. Ist Tor nicht erreichbar, kommt nichts an, bis es wieder geht. Von selbst verbindet sich die App nie direkt."
            )

            SecurityFeatureCard(
                icon = Icons.Default.VpnKey,
                title = "Kontakte prüfen",
                subtitle = "Voller Schlüssel im QR-Code",
                description = "Dein QR-Code enthält deinen vollständigen Schlüssel, aber nicht deinen Namen. Den bekommt dein Kontakt verschlüsselt, sobald ihr verbunden seid. Wer den Code direkt von deinem Handy scannt, hat dich geprüft, und seine App akzeptiert nur noch diesen Schlüssel. Eine geteilte Einladung enthält dasselbe als Text, könnte unterwegs aber ausgetauscht werden: Der Kontakt gilt deshalb erst nach einem Vergleich als geprüft. Tippst du die lange Aerox-ID ein (acht Vierergruppen, ab Version 2.5.0), nimmt die App nur einen Schlüssel an, der genau dazu passt. Das schützt nur, wenn du die ID auf einem sicheren Weg bekommen hast, deshalb gilt auch dieser Kontakt zuerst als nicht geprüft. Kurze IDs mit drei Vierergruppen lassen sich mit sehr viel Rechenleistung nachahmen, deshalb nimmt die App sie nicht mehr an."
            )

            SecurityFeatureCard(
                icon = Icons.Default.VpnKey,
                title = "Schutz beim Tippen",
                subtitle = "Inkognito-Tastatur, keine fremden Overlays",
                description = "AeroxChat bittet die Tastatur, aus deinen Eingaben nichts zu lernen; ob sie sich daran hält, liegt bei der Tastatur-App. Fremde Fenster über der App werden ab Android 12 ausgeblendet."
            )

            SectionHeader(title = "Grenzen des Schutzes")

            SecurityFeatureCard(
                icon = Icons.Default.VpnKey,
                title = "Ältere Versionen bei Kontakten",
                subtitle = "Dort noch Schlüssel für 7 Tage",
                description = "Hat dein Kontakt noch eine ältere Version als 2.0.0, wechseln die Schlüssel nur alle 7 Tage und werden nach gut drei Wochen gelöscht. Wird ein solcher Schlüssel gestohlen, sind mitgeschnittene Nachrichten der letzten rund drei Wochen lesbar. Chats, die noch auf dem Handy liegen, sind davon unabhängig."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Memory,
                title = "Lokale Daten: Schutz hängt am Gerät",
                subtitle = "Verschlüsselt mit Android-Keystore",
                description = "Chats und Medien liegen verschlüsselt im App-Speicher. Ohne den starken Schutz (Einstellungen, App-Sperre) darf die App ihre Daten jederzeit entschlüsseln. Mit ihm sind Chats und Medien nur nach Entsperren mit der Handy-Sperre lesbar, Kontaktnamen und ungesendete Nachrichten nicht eingeschlossen. Gegen Schadsoftware auf einem entsperrten Handy hilft beides nicht."
            )

            SecurityFeatureCard(
                icon = Icons.Default.PhonelinkLock,
                title = "Root-Erkennung ist nur eine einfache Prüfung",
                subtitle = "Kein vollständiger Schutz",
                description = "AeroxChat sucht nach bekannten Root-Dateien und erkennt angehängte Debugger. Das ist leicht zu umgehen und ersetzt keinen Schutz des Geräts."
            )

            SecurityFeatureCard(
                icon = Icons.Default.Speed,
                title = "Angaben zum Server",
                subtitle = "Vom Betreiber, in der App nicht prüfbar",
                description = "Der Betreiber gibt an, dass der Server keine Nachrichten dauerhaft speichert und keine IP-Adressen protokolliert. Die App kann das nicht überprüfen. Dem Server sind Empfänger, Zeitpunkt und ungefähre Größe jeder Nachricht bekannt, bei Kontakten mit älteren Versionen auch der Absender. Fügst du jemanden über eine eingetippte ID oder einen alten QR-Code hinzu, sieht er auch das, die App fragt dich vorher. Bei Anfragen über einen aktuellen QR-Code oder eine geteilte Einladung sieht er nur, dass jemand angefragt wird, nicht von wem. War ein Kontakt lange nicht erreichbar, fragt die App selten offen nach neuen Schlüsseln. Beim Empfangen und Anmelden sieht er technisch deine IP-Adresse, außer du schaltest den Empfang über Tor ein. Beim verborgenen Senden über Tor sieht er sie nicht. Aus Zeitpunkten könnte ein manipulierter Server trotzdem manchmal erraten, wer geschrieben hat, besonders solange nur wenige Leute AeroxChat nutzen. Dein Internetanbieter kann erkennen, dass dein Handy Tor nutzt. Bridges erschweren das."
            )


            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "AeroxChat v${de.devteck.aeroxchat.BuildConfig.VERSION_NAME} • devteck.de",
                fontSize = 12.sp,
                color = AppTextMuted,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
fun SectionHeader(title: String) {
    Text(
        text = title.uppercase(),
        fontSize = 12.sp,
        fontFamily = de.devteck.aeroxchat.ui.theme.Mono,
        letterSpacing = 1.sp,
        color = AppAccent,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
    )
}

@Composable
fun SecurityFeatureCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    description: String
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = AppSurface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, AppBorder, RoundedCornerShape(18.dp))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = AppAccent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = subtitle,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = AppAccent
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = description,
                fontSize = 12.5.sp,
                color = AppTextMuted,
                lineHeight = 17.5.sp
            )
        }
    }
}
