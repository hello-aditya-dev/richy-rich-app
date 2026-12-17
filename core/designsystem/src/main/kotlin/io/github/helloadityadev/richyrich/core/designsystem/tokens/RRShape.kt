package io.github.helloadityadev.richyrich.core.designsystem.tokens

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * PROPOSAL tokens (S-004). Spacing on a 4 dp grid; shapes are generous
 * and confident (the FOMO-reference quality) without novelty for its own
 * sake; motion budget is deliberately tight — springs in the 150–350 ms
 * envelope, no shader effects in the MVP (P-06 device budget).
 */
object RRShape {
    val Small = RoundedCornerShape(10.dp)
    val Medium = RoundedCornerShape(16.dp)
    val Large = RoundedCornerShape(24.dp)
    val Pill = RoundedCornerShape(percent = 50)

    val Shapes =
        Shapes(
            extraSmall = Small,
            small = Small,
            medium = Medium,
            large = Large,
            extraLarge = Large,
        )
}

object RRSpacing {
    val Xs = 4.dp
    val Sm = 8.dp
    val Md = 12.dp
    val Lg = 16.dp
    val Xl = 24.dp
    val XXl = 32.dp
    val Screen = 20.dp // horizontal screen padding
}

object RRMotion {
    /** Motion envelope (ms): every animated transition fits inside. */
    const val TAP = 120
    const val REVEAL = 220
    const val SHEET = 300
    const val MAX = 350

    /** Reduced-motion accessibility: content changes without movement. */
    const val REDUCED = 0
}
