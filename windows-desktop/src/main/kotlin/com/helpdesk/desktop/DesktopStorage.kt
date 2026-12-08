package com.helpdesk.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.helpdesk.jiraagent.domain.SysadminToolboxEngine
import com.helpdesk.jiraagent.domain.TicketFilterEngine
import com.helpdesk.jiraagent.domain.TicketReminder
import com.helpdesk.jiraagent.domain.TicketStopwatchEntry
import com.helpdesk.jiraagent.model.AdminChatCodec
import com.helpdesk.jiraagent.model.AdminChatMessage
import com.helpdesk.jiraagent.model.AppSettings
import com.helpdesk.jiraagent.model.AppThemeMode
import com.helpdesk.jiraagent.model.ClientDirectoryCodec
import com.helpdesk.jiraagent.model.ClientDirectoryEntry
import com.helpdesk.jiraagent.model.ClientTechPassport
import com.helpdesk.jiraagent.model.ClientTechPassportCodec
import com.helpdesk.jiraagent.model.DarkThemePreset
import com.helpdesk.jiraagent.model.FilterSettings
import com.helpdesk.jiraagent.model.HelpdeskTicket
import com.helpdesk.jiraagent.model.PostponedTicket
import com.helpdesk.jiraagent.model.RepairEquipmentCodec
import com.helpdesk.jiraagent.model.RepairEquipmentItem
import com.helpdesk.jiraagent.model.RepairStatus
import com.helpdesk.jiraagent.model.ZabbixDashboardSnapshot
import com.helpdesk.jiraagent.model.ZabbixMutedRule
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class DesktopPersistedState(
    val appSettings: AppSettings = AppSettings(),
    val filterSettings: FilterSettings = FilterSettings(),
    val darkTheme: Boolean = false,
    val fontScalePercent: Int = 120,
    val minimizeToTray: Boolean = true,
    val respectWorkScheduleOnDesktop: Boolean = false,
    val dismissedGifDateIso: String = "",
    val connectedUserName: String? = null,
    val resolvedChatRoomKey: String = "",
    val resolvedRepairRoomKey: String = "",
    val pinnedShiftNote: String = "",
    val baselineInitialized: Boolean = false,
    val seenTicketKeys: Set<String> = emptySet(),
    val deferredAlertKeys: Set<String> = emptySet(),
    val zabbixBaselineInitialized: Boolean = false,
    val zabbixDisasterOnlyMigrated: Boolean = true,
    val systemRoomsAutoCleanedV70: Boolean = false,
    val seenZabbixAlertKeys: Set<String> = emptySet(),
    val deferredZabbixAlertKeys: Set<String> = emptySet(),
    val dismissedZabbixAlertKeys: Set<String> = emptySet(),
    val mutedZabbixRules: List<ZabbixMutedRule> = emptyList(),
    val cachedZabbixSnapshot: ZabbixDashboardSnapshot? = null,
    val clientDossierNotes: Map<String, String> = emptyMap(),
    val clientPassports: Map<String, ClientTechPassport> = emptyMap(),
    val watchlistHosts: List<String> = SysadminToolboxEngine.DEFAULT_WATCHLIST_HOSTS,
    val watchlistLabels: Map<String, String> = emptyMap(),
    val ticketStopwatches: Map<String, TicketStopwatchEntry> = emptyMap(),
    val postponedTickets: List<PostponedTicket> = emptyList(),
    val repairItems: List<RepairEquipmentItem> = emptyList(),
    val clientDirectory: List<ClientDirectoryEntry> = emptyList(),
    val cachedTickets: List<HelpdeskTicket> = emptyList(),
    val cachedChatMessages: List<AdminChatMessage> = emptyList()
)

class DesktopStorage {

    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()
    private val dataDir: File = resolveAppDataDir().apply { mkdirs() }
    private val keyFile = File(dataDir, ".vault.key")
    private val stateFile = File(dataDir, "state.enc")

    private fun resolveAppDataDir(): File {
        val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
        return if (appData != null) {
            File(appData, "Help-CSL")
        } else {
            File(System.getProperty("user.home", "."), ".help-csl")
        }
    }

    private fun getOrCreateAesKey(): SecretKeySpec {
        if (keyFile.exists()) {
            val raw = runCatching { Base64.getDecoder().decode(keyFile.readText().trim()) }.getOrNull()
            if (raw != null && raw.size == 32) {
                return SecretKeySpec(raw, "AES")
            }
        }
        val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
        runCatching { keyFile.writeText(Base64.getEncoder().encodeToString(fresh)) }
        return SecretKeySpec(fresh, "AES")
    }

    @Synchronized
    fun loadState(): DesktopPersistedState {
        if (!stateFile.exists()) return DesktopPersistedState()
        return runCatching {
            val combined = Base64.getDecoder().decode(stateFile.readText().trim())
            val iv = combined.copyOfRange(0, 12)
            val cipherBytes = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, iv))
            val json = String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
            val raw = gson.fromJson(json, DesktopPersistedState::class.java) ?: DesktopPersistedState()

            val needsZabbixDisasterMigration = !raw.zabbixDisasterOnlyMigrated
            val safeApp = (raw.appSettings ?: AppSettings()).let { s ->
                val safeWikiUrl = (s.confluenceUrl as String?)?.takeIf { it.isNotBlank() }
                    ?: AppSettings.DEFAULT_CONFLUENCE_URL
                val safeZabbixUrl = (s.zabbixUrl as String?)?.takeIf { it.isNotBlank() }
                    ?: AppSettings.DEFAULT_ZABBIX_URL
                val migratedMinSev = if (needsZabbixDisasterMigration) {
                    AppSettings.DEFAULT_ZABBIX_MIN_SEVERITY
                } else {
                    s.normalizedZabbixMinSeverity
                }
                s.copy(
                    confluenceUrl = safeWikiUrl,
                    confluenceToken = (s.confluenceToken as String?).orEmpty(),
                    zabbixUrl = safeZabbixUrl,
                    zabbixLogin = (s.zabbixLogin as String?).orEmpty(),
                    zabbixPassword = (s.zabbixPassword as String?).orEmpty(),
                    zabbixMinAlertSeverity = migratedMinSev,
                    offHoursPollIntervalMinutes = s.normalizedOffHoursPollMinutes,
                    staleTicketRepeatMinutes = s.staleTicketRepeatMinutes.takeIf { it in 5..240 } ?: 15,
                    themeMode = (s.themeMode as AppThemeMode?) ?: AppThemeMode.SYSTEM,
                    darkThemePreset = (s.darkThemePreset as DarkThemePreset?) ?: DarkThemePreset.CSL_NAVY,
                    lightThemePreset = (s.lightThemePreset as com.helpdesk.jiraagent.model.LightThemePreset?) ?: com.helpdesk.jiraagent.model.LightThemePreset.CLASSIC,
                    quickReplyTemplates = s.quickReplyTemplates
                        ?: AppSettings.DEFAULT_QUICK_REPLY_TEMPLATES
                )
            }
            val safeFilter = raw.filterSettings ?: FilterSettings()
            val safeRepairs = (raw.repairItems ?: emptyList())
                .filter { !it.id.isNullOrBlank() }
                .map { it.copy(status = it.status ?: RepairStatus.RECEIVED) }
            val safeTickets = (raw.cachedTickets ?: emptyList()).map { t ->
                val eval = TicketFilterEngine.evaluate(t, safeFilter, safeApp.usernameOrEmail)
                t.copy(
                    resolvedIso = (t.resolvedIso as String?).orEmpty(),
                    isClientTicket = eval.isClientTicket,
                    filterReason = eval.reason
                )
            }

            val ticketClients = safeTickets.mapNotNull { t ->
                if (!t.isClientTicket) return@mapNotNull null
                if (AdminChatCodec.isAdminChatStorageIssue(t.key, t.summary, t.labels, raw.resolvedChatRoomKey.orEmpty())) {
                    return@mapNotNull null
                }
                ClientDirectoryEntry(
                    name = t.reporterName,
                    phone = t.phoneNumbers.firstOrNull()?.e164,
                    source = "Helpdesk",
                    lastSeenEpochMs = t.updatedEpochMillis.coerceAtLeast(t.createdEpochMillis)
                )
            }
            val repairClients = safeRepairs.mapNotNull { r ->
                if (r.isDeleted || r.clientName.isBlank()) null
                else ClientDirectoryEntry(
                    name = r.clientName,
                    phone = r.clientPhone.ifBlank { null },
                    source = "В ремонт",
                    lastSeenEpochMs = r.updatedAtEpochMs
                )
            }
            val safeDir = ClientDirectoryCodec.mergeEntries(
                existing = (raw.clientDirectory ?: emptyList()).filter { !(it.name as String?).isNullOrBlank() },
                incoming = ticketClients + repairClients,
                filterSettings = safeFilter
            )

            val migratedState = DesktopPersistedState(
                appSettings = safeApp,
                filterSettings = safeFilter,
                darkTheme = raw.darkTheme,
                minimizeToTray = raw.minimizeToTray,
                respectWorkScheduleOnDesktop = raw.respectWorkScheduleOnDesktop,
                dismissedGifDateIso = raw.dismissedGifDateIso.orEmpty(),
                connectedUserName = raw.connectedUserName?.takeIf { it.isNotBlank() },
                resolvedChatRoomKey = raw.resolvedChatRoomKey.orEmpty(),
                resolvedRepairRoomKey = raw.resolvedRepairRoomKey.orEmpty(),
                pinnedShiftNote = raw.pinnedShiftNote.orEmpty(),
                baselineInitialized = raw.baselineInitialized,
                seenTicketKeys = raw.seenTicketKeys ?: emptySet(),
                deferredAlertKeys = raw.deferredAlertKeys ?: emptySet(),
                zabbixBaselineInitialized = raw.zabbixBaselineInitialized,
                zabbixDisasterOnlyMigrated = true,
                systemRoomsAutoCleanedV70 = raw.systemRoomsAutoCleanedV70,
                seenZabbixAlertKeys = raw.seenZabbixAlertKeys ?: emptySet(),
                deferredZabbixAlertKeys = if (needsZabbixDisasterMigration) {
                    emptySet()
                } else {
                    raw.deferredZabbixAlertKeys ?: emptySet()
                },
                dismissedZabbixAlertKeys = raw.dismissedZabbixAlertKeys ?: emptySet(),
                mutedZabbixRules = (raw.mutedZabbixRules ?: emptyList()).filter { !(it.ruleKey as String?).isNullOrBlank() },
                cachedZabbixSnapshot = raw.cachedZabbixSnapshot,
                clientDossierNotes = raw.clientDossierNotes ?: emptyMap(),
                clientPassports = ClientTechPassportCodec.mergePassports(
                    localMap = raw.clientPassports ?: emptyMap(),
                    remoteEvents = emptyList(),
                    legacyLocalNotes = raw.clientDossierNotes ?: emptyMap()
                ),
                watchlistHosts = if (raw.watchlistHosts != null) {
                    raw.watchlistHosts.mapNotNull { (it as String?)?.trim()?.takeIf(String::isNotEmpty) }
                } else {
                    SysadminToolboxEngine.DEFAULT_WATCHLIST_HOSTS
                },
                watchlistLabels = (raw.watchlistLabels ?: emptyMap())
                    .mapKeys { (k, _) -> SysadminToolboxEngine.normalizeHostKey(k) }
                    .mapValues { (_, v) -> (v as String?)?.trim().orEmpty() }
                    .filter { (k, v) -> k.isNotEmpty() && v.isNotEmpty() },
                ticketStopwatches = raw.ticketStopwatches ?: emptyMap(),
                postponedTickets = raw.postponedTickets ?: emptyList(),
                repairItems = safeRepairs,
                clientDirectory = safeDir,
                cachedTickets = safeTickets,
                cachedChatMessages = raw.cachedChatMessages ?: emptyList()
            )
            if (needsZabbixDisasterMigration) {
                saveState(migratedState)
            }
            migratedState
        }.getOrDefault(DesktopPersistedState())
    }

    @Synchronized
    fun saveState(state: DesktopPersistedState) {
        runCatching {
            val trimmed = state.copy(
                seenTicketKeys = state.seenTicketKeys.toList().takeLast(1000).toSet(),
                seenZabbixAlertKeys = state.seenZabbixAlertKeys.toList().takeLast(800).toSet(),
                repairItems = state.repairItems.take(400),
                clientDirectory = state.clientDirectory.take(1000),
                cachedTickets = state.cachedTickets.take(80),
                cachedChatMessages = state.cachedChatMessages.takeLast(80)
            )
            val jsonBytes = gson.toJson(trimmed).toByteArray(StandardCharsets.UTF_8)
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, iv))
            val enc = cipher.doFinal(jsonBytes)
            val out = ByteArray(iv.size + enc.size)
            System.arraycopy(iv, 0, out, 0, iv.size)
            System.arraycopy(enc, 0, out, iv.size, enc.size)
            stateFile.writeText(Base64.getEncoder().encodeToString(out))
        }
    }

    private val unacceptedFile = File(dataDir, "unaccepted_alerts.enc")

    @Synchronized fun loadUnacceptedAlerts(): com.helpdesk.jiraagent.domain.UnacceptedAlertState = runCatching {
        if (!unacceptedFile.exists()) return com.helpdesk.jiraagent.domain.UnacceptedAlertState()
        val bytes = Base64.getDecoder().decode(unacceptedFile.readText())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        gson.fromJson(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), StandardCharsets.UTF_8), com.helpdesk.jiraagent.domain.UnacceptedAlertState::class.java)
            ?: com.helpdesk.jiraagent.domain.UnacceptedAlertState()
    }.getOrDefault(com.helpdesk.jiraagent.domain.UnacceptedAlertState())

    @Synchronized fun saveUnacceptedAlerts(state: com.helpdesk.jiraagent.domain.UnacceptedAlertState) {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, iv))
        val temp = File(dataDir, "unaccepted_alerts.tmp")
        temp.writeText(Base64.getEncoder().encodeToString(iv + cipher.doFinal(gson.toJson(state).toByteArray(StandardCharsets.UTF_8))))
        try { java.nio.file.Files.move(temp.toPath(), unacceptedFile.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        catch (_: java.nio.file.AtomicMoveNotSupportedException) { java.nio.file.Files.move(temp.toPath(), unacceptedFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
    }

    private val remindersFile = File(dataDir, "ticket_reminders.enc")

    @Synchronized
    fun loadTicketReminders(): List<TicketReminder> = runCatching {
        if (!remindersFile.exists()) return emptyList()
        val bytes = Base64.getDecoder().decode(remindersFile.readText())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val type = object : TypeToken<List<TicketReminder>>() {}.type
        gson.fromJson<List<TicketReminder>>(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), StandardCharsets.UTF_8), type) ?: emptyList()
    }.getOrDefault(emptyList())

    @Synchronized
    fun saveTicketReminders(items: List<TicketReminder>) {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, iv))
        val encrypted = iv + cipher.doFinal(gson.toJson(items).toByteArray(StandardCharsets.UTF_8))
        val temp = File(dataDir, "ticket_reminders.tmp")
        temp.writeText(Base64.getEncoder().encodeToString(encrypted))
        try {
            java.nio.file.Files.move(temp.toPath(), remindersFile.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            java.nio.file.Files.move(temp.toPath(), remindersFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private val solutionsFile = File(dataDir, "confirmed_solutions.enc")

    @Synchronized
    fun loadConfirmedSolutions(): List<com.helpdesk.jiraagent.domain.ConfirmedSolution> {
        if (!solutionsFile.exists()) return emptyList()
        val bytes = Base64.getDecoder().decode(solutionsFile.readText())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val type = object : TypeToken<List<com.helpdesk.jiraagent.domain.ConfirmedSolution>>() {}.type
        return gson.fromJson<List<com.helpdesk.jiraagent.domain.ConfirmedSolution>>(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), StandardCharsets.UTF_8), type) ?: emptyList()
    }

    @Synchronized
    fun saveConfirmedSolutions(items: List<com.helpdesk.jiraagent.domain.ConfirmedSolution>) {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, iv))
        val encrypted = iv + cipher.doFinal(gson.toJson(items).toByteArray(StandardCharsets.UTF_8))
        val temp = File(dataDir, "confirmed_solutions.tmp")
        temp.writeText(Base64.getEncoder().encodeToString(encrypted))
        try {
            java.nio.file.Files.move(temp.toPath(), solutionsFile.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            java.nio.file.Files.move(temp.toPath(), solutionsFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun offlineWikiDir(): File = File(dataDir, "confluence_offline")

    @Synchronized
    fun wipeAllPersistedData(keptServerUrl: String, keptConfluenceUrl: String) {
        runCatching { if (stateFile.exists()) stateFile.delete() }
        runCatching { remindersFile.delete() }
        runCatching { unacceptedFile.delete() }
        runCatching { solutionsFile.delete() }
        runCatching { File(dataDir, "confirmed_solutions.tmp").delete() }
        saveState(
            DesktopPersistedState(
                appSettings = AppSettings(
                    serverUrl = keptServerUrl,
                    confluenceUrl = keptConfluenceUrl
                ),
                watchlistHosts = emptyList()
            )
        )
    }
}

/**
 * 100% compatible with Android `SettingsTransferCodec` (`HELPCSL1:` AES-GCM + GZIP)
 * so engineers can scan the QR code from the Windows monitor with the Android Help-CSL app (or vice versa).
 */
data class DesktopTransferBundle(
    val version: Int = 1,
    val includesCredentials: Boolean = false,
    val appSettings: AppSettings,
    val filterSettings: FilterSettings
)

object DesktopQrTransferCodec {

    private const val PREFIX = "HELPCSL1:"
    private const val DEFAULT_SALT = "HelpCSL-Corporate-Onboarding-v1"
    private val gson = Gson()

    fun encode(
        appSettings: AppSettings,
        filterSettings: FilterSettings,
        includeCredentials: Boolean,
        pinCode: String = ""
    ): String {
        val sanitizedApp = if (includeCredentials) {
            appSettings.copy(customAlertSoundUri = "", customAlertSoundTitle = "")
        } else {
            appSettings.copy(
                usernameOrEmail = "",
                passwordOrToken = "",
                confluenceToken = "",
                zabbixLogin = "",
                zabbixPassword = "",
                customAlertSoundUri = "",
                customAlertSoundTitle = ""
            )
        }
        val bundle = DesktopTransferBundle(
            version = 1,
            includesCredentials = includeCredentials,
            appSettings = sanitizedApp,
            filterSettings = filterSettings
        )
        val compressed = gzip(gson.toJson(bundle).toByteArray(StandardCharsets.UTF_8))
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(pinCode), GCMParameterSpec(128, iv))
        val cipherBytes = cipher.doFinal(compressed)
        val combined = ByteArray(iv.size + cipherBytes.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherBytes, 0, combined, iv.size, cipherBytes.size)
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(combined)
    }

    fun decode(encodedPayload: String, pinCode: String = ""): Result<DesktopTransferBundle> = runCatching {
        val trimmed = encodedPayload.trim()
        require(trimmed.startsWith(PREFIX)) { "Неверный формат кода настроек Help-CSL" }
        val raw = Base64.getUrlDecoder().decode(trimmed.removePrefix(PREFIX))
        require(raw.size > 16) { "Код настроек повреждён" }
        val iv = raw.copyOfRange(0, 12)
        val cipherText = raw.copyOfRange(12, raw.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(pinCode), GCMParameterSpec(128, iv))
        val compressed = runCatching { cipher.doFinal(cipherText) }.getOrElse {
            throw IllegalArgumentException("Неверный PIN-код защиты или повреждённый код")
        }
        val json = gunzip(compressed).toString(StandardCharsets.UTF_8)
        val parsed = gson.fromJson(json, DesktopTransferBundle::class.java)
            ?: throw IllegalArgumentException("Не удалось разобрать пакет настроек")
        parsed.copy(
            appSettings = parsed.appSettings.copy(
                confluenceUrl = (parsed.appSettings.confluenceUrl as String?)?.takeIf { it.isNotBlank() }
                    ?: AppSettings.DEFAULT_CONFLUENCE_URL,
                zabbixUrl = (parsed.appSettings.zabbixUrl as String?)?.takeIf { it.isNotBlank() }
                    ?: AppSettings.DEFAULT_ZABBIX_URL,
                zabbixLogin = (parsed.appSettings.zabbixLogin as String?).orEmpty(),
                zabbixPassword = (parsed.appSettings.zabbixPassword as String?).orEmpty(),
                zabbixMinAlertSeverity = parsed.appSettings.normalizedZabbixMinSeverity,
                offHoursPollIntervalMinutes = parsed.appSettings.normalizedOffHoursPollMinutes,
                darkThemePreset = (parsed.appSettings.darkThemePreset as com.helpdesk.jiraagent.model.DarkThemePreset?) ?: com.helpdesk.jiraagent.model.DarkThemePreset.CSL_NAVY,
                lightThemePreset = (parsed.appSettings.lightThemePreset as com.helpdesk.jiraagent.model.LightThemePreset?) ?: com.helpdesk.jiraagent.model.LightThemePreset.CLASSIC,
                quickReplyTemplates = parsed.appSettings.quickReplyTemplates
                    ?: AppSettings.DEFAULT_QUICK_REPLY_TEMPLATES
            )
        )
    }

    fun renderQrImageBitmap(payload: String, sizePx: Int = 360): ImageBitmap? = runCatching {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
            EncodeHintType.MARGIN to 2
        )
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val img = BufferedImage(sizePx, sizePx, BufferedImage.TYPE_INT_ARGB)
        val dark = 0xFF04091E.toInt()
        val white = 0xFFFFFFFF.toInt()
        for (y in 0 until sizePx) {
            for (x in 0 until sizePx) {
                img.setRGB(x, y, if (matrix.get(x, y)) dark else white)
            }
        }
        img.toComposeImageBitmap()
    }.getOrNull()

    private fun deriveKey(pinCode: String): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest("$DEFAULT_SALT:${pinCode.trim()}".toByteArray(StandardCharsets.UTF_8))
        return SecretKeySpec(bytes, "AES")
    }

    private fun gzip(input: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(input) }
        return bos.toByteArray()
    }

    private fun gunzip(input: ByteArray): ByteArray {
        GZIPInputStream(ByteArrayInputStream(input)).use { return it.readBytes() }
    }
}
