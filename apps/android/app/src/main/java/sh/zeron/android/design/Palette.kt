package sh.zeron.android.design

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import uniffi.zeron_core.ColorRole

class TranscriptPalette(dark: Boolean, scheme: ColorScheme) {
    private val colors = IntArray(ColorRole.entries.size)

    val background: Int = scheme.background.toArgb()

    operator fun get(role: ColorRole): Int = colors[role.ordinal]

    init {
        fun c(light: Long, darkHex: Long, alpha: Float = 1f): Int {
            val base = Color(if (dark) darkHex or 0xFF000000 else light or 0xFF000000)
            return base.copy(alpha = alpha).toArgb()
        }
        fun w(lightAlpha: Float, darkAlpha: Float): Int =
            if (dark) Color.White.copy(alpha = darkAlpha).toArgb() else Color.Black.copy(alpha = lightAlpha).toArgb()
        val accent = scheme.primary
        for (role in ColorRole.entries) {
            colors[role.ordinal] = when (role) {
                ColorRole.TEXT -> scheme.onSurface.toArgb()
                ColorRole.TEXT_SECONDARY -> c(0x544B70, 0xC9C5D6)
                ColorRole.TEXT_TERTIARY -> c(0x8A7FA8, 0x8B869E)
                ColorRole.LINK, ColorRole.ACCENT -> accent.toArgb()
                ColorRole.DANGER -> c(0xB3261E, 0xFF6767)
                ColorRole.SUCCESS -> c(0x15803D, 0x34D399)
                ColorRole.WARNING -> c(0xA16207, 0xFACC15)
                ColorRole.INLINE_CODE_TEXT -> c(0x6F4BB8, 0xC4A5FF)
                ColorRole.INLINE_CODE_BACKGROUND -> c(0xE8E2F5, 0x1A1426)
                ColorRole.CODE_TEXT -> c(0x2D2640, 0xEDECEE)
                ColorRole.CODE_BACKGROUND -> c(0xFBF9FD, 0x0D0B14)
                ColorRole.CODE_BORDER -> c(0xE2D8F5, 0x2D2640)
                ColorRole.QUOTE_BAR -> accent.copy(alpha = 0.45f).toArgb()
                ColorRole.RULE -> c(0xE2D8F5, 0x2D2640)
                ColorRole.TABLE_BORDER -> c(0xE2D8F5, 0x2D2640)
                ColorRole.TABLE_HEADER_BACKGROUND -> c(0xEFEAF8, 0x130F1D)
                ColorRole.USER_BUBBLE -> scheme.surfaceContainerHigh.toArgb()
                ColorRole.CHIP_BACKGROUND -> c(0xE8E2F5, 0x1D172C)
                ColorRole.SYNTAX_KEYWORD -> c(0x6F4BB8, 0xA277FF)
                ColorRole.SYNTAX_STRING -> c(0x8B5CF6, 0xC4A5FF)
                ColorRole.SYNTAX_COMMENT -> c(0x8A80A0, 0x6E6580)
                ColorRole.SYNTAX_NUMBER, ColorRole.SYNTAX_CONSTANT -> c(0x8B5CF6, 0xC4A5FF)
                ColorRole.SYNTAX_FUNCTION -> c(0x6F4BB8, 0xC4A5FF)
                ColorRole.SYNTAX_TYPE -> c(0x8B5CF6, 0xC4A5FF)
                ColorRole.SYNTAX_VARIABLE -> c(0x2D2640, 0xEDECEE)
                ColorRole.SYNTAX_PROPERTY -> c(0x4A4062, 0xC9C5D6)
                ColorRole.SYNTAX_OPERATOR, ColorRole.SYNTAX_PUNCTUATION -> c(0x4A4062, 0xC9C5D6)
                ColorRole.SYNTAX_TAG -> c(0x7C5CFF, 0x7C5CFF)
                ColorRole.SYNTAX_ATTRIBUTE -> c(0x6F4BB8, 0xA277FF)
                ColorRole.SYNTAX_ESCAPE -> c(0x7C5CFF, 0xA277FF)
                ColorRole.TEXT_FAINT -> c(0x8A7FA8, 0x8B869E)
                ColorRole.DANGER_WASH -> if (dark) Color(0xFFFF6767).copy(alpha = 0.12f).toArgb() else Color(0xFFB3261E).copy(alpha = 0.08f).toArgb()
                ColorRole.DANGER_SOFT -> c(0xB3261E, 0xFF9A9A)
                ColorRole.TEXT_SOFT -> c(0x2D2640, 0xEDECEE, 0.85f)
                ColorRole.TOOL_RAIL -> w(0.162f, 0.12f)
                ColorRole.TOOL_BADGE -> w(0.06f, 0.06f)
                ColorRole.TOOL_WELL -> if (dark) Color.Black.copy(alpha = 0.16f).toArgb() else Color.White.copy(alpha = 0.16f).toArgb()
                ColorRole.AGENT_CARD -> w(0.03f, 0.03f)
                ColorRole.AGENT_CARD_BORDER -> w(0.0945f, 0.07f)
                ColorRole.AGENT_TILE -> w(0.08f, 0.08f)
                ColorRole.DIFF_ADD_WASH -> c(0x7C5CFF, 0xA277FF, 0.12f)
                ColorRole.DIFF_DEL_WASH -> c(0xB3261E, 0xFF6767, 0.1f)
                ColorRole.DIFF_ADD_BAR -> c(0x7C5CFF, 0xA277FF, 0.55f)
                ColorRole.DIFF_DEL_BAR -> c(0xB3261E, 0xFF6767, 0.55f)
                ColorRole.DIFF_HUNK -> accent.copy(alpha = if (dark) 0.08f else 0.07f).toArgb()
            }
        }
    }
}

object ProjectColors {
    private val light = longArrayOf(0x475569, 0x2563EB, 0x7C3AED, 0xBE123C, 0xA16207, 0x047857, 0x0F766E, 0xC2410C)
    private val dark = longArrayOf(0x94A3B8, 0x93C5FD, 0xC4B5FD, 0xFDA4AF, 0xFCD34D, 0x6EE7B7, 0x5EEAD4, 0xFDBA74)

    fun color(index: Int, isDark: Boolean): Color {
        val table = if (isDark) dark else light
        return Color(table[Math.floorMod(index, table.size)] or 0xFF000000)
    }
}
