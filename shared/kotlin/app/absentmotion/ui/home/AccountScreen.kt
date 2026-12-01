package app.absentmotion.ui.home

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.absentmotion.R
import app.absentmotion.library.AccountBackupManager
import app.absentmotion.library.ProjectInfo
import app.absentmotion.platform.DialogStatusBarIcons
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.Toast
import app.absentmotion.platform.folderLabel
import app.absentmotion.platform.rememberFolderPicker
import app.absentmotion.platform.sheetDialogProperties
import app.absentmotion.ui.editor.PhoneScreen
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AccountScreen(
    projects: List<ProjectInfo>,
    onRestored: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember(context) { AccountBackupManager(context) }

    var currentUser by remember { mutableStateOf(manager.current()) }
    var authSignUp by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var authError by remember { mutableStateOf<String?>(null) }

    var treeUri by remember { mutableStateOf(manager.persistedTreeUri()) }
    var backedIds by remember { mutableStateOf(manager.backedProjects().toSet()) }
    val eligible = remember(projects) { projects.filter { !it.damaged } }
    var selected by remember(eligible) { mutableStateOf(emptySet<String>()) }
    var busy by remember { mutableStateOf(false) }

    val pickFolder = rememberFolderPicker(treeUri?.toString(), "Choose Backup Folder") { picked ->
        val parsed = runCatching { Uri.parse(picked) }.getOrNull() ?: return@rememberFolderPicker
        runCatching { manager.persistTreeUri(parsed) }
        treeUri = parsed
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Am.HomeInk,
        unfocusedTextColor = Am.HomeInk,
        focusedBorderColor = Am.Navy,
        unfocusedBorderColor = Am.HomeLine,
        focusedLabelColor = Am.Navy,
        unfocusedLabelColor = Am.HomeMid,
    )
    val cardShape = RoundedCornerShape(12.dp)
    val wide = app.absentmotion.ui.adaptive.LocalAdaptiveSpace.current?.wide == true

    Dialog(onClose, sheetDialogProperties()) {
        PhoneScreen {
            DialogStatusBarIcons(darkIcons = Am.Card.luminance() > 0.5f)
            Column(Modifier.fillMaxSize().background(Am.SheetBg).navigationBarsPadding()) {
                TitleBar("Account & Backup", HomeIcons.Close, stringResource(R.string.action_close), onClose)
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = if (wide) 28.dp else 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(Am.Card)
                            .border(0.7.dp, Am.HomeLine, cardShape)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (currentUser == null) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ModeChip("Log In", !authSignUp, Modifier.weight(1f)) {
                                    authSignUp = false
                                    authError = null
                                }
                                ModeChip("Sign Up", authSignUp, Modifier.weight(1f)) {
                                    authSignUp = true
                                    authError = null
                                }
                            }
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it; authError = null },
                                label = { Text("Username") },
                                singleLine = true,
                                colors = fieldColors,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it; authError = null },
                                label = { Text("Password") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                colors = fieldColors,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            authError?.let { msg ->
                                Text(msg, color = Am.Warning, fontSize = 12.sp)
                            }
                            Button(
                                onClick = {
                                    val clean = username.trim()
                                    val ok = if (authSignUp) manager.signUp(clean, password) else manager.logIn(clean, password)
                                    if (ok) {
                                        currentUser = manager.current()
                                        password = ""
                                        authError = null
                                        Toast.makeText(context, "Signed in as $clean", Toast.LENGTH_SHORT).show()
                                    } else {
                                        authError = if (authSignUp) {
                                            "Enter a new username and non-empty password."
                                        } else {
                                            "Invalid username or password."
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Am.Navy, contentColor = Am.OnNavy),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(if (authSignUp) "Create Account" else "Log In")
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Box(
                                    Modifier.size(44.dp).clip(CircleShape).background(Am.Navy),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(manager.badge(), color = Am.OnNavy, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(currentUser.orEmpty(), color = Am.HomeInk, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                    Text("Local backup account active", color = Am.HomeMid, fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = {
                                        manager.signOut()
                                        currentUser = null
                                    },
                                ) {
                                    Text("Sign Out", color = Am.Navy)
                                }
                            }
                        }
                    }

                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(Am.Card)
                            .border(0.7.dp, Am.HomeLine, cardShape)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Backup Folder", color = Am.Navy, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            treeUri?.let { folderLabel(context, it.toString()) } ?: "No backup folder chosen yet",
                            color = Am.HomeMid,
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = pickFolder, enabled = !busy, modifier = Modifier.weight(1f)) {
                                Text("Choose Folder", color = Am.Navy)
                            }
                            Button(
                                onClick = {
                                    val target = treeUri ?: return@Button
                                    busy = true
                                    scope.launch {
                                        val count = withContext(Dispatchers.IO) { manager.restoreAll(target) }
                                        busy = false
                                        if (count > 0) {
                                            onRestored()
                                            Toast.makeText(context, "Restored $count project(s)", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "No .dxabak backups found", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                enabled = treeUri != null && !busy,
                                colors = ButtonDefaults.buttonColors(containerColor = Am.Navy, contentColor = Am.OnNavy),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Restore All")
                            }
                        }
                    }

                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(Am.Card)
                            .border(0.7.dp, Am.HomeLine, cardShape)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("Selective Backup", color = Am.Navy, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            if (eligible.isNotEmpty()) {
                                val allChosen = selected.size == eligible.size
                                Text(
                                    if (allChosen) "Clear" else "Select All",
                                    color = Am.Navy,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            selected = if (allChosen) emptySet() else eligible.mapTo(LinkedHashSet()) { it.id }
                                        }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }

                        if (eligible.isEmpty()) {
                            Text("No projects available to back up.", color = Am.HomeMid, fontSize = 13.sp)
                        } else {
                            eligible.forEach { project ->
                                val isSelected = project.id in selected
                                val isBacked = project.id in backedIds
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            selected = if (isSelected) selected - project.id else selected + project.id
                                        }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = { checked ->
                                            selected = if (checked) selected + project.id else selected - project.id
                                        },
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            project.title,
                                            color = Am.HomeInk,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "${project.width}x${project.height} · ${project.fps} fps",
                                            color = Am.HomeMid,
                                            fontSize = 12.sp,
                                        )
                                    }
                                    if (isBacked) {
                                        Text(
                                            "Backed up",
                                            color = Am.Navy,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Am.SheetBg)
                                                .padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            }
                        }

                        if (currentUser == null) {
                            Text("Sign in above to back up projects.", color = Am.HomeMid, fontSize = 12.sp)
                        } else if (treeUri == null) {
                            Text("Choose a backup folder above before backing up.", color = Am.HomeMid, fontSize = 12.sp)
                        }

                        Button(
                            onClick = {
                                val target = treeUri ?: return@Button
                                val ids = selected.toList()
                                busy = true
                                scope.launch {
                                    val done = withContext(Dispatchers.IO) {
                                        ids.count { id -> manager.backupProject(id, target) }
                                    }
                                    backedIds = manager.backedProjects().toSet()
                                    selected = emptySet()
                                    busy = false
                                    Toast.makeText(context, "Backed up $done of ${ids.size} project(s)", Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = currentUser != null && treeUri != null && selected.isNotEmpty() && !busy,
                            colors = ButtonDefaults.buttonColors(containerColor = Am.Navy, contentColor = Am.OnNavy),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Back Up Selected (${selected.size})")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier
            .height(36.dp)
            .clip(shape)
            .background(if (selected) Am.Navy else Color.Transparent)
            .border(1.dp, if (selected) Am.Navy else Am.HomeLine, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) Am.OnNavy else Am.HomeInk, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}
