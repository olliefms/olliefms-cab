package org.olliefms.cab.core

import java.time.Duration
import java.time.Instant
import org.olliefms.sdk.models.FacilityTip

/** What drivers say of a place, as shown: with how far to trust it. */
data class Tip(
    val hazard: Boolean,
    val text: String,
    val trust: String,
    /** The spot itself, as a link that map and GPS apps open. */
    val geo: String? = null,
)

/** "Backing: tight. Use the far gate." and "Confirmed 3 days ago". */
fun FacilityTip.shown(now: Instant): Tip {
    val label = topic.words().replaceFirstChar { it.uppercase() }
    val said = listOfNotNull(answer?.words(), text).filter { it.isNotBlank() }.joinToString(". ")
    val days = lastConfirmedAt.instant()?.let { Duration.between(it, now).toDays() }
    val confirmed = when {
        days == null -> null
        days < 1 -> "confirmed today"
        days == 1L -> "confirmed yesterday"
        else -> "confirmed $days days ago"
    }
    val doubt = status.takeIf { it != "current" }
    return Tip(
        topic == "hazard",
        if (said.isEmpty()) label else "$label: $said",
        listOfNotNull(doubt, confirmed).joinToString(", ").replaceFirstChar { it.uppercase() },
        place?.let { "geo:${it.lat},${it.lng}?q=${it.lat},${it.lng}(${label.replace(" ", "%20")})" },
    )
}

private fun String.words() = replace('_', ' ')
