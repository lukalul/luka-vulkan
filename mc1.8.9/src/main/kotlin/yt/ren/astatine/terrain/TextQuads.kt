package yt.ren.astatine.terrain

/** luka (2026-12-02): quads for Native.terrainSnapshotExtras, 22 floats each (see terrain_natives.cpp). */
class TextQuads {
    var data = FloatArray(22 * 64)
    var count = 0

    fun clear() {
        count = 0
    }

    fun add(px: FloatArray, py: FloatArray, pz: FloatArray, u: FloatArray, v: FloatArray, abgr: Int, index: Int) {
        if ((count + 1) * 22 > data.size) data = data.copyOf(data.size * 2)
        var at = count * 22
        for (i in 0 until 4) {
            data[at++] = px[i]
            data[at++] = py[i]
            data[at++] = pz[i]
        }
        for (i in 0 until 4) {
            data[at++] = u[i]
            data[at++] = v[i]
        }
        // only the low 24 bits: with alpha in them some colours would be NaN patterns, which need not survive a float
        data[at++] = java.lang.Float.intBitsToFloat(abgr and 0xFFFFFF)
        data[at] = java.lang.Float.intBitsToFloat(index)
        count++
    }
}
