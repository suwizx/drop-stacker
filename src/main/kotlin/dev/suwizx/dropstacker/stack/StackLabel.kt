package dev.suwizx.dropstacker.stack

import dev.suwizx.dropstacker.config.DropStackerConfig
import dev.suwizx.dropstacker.config.LabelMode
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.TextColor
import net.minecraft.world.entity.item.ItemEntity

/**
 * Builds the name tag shown on a stacked item entity from [DropStackerConfig.labelFormat].
 *
 * The mod is server-side only — a vanilla client must still see stack counts — so the label rides
 * on the entity's custom name rather than being drawn client-side. That makes every refresh a
 * synced-data write and a packet to every tracking player, so the hot path here is [labelKey]:
 * a cheap scalar that changes exactly when the *rendered text* would change. The mixin only
 * rebuilds the component tree when that key moves.
 *
 * Formats use `{placeholders}` and `&` colour codes (`&a`, `&l`, `&r`, `&#RRGGBB`, `&&` for a
 * literal `&`):
 * - `{count}` total items, `{stacks}` vanilla stacks they fill, `{countColor}` the threshold colour
 * - `{timer}` the rendered [DropStackerConfig.timerFormat], or nothing when no timer is shown
 * - `{time}` remaining `m:ss` (or `∞`), `{timerColor}` its urgency colour
 */
object StackLabel {
    /** [labelKey] value meaning "no label should be shown at all". */
    const val NO_LABEL: Long = Long.MIN_VALUE

    /** Vanilla's `ItemEntity.INFINITE_LIFETIME` sentinel. */
    const val INFINITE_LIFETIME: Int = -32768

    private val TIMER_PLACEHOLDERS = listOf("{timer}", "{time}", "{timerColor}")

    /** Legacy codes that set a colour (and so reset formatting); the rest are formats. */
    private const val COLOR_CODES = "0123456789abcdef"

    private val GREEN_STYLE: Style = Style.EMPTY.withColor(ChatFormatting.GREEN)
    private val YELLOW_STYLE: Style = Style.EMPTY.withColor(ChatFormatting.YELLOW)
    private val RED_STYLE: Style = Style.EMPTY.withColor(ChatFormatting.RED)

    private sealed interface Token {
        data class Literal(val text: String) : Token
        data class Color(val style: Style) : Token
        data class Format(val format: ChatFormatting) : Token
        data object Reset : Token
        data object Count : Token
        data object Stacks : Token
        data object CountColor : Token
        data object Time : Token
        data object TimerColor : Token
        data object Timer : Token
    }

    private class CompiledFormats(
        val labelFormat: String,
        val timerFormat: String,
        val labelTokens: Array<Token>,
        val timerTokens: Array<Token>,
    )

    @Volatile
    private var compiled: CompiledFormats? = null

    /** Bumped on every settings change, so labels built from an old format get rebuilt. */
    var generation: Int = 0
        private set

    /** Whether the format renders the timer at all; if not, it must not cause per-second rebuilds. */
    private var usesTimer: Boolean = true

    fun settingsChanged() {
        generation++
        usesTimer = DropStackerConfig.showDespawnTimer &&
            TIMER_PLACEHOLDERS.any { DropStackerConfig.labelFormat.contains(it) }
        compiled = compilePair(DropStackerConfig.labelFormat, DropStackerConfig.timerFormat)
    }

    /** Whether labels change every second and so need the periodic refresh. */
    fun showsTimer(): Boolean = usesTimer && DropStackerConfig.labelMode != LabelMode.NEVER

    /**
     * A scalar identifying the text [build] would produce for this entity right now.
     *
     * Packs the count with the whole-second remainder of the despawn timer, which is the finest
     * granularity the rendered text can distinguish. Settings changes are tracked separately
     * through [generation].
     */
    fun labelKey(entity: ItemEntity, count: Int): Long {
        if (!shouldLabel(entity, count)) return NO_LABEL

        val seconds = when {
            !usesTimer -> -1L
            entity.age <= INFINITE_LIFETIME -> -2L
            else -> {
                val remaining = ItemLifespan.despawnTicks(entity) - entity.age
                if (remaining > 0) (remaining / 20).toLong() else -1L
            }
        }
        return (count.toLong() shl 32) xor (seconds and 0xFFFFFFFFL)
    }

    private fun shouldLabel(entity: ItemEntity, count: Int): Boolean = when (DropStackerConfig.labelMode) {
        LabelMode.NEVER -> false
        LabelMode.STACKED_ONLY -> count > 1
        LabelMode.OVERSIZED_ONLY -> count > entity.item.maxStackSize
        LabelMode.ALWAYS -> !(count <= 0 || (count == 1 && DropStackerConfig.hideSingleItemLabel))
    }

    /** The label component, or `null` when this entity should carry no label. */
    fun build(entity: ItemEntity, count: Int): Component? {
        if (!shouldLabel(entity, count)) return null

        val countStyle = when {
            count >= DropStackerConfig.countHighThreshold -> RED_STYLE
            count >= DropStackerConfig.countLowThreshold -> YELLOW_STYLE
            else -> GREEN_STYLE
        }
        val maxStackSize = entity.item.maxStackSize.coerceAtLeast(1)
        val stacks = (count + maxStackSize - 1) / maxStackSize

        var time: String? = null
        var timerStyle: Style? = null
        if (DropStackerConfig.showDespawnTimer) {
            if (entity.age <= INFINITE_LIFETIME) {
                time = "∞"
                timerStyle = GREEN_STYLE
            } else {
                val remainingTicks = ItemLifespan.despawnTicks(entity) - entity.age
                if (remainingTicks > 0) {
                    val totalSeconds = remainingTicks / 20
                    val mins = totalSeconds / 60
                    val secs = totalSeconds % 60
                    time = if (secs < 10) "$mins:0$secs" else "$mins:$secs"
                    timerStyle = when {
                        remainingTicks < 600 -> RED_STYLE
                        remainingTicks < 2400 -> YELLOW_STYLE
                        else -> GREEN_STYLE
                    }
                }
            }
        }

        val formats = activeFormats()
        val root = Component.empty()
        val countText = count.toString()
        val stacksText = stacks.toString()

        var style = Style.EMPTY
        fun emit(tokens: Array<Token>) {
            for (token in tokens) {
                when (token) {
                    is Token.Literal -> root.append(Component.literal(token.text).withStyle(style))
                    is Token.Color -> style = token.style
                    is Token.Format -> style = style.applyFormat(token.format)
                    Token.Reset -> style = Style.EMPTY
                    Token.Count -> root.append(Component.literal(countText).withStyle(style))
                    Token.Stacks -> root.append(Component.literal(stacksText).withStyle(style))
                    Token.CountColor -> style = countStyle
                    Token.Time -> if (time != null) root.append(Component.literal(time).withStyle(style))
                    Token.TimerColor -> if (timerStyle != null) style = timerStyle
                    Token.Timer -> if (time != null) emit(formats.timerTokens)
                }
            }
        }

        emit(formats.labelTokens)
        return root
    }

    private fun activeFormats(): CompiledFormats {
        val labelFmt = DropStackerConfig.labelFormat
        val timerFmt = DropStackerConfig.timerFormat
        val cached = compiled
        if (cached != null && cached.labelFormat == labelFmt && cached.timerFormat == timerFmt) {
            return cached
        }
        return compilePair(labelFmt, timerFmt).also { compiled = it }
    }

    private fun compilePair(labelFormat: String, timerFormat: String): CompiledFormats = CompiledFormats(
        labelFormat = labelFormat,
        timerFormat = timerFormat,
        labelTokens = compile(labelFormat, allowTimer = true),
        timerTokens = compile(timerFormat, allowTimer = false),
    )

    private fun compile(format: String, allowTimer: Boolean): Array<Token> {
        val tokens = ArrayList<Token>()
        val literal = StringBuilder()

        fun flush() {
            if (literal.isNotEmpty()) {
                tokens.add(Token.Literal(literal.toString()))
                literal.setLength(0)
            }
        }

        var i = 0
        while (i < format.length) {
            val c = format[i]
            if (c == '{') {
                val end = format.indexOf('}', i + 1)
                if (end != -1) {
                    val placeholder = when (format.substring(i, end + 1)) {
                        "{count}" -> Token.Count
                        "{stacks}" -> Token.Stacks
                        "{countColor}" -> Token.CountColor
                        "{time}" -> Token.Time
                        "{timerColor}" -> Token.TimerColor
                        "{timer}" -> if (allowTimer) Token.Timer else null
                        else -> null
                    }
                    if (placeholder != null) {
                        flush()
                        tokens.add(placeholder)
                        i = end + 1
                        continue
                    }
                }
            }

            if (c != '&' || i + 1 >= format.length) {
                literal.append(c)
                i++
                continue
            }

            val code = format[i + 1]
            if (code == '&') {
                literal.append('&')
                i += 2
                continue
            }
            if (code == '#' && i + 8 <= format.length) {
                val digits = format.substring(i + 2, i + 8)
                // `toIntOrNull(16)` alone also accepts a sign, which is not a colour.
                val rgb = if (digits.all { it.digitToIntOrNull(16) != null }) digits.toInt(16) else null
                if (rgb != null) {
                    flush()
                    tokens.add(Token.Color(Style.EMPTY.withColor(TextColor.fromRgb(rgb))))
                    i += 8
                    continue
                }
            }

            val chatFormat = ChatFormatting.getByCode(code)
            if (chatFormat == null) {
                literal.append(c)
                i++
                continue
            }
            flush()
            tokens.add(
                when {
                    chatFormat == ChatFormatting.RESET -> Token.Reset
                    code.lowercaseChar() in COLOR_CODES -> Token.Color(Style.EMPTY.withColor(chatFormat))
                    else -> Token.Format(chatFormat)
                },
            )
            i += 2
        }
        flush()
        return tokens.toTypedArray()
    }

    /**
     * Turns `&` colour and format codes into a component. A colour code resets formatting, as in
     * vanilla's legacy codes; unknown codes are kept as plain text.
     */
    fun parse(text: String): Component {
        val root = Component.empty()
        var style = Style.EMPTY
        for (token in compile(text, allowTimer = false)) {
            when (token) {
                is Token.Literal -> root.append(Component.literal(token.text).withStyle(style))
                is Token.Color -> style = token.style
                is Token.Format -> style = style.applyFormat(token.format)
                Token.Reset -> style = Style.EMPTY
                Token.Count -> root.append(Component.literal("{count}").withStyle(style))
                Token.Stacks -> root.append(Component.literal("{stacks}").withStyle(style))
                Token.CountColor -> root.append(Component.literal("{countColor}").withStyle(style))
                Token.Time -> root.append(Component.literal("{time}").withStyle(style))
                Token.TimerColor -> root.append(Component.literal("{timerColor}").withStyle(style))
                Token.Timer -> root.append(Component.literal("{timer}").withStyle(style))
            }
        }
        return root
    }
}
