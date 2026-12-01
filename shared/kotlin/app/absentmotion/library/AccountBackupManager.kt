package app.absentmotion.library

import app.absentmotion.platform.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

class AccountBackupManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("account_backup", Context.MODE_PRIVATE)
    private val root = context.filesDir

    data class Account(val username: String, val passwordHash: String)

    fun signUp(username: String, password: String): Boolean {
        if (username.isBlank() || password.isBlank()) return false
        if (prefs.contains("user_$username")) return false
        prefs.edit().putString("user_$username", hash(password)).putString("current", username).apply()
        return true
    }

    fun logIn(username: String, password: String): Boolean {
        val stored = prefs.getString("user_$username", null) ?: return false
        if (stored != hash(password)) return false
        prefs.edit().putString("current", username).apply()
        return true
    }

    fun current(): String? = prefs.getString("current", null)

    fun signOut() { prefs.edit().remove("current").apply() }

    fun badge(): String = current()?.take(2)?.uppercase() ?: "?"

    private fun hash(p: String): String {
        val d = MessageDigest.getInstance("SHA-256")
        return d.digest(p.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun persistedTreeUri(): Uri? = prefs.getString("tree_uri", null)?.let(Uri::parse)

    fun persistTreeUri(uri: Uri) {
        prefs.edit().putString("tree_uri", uri.toString()).apply()
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    fun backupProject(projectId: String, treeUri: Uri): Boolean {
        return runCatching {
            val projectFile = File(root, "projects/$projectId.xml")
            if (!projectFile.exists()) return false
            val outName = "$projectId.dxabak"
            val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val treeDocumentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocumentId)
            val docUri = DocumentsContract.createDocument(context.contentResolver, treeDocumentUri, "application/octet-stream", outName) ?: return false
            context.contentResolver.openOutputStream(docUri)?.use { out ->
                java.util.zip.ZipOutputStream(out).use { zip ->
                    zip.putNextEntry(java.util.zip.ZipEntry("$projectId.xml"))
                    FileInputStream(projectFile).copyTo(zip)
                    zip.closeEntry()
                    val idx = JSONObject().put("id", projectId).put("backed", System.currentTimeMillis())
                    zip.putNextEntry(java.util.zip.ZipEntry("index.json"))
                    zip.write(idx.toString().toByteArray())
                    zip.closeEntry()
                }
            }
            val arr = JSONArray(prefs.getString("backed", "[]"))
            if ((0 until arr.length()).none { arr.optString(it) == projectId }) arr.put(projectId)
            prefs.edit().putString("backed", arr.toString()).apply()
            true
        }.getOrDefault(false)
    }

    fun backedProjects(): List<String> {
        val arr = JSONArray(prefs.getString("backed", "[]"))
        return (0 until arr.length()).map { arr.optString(it) }
    }

    fun restoreAll(treeUri: Uri): Int {
        val resolver = context.contentResolver
        val treeDocumentId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return 0
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocumentId)
        val backups = mutableListOf<Uri>()
        runCatching {
            resolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameColumn).orEmpty()
                    if (!name.endsWith(".dxabak")) continue
                    val documentId = cursor.getString(idColumn) ?: continue
                    backups.add(DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId))
                }
            }
        }
        var restored = 0
        for (uri in backups) {
            runCatching {
                resolver.openInputStream(uri)?.use { input ->
                    java.util.zip.ZipInputStream(input).use { zip ->
                        var e = zip.nextEntry
                        while (e != null) {
                            if (e.name.endsWith(".xml")) {
                                val id = e.name.removeSuffix(".xml")
                                val out = File(root, "projects/$id.xml").apply { parentFile?.mkdirs() }
                                FileOutputStream(out).use { zip.copyTo(it) }
                                restored++
                            }
                            zip.closeEntry()
                            e = zip.nextEntry
                        }
                    }
                }
            }
        }
        return restored
    }
}