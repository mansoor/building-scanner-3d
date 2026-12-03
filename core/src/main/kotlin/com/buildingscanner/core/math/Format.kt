package com.buildingscanner.core.math

import java.util.Locale

/** Formats with a fixed number of decimals and a dot, whatever the device language is. */
fun Float.fmt(decimals: Int = 2): String = String.format(Locale.US, "%.${decimals}f", this)

const val SQFT_PER_SQM = 10.7639f
const val FT_PER_M = 3.28084f

/** "12.5 m² (135 sq ft)" */
fun areaText(sqm: Float): String = "${sqm.fmt(1)} m² (${(sqm * SQFT_PER_SQM).fmt(0)} sq ft)"

/** "2.60 m (8.5 ft)" */
fun lengthText(m: Float): String = "${m.fmt(2)} m (${(m * FT_PER_M).fmt(1)} ft)"
