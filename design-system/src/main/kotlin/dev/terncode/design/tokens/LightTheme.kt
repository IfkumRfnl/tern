package dev.terncode.design.tokens

import androidx.compose.ui.graphics.Color

/** design/prototype/src/light.css. */
val LightTheme = Theme(
    dark = false,
    bg = Backgrounds(
        base = Color(0xFFF6F6F8),
        raised = Color(0xFFFFFFFF),
        overlay = Color(0xFFFFFFFF),
        inset = Color(0xFFF0F0F4),
        track = Color(0xFFEAEAEF),
        thumb = Color(0xFFFFFFFF),
        scrim = Color(0x57121218),
        state = Color(0xFF0B0B14),
    ),
    stroke = Strokes(subtle = Color(0xFFE3E3E9), strong = Color(0xFFCBCBD4)),
    text = TextColors(primary = Color(0xFF17171B), secondary = Color(0xFF55555F), tertiary = Color(0xFF666671)),
    accent = Accent(
        base = Color(0xFF2F5FE0),
        subtle = Color(0x1A2F5FE0),
        fill = Color(0xFF2F5FE0),
        onFill = Color(0xFFFFFFFF),
        text = Color(0xFF2350CC),
    ),
    status = Status(
        success = Color(0xFF0B7345),
        warning = Color(0xFF8A5300),
        warningFill = Color(0xFFD98A00),
        danger = Color(0xFFC42632),
        dangerText = Color(0xFFB91F2B),
        merged = Color(0xFF7443BF),
        subtle = StatusTints(success = Color(0x1A0B7345), warning = Color(0x24D68A00), danger = Color(0x17C42632)),
    ),
    code = CodeColors(
        syntax = Syntax(
            keyword = Color(0xFF2350CC),
            string = Color(0xFF0F6B3F),
            number = Color(0xFF8A4B00),
            function = Color(0xFF6A3CB5),
            comment = Color(0xFF62626D),
        ),
        diff = DiffColors(
            addBg = Color(0xFFDDF2E5),
            addWord = Color(0xFFB2E0C5),
            addText = Color(0xFF075C36),
            delBg = Color(0xFFFAE3E5),
            delWord = Color(0xFFF2BFC4),
            delText = Color(0xFF9E1722),
        ),
    ),
    marks = Marks(
        chart = ChartColors(Color(0xFF2F5FE0), Color(0xFF11897A), Color(0xFF8A5AD0)),
        avatar = AvatarSet(
            AvatarColors(Color(0xFFDFE7FB), Color(0xFF2C4A94)),
            AvatarColors(Color(0xFFD8EFE1), Color(0xFF17603D)),
            AvatarColors(Color(0xFFF6E7CC), Color(0xFF744706)),
            AvatarColors(Color(0xFFFADFE4), Color(0xFF95293F)),
            AvatarColors(Color(0xFFE9E0FA), Color(0xFF5B3A9E)),
            AvatarColors(Color(0xFFD5EDEF), Color(0xFF0F5C66)),
        ),
        env = EnvColors(
            studio = Color(0xFF3D6CF0),
            laptop = Color(0xFF9558D8),
            cloud = Color(0xFF128C97),
            mini = Color(0xFFA87414),
        ),
    ),
)
