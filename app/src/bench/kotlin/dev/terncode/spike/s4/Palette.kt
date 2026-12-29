package dev.terncode.spike.s4

/** Colour tokens of PLAN.md 3.9 as ARGB ints, so Compose and platform paints read the same values. */
internal abstract class Palette {
    abstract val bgBase: Int
    abstract val bgRaised: Int
    abstract val bgInset: Int
    abstract val strokeSubtle: Int
    abstract val textPrimary: Int
    abstract val textSecondary: Int
    abstract val accent: Int
    abstract val codeWeight: Int
    abstract val synKey: Int
    abstract val synStr: Int
    abstract val synNum: Int
    abstract val synFn: Int
    abstract val synCom: Int
    abstract val addBg: Int
    abstract val delBg: Int
    abstract val addText: Int
    abstract val delText: Int
}

internal object DarkPalette : Palette() {
    override val bgBase = 0xFF0A0A0B.toInt()
    override val bgRaised = 0xFF141416.toInt()
    override val bgInset = 0xFF060607.toInt()
    override val strokeSubtle = 0xFF232327.toInt()
    override val textPrimary = 0xFFEDEDEF.toInt()
    override val textSecondary = 0xFFA0A0A8.toInt()
    override val accent = 0xFF4C7DFF.toInt()
    override val codeWeight = 380
    override val synKey = 0xFF8FB0FF.toInt()
    override val synStr = 0xFF8FD6A6.toInt()
    override val synNum = 0xFFE8B86D.toInt()
    override val synFn = 0xFFD6C1FA.toInt()
    override val synCom = 0xFF85858F.toInt()
    override val addBg = 0x1C3DD68C
    override val delBg = 0x1FF2555A
    override val addText = 0xFF6FE0AA.toInt()
    override val delText = 0xFFFF8F92.toInt()
}

/** 3.9 names no light values; these are D0's working values and only matter here as a second set of colours. */
internal object LightPalette : Palette() {
    override val bgBase = 0xFFF6F6F8.toInt()
    override val bgRaised = 0xFFFFFFFF.toInt()
    override val bgInset = 0xFFF0F0F4.toInt()
    override val strokeSubtle = 0xFFE3E3E9.toInt()
    override val textPrimary = 0xFF17171B.toInt()
    override val textSecondary = 0xFF55555F.toInt()
    override val accent = 0xFF2F5FE0.toInt()
    override val codeWeight = 400
    override val synKey = 0xFF2350CC.toInt()
    override val synStr = 0xFF0F6B3F.toInt()
    override val synNum = 0xFF8A4B00.toInt()
    override val synFn = 0xFF6A3CB5.toInt()
    override val synCom = 0xFF62626D.toInt()
    override val addBg = 0xFFDDF2E5.toInt()
    override val delBg = 0xFFFAE3E5.toInt()
    override val addText = 0xFF075C36.toInt()
    override val delText = 0xFF9E1722.toInt()
}
