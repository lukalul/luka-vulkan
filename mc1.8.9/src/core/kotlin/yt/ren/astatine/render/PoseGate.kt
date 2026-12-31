package yt.ren.astatine.render

/**
 * luka: open while a body is being recorded (render/poses.h). What a recording cannot hold (vertices sent one by one, lights,
 * another target) says so here, and that body is drawn the plain way instead.
 */
object PoseGate {
    @JvmField
    var recording = false

    @JvmField
    var refused = false

    /** What was drawn, in order: the same number means the same parts. */
    @JvmField
    var parts = 0L

    @JvmStatic
    fun touch() {
        if (recording) refused = true
    }
}
