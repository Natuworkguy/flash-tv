package dev.flashproject.tv

import android.graphics.Bitmap
import android.graphics.Color
import org.json.JSONObject

internal data class FlashScene(val id: String, val title: String, val bitmap: Bitmap) {
    companion object {
        fun decode(scene: JSONObject): FlashScene {
            val w = scene.getInt("width")
            val h = scene.getInt("height")
            require(w in 1..2048 && h in 1..2048)
            val palette = scene.getJSONArray("palette")
            val colors = IntArray(palette.length()) { Color.parseColor(palette.getString(it)) }
            val pixels = scene.getJSONArray("pixels")
            require(pixels.length() == w * h)
            val bitmap = Bitmap.createBitmap(IntArray(w * h) { colors[pixels.getInt(it)] }, w, h, Bitmap.Config.ARGB_8888)
            return FlashScene(scene.getString("name"), scene.getString("title"), bitmap)
        }
    }
}
