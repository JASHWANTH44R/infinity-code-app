package com.infinitycode.editor

/* Lightweight static editor checks (moved from the former SoraSyntaxLanguage file). */


/**
 * Real lightweight static buffer checks for the Editor Problems panel (clearly labeled as local
 * static checks — never pretending to be a full LSP server).
 */
fun computeStaticProblems(relativePath: String, content: String): List<EditorProblem> {
    val problems = mutableListOf<EditorProblem>()
    val ext = relativePath.substringAfterLast('.', "").lowercase()

    // 1. Strict RFC 8259 JSON validation with exact line/column error reporting
    if (ext == "json" && content.isNotBlank()) {
        validateStrictJson(content)?.let { (line, col, msg) ->
            problems.add(
                EditorProblem(
                    relativePath = relativePath,
                    line = line,
                    column = col,
                    severity = ProblemSeverity.ERROR,
                    message = "JSON syntax error: $msg",
                    source = "JSON parser",
                )
            )
        }
    }

    // 2. Bracket/brace/parenthesis balance check (for code & JSON files)
    if (ext in setOf("kt", "kts", "java", "js", "ts", "tsx", "jsx", "json", "c", "cpp", "rs", "go", "css", "py")) {
        data class OpenDelim(val ch: Char, val line: Int, val col: Int)
        val stack = ArrayDeque<OpenDelim>()
        val lines = content.split('\n')
        for ((idx, line) in lines.withIndex()) {
            var inSingle = false
            var inDouble = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                if (!inSingle && !inDouble) {
                    if (c == '/' && i + 1 < line.length && line[i + 1] == '/') break
                    if (ext == "py" && c == '#') break
                }
                if (c == '\\' && (inSingle || inDouble)) {
                    i += 2
                    continue
                }
                if (c == '\'' && !inDouble) {
                    inSingle = !inSingle
                } else if (c == '"' && !inSingle) {
                    inDouble = !inDouble
                } else if (!inSingle && !inDouble) {
                    when (c) {
                        '(', '[', '{' -> stack.addLast(OpenDelim(c, idx + 1, i + 1))
                        ')', ']', '}' -> {
                            val expectedOpen = when (c) {
                                ')' -> '('
                                ']' -> '['
                                else -> '{'
                            }
                            val top = stack.lastOrNull()
                            if (top == null) {
                                problems.add(
                                    EditorProblem(
                                        relativePath = relativePath,
                                        line = idx + 1,
                                        column = i + 1,
                                        severity = ProblemSeverity.ERROR,
                                        message = "Unexpected closing '$c' with no matching '$expectedOpen'.",
                                        source = "Delimiter check",
                                    )
                                )
                            } else if (top.ch != expectedOpen) {
                                problems.add(
                                    EditorProblem(
                                        relativePath = relativePath,
                                        line = idx + 1,
                                        column = i + 1,
                                        severity = ProblemSeverity.ERROR,
                                        message = "Mismatched '$c': expected closing for '${top.ch}' opened at line ${top.line}.",
                                        source = "Delimiter check",
                                    )
                                )
                                stack.removeLast()
                            } else {
                                stack.removeLast()
                            }
                        }
                    }
                }
                i++
            }
        }
        for (unclosed in stack.take(5)) {
            problems.add(
                EditorProblem(
                    relativePath = relativePath,
                    line = unclosed.line,
                    column = unclosed.col,
                    severity = ProblemSeverity.ERROR,
                    message = "Unclosed '${unclosed.ch}' opened at line ${unclosed.line}, col ${unclosed.col}.",
                    source = "Delimiter check",
                )
            )
        }
    }

    // 3. TODO / FIXME markers (capped at 20)
    val lines = content.split('\n')
    var todoCount = 0
    for ((idx, line) in lines.withIndex()) {
        val markerIdx = line.indexOf("FIXME").takeIf { it >= 0 } ?: line.indexOf("TODO")
        if (markerIdx >= 0 && todoCount < 20) {
            todoCount++
            problems.add(
                EditorProblem(
                    relativePath = relativePath,
                    line = idx + 1,
                    column = markerIdx + 1,
                    severity = ProblemSeverity.INFO,
                    message = line.substring(markerIdx).trim().take(100),
                    source = "Marker",
                )
            )
        }
    }

    return problems
}

private fun validateStrictJson(input: String): Triple<Int, Int, String>? {
    var pos = 0
    var line = 1
    var col = 1
    val len = input.length

    fun fail(msg: String): Nothing = throw IllegalArgumentException("$line:$col:$msg")

    fun advance(): Char {
        val ch = input[pos++]
        if (ch == '\n') {
            line++
            col = 1
        } else {
            col++
        }
        return ch
    }

    fun skipWs() {
        while (pos < len && input[pos] in " \t\r\n") advance()
    }

    fun parseString() {
        if (pos >= len || advance() != '"') fail("Expected '\"'")
        while (pos < len) {
            val ch = advance()
            if (ch == '"') return
            if (ch < ' ') fail("Unescaped control character in string")
            if (ch == '\\') {
                if (pos >= len) fail("Unterminated escape sequence")
                when (advance()) {
                    '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                    'u' -> repeat(4) {
                        if (pos >= len || advance() !in "0123456789abcdefABCDEF") {
                            fail("Invalid unicode escape")
                        }
                    }
                    else -> fail("Invalid escape character")
                }
            }
        }
        fail("Unterminated string")
    }

    fun parseNumber() {
        if (pos < len && input[pos] == '-') advance()
        if (pos >= len) fail("Expected digit")
        if (input[pos] == '0') {
            advance()
        } else if (input[pos] in '1'..'9') {
            while (pos < len && input[pos] in '0'..'9') advance()
        } else {
            fail("Invalid number")
        }
        if (pos < len && input[pos] == '.') {
            advance()
            if (pos >= len || input[pos] !in '0'..'9') fail("Expected digit after decimal point")
            while (pos < len && input[pos] in '0'..'9') advance()
        }
        if (pos < len && (input[pos] == 'e' || input[pos] == 'E')) {
            advance()
            if (pos < len && (input[pos] == '+' || input[pos] == '-')) advance()
            if (pos >= len || input[pos] !in '0'..'9') fail("Expected exponent digit")
            while (pos < len && input[pos] in '0'..'9') advance()
        }
    }

    fun parseLiteral(lit: String) {
        for (expected in lit) {
            if (pos >= len || advance() != expected) fail("Expected '$lit'")
        }
    }

    lateinit var parseValue: (Int) -> Unit
    parseValue = { depth ->
        if (depth > 128) fail("Maximum nesting depth exceeded")
        skipWs()
        if (pos >= len) fail("Unexpected end of JSON input")
        when (input[pos]) {
            '{' -> {
                advance()
                skipWs()
                if (pos < len && input[pos] == '}') {
                    advance()
                } else {
                    while (true) {
                        skipWs()
                        if (pos >= len || input[pos] != '"') fail("Expected property name string")
                        parseString()
                        skipWs()
                        if (pos >= len || advance() != ':') fail("Expected ':' after property name")
                        parseValue(depth + 1)
                        skipWs()
                        if (pos >= len) fail("Unterminated object")
                        when (advance()) {
                            ',' -> continue
                            '}' -> break
                            else -> fail("Expected ',' or '}' in object")
                        }
                    }
                }
            }
            '[' -> {
                advance()
                skipWs()
                if (pos < len && input[pos] == ']') {
                    advance()
                } else {
                    while (true) {
                        parseValue(depth + 1)
                        skipWs()
                        if (pos >= len) fail("Unterminated array")
                        when (advance()) {
                            ',' -> continue
                            ']' -> break
                            else -> fail("Expected ',' or ']' in array")
                        }
                    }
                }
            }
            '"' -> parseString()
            't' -> parseLiteral("true")
            'f' -> parseLiteral("false")
            'n' -> parseLiteral("null")
            '-', in '0'..'9' -> parseNumber()
            else -> fail("Unexpected token '${input[pos]}'")
        }
    }

    return try {
        parseValue(0)
        skipWs()
        if (pos < len) fail("Unexpected trailing token '${input[pos]}'")
        null
    } catch (e: IllegalArgumentException) {
        val parts = (e.message ?: "1:1:Invalid JSON").split(":", limit = 3)
        val errLine = parts.getOrNull(0)?.toIntOrNull() ?: 1
        val errCol = parts.getOrNull(1)?.toIntOrNull() ?: 1
        val errMsg = parts.getOrNull(2) ?: "Invalid JSON"
        Triple(errLine, errCol, errMsg)
    }
}

