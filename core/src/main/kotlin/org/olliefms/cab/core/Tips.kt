package org.olliefms.cab.core

import java.time.Duration
import java.time.Instant
import org.olliefms.sdk.models.FacilityTip

/** What drivers say of a place, as shown: with how far to trust it. */
data class Tip(val hazard: Boolean, val text: String, val trust: String)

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
    return Tip(topic == "hazard", "$label: $said", listOfNotNull(doubt, confirmed).joinToString(", ").replaceFirstChar { it.uppercase() })
}

private fun String.words() = replace('_', ' ')
