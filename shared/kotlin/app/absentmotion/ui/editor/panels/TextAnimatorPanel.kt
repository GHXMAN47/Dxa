package app.absentmotion.ui.editor.panels

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.absentmotion.editor.EditorState
import app.absentmotion.ui.theme.Am

@Composable
fun TextAnimatorPanel(state: EditorState, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Column(modifier) {
        androidx.compose.material3.Button(onClick = { state.textPresetBrowserOpen = true }) {
            Text("Presets")
        }
    }
}