package com.example.pococam

import android.graphics.ColorMatrix

/**
 * Filter warna terinspirasi gaya "Leica Authentic / Vibrant" di kamera Xiaomi.
 * Ini pendekatan software (saturasi, kontras, kehangatan, vignette), bukan lensa Leica asli.
 */
enum class Look(
    val label: String,
    private val saturation: Float,
    private val contrast: Float,
    private val warmth: Float,
    val vignette: Float
) {
    NATURAL("Alami", 1f, 1f, 0f, 0f),
    AUTHENTIC("Autentik", 0.88f, 1.12f, 0.03f, 0.35f),
    VIBRANT("Vivid", 1.35f, 1.10f, 0f, 0.15f),
    WARM("Hangat", 1.05f, 1.05f, 0.09f, 0.10f),
    MONO("Hitam Putih", 0f, 1.20f, 0f, 0.30f);

    /** Null berarti tanpa filter. */
    fun colorMatrix(): ColorMatrix? {
        if (this == NATURAL) return null

        val result = ColorMatrix()
        result.setSaturation(saturation)

        val t = 128f * (1f - contrast)
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, t,
                0f, contrast, 0f, 0f, t,
                0f, 0f, contrast, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        )
        result.postConcat(contrastMatrix)

        val warmMatrix = ColorMatrix(
            floatArrayOf(
                1f + warmth, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                0f, 0f, 1f - warmth, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        result.postConcat(warmMatrix)
        return result
    }
}
