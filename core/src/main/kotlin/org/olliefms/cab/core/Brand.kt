package org.olliefms.cab.core

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** A button's colour and that of the words on it, as 0xRRGGBB. */
data class MainColor(val back: Int, val ink: Int)

/**
 * The company's own [color], such as "#1f6f43", made lighter or darker, in the
 * same hue, until a button of it stands out from [ground]. Null when there is none.
 */
fun mainColor(color: String?, ground: Int): MainColor? {
    val own = color?.let(HEX::matchEntire)?.groupValues?.get(1)?.toInt(16) ?: return null
    val to = if (light(ground) < 0.18) 1.0 else 0.0
    val back = (0..STEPS).firstNotNullOf { step -> own.lit(to, step / STEPS.toDouble()).takeIf { step == STEPS || contrast(it, ground) >= CLEAR } }
    return MainColor(back, if (contrast(back, WHITE) >= contrast(back, BLACK)) WHITE else BLACK)
}

/** What the company's palette gives the screens, each as 0xRRGGBB. */
data class CompanyColors(
    val background: Int, val surface: Int, val text: Int, val textMuted: Int, val border: Int, val control: Int,
    val button: Int, val onButton: Int, val accent: Int,
    val nav: Int, val onNav: Int, val navActive: Int, val onNavActive: Int,
)

/**
 * The company's colours by [day] or at night, worked out by the server for a screen read at arm's length.
 * Null without them, and when any is missing or could not be read: [good] and [warn], the app's own on the page and,
 * at night's, on the menu, are measured too.
 */
fun companyColors(palette: TabletSelf.Palette?, day: Boolean, good: Int, warn: Int, navGood: Int, navWarn: Int): CompanyColors? {
    val named = palette?.tablet?.let { if (day) it.light else it.dark } ?: return null
    fun of(name: String) = named[name]?.let(HEX::matchEntire)?.groupValues?.get(1)?.toInt(16)
    val c = CompanyColors(
        of("background") ?: return null, of("surface") ?: return null, of("text") ?: return null, of("textMuted") ?: return null,
        of("border") ?: return null, of("control") ?: return null, of("button") ?: return null, of("onButton") ?: return null,
        of("accent") ?: return null, of("nav") ?: return null, of("onNav") ?: return null, of("navActive") ?: return null,
        of("onNavActive") ?: return null,
    )
    val grounds = listOf(c.background, c.surface)
    val reads = grounds.all { ground ->
        contrast(c.text, ground) >= 12 && listOf(c.textMuted, good, warn).all { contrast(it, ground) >= 6 } &&
            listOf(c.accent, c.control).all { contrast(it, ground) >= CLEAR } && contrast(c.border, ground) >= 1.5 && contrast(c.button, ground) >= 1.25
    } && contrast(c.navActive, c.nav) >= CLEAR && contrast(c.onButton, c.button) >= 4.5 && contrast(c.onNav, c.nav) >= 7 && contrast(c.onNavActive, c.navActive) >= 7 &&
        listOf(navGood, navWarn).all { contrast(it, c.nav) >= 4.5 }
    // Night stays dark, and day light enough for the sun.
    val lit = if (day) light(c.background) >= 0.9 && light(c.surface) >= 0.75 else light(c.background) <= 0.01 && light(c.surface) <= 0.025 && light(c.nav) <= 0.025
    return c.takeIf { reads && lit }
}

/** From 1, the same, to 21, black on white, as WCAG counts it. */
fun contrast(a: Int, b: Int): Double {
    val (low, high) = listOf(light(a), light(b)).sorted()
    return (high + 0.05) / (low + 0.05)
}

/** How light a colour is, 0 to 1. */
fun light(color: Int): Double {
    fun part(shift: Int): Double {
        val v = (color shr shift and 0xFF) / 255.0
        return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * part(16) + 0.7152 * part(8) + 0.0722 * part(0)
}

// Its lightness, as HSL has it, moved a share of the way to 0 or 1, with hue and saturation as they were.
private fun Int.lit(to: Double, share: Double): Int {
    if (share == 0.0) return this
    val parts = listOf(16, 8, 0).map { (this shr it and 0xFF) / 255.0 }
    val middle = (parts.max() + parts.min()) / 2
    val next = middle + (to - middle) * share
    fun room(at: Double) = 1 - abs(2 * at - 1)
    val stretch = if (room(middle) == 0.0) 0.0 else room(next) / room(middle)
    return parts.fold(0) { all, part -> (all shl 8) or ((next + (part - middle) * stretch) * 255).roundToInt().coerceIn(0, 255) }
}

private val HEX = Regex("#([0-9a-fA-F]{6})")
private const val WHITE = 0xFFFFFF
private const val BLACK = 0x000000
private const val STEPS = 20
// What WCAG asks of a button's shape. The words on it always have 4.5, as black or white has on any colour.
private const val CLEAR = 3.0
