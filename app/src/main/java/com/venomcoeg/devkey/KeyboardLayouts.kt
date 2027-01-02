package com.venomcoeg.devkey

/**
 * TermKey-style six-row landmark layout. Every layer shares Row 0 (control
 * bar) and Row 5 (layer / navigation anchor) so muscle memory never breaks.
 */
object KeyboardLayouts {

    private const val LET = KeyStyle.LETTER
    private const val ACT = KeyStyle.ACTION
    private const val MOD = KeyStyle.MODIFIER
    private const val SYM = KeyStyle.SYMBOL
    private const val ACTIVE = KeyStyle.ACTIVE
    private const val SNIP = KeyStyle.SNIPPET

    private const val ROW0_SCALE = 0.86f
    private const val ROW1_SCALE = 0.92f

    private fun ch(
        text: String,
        hint: String = "",
        style: Int = LET,
        weight: Float = 1f,
        uppercase: Boolean = false,
        repeatable: Boolean = false
    ) = KeySpec(
        action = KeyAction.CHAR,
        text = text,
        hint = hint,
        style = style,
        weight = weight,
        hintIsLegend = hint.isNotEmpty(),
        uppercase = uppercase,
        repeatable = repeatable
    )

    private fun pair(open: String, close: String, hint: String) = KeySpec(
        action = KeyAction.PAIR,
        text = open,
        arg = close,
        hint = hint,
        style = SYM,
        hintIsLegend = true
    )

    private fun act(
        text: String,
        action: KeyAction,
        style: Int = ACT,
        icon: Int = KeyIcon.NONE,
        weight: Float = 1f,
        arg: String = "",
        hint: String = "",
        subLabel: String = "",
        swipe: Int = 0,
        longPress: KeyAction? = null,
        repeatable: Boolean = false
    ) = KeySpec(
        action = action,
        text = text,
        arg = arg,
        hint = hint,
        subLabel = subLabel,
        style = style,
        icon = icon,
        weight = weight,
        swipe = swipe,
        longPress = longPress,
        repeatable = repeatable
    )

    private fun letters(chars: String, hints: List<String>, style: Int = LET, weight: Float = 1f, uppercase: Boolean = true): List<KeySpec> {
        val out = ArrayList<KeySpec>(chars.length)
        for (i in chars.indices) {
            val hint = if (i < hints.size) hints[i] else ""
            out.add(ch(chars[i].toString(), hint = hint, style = style, weight = weight, uppercase = uppercase))
        }
        return out
    }

    private fun shiftKey(weight: Float = 1.45f) =
        KeySpec(KeyAction.SHIFT, style = MOD, icon = KeyIcon.SHIFT, weight = weight, swipe = KeySwipe.RIGHT)

    private fun backspaceKey(weight: Float = 1.6f) = KeySpec(
        KeyAction.BACKSPACE,
        style = ACT,
        icon = KeyIcon.BACKSPACE,
        weight = weight,
        swipe = KeySwipe.LEFT,
        repeatable = true
    )

    private fun deleteForwardKey() = KeySpec(
        KeyAction.DEL_FORWARD, style = ACT, weight = 1.05f, repeatable = true
    )

    private fun spaceKey() = KeySpec(
        KeyAction.SPACE,
        style = KeyStyle.SPACE,
        icon = KeyIcon.SPACE,
        weight = 2.8f,
        swipe = KeySwipe.UP or KeySwipe.SLIDE
    )

    private fun enterKey() = KeySpec(
        KeyAction.ENTER,
        style = KeyStyle.ENTER,
        icon = KeyIcon.ENTER,
        weight = 1.75f,
        swipe = KeySwipe.LEFT
    )

    private fun gearKey(weight: Float = 0.86f) = act("", KeyAction.GEAR, icon = KeyIcon.GEAR, weight = weight)

    private fun globeKey() = act("", KeyAction.GLOBE, icon = KeyIcon.GLOBE, weight = 1.05f)

    private fun abcTop() = KeySpec(KeyAction.LAYER_ABC, text = "ABC", style = ACTIVE, weight = 0.96f)

    private fun abcBottom(weight: Float = 1.25f) =
        KeySpec(KeyAction.LAYER_ABC, text = "ABC", style = ACTIVE, weight = weight)

    private fun openCodeKey(weight: Float = 1.12f) =
        KeySpec(KeyAction.OPEN_CODE, text = "{}", style = MOD, weight = weight)

    private fun controlRow(fnKey: KeySpec? = null) = KeyRow(
        listOf(
            act("Esc", KeyAction.ESC, style = SYM, weight = 1.12f),
            act("Tab", KeyAction.TAB, weight = 1.02f),
            act("Ctrl", KeyAction.CTRL, style = MOD, weight = 1.08f),
            act("Alt", KeyAction.ALT, weight = 1.0f),
            act("", KeyAction.ARROW_LEFT, icon = KeyIcon.ARROW_LEFT, weight = 0.82f, repeatable = true),
            act("", KeyAction.ARROW_UP, icon = KeyIcon.ARROW_UP, weight = 0.82f, repeatable = true),
            act("", KeyAction.ARROW_DOWN, icon = KeyIcon.ARROW_DOWN, weight = 0.82f, repeatable = true),
            act("", KeyAction.ARROW_RIGHT, icon = KeyIcon.ARROW_RIGHT, weight = 0.82f, repeatable = true),
            fnKey ?: act("Fn", KeyAction.LAYER_FN, style = MOD, weight = 0.96f),
            gearKey()
        ),
        ROW0_SCALE
    )

    private fun bottomRow(
        first: KeySpec,
        codeKey: KeySpec = openCodeKey(),
        navKey: KeySpec = act("Nav", KeyAction.LAYER_NAV, style = MOD, weight = 1.2f)
    ) = KeyRow(
        listOf(
            first,
            globeKey(),
            codeKey,
            ch(",", hint = "<", weight = 0.8f),
            spaceKey(),
            ch(".", hint = ">", weight = 0.8f),
            navKey,
            enterKey()
        ),
        1f
    )

    private val shellSymbols = listOf("/", "-", "_", "~", "|", "$", "=", ":", "'", "\"")
    private val shellHomeHints = listOf("!", "@", "#", "&", "*", "(", ")", "[", "]")
    private val shellBottomHints = listOf("`", "\\", ";", "+", "?", "{", "}")

    val shell: KeyLayer = KeyLayer(
        listOf(
            controlRow(),
            KeyRow(shellSymbols.map { ch(it, style = SYM) }, ROW1_SCALE),
            KeyRow(letters("qwertyuiop", listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"))),
            KeyRow(letters("asdfghjkl", shellHomeHints)),
            KeyRow(
                listOf(shiftKey()) +
                    letters("zxcvbnm", shellBottomHints) +
                    backspaceKey()
            ),
            bottomRow(act("123", KeyAction.LAYER_123, style = MOD, weight = 1.25f))
        )
    )

    val code: KeyLayer = KeyLayer(
        listOf(
            controlRow(),
            KeyRow(
                listOf(
                    pair("(", ")", "()"), ch(")", style = SYM),
                    pair("[", "]", "[]"), ch("]", style = SYM),
                    pair("{", "}", "{}"), ch("}", style = SYM),
                    pair("<", ">", "<>"), ch(">", style = SYM),
                    pair("'", "'", "''"), pair("\"", "\"", "\"\"")
                ),
                ROW1_SCALE
            ),
            KeyRow("+-*/%=!&|^".map { ch(it.toString()) }),
            KeyRow("_:;?~`\\@#$".map { ch(it.toString()) }),
            KeyRow(
                listOf(shiftKey(1.35f)) +
                    listOf("=>", "->", "==", "!=", "&&", "||").map { ch(it, weight = 1.15f) } +
                    backspaceKey(1.6f)
            ),
            bottomRow(
                act("123", KeyAction.LAYER_123, style = MOD, weight = 1.25f),
                codeKey = abcBottom(1.12f)
            )
        )
    )

    val digits: KeyLayer = KeyLayer(
        listOf(
            controlRow(),
            KeyRow(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").mapIndexed { i, d ->
                    ch(d, hint = listOf("!", "@", "#", "$", "%", "^", "&", "*", "(", ")")[i], style = SYM)
                },
                ROW1_SCALE
            ),
            KeyRow(letters("qwertyuiop", listOf("/", "-", "_", "~", "|", "$", "=", ":", "'", "\""))),
            KeyRow(letters("asdfghjkl", shellHomeHints)),
            KeyRow(
                listOf(shiftKey()) +
                    letters("zxcvbnm", shellBottomHints) +
                    backspaceKey()
            ),
            bottomRow(abcBottom(), codeKey = openCodeKey())
        )
    )

    private val numRowWeights = listOf(0.95f, 0.95f, 1.15f, 1.15f, 1.15f, 0.95f, 0.95f)

    private fun numpadRow(specs: List<KeySpec>) = KeyRow(specs.mapIndexed { i, s ->
        KeySpec(
            s.action, text = s.text, hint = s.hint, arg = s.arg, style = s.style,
            weight = numRowWeights[i]
        )
    })

    private fun nchar(text: String, style: Int) = ch(text, style = style)

    val numpad: KeyLayer = KeyLayer(
        listOf(
            controlRow(),
            numpadRow(
                listOf(
                    nchar("A", SYM), nchar("B", SYM),
                    nchar("7", LET), nchar("8", LET), nchar("9", LET),
                    nchar("+", LET), nchar("-", LET)
                )
            ),
            numpadRow(
                listOf(
                    nchar("C", SYM), nchar("D", SYM),
                    nchar("4", LET), nchar("5", LET), nchar("6", LET),
                    nchar("*", LET), nchar("/", LET)
                )
            ),
            numpadRow(
                listOf(
                    nchar("E", SYM), nchar("F", SYM),
                    nchar("1", LET), nchar("2", LET), nchar("3", LET),
                    nchar("%", LET), nchar("=", LET)
                )
            ),
            KeyRow(
                listOf(
                    shiftKey(1.4f),
                    nchar("x", SYM),
                    nchar(":", LET),
                    nchar("0", LET),
                    nchar("00", LET),
                    nchar("_", LET),
                    backspaceKey(1.5f)
                )
            ),
            bottomRow(abcBottom(), codeKey = openCodeKey())
        )
    )

    private const val DIAL_ROW_SCALE = 1.32f

    private fun dialKey(digit: String) = KeySpec(
        action = KeyAction.CHAR,
        text = digit,
        style = LET
    )

    /**
     * Large numeric dialpad shown automatically for TYPE_CLASS_NUMBER and
     * TYPE_CLASS_PHONE fields (PIN, OTP, phone number, banking/e-wallet apps).
     */
    val dialpad: KeyLayer = KeyLayer(
        listOf(
            KeyRow(listOf(dialKey("1"), dialKey("2"), dialKey("3")), DIAL_ROW_SCALE),
            KeyRow(listOf(dialKey("4"), dialKey("5"), dialKey("6")), DIAL_ROW_SCALE),
            KeyRow(listOf(dialKey("7"), dialKey("8"), dialKey("9")), DIAL_ROW_SCALE),
            KeyRow(
                listOf(
                    backspaceKey(1f),
                    dialKey("0"),
                    KeySpec(
                        action = KeyAction.ENTER,
                        text = "Selesai",
                        style = KeyStyle.ENTER,
                        weight = 1f
                    )
                ),
                DIAL_ROW_SCALE
            )
        )
    )

    private val navShortcutHints = listOf("Ctrl+C", "Ctrl+R", "Ctrl+L", "Ctrl+W", "Ctrl+U")

    val nav: KeyLayer = KeyLayer(
        listOf(
            controlRow(),
            KeyRow(
                listOf(
                    act("Home", KeyAction.NAV_HOME, weight = 1.0f),
                    act("Word", KeyAction.NAV_WORD_LEFT, icon = KeyIcon.ARROW_LEFT, weight = 1.5f),
                    act("", KeyAction.ARROW_UP, icon = KeyIcon.ARROW_UP, weight = 1.0f),
                    act("Word", KeyAction.NAV_WORD_RIGHT, icon = KeyIcon.ARROW_RIGHT, weight = 1.5f),
                    act("End", KeyAction.NAV_END, weight = 1.0f)
                )
            ),
            KeyRow(
                listOf(
                    act("PgUp", KeyAction.NAV_PGUP),
                    act("", KeyAction.ARROW_LEFT, icon = KeyIcon.ARROW_LEFT, repeatable = true),
                    act("", KeyAction.ARROW_DOWN, icon = KeyIcon.ARROW_DOWN, repeatable = true),
                    act("", KeyAction.ARROW_RIGHT, icon = KeyIcon.ARROW_RIGHT, repeatable = true),
                    act("PgDn", KeyAction.NAV_PGDN)
                )
            ),
            KeyRow(
                listOf(
                    act("Stop", KeyAction.NAV_STOP, subLabel = navShortcutHints[0]),
                    act("History", KeyAction.NAV_HISTORY, subLabel = navShortcutHints[1]),
                    act("Clear", KeyAction.NAV_CLEAR, subLabel = navShortcutHints[2]),
                    act("Cut word", KeyAction.NAV_CUT_WORD, subLabel = navShortcutHints[3]),
                    act("Cut left", KeyAction.NAV_CUT_LEFT, subLabel = navShortcutHints[4])
                )
            ),
            KeyRow(
                listOf(
                    shiftKey(),
                    act("Cut", KeyAction.NAV_CUT, weight = 1.05f),
                    act("Copy", KeyAction.NAV_COPY, weight = 1.05f),
                    act("Paste", KeyAction.NAV_PASTE, weight = 1.05f),
                    deleteForwardKey(),
                    backspaceKey(1.45f)
                )
            ),
            bottomRow(
                act("123", KeyAction.LAYER_123, style = MOD, weight = 1.25f),
                navKey = abcBottom(1.2f)
            )
        )
    )

    private fun fnKey(i: Int) = act("F$i", KeyAction.FN_FUNCTION, arg = i.toString())

    private fun snippet(text: String, label: String, action: KeyAction = KeyAction.SNIPPET_TEXT, weight: Float = 1f, hint: String = "") =
        KeySpec(action = action, text = label, arg = text, hint = hint, style = SNIP, weight = weight)

    private val fnEditKey = act(
        "", KeyAction.EDIT_MACROS, style = MOD, icon = KeyIcon.EDIT, weight = 1.05f,
        longPress = KeyAction.LAYER_MACROS
    )

    val fn: KeyLayer = KeyLayer(
        listOf(
            controlRow(abcTop()),
            KeyRow((1..6).map { fnKey(it) }),
            KeyRow((7..12).map { fnKey(it) }),
            KeyRow(
                listOf(
                    snippet("ssh user@host", "ssh user@host", weight = 2.2f),
                    snippet("git status -sb", "git status -sb", weight = 1.45f),
                    snippet("ls -la", "ls -la", weight = 1.45f),
                    act("Ins", KeyAction.NAV_INSERT, weight = 1.0f)
                )
            ),
            KeyRow(
                listOf(
                    shiftKey(1.45f),
                    snippet("sudo !!", "sudo !!", weight = 1.55f),
                    snippet("npm run dev", "npm run dev", weight = 2.3f),
                    fnEditKey,
                    backspaceKey(1.45f)
                )
            ),
            bottomRow(act("123", KeyAction.LAYER_123, style = MOD, weight = 1.25f))
        )
    )

    val macros: KeyLayer = KeyLayer(
        listOf(
            controlRow(),
            KeyRow(
                listOf(
                    snippet("ssh user@host", "ssh", weight = 1f, hint = "ssh user@host"),
                    snippet("git status -sb", "> git status", KeyAction.SNIPPET_RUN, hint = "git status -sb")
                )
            ),
            KeyRow(
                listOf(
                    snippet("ls -la", "ls -la", hint = "ls -la"),
                    snippet("sudo !!", "sudo !!", hint = "sudo !!")
                )
            ),
            KeyRow(
                listOf(
                    snippet("npm run dev", "npm run dev", hint = "npm run dev"),
                    snippet("docker ps --format \"table {{.ID}}\\t{{.Image}}\\t{{.Status}}\"", "docker ps", hint = "docker ps --format ...")
                )
            ),
            KeyRow(
                listOf(
                    snippet("git add . && git commit -m \"update\" && git push", "My Custom Macro", hint = "git add . && git commit ..."),
                    snippet("<C-c><C-l>", "cancel + clear", KeyAction.SNIPPET_KEYS, hint = "<C-c><C-l>")
                )
            ),
            KeyRow(
                listOf(
                    abcBottom(1.0f),
                    act("+ Macros", KeyAction.GEAR, style = MOD, weight = 1.6f),
                    snippet("git status -sb", "▶ git status", KeyAction.SNIPPET_RUN, weight = 1.9f),
                    act("Paste", KeyAction.NAV_PASTE, style = MOD, weight = 1.5f),
                    gearKey(0.8f)
                )
            )
        )
    )

    fun get(layer: Layer): KeyLayer = when (layer) {
        Layer.SHELL -> shell
        Layer.CODE -> code
        Layer.DIGITS -> digits
        Layer.NUMPAD -> numpad
        Layer.DIALPAD -> dialpad
        Layer.NAV -> nav
        Layer.FN -> fn
        Layer.MACROS -> macros
    }
}
