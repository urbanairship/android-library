package com.urbanairship.android.layout.model

import com.urbanairship.android.layout.property.Border
import com.urbanairship.android.layout.property.Color
import com.urbanairship.android.layout.property.Shadow

internal data class Background(
    val color: Color?,
    val border: Border?,
    val shadow: Shadow.BoxShadow? = null
)
