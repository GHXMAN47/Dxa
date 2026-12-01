package app.absentmotion.ui.home

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.ui.theme.Am
import java.io.File

@Composable
fun FeedbackDialog(onDismiss: () -> Unit) {
    var category by remember { mutableStateOf("Bug Report") }
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var includeDevice by remember { mutableStateOf(true) }
    val context = LocalContext.current
    val categories = listOf("Bug Report", "Effect Suggestion", "Feature Request")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Feedback", color = Am.OnDark) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    categories.forEach { c ->
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(selected = category == c, onClick = { category = c })
                            Text(c, color = Am.OnDark, fontSize = 12.sp)
                        }
                    }
                }
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(checked = includeDevice, onCheckedChange = { includeDevice = it })
                    Text("Include device & app version", color = Am.OnDark, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val device = if (includeDevice) "\n\nDevice: ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}" else ""
                val body = "$description$device"
                // save offline copy
                runCatching {
                    val dir = File(context.filesDir, "feedback").apply { mkdirs() }
                    File(dir, "${System.currentTimeMillis()}.txt").writeText("$category\n$title\n$body")
                }
                val url = "https://github.com/absentmotion/Dxa/issues/new?title=${Uri.encode(title)}&body=${Uri.encode(body)}&labels=${Uri.encode(category)}"
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                android.widget.Toast.makeText(context, "Thank you for your feedback!", android.widget.Toast.LENGTH_SHORT).show()
                onDismiss()
            }) { Text("Submit") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Am.Card,
    )
}