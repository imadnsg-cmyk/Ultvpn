package com.imad.library

/**
 * Region metadata, emoji flags, and Syria-nearest routing tiers bundled inside Imadlibrary.
 */
object ImadRegions {
    data class RegionInfo(val name: String, val flag: String)

    val REGIONS: Map<String, RegionInfo> = mapOf(
        "US" to RegionInfo("United States", "🇺🇸"),
        "DE" to RegionInfo("Germany", "🇩🇪"),
        "GB" to RegionInfo("United Kingdom", "🇬🇧"),
        "CA" to RegionInfo("Canada", "🇨🇦"),
        "NL" to RegionInfo("Netherlands", "🇳🇱"),
        "PL" to RegionInfo("Poland", "🇵🇱"),
        "ES" to RegionInfo("Spain", "🇪🇸"),
        "IN" to RegionInfo("India", "🇮🇳"),
        "SE" to RegionInfo("Sweden", "🇸🇪"),
        "SG" to RegionInfo("Singapore", "🇸🇬"),
        "RS" to RegionInfo("Serbia", "🇷🇸"),
        "IT" to RegionInfo("Italy", "🇮🇹"),
        "JP" to RegionInfo("Japan", "🇯🇵"),
        "FR" to RegionInfo("France", "🇫🇷"),
        "AT" to RegionInfo("Austria", "🇦🇹"),
        "BE" to RegionInfo("Belgium", "🇧🇪"),
        "CH" to RegionInfo("Switzerland", "🇨🇭"),
        "NO" to RegionInfo("Norway", "🇳🇴"),
        "IE" to RegionInfo("Ireland", "🇮🇪"),
        "LT" to RegionInfo("Lithuania", "🇱🇹"),
        "AU" to RegionInfo("Australia", "🇦🇺"),
        "DK" to RegionInfo("Denmark", "🇩🇰"),
        "CZ" to RegionInfo("Czechia", "🇨🇿"),
        "RO" to RegionInfo("Romania", "🇷🇴"),
        "ID" to RegionInfo("Indonesia", "🇮🇩"),
        "FI" to RegionInfo("Finland", "🇫🇮"),
    )

    fun regionName(code: String): String =
        if (code.isBlank()) "Fastest Auto" else REGIONS[code.uppercase()]?.name ?: code.uppercase()

    fun regionFlag(code: String): String =
        if (code.isBlank()) "⚡" else REGIONS[code.uppercase()]?.flag ?: "🌐"

    fun regionDistanceTierForSyria(region: String): Int = when (region.uppercase()) {
        "IT", "RS", "RO", "AT" -> 0
        "DE", "CZ", "CH", "FR", "NL" -> 1
        "ES", "PL", "BE", "DK" -> 2
        "GB", "NO", "SE", "FI", "IE", "LT" -> 3
        else -> 4
    }
}
