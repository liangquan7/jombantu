package com.jombantu.app.vault

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

data class VaultEntry(
    val id: String,
    val appLabel: String,
    val packageName: String,
    val username: String,
    val password: String,
    val notes: String,
    val createdAt: Long
)

/**
 * 100% offline password vault, encrypted with an AndroidKeyStore AES-256-GCM
 * master key (TEE hardware-backed; no StrongBox claim unless explicitly
 * enabled), stored in filesDir/vault_encrypted.bin with the IV prepended.
 * This class performs ZERO network calls by design — the vault package never
 * touches the Internet.
 *
 * Offline Encrypted Recovery Backup: exportEncryptedBackup() derives an
 * AES-256-GCM key from a user passphrase via PBKDF2WithHmacSHA256 (120,000
 * iterations, random 16-byte salt) and emits a printable Base64 code block —
 * nothing ever leaves the device.
 */
class KeystoreVaultRepository private constructor(private val context: Context) {

    companion object {
        private const val KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "jombantu_vault_master_key"
        private const val VAULT_FILE = "vault_encrypted.bin"
        private const val GCM_TAG_BITS = 128

        private const val BACKUP_PREFIX = "JOMBANTU-BACKUP-V1:"
        private const val PBKDF2_ITERATIONS = 120_000
        private const val PBKDF2_KEY_BITS = 256
        private const val AUTO_LOCK_DELAY_MS = 60_000L

        @Volatile
        private var instance: KeystoreVaultRepository? = null

        fun get(context: Context): KeystoreVaultRepository =
            instance ?: synchronized(this) {
                instance ?: KeystoreVaultRepository(context.applicationContext)
                    .also { instance = it }
            }
    }

    private val vaultFile: File get() = File(context.filesDir, VAULT_FILE)
    private val secureRandom = SecureRandom()

    private val _entries = MutableStateFlow<List<VaultEntry>>(emptyList())
    val entries: StateFlow<List<VaultEntry>> = _entries

    private val _isUnlockedState = MutableStateFlow(false)
    val isUnlockedState: StateFlow<Boolean> = _isUnlockedState

    val isUnlocked: Boolean get() = _isUnlockedState.value

    private val autoLockExecutor = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "jombantu-vault-autolock").apply { isDaemon = true }
    }
    private var autoLockFuture: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile
    private var appInForeground = false

    /**
     * Tracks MainActivity foreground state so the repository's own 60s
     * auto-lock timer protects EVERY unlock path (including AutofillAuthActivity
     * unlocks where MainActivity never runs) without locking while the user is
     * actively reading or typing inside the Vault screen.
     */
    @Synchronized
    fun setForegroundActive(active: Boolean) {
        appInForeground = active
        if (active) {
            cancelAutoLockTimer()
        } else if (isUnlocked) {
            scheduleAutoLockTimer()
        }
    }

    @Synchronized
    private fun scheduleAutoLockTimer() {
        autoLockFuture?.cancel(false)
        autoLockFuture = autoLockExecutor.schedule(
            {
                if (!appInForeground) {
                    lock()
                }
            },
            AUTO_LOCK_DELAY_MS,
            java.util.concurrent.TimeUnit.MILLISECONDS
        )
    }

    @Synchronized
    private fun cancelAutoLockTimer() {
        autoLockFuture?.cancel(false)
        autoLockFuture = null
    }

    /** True when an encrypted vault file already exists on disk. */
    fun hasExistingVault(): Boolean = vaultFile.exists()

    // ------------------------------------------------------------------
    // AndroidKeyStore AES-256-GCM master key
    // ------------------------------------------------------------------

    private fun getOrCreateMasterKey(): javax.crypto.SecretKey {
        val keyStore = java.security.KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(MASTER_KEY_ALIAS, null) as? javax.crypto.SecretKey
        if (existing != null) return existing

        val builder = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setUnlockedDeviceRequired(false)
        }
        val generator = javax.crypto.KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, KEYSTORE
        )
        generator.init(builder.build())
        return generator.generateKey()
    }

    private fun encryptWithKey(key: javax.crypto.SecretKey, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain)
        return iv + ciphertext
    }

    private fun decryptWithKey(key: javax.crypto.SecretKey, blob: ByteArray): ByteArray {
        require(blob.size > 12) { "Corrupted vault blob" }
        val iv = blob.copyOfRange(0, 12)
        val ciphertext = blob.copyOfRange(12, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    // ------------------------------------------------------------------
    // Public vault API
    // ------------------------------------------------------------------

    /**
     * Decrypts and loads the vault into [entries]. Returns true if a vault
     * exists and was decrypted (or if there is no vault yet — first unlock).
     */
    @Synchronized
    fun unlock(): Boolean {
        if (isUnlocked) {
            if (!appInForeground) scheduleAutoLockTimer()
            return true
        }
        if (!vaultFile.exists()) {
            _isUnlockedState.value = true
            _entries.value = emptyList()
            if (!appInForeground) scheduleAutoLockTimer()
            return true
        }
        return try {
            val plain = decryptWithKey(getOrCreateMasterKey(), vaultFile.readBytes())
            _entries.value = parseEntries(String(plain, Charsets.UTF_8))
            _isUnlockedState.value = true
            if (!appInForeground) scheduleAutoLockTimer()
            true
        } catch (e: Exception) {
            false
        }
    }

    @Synchronized
    fun lock() {
        cancelAutoLockTimer()
        _isUnlockedState.value = false
        _entries.value = emptyList()
    }

    @Synchronized
    fun saveOrUpdateEntry(
        appLabel: String,
        packageName: String,
        username: String,
        password: String,
        notes: String = "",
        existingId: String? = null,
        replaceExisting: Boolean = false
    ): VaultEntry {
        check(isUnlocked) { "Vault is locked" }
        val current = _entries.value
        // Deduplicate: an explicit id wins; otherwise an entry with the same
        // package + username (case-insensitive) is updated in place instead of
        // duplicated. With replaceExisting, the first entry for the package is
        // replaced even when the username differs.
        val target = current.firstOrNull { it.id == existingId }
            ?: current.firstOrNull {
                it.packageName.equals(packageName, ignoreCase = true) &&
                    (replaceExisting || it.username.equals(username, ignoreCase = true))
            }
        val entry = VaultEntry(
            id = target?.id ?: existingId ?: newId(),
            appLabel = betterAppLabel(target?.appLabel, appLabel, packageName),
            packageName = packageName,
            username = username,
            password = password,
            notes = if (notes.isNotBlank()) notes else target?.notes ?: notes,
            createdAt = target?.createdAt ?: System.currentTimeMillis()
        )
        val updated = current.filterNot { it.id == entry.id } + entry
        persist(updated)
        return entry
    }

    @Synchronized
    fun deleteEntry(id: String) {
        check(isUnlocked) { "Vault is locked" }
        persist(_entries.value.filterNot { it.id == id })
    }

    fun findEntriesForPackage(packageName: String): List<VaultEntry> =
        _entries.value.filter { it.packageName.equals(packageName, ignoreCase = true) }

    fun hasEntriesForPackage(packageName: String): Boolean =
        findEntriesForPackage(packageName).isNotEmpty()

    /**
     * Safely appends a newly created credential from Android's system AutofillService
     * even if the user hasn't opened the Vault UI yet in this session, without
     * unlocking or exposing existing entries in memory unless already unlocked.
     */
    @Synchronized
    fun saveEntryFromAutofill(
        appLabel: String,
        packageName: String,
        username: String,
        password: String,
        notes: String = "Saved via Android Autofill"
    ) {
        val currentList = if (isUnlocked) {
            _entries.value
        } else if (vaultFile.exists()) {
            try {
                val plain = decryptWithKey(getOrCreateMasterKey(), vaultFile.readBytes())
                parseEntries(String(plain, Charsets.UTF_8))
            } catch (e: Exception) {
                // NEVER silently replace an undecryptable vault — that would
                // wipe every saved credential. Preserve the file, then abort.
                backupCorruptedVaultFile()
                throw IllegalStateException(
                    "Vault file could not be decrypted; aborting save to prevent data loss", e
                )
            }
        } else {
            emptyList()
        }
        // Deduplicate by packageName + username (case-insensitive): update the
        // existing entry's password instead of appending a duplicate.
        val existing = currentList.firstOrNull {
            it.packageName.equals(packageName, ignoreCase = true) &&
                it.username.equals(username, ignoreCase = true)
        }
        val entry = VaultEntry(
            id = existing?.id ?: newId(),
            appLabel = betterAppLabel(existing?.appLabel, appLabel, packageName),
            packageName = packageName,
            username = username,
            password = password,
            notes = if (notes.isNotBlank()) notes else existing?.notes ?: notes,
            createdAt = existing?.createdAt ?: System.currentTimeMillis()
        )
        val updated = currentList.filterNot { it.id == entry.id } + entry
        val plain = serializeEntries(updated).toByteArray(Charsets.UTF_8)
        val blob = encryptWithKey(getOrCreateMasterKey(), plain)
        writeAtomically(blob)
        if (isUnlocked) {
            _entries.value = updated
        }
    }

    /**
     * Copies an unreadable vault file to `vault_corrupted_backup_<ts>.bin`
     * (once per timestamp) so the user can attempt recovery later.
     */
    private fun backupCorruptedVaultFile() {
        if (!vaultFile.exists()) return
        val backup = File(
            context.filesDir,
            "vault_corrupted_backup_${System.currentTimeMillis()}.bin"
        )
        if (!backup.exists()) {
            runCatching { vaultFile.copyTo(backup, overwrite = false) }
        }
    }

    // ------------------------------------------------------------------
    // Offline encrypted recovery backup (zero cloud)
    // ------------------------------------------------------------------

    /**
     * Derives an AES-256-GCM key from [passphrase] (PBKDF2WithHmacSHA256,
     * 120,000 iterations, fresh random salt) and returns a printable recovery
     * code: `JOMBANTU-BACKUP-V1:<base64(salt)>.<base64(iv+ciphertext)>`.
     * Save it to a USB drive, share with a trusted child, or print on paper.
     */
    fun exportEncryptedBackup(passphrase: String): String {
        check(isUnlocked) { "Vault is locked" }
        require(passphrase.length >= 8) { "Passphrase must be at least 8 characters" }

        val plain = serializeEntries(_entries.value).toByteArray(Charsets.UTF_8)
        val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
        val derivedKey = deriveKeyFromPassphrase(passphrase, salt)
        val blob = encryptWithKey(derivedKey, plain)

        val encodedSalt = Base64.encodeToString(salt, Base64.NO_WRAP)
        val encodedBlob = Base64.encodeToString(blob, Base64.NO_WRAP)
        return "$BACKUP_PREFIX$encodedSalt.$encodedBlob"
    }

    /**
     * Decrypts a recovery code and merges entries back into this vault.
     * Returns the number of entries imported. Throws on wrong passphrase.
     */
    @Synchronized
    fun importEncryptedBackup(backupCode: String, passphrase: String): Int {
        check(isUnlocked) { "Vault is locked" }
        val code = backupCode.trim()
        require(code.startsWith(BACKUP_PREFIX)) { "Not a JomBantu backup code" }
        val body = code.removePrefix(BACKUP_PREFIX)
        val parts = body.split('.')
        require(parts.size == 2) { "Backup code is malformed" }

        val salt = Base64.decode(parts[0], Base64.NO_WRAP)
        val blob = Base64.decode(parts[1], Base64.NO_WRAP)
        val derivedKey = deriveKeyFromPassphrase(passphrase, salt)
        val plain = decryptWithKey(derivedKey, blob)
        val imported = parseEntries(String(plain, Charsets.UTF_8))

        // Deduplicate strictly: same id, OR same app package AND same username
        // (so multiple accounts under one app are preserved on restore).
        val merged = _entries.value.filterNot { existing ->
            imported.any { importedEntry ->
                importedEntry.id == existing.id ||
                    (
                        importedEntry.packageName.equals(existing.packageName, ignoreCase = true) &&
                            importedEntry.username.equals(existing.username, ignoreCase = true)
                        )
            }
        } + imported
        persist(merged)
        return imported.size
    }

    private fun deriveKeyFromPassphrase(passphrase: String, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(
            passphrase.toCharArray(),
            salt,
            PBKDF2_ITERATIONS,
            PBKDF2_KEY_BITS
        )
        val keyBytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(keyBytes, "AES")
    }

    // ------------------------------------------------------------------
    // Persistence
    // ------------------------------------------------------------------

    @Synchronized
    private fun persist(entries: List<VaultEntry>) {
        val plain = serializeEntries(entries).toByteArray(Charsets.UTF_8)
        val blob = encryptWithKey(getOrCreateMasterKey(), plain)
        writeAtomically(blob)
        _entries.value = entries
    }

    /**
     * Recovery path for an undecryptable vault: copies the corrupted file to a
     * single `vault_corrupted.bak` (overwritten, so backups never accumulate
     * endlessly), deletes the active vault file, and unlocks with an empty
     * vault. Returns true on success.
     *
     * The original vault file is only deleted AFTER the backup copy exists,
     * is fully readable and matches the original byte length — a failed copy
     * returns false and leaves the vault file untouched (fail closed, never
     * destroy the only copy).
     */
    @Synchronized
    fun resetVaultWithBackup(): Boolean {
        if (vaultFile.exists()) {
            val backup = File(
                context.filesDir,
                "vault_corrupted_${System.currentTimeMillis()}.bak"
            )
            try {
                vaultFile.copyTo(backup, overwrite = false)
            } catch (e: Exception) {
                return false
            }
            if (!(backup.exists() && backup.length() == vaultFile.length() && backup.canRead())) {
                return false
            }
            if (!vaultFile.delete()) return false
        }
        _entries.value = emptyList()
        _isUnlockedState.value = true
        return true
    }

    /**
     * Atomic vault write: write `vault_encrypted.bin.tmp`, fsync, then rename
     * over the real file. The existing vault file is never deleted first — a
     * crash mid-write can therefore never destroy the only copy.
     */
    @Synchronized
    private fun writeAtomically(blob: ByteArray) {
        val tmp = File(context.filesDir, "$VAULT_FILE.tmp")
        java.io.FileOutputStream(tmp).use { out ->
            out.write(blob)
            out.fd.sync()
        }
        try {
            java.nio.file.Files.move(
                tmp.toPath(),
                vaultFile.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE
            )
        } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
            // Non-atomic filesystem: plain replace, still never deleting first.
            java.nio.file.Files.move(
                tmp.toPath(),
                vaultFile.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private fun newId(): String =
        java.util.UUID.randomUUID().toString()

    /**
     * Keeps the richer label when updating: an incoming label beats a blank one
     * or one that was derived from the package name (e.g. "Katana" from
     * "com.facebook.katana"), but a real friendly name ("Facebook") is never
     * downgraded.
     */
    private fun betterAppLabel(existing: String?, incoming: String, packageName: String): String {
        if (existing.isNullOrBlank()) return incoming
        val suffix = packageName.substringAfterLast('.')
        return if (existing.equals(suffix, ignoreCase = true)) incoming else existing
    }

    private fun serializeEntries(entries: List<VaultEntry>): String {
        val array = JSONArray()
        entries.forEach { e ->
            array.put(
                JSONObject()
                    .put("id", e.id)
                    .put("appLabel", e.appLabel)
                    .put("packageName", e.packageName)
                    .put("username", e.username)
                    .put("password", e.password)
                    .put("notes", e.notes)
                    .put("createdAt", e.createdAt)
            )
        }
        return array.toString()
    }

    private fun parseEntries(json: String): List<VaultEntry> {
        if (json.isBlank()) return emptyList()
        val array = JSONArray(json)
        return buildList {
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                add(
                    VaultEntry(
                        id = o.optString("id", newId()),
                        appLabel = o.optString("appLabel"),
                        packageName = o.optString("packageName"),
                        username = o.optString("username"),
                        password = o.optString("password"),
                        notes = o.optString("notes"),
                        createdAt = o.optLong("createdAt", System.currentTimeMillis())
                    )
                )
            }
        }
    }
}
