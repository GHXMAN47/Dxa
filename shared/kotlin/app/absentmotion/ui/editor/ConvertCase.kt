package app.absentmotion.ui.editor

import app.absentmotion.model.*

enum class CaseMode(val label: String) {
    UPPERCASE("UPPERCASE"),
    LOWERCASE("lowercase"),
    TITLE("Title Case"),
    SENTENCE("Sentence case"),
    TOGGLE("tOGGLE cASE"),
}

fun convertCase(text: String, mode: CaseMode): String = when (mode) {
    CaseMode.UPPERCASE -> text.uppercase()
    CaseMode.LOWERCASE -> text.lowercase()
    CaseMode.TITLE -> text.split(Regex("(?<=\\s)")).joinToString("") { part ->
        part.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }
    CaseMode.SENTENCE -> {
        val lower = text.lowercase()
        val sb = StringBuilder(lower.length)
        var capitalize = true
        for (c in lower) {
            if (capitalize && c.isLetter()) { sb.append(c.uppercaseChar()); capitalize = false }
            else sb.append(c)
            if (c == '.' || c == '!' || c == '?') capitalize = true
        }
        sb.toString()
    }
    CaseMode.TOGGLE -> text.map { c -> if (c.isUpperCase()) c.lowercaseChar() else if (c.isLowerCase()) c.uppercaseChar() else c }.joinToString("")
}

fun Layer.withConvertedCase(mode: CaseMode): Layer = withContent(convertCase(content, mode))