package com.nexo.transvideo.core.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

object NexoShapes {
    val Card = RoundedCornerShape(12.dp)
    val Preview = RoundedCornerShape(10.dp)
    val PrimaryCta = RoundedCornerShape(16.dp)
    val Pill = RoundedCornerShape(999.dp)
    val Clip = RoundedCornerShape(5.dp)
    val Control = RoundedCornerShape(10.dp)
    val Sheet = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)

    val MaterialShapes = Shapes(
        extraSmall = RoundedCornerShape(5.dp),
        small = RoundedCornerShape(10.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
        extraLarge = RoundedCornerShape(20.dp),
    )
}
