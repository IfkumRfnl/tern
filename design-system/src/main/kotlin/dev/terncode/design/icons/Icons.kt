package dev.terncode.design.icons

import androidx.compose.runtime.Immutable

/** The prototype's stroke set on a 24 grid (design/prototype/src/icons.js, drawn for this app). IconTest compares them. */
@Suppress("ktlint", "MaxLineLength")
@Immutable
object Icons {
    val Back = IconShape("M19 12H5.5M11 5.5 4.5 12l6.5 6.5")
    val More = IconShape("M5.5 12h.01M12 12h.01M18.5 12h.01", stroke = 2.6f)
    val Gear = IconShape(
        "M9.7 4.2h4.6l.9 2.3 2.4-.4 2.3 4-1.5 1.9 1.5 1.9-2.3 4-2.4-.4-.9 2.3H9.7l-.9-2.3-2.4.4-2.3-4L5.6 12l-1.5-" +
            "1.9 2.3-4 2.4.4ZM12 9.25a2.75 2.75 0 1 1 0 5.5 2.75 2.75 0 0 1 0-5.5Z",
    )
    val Search = IconShape("M10.75 4.5a6.25 6.25 0 1 1 0 12.5 6.25 6.25 0 0 1 0-12.5ZM15.5 15.5l4.5 4.5")
    val Compose = IconShape(
        "M12 5H7a2.5 2.5 0 0 0-2.5 2.5V17A2.5 2.5 0 0 0 7 19.5h9.5A2.5 2.5 0 0 0 19 17v-5" +
            "M18.2 4.3a1.7 1.7 0 0 1 2.4 2.4l-7.4 7.4-3.2.8.8-3.2Z",
    )
    val Threads = IconShape("M4.5 7h15M4.5 12h15M4.5 17h9")
    val PullRequest = IconShape(
        "M6.5 8.5v7M17.5 15.5V10a3 3 0 0 0-3-3H12M14 4.5 11.5 7 14 9.5" +
            "M6.5 4a2.25 2.25 0 1 1 0 4.5 2.25 2.25 0 0 1 0-4.5ZM6.5 15.5a2.25 2.25 0 1 1 0 4.5 2.25 2.25 0 0 1 0-4.5Z" +
            "M17.5 15.5a2.25 2.25 0 1 1 0 4.5 2.25 2.25 0 0 1 0-4.5Z",
    )
    val Merged = IconShape(
        "M7 8.5v7M7 8.5c.5 3.5 3 5 7.5 5.2M7 4a2.25 2.25 0 1 1 0 4.5A2.25 2.25 0 0 1 7 4Z" +
            "M7 15.5a2.25 2.25 0 1 1 0 4.5 2.25 2.25 0 0 1 0-4.5ZM17 11.5a2.25 2.25 0 1 1 0 4.5 2.25 2.25 0 0 1 0-4.5Z",
    )
    val Issue = IconShape("M12 4a8 8 0 1 1 0 16 8 8 0 0 1 0-16ZM12 11.5a.5.5 0 1 1 0 1 .5.5 0 0 1 0-1Z")

    /** A goal: rings round a point. Tern's own, made after the prototype. */
    val Target = IconShape("M12 4a8 8 0 1 1 0 16 8 8 0 0 1 0-16ZM12 8a4 4 0 1 1 0 8 4 4 0 0 1 0-8ZM12 11.5a.5.5 0 1 1 0 1 .5.5 0 0 1 0-1Z")
    /** A captain: a stack, as T3's phone app has it. Drawn for this app. */
    val Captain = IconShape("M12 3.5 19.5 7.3 12 11.1 4.5 7.3ZM4.5 12 12 15.8 19.5 12M4.5 16.6 12 20.4 19.5 16.6")
    /** At work, with nothing to say of how far. */
    val Circling = IconShape("M19.79 10.2A8 8 0 0 1 19.79 13.8M18.78 16.24A8 8 0 0 1 16.24 18.78M13.8 19.79A8 8 0 0 1 10.2 19.79M7.76 18.78A8 8 0 0 1 5.22 16.24M4.21 13.8A8 8 0 0 1 4.21 10.2M5.22 7.76A8 8 0 0 1 7.76 5.22M10.2 4.21A8 8 0 0 1 13.8 4.21M16.24 5.22A8 8 0 0 1 18.78 7.76")
    val Alert = IconShape("M12 4a8 8 0 1 1 0 16 8 8 0 0 1 0-16ZM12 8v4.7M12 15.8h.01")
    val Workflow = IconShape("M4.5 4.5h6v6h-6ZM13.5 13.5h6v6h-6ZM7.5 10.5V14a2.5 2.5 0 0 0 2.5 2.5h3.5")
    val Plus = IconShape("M12 5v14M5 12h14")
    val ArrowUp = IconShape("M12 19V5.5M5.5 11.5 12 5l6.5 6.5")
    val Stop = IconShape(
        "M8 6.5h8A1.5 1.5 0 0 1 17.5 8v8a1.5 1.5 0 0 1-1.5 1.5H8A1.5 1.5 0 0 1 6.5 16V8A1.5 1.5 0 0 1 8 6.5Z",
    )
    /** Sound: a speaker, and what plays it. Tern's own, made after the prototype. */
    val Speaker = IconShape("M4.5 9.5v5H8l4.5 4v-13L8 9.5ZM15.5 9.5a3.5 3.5 0 0 1 0 5M18 7a7 7 0 0 1 0 10")
    val Pause = IconShape("M9 6v12M15 6v12", stroke = 2.4f)
    val Play = IconShape("M8 5.5v13l10.5-6.5Z")
    val Copy = IconShape(
        "M10 8h7.5a2 2 0 0 1 2 2v7.5a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2Z" +
            "M5 15.5a2 2 0 0 1-.5-1.5V6.5a2 2 0 0 1 2-2H14a2 2 0 0 1 1.5.5",
    )
    val Fork = IconShape(
        "M6.5 8.5V10a3 3 0 0 0 3 3h5a3 3 0 0 0 3-3V8.5M12 13v2.5" +
            "M6.5 4a2.25 2.25 0 1 1 0 4.5 2.25 2.25 0 0 1 0-4.5ZM17.5 4a2.25 2.25 0 1 1 0 4.5 2.25 2.25 0 0 1 0-4.5Z" +
            "M12 15.5a2.25 2.25 0 1 1 0 4.5 2.25 2.25 0 0 1 0-4.5Z",
    )
    val ChevronRight = IconShape("M9.5 5.5 16 12l-6.5 6.5")
    val ChevronDown = IconShape("M5.5 9.5 12 16l6.5-6.5")
    val Check = IconShape("M5 12.5l5 5L19.5 7")
    val Close = IconShape("M6 6l12 12M18 6 6 18")
    val Clock = IconShape("M12 4a8 8 0 1 1 0 16 8 8 0 0 1 0-16ZM12 8v4.25l3 1.75")
    val Archive = IconShape("M4.5 5h15v4h-15ZM6 9v8.5A1.5 1.5 0 0 0 7.5 19h9a1.5 1.5 0 0 0 1.5-1.5V9M10 12.5h4")
    val Pin = IconShape("M9 4.5h6M10 4.5V10l-3 3.5h10L14 10V4.5M12 13.5V20")
    val Dot = IconShape("M12 8a4 4 0 1 1 0 8 4 4 0 0 1 0-8Z")
    val Trash = IconShape(
        "M5 7h14M9.5 7V4.5h5V7M6.5 7l.8 11a1.6 1.6 0 0 0 1.6 1.5h6.2a1.6 1.6 0 0 0 1.6-1.5l.8-11",
    )
    val Link = IconShape(
        "M10 14a4 4 0 0 0 5.7 0l2.8-2.8a4 4 0 0 0-5.7-5.7l-1.3 1.3" +
            "M14 10a4 4 0 0 0-5.7 0l-2.8 2.8a4 4 0 0 0 5.7 5.7l1.3-1.3",
    )
    val Terminal = IconShape("M5 7.5 9.5 12 5 16.5M12.5 17H19")
    val File = IconShape("M13.5 4H8a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2V8.5ZM13.5 4v4.5H18")
    val Folder = IconShape("M4 7.5a2 2 0 0 1 2-2h3.5l2 2.5H18a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2Z")
    val Pencil = IconShape("M15.5 5.2a2.2 2.2 0 0 1 3.2 3.2L8.5 18.5l-4 1 1-4Z")
    val Thought = IconShape(
        "M12 4.5c4.5 0 8 2.9 8 6.5s-3.5 6.5-8 6.5c-.9 0-1.7-.1-2.5-.3l-4 2.3.7-3.6C4.8 14.7 4 13 4 11c0-3.6 3.5-6." +
            "5 8-6.5Z",
    )
    val Globe = IconShape(
        "M12 4a8 8 0 1 1 0 16 8 8 0 0 1 0-16ZM4 12h16" +
            "M12 4c2.2 2.3 3.2 5 3.2 8s-1 5.7-3.2 8c-2.2-2.3-3.2-5-3.2-8s1-5.7 3.2-8Z",
    )
    val Phone = IconShape("M9 3.5h6a2 2 0 0 1 2 2v13a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2v-13a2 2 0 0 1 2-2ZM11 17.5h2")
    val Branch = IconShape(
        "M7 8.5v7M17 8.5c0 4-4 3.5-7 4.5-2 .7-3 1.5-3 2.5M7 4a2.25 2.25 0 1 1 0 4.5A2.25 2.25 0 0 1 7 4Z" +
            "M7 15.5a2.25 2.25 0 1 1 0 4.5 2.25 2.25 0 0 1 0-4.5ZM17 4a2.25 2.25 0 1 1 0 4.5A2.25 2.25 0 0 1 17 4Z",
    )
    val Agents = IconShape(
        "M9 5a3 3 0 1 1 0 6 3 3 0 0 1 0-6ZM3.5 19c.3-3 2.5-5 5.5-5s5.2 2 5.5 5M15.5 5.3a3 3 0 0 1 0 5.4" +
            "M17.5 14.5c1.7.7 2.8 2.3 3 4.5",
    )
    val Layers = IconShape("M12 4.5 20 9l-8 4.5L4 9ZM4.5 13.5 12 17.7l7.5-4.2")
    /** The home filter, as T3's header shows it: a funnel. */
    val Funnel = IconShape("M4.5 5.5h15l-5.8 6.9v5.4l-3.4 1.7v-7.1Z")
    val Star = IconShape("M12 4.5l2.3 4.8 5.2.7-3.8 3.7.9 5.2L12 16.4l-4.6 2.5.9-5.2L4.5 10l5.2-.7Z")
    val EyeOff = IconShape(
        "M4.5 4.5l15 15M9.8 9.9a3 3 0 0 0 4.2 4.2" +
            "M7 7.2C5.3 8.4 4.2 10 3.5 12c1.3 3.7 4.6 6 8.5 6 1.6 0 3.1-.4 4.4-1.1" +
            "M10.5 6.1c.5-.1 1-.1 1.5-.1 3.9 0 7.2 2.3 8.5 6-.4 1.2-1 2.2-1.8 3.1",
    )
    val Eye = IconShape(
        "M3.5 12c1.3-3.7 4.6-6 8.5-6s7.2 2.3 8.5 6c-1.3 3.7-4.6 6-8.5 6s-7.2-2.3-8.5-6Z" +
            "M12 9a3 3 0 1 1 0 6 3 3 0 0 1 0-6Z",
    )
    val Bolt = IconShape("M13 3.5 5.5 13.5H11l-1 7 7.5-10H12Z")
    val Stack = IconShape(
        "M12 3.5v4M12 16.5v4M3.5 12h4M16.5 12h4M6 6l2.8 2.8M15.2 15.2 18 18M18 6l-2.8 2.8M8.8 15.2 6 18",
    )
    val Shield = IconShape("M12 3.8l6.5 2.4v5c0 4.2-2.6 7.3-6.5 9-3.9-1.7-6.5-4.8-6.5-9v-5Z")
    val Plan = IconShape("M4.5 6.5l1.3 1.3 2.5-2.5M4.5 16l1.3 1.3 2.5-2.5M12 6.7h7.5M12 16.2h7.5")
    val Image = IconShape(
        "M6 4.5h12A1.5 1.5 0 0 1 19.5 6v12a1.5 1.5 0 0 1-1.5 1.5H6A1.5 1.5 0 0 1 4.5 18V6A1.5 1.5 0 0 1 6 4.5Z" +
            "M9 8a1.25 1.25 0 1 1 0 2.5A1.25 1.25 0 0 1 9 8ZM4.5 16.5l4-3.5 3 2.5 4-4 4 3.5",
    )
    val Camera = IconShape(
        "M4 9a2 2 0 0 1 2-2h2l1.5-2h5L16 7h2a2 2 0 0 1 2 2v7.5a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2Z" +
            "M12 9.7a3 3 0 1 1 0 6 3 3 0 0 1 0-6Z",
    )
    val Wrap = IconShape("M4.5 6.5h15M4.5 12h12a3 3 0 0 1 0 6H12M14 15.5 11.5 18l2.5 2.5M4.5 18H8")
    val Expand = IconShape("M13.5 4.5h6v6M10.5 19.5h-6v-6M19 5l-6 6M5 19l6-6")

    /** Inward: a history that is made smaller. */
    val Compress = IconShape("M19.5 4.5 14 10M14 5.5V10h4.5M4.5 19.5 10 14M10 18.5V14H5.5")

    /** A thread without a project: T3 shows a dashed speech bubble; drawn here in this set's own lines. */
    val NoProject = IconShape(
        "M6.5 4.5a2 2 0 0 0-2 2M9.5 4.5H11M13 4.5h1.5M17.5 4.5a2 2 0 0 1 2 2M19.5 9.5V11M19.5 14v.5a2 2 0 0 1-2 2" +
            "M13.5 16.5H15M4.5 9.5V11M10.5 16.5H8l-3.5 3V14",
    )
    val ArrowDown = IconShape("M12 5v13.5M5.5 12.5 12 19l6.5-6.5")
    val Refresh = IconShape("M19.5 12a7.5 7.5 0 1 1-2.2-5.3L19.5 9M19.5 4.5V9H15")
    val Monitor = IconShape(
        "M5 5h14a1.5 1.5 0 0 1 1.5 1.5v8A1.5 1.5 0 0 1 19 16H5a1.5 1.5 0 0 1-1.5-1.5v-8A1.5 1.5 0 0 1 5 5Z" +
            "M9 19.5h6M12 16v3.5",
    )
    val Laptop = IconShape("M6.5 5.5h11A1.5 1.5 0 0 1 19 7v8.5H5V7a1.5 1.5 0 0 1 1.5-1.5ZM3 18.5h18")
    val Cloud = IconShape("M7.5 18.5a4 4 0 0 1-.5-8 5.5 5.5 0 0 1 10.6-.5 4.25 4.25 0 0 1-.6 8.5Z")
    val Server = IconShape("M5 4.5h14V11H5ZM5 13h14v6.5H5ZM8 7.7h.01M8 16.2h.01")
    val Mail = IconShape(
        "M5 6h14a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1ZM4.5 7.5 12 13l7.5-5.5",
    )
    val Key = IconShape("M8 12a4 4 0 1 1 0 8 4 4 0 0 1 0-8ZM11 13l8-8M16.5 7.5 19 10M14 10l1.8 1.8")
    val User = IconShape(
        "M12 4.5a3.75 3.75 0 1 1 0 7.5 3.75 3.75 0 0 1 0-7.5ZM5 19.5c.6-3.3 3.4-5 7-5s6.4 1.7 7 5",
    )
    val Sun = IconShape(
        "M12 8a4 4 0 1 1 0 8 4 4 0 0 1 0-8ZM12 3v1.5M12 19.5V21M3 12h1.5M19.5 12H21M5.6 5.6l1.1 1.1" +
            "M17.3 17.3l1.1 1.1M18.4 5.6l-1.1 1.1M6.7 17.3l-1.1 1.1",
    )
    val TextSize = IconShape("M3.5 18 8.5 6l5 12M5.2 14h6.6M15 18l3-7 3 7M16 15.8h4")
    val Info = IconShape("M12 4a8 8 0 1 1 0 16 8 8 0 0 1 0-16ZM12 11.5V16M12 8.2h.01")
    val Logout = IconShape(
        "M14 4.5H7A1.5 1.5 0 0 0 5.5 6v12A1.5 1.5 0 0 0 7 19.5h7M11 12h9M16.5 8.5 20 12l-3.5 3.5",
    )
    val Share = IconShape(
        "M12 14.5V4M8 7.5l4-4 4 4M7 11H6a1 1 0 0 0-1 1v7a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-7a1 1 0 0 0-1-1h-1",
    )
    /** Three linked nodes: what T3 shows for Share on Android. Drawn for this app. */
    val ShareNodes = IconShape(
        "M6.5 9.5a2.5 2.5 0 1 1 0 5 2.5 2.5 0 0 1 0-5ZM17.5 3.5a2.5 2.5 0 1 1 0 5 2.5 2.5 0 0 1 0-5Z" +
            "M17.5 15.5a2.5 2.5 0 1 1 0 5 2.5 2.5 0 0 1 0-5ZM8.7 10.8l6.6-3.6M8.7 13.2l6.6 3.6",
    )
    val Undo = IconShape("M8.5 4.5 4 9l4.5 4.5M4.5 9H14a5.5 5.5 0 0 1 0 11h-3")
    val Warning = IconShape("M12 4.5 20.5 19h-17ZM12 10v4M12 16.5h.01")
    val Code = IconShape("M8.5 7 3.5 12l5 5M15.5 7l5 5-5 5")

    /** The marks of alerts in a message: a tip, what matters, a danger. */
    val Bulb = IconShape("M9 15.5c-1.8-1.1-3-3-3-5.2a6 6 0 0 1 12 0c0 2.2-1.2 4.1-3 5.2V17.5H9ZM10 20.5h4")
    val Notice = IconShape("M6 4.5h12A1.5 1.5 0 0 1 19.5 6v9a1.5 1.5 0 0 1-1.5 1.5h-5.5L9 20v-3.5H6A1.5 1.5 0 0 1 4.5 15V6A1.5 1.5 0 0 1 6 4.5ZM12 7.5v3.2M12 13.4h.01")
    val Caution = IconShape("M8.7 4h6.6L20 8.7v6.6L15.3 20H8.7L4 15.3V8.7ZM12 8v4.5M12 15.8h.01")
    /** A script that tests, and one that debugs. Tern's own, made after the prototype. */
    val Flask = IconShape("M9.5 4.5h5M10.5 4.5V10l-5 7.6A1.3 1.3 0 0 0 6.6 19.5h10.8a1.3 1.3 0 0 0 1.1-1.9L13.5 10V4.5M8 14.5h8")
    val Bug = IconShape("M12 8a4 4 0 0 1 4 4v3.5a4 4 0 0 1-8 0V12a4 4 0 0 1 4-4ZM9.8 8.3a2.3 2.3 0 1 1 4.4 0M12 12v7.5M8 12.5 4.5 11M8 15.5H4.5M8.5 17.8 5.5 20M16 12.5 19.5 11M16 15.5h3.5M15.5 17.8l3 2.2")

    /** A keyboard. Tern's own, made after the prototype. */
    val Keys = IconShape("M5 6.5h14A1.5 1.5 0 0 1 20.5 8v8a1.5 1.5 0 0 1-1.5 1.5H5A1.5 1.5 0 0 1 3.5 16V8A1.5 1.5 0 0 1 5 6.5ZM7.2 10h.01M10.4 10h.01M13.6 10h.01M16.8 10h.01M8.5 14h7")
    val Calendar = IconShape("M5 6h14v13.5H5ZM5 10.5h14M8.5 4v3.5M15.5 4v3.5")
    val Mic = IconShape("M12 4a3 3 0 0 1 3 3v4.5a3 3 0 0 1-6 0V7a3 3 0 0 1 3-3ZM5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v2.5")
    val Bell = IconShape("M6 16.5c1-1.2 1.5-2.5 1.5-5.5a4.5 4.5 0 0 1 9 0c0 3 .5 4.3 1.5 5.5ZM10.5 19.5h3")
    val Cube = IconShape("M12 3.5 19.5 8v8L12 20.5 4.5 16V8ZM4.5 8l7.5 4.5L19.5 8M12 12.5v8")
    val Tag = IconShape("M4.5 5.5a1 1 0 0 1 1-1H12l7.5 7.5-7 7-8-7.5ZM8.5 8.5h.01")
    val Select = IconShape(
        "M9 4.5h1.5A1.5 1.5 0 0 1 12 6v12a1.5 1.5 0 0 1-1.5 1.5H9" +
            "M15 4.5h-1.5A1.5 1.5 0 0 0 12 6v12a1.5 1.5 0 0 0 1.5 1.5H15M5 9.5v5M19 9.5v5",
    )
    val Steer = IconShape("M4.5 18.5c0-6 3-9 9-9h6M15 5l4.5 4.5L15 14")
    val Queue = IconShape("M4.5 6.5h15M4.5 11.5h9M4.5 16.5h9M17 13.5v6M14 16.5h6")
    val Question = IconShape(
        "M12 4a8 8 0 1 1 0 16 8 8 0 0 1 0-16ZM9.8 9.8a2.3 2.3 0 1 1 3.5 2c-.9.6-1.3 1-1.3 1.9M12 16.3h.01",
    )
    val Box = IconShape("M4.5 8.5v-4h4M19.5 8.5v-4h-4M4.5 15.5v4h4M19.5 15.5v4h-4")
    val Slash = IconShape("M15 4.5 9 19.5")
    val At = IconShape(
        "M12 8.5a3.5 3.5 0 1 1 0 7 3.5 3.5 0 0 1 0-7ZM15.5 8.5v4.7a2.25 2.25 0 0 0 4.5 0V12a8 8 0 1 0-3.2 6.4",
    )
    val Chart = IconShape("M5 19.5V11M10 19.5V5M15 19.5v-6M20 19.5V8")
    val Claude = IconShape("M12 4.5v15M5.5 8.25l13 7.5M18.5 8.25l-13 7.5")
    val Codex = IconShape(
        "M12 4.5a7.5 7.5 0 1 1 0 15 7.5 7.5 0 0 1 0-15ZM12 9.25a2.75 2.75 0 1 1 0 5.5 2.75 2.75 0 0 1 0-5.5Z",
    )
    val Gemini = IconShape("M12 4l8 8-8 8-8-8ZM12 4v16")
    val LocalModel = IconShape("M7 7h10v10H7ZM10 4v3M14 4v3M10 17v3M14 17v3M4 10h3M4 14h3M17 10h3M17 14h3")
}
