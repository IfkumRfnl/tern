package dev.terncode.design.tokens

import androidx.compose.ui.graphics.Color

/** design/prototype/src/tokens.css. Alpha bytes are the CSS alpha times 255, rounded. ThemeTest compares every value. */
val DarkTheme = Theme(
    dark = true,
    bg = Backgrounds(
        base = Color(0xFF0A0A0B),
        raised = Color(0xFF141416),
        overlay = Color(0xFF1C1C1F),
        inset = Color(0xFF060607),
        track = Color(0xFF111113),
        thumb = Color(0xFF303036),
        scrim = Color(0x8F000000),
        state = Color(0xFFFFFFFF),
    ),
    stroke = Strokes(subtle = Color(0xFF232327), strong = Color(0xFF34343A)),
    text = TextColors(primary = Color(0xFFEDEDEF), secondary = Color(0xFFA0A0A8), tertiary = Color(0xFF8B8B95)),
    accent = Accent(
        base = Color(0xFF4C7DFF),
        subtle = Color(0x294C7DFF),
        fill = Color(0xFF3A68EC),
        onFill = Color(0xFFFFFFFF),
        text = Color(0xFF7FA2FF),
    ),
    status = Status(
        success = Color(0xFF3DD68C),
        warning = Color(0xFFF5A524),
        warningFill = Color(0xFFF5A524),
        danger = Color(0xFFF2555A),
        dangerText = Color(0xFFFF7377),
        merged = Color(0xFFB98AF0),
        subtle = StatusTints(success = Color(0x213DD68C), warning = Color(0x24F5A524), danger = Color(0x26F2555A)),
    ),
    code = CodeColors(
        syntax = Syntax(
            keyword = Color(0xFF8FB0FF),
            string = Color(0xFF8FD6A6),
            number = Color(0xFFE8B86D),
            function = Color(0xFFD6C1FA),
            comment = Color(0xFF85858F),
        ),
        diff = DiffColors(
            addBg = Color(0x1C3DD68C),
            addWord = Color(0x473DD68C),
            addText = Color(0xFF6FE0AA),
            delBg = Color(0x1FF2555A),
            delWord = Color(0x52F2555A),
            delText = Color(0xFFFF8F92),
        ),
    ),
    marks = Marks(
        chart = ChartColors(Color(0xFF4C7DFF), Color(0xFF35B5A2), Color(0xFFB98AF0)),
        avatar = AvatarSet(
            AvatarColors(Color(0xFF1B2438), Color(0xFF9DB7F5)),
            AvatarColors(Color(0xFF16291F), Color(0xFF86D3A8)),
            AvatarColors(Color(0xFF2C2212), Color(0xFFE2B36B)),
            AvatarColors(Color(0xFF2F1A20), Color(0xFFEFA0AE)),
            AvatarColors(Color(0xFF251D36), Color(0xFFC3A8F2)),
            AvatarColors(Color(0xFF12282B), Color(0xFF7FCBD3)),
        ),
        env = EnvColors(
            studio = Color(0xFF6E97FF),
            laptop = Color(0xFFC08DF5),
            cloud = Color(0xFF3FBFC9),
            mini = Color(0xFFC7A05A),
        ),
    ),
)
