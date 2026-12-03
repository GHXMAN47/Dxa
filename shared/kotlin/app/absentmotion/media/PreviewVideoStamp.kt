package app.absentmotion.media

import app.absentmotion.model.Scene

internal data class PreviewVideoStamp(val scene: Scene, val timeMs: Int, val playing: Boolean, val uri: String? = null, val exact: Boolean = true) {
    fun matches(scene: Scene, timeMs: Int, playing: Boolean): Boolean =
        exact && this.scene == scene && if (playing) this.playing || this.timeMs == timeMs else this.timeMs == timeMs
}
