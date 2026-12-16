package com.nativepy.fridainjector

/**
 * Best-effort TypeScript -> JavaScript stripper for frida scripts dropped in as .ts.
 *
 * It is NOT a real TypeScript compiler. It scans with awareness of strings, template
 * literals and comments (so those are never touched), then removes TS-only syntax:
 * type annotations, `interface`/`type`/`declare`, `import type`, `as` casts, non-null `!`.
 * Decorators, enums with bodies, generics on calls and other advanced constructs are left
 * as-is and may need pre-compiling with frida-compile. The UI warns about this.
 *
 * shortcut: heuristic stripper, not a parser; upgrade to frida-compile output if a script
 * with exotic types fails to load.
 */
object TsStripper {

    fun strip(src: String): String {
        val out = StringBuilder(src.length)
        val frames = ArrayDeque<IntArray>()   // [openCharCode, ternaryQuestionCount]
        var declAnno = false                   // inside a const/let/var declarator, before '=' / ';'
        var i = 0
        val n = src.length

        fun atStatementStart(): Boolean {
            var k = out.length - 1
            while (k >= 0 && out[k].isWhitespace()) k--
            return k < 0 || out[k] == ';' || out[k] == '{' || out[k] == '}'
        }

        fun prevNonSpace(): Char {
            var k = out.length - 1
            while (k >= 0 && (out[k] == ' ' || out[k] == '\t')) k--
            return if (k >= 0) out[k] else '\u0000'
        }

        // Consume a balanced type expression from [start]; return the index after it.
        // braceOpens=true lets `{...}` object/tuple types be consumed; false stops at `{` (a function body).
        fun skipType(start: Int, braceOpens: Boolean): Int {
            var j = start
            var depth = 0
            while (j < n) {
                when (src[j]) {
                    '<', '(', '[' -> depth++
                    '>' -> if (depth > 0) depth--
                    ')', ']' -> { if (depth == 0) return j; depth-- }
                    '{' -> if (braceOpens) depth++ else if (depth == 0) return j
                    '}' -> { if (depth == 0) return j; depth-- }
                    ',', ';', '=', '\n' -> if (depth == 0) return j
                }
                j++
            }
            return j
        }

        while (i < n) {
            val c = src[i]

            // line comment
            if (c == '/' && i + 1 < n && src[i + 1] == '/') {
                while (i < n && src[i] != '\n') { out.append(src[i]); i++ }
                continue
            }
            // block comment
            if (c == '/' && i + 1 < n && src[i + 1] == '*') {
                out.append("/*"); i += 2
                while (i < n && !(src[i] == '*' && i + 1 < n && src[i + 1] == '/')) { out.append(src[i]); i++ }
                if (i < n) { out.append("*/"); i += 2 }
                continue
            }
            // string / template
            if (c == '\'' || c == '"' || c == '`') {
                out.append(c); i++
                while (i < n) {
                    val d = src[i]; out.append(d); i++
                    if (d == '\\' && i < n) { out.append(src[i]); i++; continue }
                    if (d == c) break
                }
                continue
            }

            // statement-start TS declarations
            if (atStatementStart()) {
                val rest = src.substring(i)
                val block = Regex("^(export\\s+)?(interface|namespace)\\b").find(rest)
                if (block != null) {
                    var j = i + block.value.length
                    while (j < n && src[j] != '{') j++
                    var depth = 0
                    while (j < n) { if (src[j] == '{') depth++ else if (src[j] == '}') { depth--; if (depth == 0) { j++; break } }; j++ }
                    i = j; continue
                }
                val line = Regex("^(export\\s+)?(import\\s+type|declare)\\b").find(rest)
                if (line != null) {
                    var j = i + line.value.length
                    while (j < n && src[j] != ';' && src[j] != '\n') j++
                    if (j < n) j++      // consume the ';' / newline
                    i = j; continue
                }
                val alias = Regex("^(export\\s+)?type\\s+[A-Za-z_$][\\w$]*\\s*(<[^=]*>)?\\s*=").find(rest)
                if (alias != null) {
                    var j = skipType(i + alias.value.length, braceOpens = true)
                    if (j < n && src[j] == ';') j++
                    i = j; continue
                }
                if (Regex("^(export\\s+)?(const|let|var)\\b").containsMatchIn(rest)) declAnno = true
            }

            // `as Type` cast
            if (c == 'a' && src.startsWith("as", i) &&
                (i == 0 || (!src[i - 1].isLetterOrDigit() && src[i - 1] != '_' && src[i - 1] != '$')) &&
                i + 2 < n && (src[i + 2] == ' ' || src[i + 2] == '\t')
            ) { i = skipType(i + 2, braceOpens = true); continue }

            // non-null assertion `x!`
            if (c == '!') {
                val next = if (i + 1 < n) src[i + 1] else '\u0000'
                if (next == '.' || next == ')' || next == ']' || next == ',' || next == ';' || next == ' ' || next == '\n' || next == '\u0000') {
                    val p = prevNonSpace()
                    if (p.isLetterOrDigit() || p == '_' || p == '$' || p == ')' || p == ']') { i++; continue }
                }
            }

            // brackets
            if (c == '(' || c == '[' || c == '{') {
                if (c == '{') declAnno = false
                frames.addLast(intArrayOf(c.code, 0)); out.append(c); i++; continue
            }
            if (c == ')' || c == ']' || c == '}') { if (frames.isNotEmpty()) frames.removeLast(); out.append(c); i++; continue }

            // ternary tracking (so a param-list `cond ? a : b` isn't mistaken for an annotation)
            if (c == '?') {
                val next = if (i + 1 < n) src[i + 1] else ' '
                if (next != '.' && next != '?' && next != ':' && frames.isNotEmpty()) frames.last()[1]++
            }

            // type annotation `:`
            if (c == ':') {
                val inParen = frames.isNotEmpty() && frames.last()[0] == '('.code
                val afterParen = prevNonSpace() == ')'
                val atDeclTop = frames.isEmpty() && declAnno
                val dangling = if (frames.isNotEmpty()) frames.last()[1] else 0
                val p = prevNonSpace()
                val eligible = (afterParen || (inParen && dangling == 0) || atDeclTop) &&
                    (p.isLetterOrDigit() || p == '_' || p == '$' || p == ')' || p == ']' || p == '?')
                if (eligible) {
                    var k = out.length - 1
                    while (k >= 0 && (out[k] == ' ' || out[k] == '\t')) k--
                    if (k >= 0 && out[k] == '?') out.deleteCharAt(k)   // optional-param `?`
                    i = skipType(i + 1, braceOpens = !afterParen)
                    continue
                }
            }

            if (c == '=' || c == ';') declAnno = false
            out.append(c); i++
        }
        return out.toString()
    }
}
