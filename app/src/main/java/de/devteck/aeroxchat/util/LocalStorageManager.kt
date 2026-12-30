package de.devteck.aeroxchat.util

import android.content.Context
import androidx.core.content.edit
import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.model.Contact
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object LocalStorageManager {

    private const val SECURITY_FILE_NAME = "trivor_security.json"

    /**
     * Schreibt eine Datei atomar: erst in eine Temp-Datei, dann umbenennen.
     * So bleibt bei einem Absturz die alte, vollständige Datei erhalten.
     */
    fun writeFileAtomically(file: File, content: String) {
        de.devteck.aeroxchat.crypto.SecureFileStore.writeAtomically(file, content.toByteArray(Charsets.UTF_8), durable = true)
    }

    /** Speichert die PIN nur noch als Hash mit Salt. `null` oder leer deaktiviert die Sperre. */
    @Synchronized
    fun saveAppPin(context: Context, pin: String?, keepEmergency: Boolean = false) {
        val file = File(context.filesDir, SECURITY_FILE_NAME)
        try {
            val obj = JSONObject()
            if (keepEmergency && !pin.isNullOrBlank()) copyEmergencyFields(readSecurityFile(file), obj)
            if (!pin.isNullOrBlank()) {
                val h = de.devteck.aeroxchat.security.PinHasher.hash(pin)
                obj.put("v", 2)
                obj.put("salt", h.saltB64)
                obj.put("hash", h.hashB64)
                obj.put("iter", h.iterations)
                obj.put("len", pin.length)
            }
            writeFileAtomically(file, obj.toString())
        } catch (e: Exception) {
            android.util.Log.w("LocalStorage", "PIN konnte nicht gespeichert werden")
        }
    }

    @Synchronized
    fun hasAppPin(context: Context): Boolean = getAppPinLength(context) > 0

    private val EMERGENCY_KEYS = listOf("emSalt", "emHash", "emIter", "emLen")

    private fun readSecurityFile(file: File): JSONObject = try {
        if (file.exists()) JSONObject(file.readText()) else JSONObject()
    } catch (_: Exception) {
        JSONObject()
    }

    private fun copyEmergencyFields(from: JSONObject, to: JSONObject) {
        EMERGENCY_KEYS.forEach { k -> if (from.has(k)) to.put(k, from.get(k)) }
    }

    /** Ob eine Notfall-PIN gesetzt ist. */
    @Synchronized
    fun hasEmergencyPin(context: Context): Boolean =
        readSecurityFile(File(context.filesDir, SECURITY_FILE_NAME)).optString("emHash", "").isNotBlank()

    /** Speichert die Notfall-PIN als Hash. Ändert die normale PIN, geht die Notfall-PIN verloren. */
    @Synchronized
    fun setEmergencyPin(context: Context, pin: String?) {
        val file = File(context.filesDir, SECURITY_FILE_NAME)
        val obj = readSecurityFile(file)
        if (obj.optString("hash", "").isBlank()) return // ohne normale PIN keine Notfall-PIN
        EMERGENCY_KEYS.forEach { obj.remove(it) }
        if (!pin.isNullOrBlank()) {
            val h = de.devteck.aeroxchat.security.PinHasher.hash(pin)
            obj.put("emSalt", h.saltB64)
            obj.put("emHash", h.hashB64)
            obj.put("emIter", h.iterations)
            obj.put("emLen", pin.length)
        }
        writeFileAtomically(file, obj.toString())
    }

    /** Prüft, ob die eingegebene PIN die Notfall-PIN ist. */
    @Synchronized
    fun isEmergencyPin(context: Context, entered: String): Boolean {
        val obj = readSecurityFile(File(context.filesDir, SECURITY_FILE_NAME))
        val hash = obj.optString("emHash", "")
        if (hash.isBlank()) return false
        return de.devteck.aeroxchat.security.PinHasher.verify(
            entered,
            de.devteck.aeroxchat.security.PinHasher.Hashed(
                obj.optString("emSalt", ""), hash,
                obj.optInt("emIter", de.devteck.aeroxchat.security.PinHasher.DEFAULT_ITERATIONS)
            )
        )
    }

    /** Länge der gespeicherten PIN (für die Punkte-Anzeige), 0 wenn keine PIN gesetzt ist. */
    @Synchronized
    fun getAppPinLength(context: Context): Int {
        val file = File(context.filesDir, SECURITY_FILE_NAME)
        if (!file.exists()) return 0
        return try {
            val obj = JSONObject(file.readText())
            when {
                obj.optString("hash", "").isNotBlank() -> obj.optInt("len", 4)
                obj.optString("pin", "").isNotBlank() -> obj.optString("pin").length
                else -> 0
            }
        } catch (_: Exception) {
            0
        }
    }

    /**
     * Prüft die PIN. Alte Installationen mit Klartext-PIN werden beim ersten
     * erfolgreichen Entsperren automatisch auf den Hash umgestellt.
     */
    @Synchronized
    fun verifyAppPin(context: Context, entered: String): Boolean {
        val file = File(context.filesDir, SECURITY_FILE_NAME)
        if (!file.exists()) return false
        return try {
            val obj = JSONObject(file.readText())
            val hash = obj.optString("hash", "")
            if (hash.isNotBlank()) {
                de.devteck.aeroxchat.security.PinHasher.verify(
                    entered,
                    de.devteck.aeroxchat.security.PinHasher.Hashed(
                        obj.optString("salt", ""),
                        hash,
                        obj.optInt("iter", de.devteck.aeroxchat.security.PinHasher.DEFAULT_ITERATIONS)
                    )
                )
            } else {
                val legacy = obj.optString("pin", "")
                val ok = legacy.isNotBlank() && java.security.MessageDigest.isEqual(
                    legacy.toByteArray(), entered.toByteArray()
                )
                if (ok) saveAppPin(context, entered, keepEmergency = true)
                ok
            }
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun setSessionStartTime(context: Context, time: Long) {
        val prefs = context.getSharedPreferences("trivor_sec_prefs", Context.MODE_PRIVATE)
        prefs.edit { putLong("session_start_time", time) }
    }

    @Synchronized
    fun getSessionStartTime(context: Context): Long {
        val prefs = context.getSharedPreferences("trivor_sec_prefs", Context.MODE_PRIVATE)
        return prefs.getLong("session_start_time", 0L)
    }

    @Volatile
    var activeChatId: String? = null

    private val changeCounter = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /** Zählt jede Änderung an Kontakten oder Chats. Oberflächen reagieren darauf, statt dauernd nachzulesen. */
    val changes: kotlinx.coroutines.flow.StateFlow<Long> = changeCounter

    fun notifyChanged() {
        changeCounter.value = changeCounter.value + 1
    }

    private const val CONTACTS_FILE_NAME = "trivor_contacts.json"

    fun formatTimestamp(timestamp: Long): String {
        if (timestamp <= 0) return ""
        val msgDate = java.util.Date(timestamp)
        val now = java.util.Date()
        val fmtTime = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        val fmtDate = java.text.SimpleDateFormat("dd.MM.yy HH:mm", java.util.Locale.getDefault())

        val msgCal = java.util.Calendar.getInstance().apply { time = msgDate }
        val nowCal = java.util.Calendar.getInstance().apply { time = now }

        return if (msgCal.get(java.util.Calendar.YEAR) == nowCal.get(java.util.Calendar.YEAR) &&
            msgCal.get(java.util.Calendar.DAY_OF_YEAR) == nowCal.get(java.util.Calendar.DAY_OF_YEAR)) {
            fmtTime.format(msgDate)
        } else if (msgCal.get(java.util.Calendar.YEAR) == nowCal.get(java.util.Calendar.YEAR) &&
            msgCal.get(java.util.Calendar.DAY_OF_YEAR) == nowCal.get(java.util.Calendar.DAY_OF_YEAR) - 1) {
            "Gestern ${fmtTime.format(msgDate)}"
        } else {
            fmtDate.format(msgDate)
        }
    }

    // --- CONTACTS PERSISTENCE ---

    @Synchronized
    fun getContacts(context: Context): List<Contact> {
        val file = File(context.filesDir, CONTACTS_FILE_NAME)
        if (!file.exists()) {
            val defaultContacts = emptyList<Contact>()
            saveContacts(context, defaultContacts)
            return defaultContacts
        }

        return try {
            val jsonString = de.devteck.aeroxchat.crypto.SecureFileStore.readText(file)
            val jsonArray = JSONArray(jsonString)
            val contactsList = mutableListOf<Contact>()

            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val trivorId = obj.optString("trivorId", "TVR-0000-0000-0000")
                var lastMsg = cleanIcons(de.devteck.aeroxchat.crypto.Vault.openText(obj.optString("lastMessage", "")))
                var lastMsgTime = obj.optString("lastMessageTime", "")

                if (!obj.optBoolean("isPending", false)) {
                    val formatted = getFormattedLastMessage(context, trivorId)
                    if (formatted.isNotBlank()) {
                        lastMsg = formatted
                        val chatMsgs = getChatMessages(context, trivorId)
                        val latest = chatMsgs.lastOrNull()
                        if (latest != null) {
                            lastMsgTime = formatTimestamp(latest.timestamp)
                        }
                    }
                }

                if (lastMsg.startsWith("[TRIVOR_")) {
                    lastMsg = "Chat gestartet"
                }

                val contact = Contact(
                    id = obj.optString("id", System.currentTimeMillis().toString()),
                    name = obj.optString("name", "Kontakt"),
                    trivorId = trivorId,
                    publicKeyBase64 = obj.optString("publicKeyBase64", ""),
                    isVerified = obj.optBoolean("isVerified", true),
                    lastMessage = lastMsg,
                    lastMessageTime = lastMsgTime,
                    isPending = obj.optBoolean("isPending", false),
                    avatarPath = obj.optString("avatarPath", "").ifBlank { null },
                    unreadCount = obj.optInt("unreadCount", 0),
                    isPinned = obj.optBoolean("isPinned", false),
                    pinnedTimestamp = obj.optLong("pinnedTimestamp", 0L),
                    note = obj.optString("note", ""),
                    disappearAfterMs = obj.optLong("disappearAfterMs", 0L),
                    encPublicKeyBase64 = obj.optString("encPublicKeyBase64", ""),
                    preKeyBase64 = obj.optString("preKeyBase64", ""),
                    preKeyId = obj.optLong("preKeyId", 0L),
                    removedByPeer = obj.optBoolean("removedByPeer", false),
                    verifiedSafetyNumber = obj.optString("verifiedSafetyNumber", ""),
                    profileOwed = obj.optBoolean("profileOwed", false),
                    sendsReceipts = obj.optBoolean("sendsReceipts", false),
                    readsV4 = obj.optBoolean("readsV4", false),
                    // Eigener Name, damit nach dem Update auf AX5 sofort eine neue Mitteilung fällig ist.
                    capsSentAt = obj.optLong("caps5SentAt", 0L),
                    readsV5 = obj.optBoolean("readsV5", false),
                    ratchet = obj.optBoolean("ratchet", false),
                    sealedSender = obj.optBoolean("sealedSender", false),
                    passId = obj.optLong("passId", 0L),
                    passSig = obj.optString("passSig", ""),
                    passKeyBase64 = obj.optString("passKeyBase64", ""),
                    passSecretBase64 = obj.optString("passSecretBase64", ""),
                    passSentId = obj.optLong("passSentId", 0L),
                    passSentAt = obj.optLong("passSentAt", 0L),
                    passAckedId = obj.optLong("passAckedId", 0L),
                    intro = de.devteck.aeroxchat.model.Intro.fromJson(obj.optString("intro", "")),
                    restartAsked = obj.optBoolean("restartAsked", false),
                    fullId = obj.optString("fullId", ""),
                    call = de.devteck.aeroxchat.call.CallKey.fromJson(obj.optJSONObject("call"))
                )
                if (contact.id != "1" && contact.id != "2") {
                    contactsList.add(contact)
                }
            }
            contactsList.sortedWith(
                compareByDescending<Contact> { it.isPinned }
                    .thenByDescending { it.pinnedTimestamp }
                    .thenByDescending { contact ->
                        getChatMessages(context, contact.trivorId).maxOfOrNull { it.timestamp } ?: 0L
                    }
            )
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun saveContacts(context: Context, contacts: List<Contact>) {
        try {
            val jsonArray = JSONArray()
            contacts.forEach { contact ->
                val obj = JSONObject().apply {
                    put("id", contact.id)
                    put("name", contact.name)
                    put("trivorId", contact.trivorId)
                    put("publicKeyBase64", contact.publicKeyBase64)
                    put("isVerified", contact.isVerified)
                    put("lastMessage", de.devteck.aeroxchat.crypto.Vault.sealText(context.filesDir, contact.lastMessage))
                    put("lastMessageTime", contact.lastMessageTime)
                    put("isPending", contact.isPending)
                    put("avatarPath", contact.avatarPath ?: "")
                    put("unreadCount", contact.unreadCount)
                    put("isPinned", contact.isPinned)
                    put("pinnedTimestamp", contact.pinnedTimestamp)
                    put("note", contact.note)
                    put("disappearAfterMs", contact.disappearAfterMs)
                    put("encPublicKeyBase64", contact.encPublicKeyBase64)
                    put("preKeyBase64", contact.preKeyBase64)
                    put("preKeyId", contact.preKeyId)
                    put("removedByPeer", contact.removedByPeer)
                    put("verifiedSafetyNumber", contact.verifiedSafetyNumber)
                    put("profileOwed", contact.profileOwed)
                    put("sendsReceipts", contact.sendsReceipts)
                    put("readsV4", contact.readsV4)
                    put("caps5SentAt", contact.capsSentAt)
                    put("readsV5", contact.readsV5)
                    put("ratchet", contact.ratchet)
                    put("sealedSender", contact.sealedSender)
                    put("passId", contact.passId)
                    put("passSig", contact.passSig)
                    put("passKeyBase64", contact.passKeyBase64)
                    put("passSecretBase64", contact.passSecretBase64)
                    put("passSentId", contact.passSentId)
                    put("passSentAt", contact.passSentAt)
                    put("passAckedId", contact.passAckedId)
                    contact.intro?.let { put("intro", it.toJson()) }
                    put("restartAsked", contact.restartAsked)
                    if (contact.fullId.isNotBlank()) put("fullId", contact.fullId)
                    contact.call?.let { put("call", it.toJson()) }
                }
                jsonArray.put(obj)
            }
            val file = File(context.filesDir, CONTACTS_FILE_NAME)
            de.devteck.aeroxchat.crypto.SecureFileStore.writeText(file, jsonArray.toString())
        } catch (e: Exception) {
            android.util.Log.e("LocalStorage", "Speichern fehlgeschlagen: ${e.javaClass.simpleName}")
        }
        notifyChanged()
    }

    @Synchronized
    fun addContact(context: Context, contact: Contact) {
        val currentContacts = getContacts(context).toMutableList()
        val existingIndex = currentContacts.indexOfFirst { it.trivorId == contact.trivorId }
        if (existingIndex == -1) {
            currentContacts.add(0, contact)
            saveContacts(context, currentContacts)
        } else {
            currentContacts[existingIndex] = contact
            saveContacts(context, currentContacts)
        }
    }

    @Synchronized
    fun togglePinContact(context: Context, trivorId: String): Boolean {
        val currentContacts = getContacts(context).toMutableList()
        val contact = currentContacts.find { it.trivorId == trivorId } ?: return false

        if (contact.isPinned) {
            val updated = currentContacts.map { c ->
                if (c.trivorId == trivorId) c.copy(isPinned = false, pinnedTimestamp = 0L) else c
            }
            saveContacts(context, updated)
            return true
        } else {
            val pinnedCount = currentContacts.count { it.isPinned }
            if (pinnedCount >= 3) {
                return false
            }
            val updated = currentContacts.map { c ->
                if (c.trivorId == trivorId) c.copy(isPinned = true, pinnedTimestamp = System.currentTimeMillis()) else c
            }
            saveContacts(context, updated)
            return true
        }
    }

    @Synchronized
    fun clearChatHistory(context: Context, trivorId: String) {
        invalidateCache(trivorId)
        try {
            val file = File(context.filesDir, getChatFileName(trivorId))
            if (file.exists()) {
                file.delete()
            }
        } catch (_: Exception) {}

        val initial = ChatMessage(
            id = "init_notice_$trivorId",
            senderId = trivorId,
            recipientId = "",
            text = "Chat gestartet",
            timestamp = 1L,
            isFromMe = false
        )
        saveChatMessage(context, trivorId, initial)

        val currentContacts = getContacts(context).toMutableList()
        val updated = currentContacts.map { c ->
            if (c.trivorId == trivorId) c.copy(lastMessage = "Chat gestartet", lastMessageTime = formatTimestamp(initial.timestamp), unreadCount = 0) else c
        }
        saveContacts(context, updated)
    }

    /**
     * True if [text] is a control message ("[TRIVOR_REQUEST:...]", "[TRIVOR_CONFIRM:...]" etc.),
     * either as plain text or as Base64 of such text. Control messages with an avatar are long
     * Base64 strings and must never be mistaken for media (voice message, image, ...).
     */
    fun isControlMessage(text: String): Boolean {
        val clean = text.trim()
        if (clean.startsWith("[TRIVOR_")) return true
        if (clean.length < 12) return false
        return try {
            val head = String(android.util.Base64.decode(clean.take(32), android.util.Base64.DEFAULT), Charsets.UTF_8)
            head.startsWith("[TRIVOR_")
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Deletes the complete local chat with a contact: all messages plus the stored media files
     * (images/videos). The contact itself stays in the contact list.
     */
    @Synchronized
    fun clearChatCompletely(context: Context, trivorId: String) {
        wipeChatMedia(context, trivorId)
        clearChatHistory(context, trivorId)
    }

    /** Überschreibt und löscht die Foto- und Videodateien eines Chats. */
    private fun wipeChatMedia(context: Context, trivorId: String) {
        val filesDir = context.filesDir
        getChatMessages(context, trivorId)
            .filter { it.msgType == "image" || it.msgType == "video" }
            .forEach { msg ->
                try {
                    val f = File(msg.text)
                    if (f.exists() && f.parentFile?.canonicalPath == filesDir.canonicalPath) {
                        wipeFileSecurely(f)
                    }
                } catch (_: Exception) {}
            }
    }

    /**
     * Art einer empfangenen Nachricht. Text kommt immer als Base64 an und sieht ab etwa 300 Zeichen aus wie eine
     * Aufnahme. Deshalb gilt hier die Angabe des Absenders (sie ist mitverschlüsselt), geraten wird nicht.
     */
    fun receivedType(wireType: String, payload: String): String =
        if (wireType == "text") "text" else detectMessageType(wireType, payload)

    /** Lange, lückenlose Base64-Daten. Ein langer Link oder eine Liste ohne Leerzeichen ist Text. */
    fun looksLikeBase64Data(text: String, minLength: Int): Boolean {
        if (text.length <= minLength) return false
        return text.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' || it == '=' || it == '\n' || it == '\r' }
    }

    fun detectMessageType(msgType: String, text: String): String {
        val clean = text.trim()
        if (isControlMessage(clean)) return "text"
        if (clean.startsWith("{") && clean.contains("\"filename\"")) {
            return "file"
        }
        // Base64 common image headers:
        // JPEG: /9j/
        // PNG: iVBORw0KGgo
        // WebP: UklGR
        // GIF: R0lGOD
        if (clean.startsWith("/9j/") || clean.startsWith("iVBORw0KGgo") || clean.startsWith("UklGR") || clean.startsWith("R0lGOD")) {
            return "image"
        }

        // Base64 video signatures (MP4/3GP/MOV with ftyp box)
        val prefix = clean.take(120)
        if (prefix.contains("ZnR5cA") || prefix.contains("AAAAIGZ0eXA") || prefix.contains("AAAAGGZ0eXA") || prefix.contains("AAAACGZ0eXA") || prefix.contains("AAAAHGZ0eXA") || prefix.contains("ftypisom") || prefix.contains("ftypmp4")) {
            return "video"
        }

        if (msgType == "image" || msgType == "video" || msgType == "file") return msgType

        if (msgType == "audio" || clean.startsWith("IyFBTVI") || (clean.startsWith("AAAA") && prefix.contains("ftyp3g"))) {
            return "audio"
        }

        if (looksLikeBase64Data(clean, 400)) {
            try {
                val head = android.util.Base64.decode(clean.take(64), android.util.Base64.NO_WRAP)
                if (head.size >= 8) {
                    if (head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()) return "image"
                    if (head[0] == 0x89.toByte() && head[1] == 0x50.toByte() && head[2] == 0x4E.toByte() && head[3] == 0x47.toByte()) return "image"
                    if (head[0] == 0x47.toByte() && head[1] == 0x49.toByte() && head[2] == 0x46.toByte()) return "image"
                    if (head[0] == 'R'.code.toByte() && head[1] == 'I'.code.toByte() && head[2] == 'F'.code.toByte() && head[3] == 'F'.code.toByte()) return "image"
                    if (head.size >= 8 && head[4] == 'f'.code.toByte() && head[5] == 't'.code.toByte() && head[6] == 'y'.code.toByte() && head[7] == 'p'.code.toByte()) return "video"
                }
            } catch (_: Exception) {}
            return "audio"
        }
        return msgType
    }

    /** Entfernt Emoji-Symbole aus älteren, bereits gespeicherten Vorschautexten. */
    fun cleanIcons(text: String): String =
        text.replace(Regex("(?:\uD83D\uDCF7|\uD83C\uDFA5|\uD83C\uDFA4|\uD83D\uDCC4|\uD83D\uDEAB|\uD83D\uDD12|\uD83D\uDCCE) ?"), "")

    @Synchronized
    fun getFormattedLastMessage(context: Context, contactTrivorId: String): String {
        val messages = getChatMessages(context, contactTrivorId)
        val latest = messages.sortedBy { it.timestamp }.lastOrNull()
        val detectedType = if (latest != null) detectMessageType(latest.msgType, latest.text) else "text"
        return when {
            latest == null -> "Chat gestartet"
            latest.isDeleted || latest.text.contains("Diese Nachricht wurde gelöscht") -> "Diese Nachricht wurde gelöscht"
            detectedType == "audio" -> "Sprachnachricht"
            detectedType == "image" -> "Bild"
            detectedType == "video" -> "Video"
            detectedType == "file" -> "Datei"
            latest.text.startsWith("[TRIVOR_") -> "Chat gestartet"
            else -> latest.text
        }
    }

    fun clearChatHistoryBeforeTimestamp(context: Context, trivorId: String, cutoffTimestamp: Long) {
        val messages = getChatMessages(context, trivorId).toMutableList()
        val filtered = messages.filter { it.timestamp > cutoffTimestamp || it.text == "Chat gestartet" }
        saveChatMessages(context, trivorId, filtered)

        val latest = filtered.maxByOrNull { it.timestamp }
        val currentContacts = getContacts(context).toMutableList()
        val updated = currentContacts.map { c ->
            if (c.trivorId == trivorId) {
                c.copy(
                    lastMessage = getFormattedLastMessage(context, trivorId),
                    lastMessageTime = latest?.let { formatTimestamp(it.timestamp) } ?: ""
                )
            } else {
                c
            }
        }
        saveContacts(context, updated)
    }

    @Synchronized
    fun updateContactNote(context: Context, trivorId: String, note: String) {
        val noteBytes = note.toByteArray(Charsets.UTF_8)
        val currentContacts = getContacts(context).toMutableList()
        val updated = currentContacts.map { c ->
            if (c.trivorId == trivorId) c.copy(note = note) else c
        }
        saveContacts(context, updated)
        de.devteck.aeroxchat.crypto.CryptoManager.wipeMemory(noteBytes)
    }

    @Synchronized
    fun updateChatMessageText(context: Context, contactTrivorId: String, messageId: String, newText: String, msgTimestamp: Long = 0L) {
        val messages = getChatMessages(context, contactTrivorId).toMutableList()
        val index = messages.indexOfFirst {
            (msgTimestamp > 0L && kotlin.math.abs(it.timestamp - msgTimestamp) < 2000L) ||
            it.id.trim() == messageId.trim()
        }
        if (index != -1) {
            val old = messages[index]
            messages[index] = old.copy(text = newText, isEdited = true)
            saveChatMessages(context, contactTrivorId, messages)

            val currentContacts = getContacts(context).toMutableList()
            val latest = messages.maxByOrNull { it.timestamp }
            val updatedContacts = currentContacts.map { c ->
                if (c.trivorId == contactTrivorId) {
                    c.copy(
                        lastMessage = getFormattedLastMessage(context, contactTrivorId),
                        lastMessageTime = latest?.let { formatTimestamp(it.timestamp) } ?: c.lastMessageTime
                    )
                } else {
                    c
                }
            }
            saveContacts(context, updatedContacts)
        }
    }

    /** Setzt den Sendestatus einer eigenen Nachricht ("sent", "delivered", "pending" oder "failed"). */
    @Synchronized
    fun updateMessageSendStatus(context: Context, contactTrivorId: String, messageId: String, status: String) {
        val messages = getChatMessages(context, contactTrivorId).toMutableList()
        val index = messages.indexOfFirst { it.id == messageId }
        // „Zugestellt“ ist endgültig: Eine späte Antwort des Servers ändert daran nichts mehr.
        if (index != -1 && messages[index].sendStatus != status && messages[index].sendStatus != de.devteck.aeroxchat.model.SendStatus.DELIVERED) {
            messages[index] = messages[index].copy(sendStatus = status)
            saveChatMessages(context, contactTrivorId, messages)
        }
    }

    /**
     * Öffnet ein Einmal-Medium: liest die Bytes, löscht die Datei sofort und markiert die Nachricht als geöffnet.
     * Danach gibt es auf dem Gerät keine Kopie mehr. Liefert null, wenn es nichts (mehr) zu öffnen gibt.
     */
    @Synchronized
    fun consumeViewOnce(context: Context, contactTrivorId: String, messageId: String): ByteArray? {
        val messages = getChatMessages(context, contactTrivorId).toMutableList()
        val index = messages.indexOfFirst { it.id == messageId }
        if (index == -1) return null
        val msg = messages[index]
        if (!de.devteck.aeroxchat.util.ViewOnce.canOpen(msg.isFromMe, msg.viewOnce, msg.viewed, msg.isDeleted)) return null
        val f = File(msg.text)
        val ours = msg.text.isNotEmpty() && f.isAbsolute && f.parentFile?.canonicalPath == context.filesDir.canonicalPath && isAppOwnedDataFile(f.name)
        val bytes = try {
            if (ours && f.isFile) de.devteck.aeroxchat.crypto.SecureFileStore.readBytes(f) else null
        } catch (_: Exception) { null }
        if (ours) wipeFileSecurely(f)
        messages[index] = msg.copy(text = "", viewed = true)
        saveChatMessages(context, contactTrivorId, messages)
        return bytes
    }

    /** Der Empfänger hat ein Einmal-Medium geöffnet: nur eigene, noch nicht geöffnete Einmal-Nachrichten werden markiert. */
    @Synchronized
    fun markViewOnceOpenedByPeer(context: Context, contactTrivorId: String, messageId: String) {
        val messages = getChatMessages(context, contactTrivorId).toMutableList()
        val index = messages.indexOfFirst { it.id == messageId }
        if (index == -1) return
        val msg = messages[index]
        if (!msg.isFromMe || !msg.viewOnce || msg.viewed) return
        messages[index] = msg.copy(viewed = true)
        saveChatMessages(context, contactTrivorId, messages)
    }

    @Synchronized
    fun markMessageAsDeleted(context: Context, contactTrivorId: String, messageId: String, msgTimestamp: Long = 0L) {
        val messages = getChatMessages(context, contactTrivorId).toMutableList()
        val index = messages.indexOfFirst {
            (msgTimestamp > 0L && kotlin.math.abs(it.timestamp - msgTimestamp) < 2000L) ||
            it.id.trim() == messageId.trim()
        }
        if (index != -1) {
            val old = messages[index]
            val deletedId = old.id
            messages[index] = old.copy(text = "Diese Nachricht wurde gelöscht", isDeleted = true)

            for (i in messages.indices) {
                val m = messages[i]
                val matchesQuoteId = !m.replyToMessageId.isNullOrBlank() && m.replyToMessageId.trim() == deletedId.trim()
                val matchesQuoteText = m.replyToText != null && (m.replyToText == old.text || (old.msgType == "audio" && m.replyToText.contains("Sprachnachricht")))
                if (matchesQuoteId || matchesQuoteText) {
                    messages[i] = m.copy(replyToText = "Diese Nachricht wurde gelöscht")
                }
            }

            saveChatMessages(context, contactTrivorId, messages)

            val currentContacts = getContacts(context).toMutableList()
            val latest = messages.maxByOrNull { it.timestamp }
            val updatedContacts = currentContacts.map { c ->
                if (c.trivorId == contactTrivorId) {
                    c.copy(
                        lastMessage = getFormattedLastMessage(context, contactTrivorId),
                        lastMessageTime = latest?.let { formatTimestamp(it.timestamp) } ?: ""
                    )
                } else {
                    c
                }
            }
            saveContacts(context, updatedContacts)
        }
    }

    @Synchronized
    fun deleteSingleMessage(context: Context, contactTrivorId: String, messageId: String) {
        val messages = getChatMessages(context, contactTrivorId).toMutableList()
        messages.removeAll { it.id == messageId }
        saveChatMessages(context, contactTrivorId, messages)

        val currentContacts = getContacts(context).toMutableList()
        val latest = messages.maxByOrNull { it.timestamp }
        val updatedContacts = currentContacts.map { c ->
            if (c.trivorId == contactTrivorId) {
                c.copy(
                    lastMessage = getFormattedLastMessage(context, contactTrivorId),
                    lastMessageTime = latest?.let { formatTimestamp(it.timestamp) } ?: ""
                )
            } else {
                c
            }
        }
        saveContacts(context, updatedContacts)
    }

    @Synchronized
    fun deleteContact(context: Context, trivorId: String) {
        wipeChatMedia(context, trivorId)
        invalidateCache(trivorId)
        val currentContacts = getContacts(context).toMutableList()
        val filtered = currentContacts.filter { it.trivorId != trivorId }
        saveContacts(context, filtered)
        de.devteck.aeroxchat.crypto.RatchetStore.forget(context, trivorId)
        // Er darf nicht weiter ohne Absenderangabe schreiben können.
        if (currentContacts.any { it.trivorId == trivorId && it.passSentId > 0L }) de.devteck.aeroxchat.crypto.Passes.revoke(context)

        try {
            val file = File(context.filesDir, getChatFileName(trivorId))
            if (file.exists()) {
                file.delete()
            }
        } catch (_: Exception) {}

        try {
            val avatarFile = File(context.filesDir, "avatar_$trivorId.jpg")
            if (avatarFile.exists()) {
                avatarFile.delete()
            }
        } catch (_: Exception) {}
        // Zum Schluss: getContacts() oben hat den Verlauf wieder eingelesen. Bliebe er im Speicher, käme er beim erneuten Hinzufügen zurück.
        invalidateCache(trivorId)
    }

    // --- CHAT HISTORY PERSISTENCE ---

    private val chatMessagesCache = java.util.concurrent.ConcurrentHashMap<String, List<ChatMessage>>()

    @Synchronized
    fun invalidateCache(contactTrivorId: String? = null) {
        if (contactTrivorId != null) {
            chatMessagesCache.remove(contactTrivorId)
        } else {
            chatMessagesCache.clear()
        }
        notifyChanged()
    }

    fun getChatFileName(contactTrivorId: String): String {
        val safeId = contactTrivorId.trim().lowercase().replace("[^a-zA-Z0-9]".toRegex(), "_")
        return "trivor_chat_$safeId.json"
    }

    @Synchronized
    fun getChatMessages(context: Context, contactTrivorId: String): List<ChatMessage> {
        if (de.devteck.aeroxchat.crypto.Vault.isLocked(context.filesDir)) return emptyList()
        chatMessagesCache[contactTrivorId]?.let { return it }

        val file = File(context.filesDir, getChatFileName(contactTrivorId))
        if (!file.exists()) return emptyList()

        return try {
            val jsonString = de.devteck.aeroxchat.crypto.SecureFileStore.readText(file)
            val jsonArray = JSONArray(jsonString)
            val messages = mutableListOf<ChatMessage>()

            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val textVal = cleanIcons(obj.optString("text", ""))
                val rawMsgType = obj.optString("msgType", "text")
                val msgTypeVal = detectMessageType(rawMsgType, textVal)
                messages.add(
                    ChatMessage(
                        id = obj.optString("id", java.util.UUID.randomUUID().toString()),
                        senderId = obj.optString("senderId", ""),
                        recipientId = obj.optString("recipientId", ""),
                        text = textVal,
                        timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                        isFromMe = obj.optBoolean("isFromMe", false),
                        isEdited = obj.optBoolean("isEdited", false),
                        isDeleted = obj.optBoolean("isDeleted", false),
                        replyToText = cleanIcons(obj.optString("replyToText", "")).ifBlank { null },
                        replyToMessageId = obj.optString("replyToMessageId", "").ifBlank { null },
                        msgType = msgTypeVal,
                        durationMs = obj.optLong("durationMs", 0L),
                        sendStatus = obj.optString("sendStatus", "sent").ifBlank { "sent" },
                        expiresAt = obj.optLong("expiresAt", 0L),
                        disappearMs = obj.optLong("disappearMs", 0L),
                        viewOnce = obj.optBoolean("viewOnce", false),
                        viewed = obj.optBoolean("viewed", false),
                        sentAt = obj.optLong("sentAt", 0L)
                    )
                )
            }
            chatMessagesCache[contactTrivorId] = messages
            messages
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Für Empfangenes. false: Die Nachricht steht nicht auf dem Gerät, dann erscheint sie auch nicht im Chat. */
    @Synchronized
    fun storeIncoming(context: Context, contactTrivorId: String, message: ChatMessage): Boolean {
        val before = getChatMessages(context, contactTrivorId)
        if (saveChatMessage(context, contactTrivorId, message)) return true
        chatMessagesCache[contactTrivorId] = before
        notifyChanged()
        return false
    }

    /** false: nicht auf dem Gerät gespeichert. */
    @Synchronized
    fun saveChatMessage(context: Context, contactTrivorId: String, message: ChatMessage): Boolean {
        val messages = getChatMessages(context, contactTrivorId).toMutableList()
        val index = messages.indexOfFirst { it.id == message.id }
        return if (index == -1) {
            saveChatMessages(context, contactTrivorId, MessageOrder.insert(messages, withExpiry(context, contactTrivorId, message)))
        } else {
            val old = messages[index]
            messages[index] = message.copy(
                isEdited = message.isEdited || old.isEdited,
                isDeleted = message.isDeleted || old.isDeleted
            )
            saveChatMessages(context, contactTrivorId, messages)
        }
    }

    /** Versieht neue Nachrichten mit dem Löschzeitpunkt, wenn im Chat selbstlöschende Nachrichten aktiv sind. */
    private fun withExpiry(context: Context, contactTrivorId: String, message: ChatMessage): ChatMessage {
        if (message.expiresAt != 0L || message.disappearMs != 0L || message.msgType == "system" || message.msgType == "notice" ||
            message.id.startsWith("init_notice")
        ) return message
        val after = getContacts(context).firstOrNull { it.trivorId == contactTrivorId }?.disappearAfterMs ?: 0L
        return if (after > 0L) message.copy(disappearMs = after) else message
    }

    /**
     * Startet den Löschtimer für Nachrichten, deren Dauer gesetzt ist und deren Timer noch nicht läuft.
     * [ids] = null: alle empfangenen Nachrichten des Chats (Empfänger hat gelesen); sonst nur diese eigenen (Lesebestätigung).
     * Gibt die IDs zurück, deren Timer jetzt gestartet wurde.
     */
    @Synchronized
    fun startExpiryTimers(context: Context, contactTrivorId: String, ids: Set<String>?, now: Long = System.currentTimeMillis()): List<String> {
        val messages = getChatMessages(context, contactTrivorId)
        val started = mutableListOf<String>()
        val updated = messages.map { m ->
            val match = m.disappearMs > 0L && m.expiresAt == 0L && (if (ids == null) !m.isFromMe else (m.isFromMe && m.id in ids))
            if (match) { started.add(m.id); m.copy(expiresAt = Disappearing.expiresAt(now, m.disappearMs)) } else m
        }
        if (started.isNotEmpty()) saveChatMessages(context, contactTrivorId, updated)
        return started
    }

    /** Stellt die Zeit für selbstlöschende Nachrichten eines Chats ein (0 = aus). Gilt nur für neue Nachrichten. */
    /** Merkt sich die verglichene Sicherheitsnummer (leer = Markierung entfernen). */
    @Synchronized
    fun setVerifiedSafetyNumber(context: Context, contactTrivorId: String, number: String) {
        val updated = getContacts(context).map { if (it.trivorId == contactTrivorId) it.copy(verifiedSafetyNumber = number) else it }
        saveContacts(context, updated)
    }

    /** Ein bekannter Identitätsschlüssel (z. B. aus dem QR-Code) wird nie durch einen anderen ersetzt. */
    private fun keyFits(contact: Contact, identityPubB64: String): Boolean = de.devteck.aeroxchat.crypto.AeroxId.accepts(contact, identityPubB64)

    /** Speichert die geprüften Schlüssel eines Kontakts. */
    @Synchronized
    fun setContactKeys(context: Context, contactTrivorId: String, identityPubB64: String, encPubB64: String) {
        val updated = getContacts(context).map {
            if (it.trivorId.equals(contactTrivorId, ignoreCase = true) && keyFits(it, identityPubB64)) it.copy(publicKeyBase64 = identityPubB64, encPublicKeyBase64 = encPubB64) else it
        }
        saveContacts(context, updated)
    }

    /** Die App des Kontakts kann AX4 lesen. */
    @Synchronized
    fun setReadsV4(context: Context, contactTrivorId: String) =
        saveContacts(context, getContacts(context).map { if (it.trivorId.equals(contactTrivorId, ignoreCase = true)) it.copy(readsV4 = true) else it })

    /** Die App des Kontakts kann AX5. Mit [running] = true läuft es schon. */
    @Synchronized
    fun setReadsV5(context: Context, contactTrivorId: String, running: Boolean = false) =
        saveContacts(context, getContacts(context).map {
            if (it.trivorId.equals(contactTrivorId, ignoreCase = true)) it.copy(readsV4 = true, readsV5 = true, ratchet = it.ratchet || running) else it
        })

    @Synchronized
    fun setCapsSentAt(context: Context, contactTrivorId: String, at: Long) =
        saveContacts(context, getContacts(context).map { if (it.trivorId.equals(contactTrivorId, ignoreCase = true)) it.copy(capsSentAt = at) else it })

    fun findContact(context: Context, id: String): Contact? =
        getContacts(context).firstOrNull { it.trivorId.trim().equals(id.trim(), ignoreCase = true) }

    @Synchronized
    fun updateContact(context: Context, trivorId: String, change: (Contact) -> Contact) {
        val before = getContacts(context)
        val after = before.map { if (it.trivorId.trim().equals(trivorId.trim(), ignoreCase = true)) change(it) else it }
        if (after != before) saveContacts(context, after)
    }

    /** Neuer Zustellausweis eines Kontakts. Ab jetzt gehen Nachrichten an ihn ohne Absenderangabe hinaus. */
    @Synchronized
    fun setPeerPass(context: Context, trivorId: String, p: de.devteck.aeroxchat.crypto.DeliveryPass.Peer) = updateContact(context, trivorId) {
        it.copy(sealedSender = true, passId = p.id, passSig = p.sigB64, passKeyBase64 = p.publicB64, passSecretBase64 = p.secretB64,
            intro = it.intro?.takeUnless { i -> i.accepted })
    }

    /** Der Server hat den Ausweis [passId] abgelehnt. Ein inzwischen eingetroffener neuer bleibt. */
    @Synchronized
    fun dropPeerPass(context: Context, trivorId: String, passId: Long) =
        updateContact(context, trivorId) { if (it.passId == passId) it.copy(passId = 0L) else it }

    @Synchronized
    fun setPassSent(context: Context, trivorId: String, id: Long, at: Long) =
        updateContact(context, trivorId) { it.copy(passSentId = id, passSentAt = at) }

    @Synchronized
    fun setPassAcked(context: Context, trivorId: String, id: Long) = updateContact(context, trivorId) { it.copy(passAckedId = id) }

    /** Merkt sich den rotierenden Schlüssel eines Kontakts. Ältere (z. B. wiederholt eingespielte) werden ignoriert. */
    @Synchronized
    fun setContactPreKey(context: Context, contactTrivorId: String, identityPubB64: String, preKeyB64: String, preKeyId: Long) {
        var changed = false
        val updated = getContacts(context).map {
            if (it.trivorId.equals(contactTrivorId, ignoreCase = true) && preKeyId > it.preKeyId && keyFits(it, identityPubB64)) {
                changed = true
                it.copy(publicKeyBase64 = identityPubB64, preKeyBase64 = preKeyB64, preKeyId = preKeyId)
            } else it
        }
        if (changed) saveContacts(context, updated)
    }

    @Synchronized
    fun setDisappearAfter(context: Context, contactTrivorId: String, ms: Long) {
        if (!Disappearing.isValid(ms)) return
        val updated = getContacts(context).map { if (it.trivorId == contactTrivorId) it.copy(disappearAfterMs = ms) else it }
        saveContacts(context, updated)
    }

    /**
     * Löscht abgelaufene Nachrichten samt zugehöriger Mediendatei. Gibt die Zahl der gelöschten Nachrichten zurück.
     */
    @Volatile
    private var purgeScanned = false

    @Synchronized
    fun purgeExpiredMessages(context: Context, now: Long = System.currentTimeMillis()): Int {
        if (de.devteck.aeroxchat.crypto.Vault.isLocked(context.filesDir)) return 0
        // Schneller Weg: Sind alle Chats im Speicher und ist nichts abgelaufen, gibt es nichts zu tun (keine Dateizugriffe).
        if (purgeScanned && chatMessagesCache.values.none { list -> list.any { Disappearing.isExpired(it.expiresAt, now) } }) return 0
        purgeScanned = true
        var removed = 0
        val chatFiles = context.filesDir.listFiles { f -> f.name.startsWith("trivor_chat_") && f.name.endsWith(".json") } ?: return 0
        if (chatFiles.isEmpty()) return 0
        for (contact in getContacts(context)) {
            val messages = getChatMessages(context, contact.trivorId)
            if (messages.none { Disappearing.isExpired(it.expiresAt, now) }) continue
            val (expired, kept) = messages.partition { Disappearing.isExpired(it.expiresAt, now) }
            expired.forEach { m ->
                if (m.msgType == "image" || m.msgType == "video") {
                    val f = File(m.text)
                    if (f.isAbsolute && f.parentFile?.absolutePath == context.filesDir.absolutePath && isAppOwnedDataFile(f.name)) wipeFileSecurely(f)
                }
            }
            removed += expired.size
            saveChatMessages(context, contact.trivorId, kept)
            val latest = kept.maxByOrNull { it.timestamp }
            val refreshed = getContacts(context).map { c ->
                if (c.trivorId == contact.trivorId) c.copy(
                    lastMessage = getFormattedLastMessage(context, contact.trivorId),
                    lastMessageTime = latest?.let { formatTimestamp(it.timestamp) } ?: ""
                ) else c
            }
            saveContacts(context, refreshed)
        }
        return removed
    }

    @Synchronized
    fun saveChatMessages(context: Context, contactTrivorId: String, messages: List<ChatMessage>): Boolean {
        // Gesperrt ist der gelesene Verlauf leer: Speichern würde ihn überschreiben.
        if (de.devteck.aeroxchat.crypto.Vault.isLocked(context.filesDir)) return false
        chatMessagesCache[contactTrivorId] = messages
        val saved = try {
            val jsonArray = JSONArray()
            messages.forEach { msg ->
                val obj = JSONObject().apply {
                    put("id", msg.id)
                    put("senderId", msg.senderId)
                    put("recipientId", msg.recipientId)
                    put("text", msg.text)
                    put("timestamp", msg.timestamp)
                    put("isFromMe", msg.isFromMe)
                    put("isEdited", msg.isEdited)
                    put("isDeleted", msg.isDeleted)
                    put("replyToText", msg.replyToText ?: "")
                    put("replyToMessageId", msg.replyToMessageId ?: "")
                    put("msgType", msg.msgType)
                    put("durationMs", msg.durationMs)
                    put("sendStatus", msg.sendStatus)
                    put("expiresAt", msg.expiresAt)
                    put("disappearMs", msg.disappearMs)
                    put("viewOnce", msg.viewOnce)
                    put("viewed", msg.viewed)
                    if (msg.sentAt > 0L) put("sentAt", msg.sentAt)
                }
                jsonArray.put(obj)
            }
            val file = File(context.filesDir, getChatFileName(contactTrivorId))
            de.devteck.aeroxchat.crypto.SecureFileStore.writeText(file, jsonArray.toString())
            true
        } catch (e: Exception) {
            android.util.Log.e("LocalStorage", "Speichern fehlgeschlagen: ${e.javaClass.simpleName}")
            false
        }
        notifyChanged()
        return saved
    }

    @Synchronized
    fun clearAllData(context: Context) {
        invalidateCache()
        try {
            val filesDir = context.filesDir
            filesDir.listFiles()?.forEach { file ->
                if (isAppOwnedDataFile(file.name)) {
                    wipeFileSecurely(file)
                }
            }
        } catch (_: Exception) {
        }
        clearCachedMedia(context)
        de.devteck.aeroxchat.crypto.Vault.forget()
        de.devteck.aeroxchat.crypto.VaultKeys.deleteKey()
        // Datenschlüssel löschen: Reste verschlüsselter Dateien sind danach endgültig unlesbar.
        de.devteck.aeroxchat.crypto.SecureFileStore.deleteKey()
    }

    /**
     * Stellt alte Klartext-Dateien (Chats, Kontakte, Medien, Avatare) auf Verschlüsselung um.
     * Jede Datei wird erst ersetzt, wenn sie sich wieder zum identischen Inhalt entschlüsseln lässt.
     * Läuft bei jedem Start und ist bei bereits verschlüsselten Dateien fast kostenlos.
     * Gibt die Zahl der umgestellten Dateien zurück.
     */
    @Synchronized
    fun migrateToEncryptedStorage(context: Context): Int {
        var migrated = 0
        try {
            context.filesDir.listFiles()?.forEach { file ->
                val name = file.name
                if (!file.isFile || name == SECURITY_FILE_NAME || name.endsWith(".tmp")) return@forEach
                if (name == "temp_profile_crop.jpg") {
                    wipeFileSecurely(file)
                    return@forEach
                }
                if (isAppOwnedDataFile(name) && !de.devteck.aeroxchat.crypto.SecureFileStore.isFileEncrypted(file)) {
                    if (de.devteck.aeroxchat.crypto.SecureFileStore.migrateFile(file)) migrated++
                    else android.util.Log.w("LocalStorage", "Migration fehlgeschlagen für eine Datei")
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("LocalStorage", "Migration abgebrochen: ${e.javaClass.simpleName}")
        }
        if (migrated > 0) invalidateCache()
        return migrated
    }

    /** Dateinamen, die AeroxChat selbst anlegt (Chats, Kontakte, Medien, Avatare). */
    fun isAppOwnedDataFile(name: String): Boolean =
        name.startsWith("trivor_") || name.startsWith("media_") || name.startsWith("avatar_") ||
            name == "profile_avatar.jpg" || name == "temp_profile_crop.jpg"

    /** Entfernt entschlüsselte Zwischendateien (Video-, Audio- und Kamera-Cache). */
    fun clearCachedMedia(context: Context) {
        VoiceMemory.clear()
        try {
            context.cacheDir.listFiles()?.forEach { f ->
                if (f.isFile && (f.name.startsWith("vid_") || f.name.startsWith("aud_") ||
                        f.name.startsWith("rec_") || f.name.startsWith("cam_"))
                ) {
                    wipeFileSecurely(f)
                }
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun getWrongPinAttempts(context: Context): Int {
        val prefs = context.getSharedPreferences("trivor_sec_prefs", Context.MODE_PRIVATE)
        return prefs.getInt("wrong_pin_attempts", 0)
    }

    @Synchronized
    fun setWrongPinAttempts(context: Context, count: Int) {
        val prefs = context.getSharedPreferences("trivor_sec_prefs", Context.MODE_PRIVATE)
        prefs.edit { putInt("wrong_pin_attempts", count) }
    }

    @Synchronized
    fun getLockoutUntil(context: Context): Long {
        val prefs = context.getSharedPreferences("trivor_sec_prefs", Context.MODE_PRIVATE)
        return prefs.getLong("lockout_until", 0L)
    }

    @Synchronized
    fun setLockoutUntil(context: Context, timestamp: Long) {
        val prefs = context.getSharedPreferences("trivor_sec_prefs", Context.MODE_PRIVATE)
        prefs.edit { putLong("lockout_until", timestamp) }
    }

    /**
     * Überschreibt die Datei mit Nullen und löscht sie. Schreibt in 64-KB-Blöcken (kein Speicherbedarf in
     * Dateigröße, auch große Videos sind unkritisch) und zwingt die Nullen mit sync auf den Speicher, bevor
     * gelöscht wird. Fängt auch Fehler wie zu wenig Speicher ab; die Datei wird in jedem Fall gelöscht.
     */
    @Synchronized
    fun wipeFileSecurely(file: File?) {
        if (file == null || !file.exists()) return
        try {
            val length = file.length()
            if (length > 0) {
                java.io.RandomAccessFile(file, "rw").use { raf ->
                    val zeros = ByteArray(64 * 1024)
                    var left = length
                    while (left > 0) {
                        val n = minOf(left, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, n)
                        left -= n
                    }
                    raf.fd.sync()
                }
            }
        } catch (_: Throwable) {
        }
        try { file.delete() } catch (_: Throwable) {}
    }

    @Synchronized
    fun wipeAllChatsAndReset(context: Context) {
        clearAllData(context)
        setWrongPinAttempts(context, 0)
        setLockoutUntil(context, 0L)
    }
}
