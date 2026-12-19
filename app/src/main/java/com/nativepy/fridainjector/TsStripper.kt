package com.nativepy.fridainjector

/**
 * Best-effort TypeScript -> JavaScript stripper for frida scripts dropped in as .ts.
 *
 * It is NOT a real TypeScript compiler. It scans with awareness of strings, template literals and
 * comments (so those are never touched), then removes/transforms TS-only syntax: type annotations,
 * `interface`/`type`/`namespace`/`declare`, `import type` and inline `type` specifiers, `as`/`satisfies`
 * casts, non-null `!`, decorators, class member modifiers (public/private/…), generic type arguments
 * on declarations and calls, `implements` clauses, and `enum` (rewritten to a frozen object).
 *
 * It still can't cover everything. [validate] reports leftover TS that would be invalid JavaScript so
 * the caller can refuse a script instead of injecting something that throws, and the UI points at
 * frida-compile for anything exotic.
 */
object TsStripper {

    fun strip(src: String): String {
        val out = StringBuilder(src.length)
        // frame: [openCharCode, ternaryCount, classBody(0/1)]
        val frames = ArrayDeque<IntArray>()
        var declAnno = false          // inside a const/let/var declarator, before '=' / ';'
        var pendingClassBody = false  // the next '{' opens a class body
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

        fun inClassBody() = frames.isNotEmpty() && frames.last()[2] == 1

        fun identStart(c: Char) = c.isLetter() || c == '_' || c == '$'

        // Consume a balanced type expression from [start]; return the index after it.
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

        // Balanced <...> of type-ish chars ending right before '(' (a call/new/decl generic).
        // Returns the index after '>' when it is one, else -1 (so '<' stays as a less-than operator).
        fun callGenerics(start: Int): Int {
            var j = start
            var depth = 0
            while (j < n) {
                when (src[j]) {
                    '<' -> depth++
                    '>' -> {
                        depth--
                        if (depth == 0) {
                            var k = j + 1
                            while (k < n && (src[k] == ' ' || src[k] == '\t')) k++
                            return if (k < n && src[k] == '(') j + 1 else -1
                        }
                    }
                    ';', '{', '}', '\n', '=', '+', '*', '/', '%', '(', ')' -> return -1
                }
                j++
            }
            return -1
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

            // decorators: @Name, @Name(...), @ns.Name(...) at a statement / member start
            if (c == '@' && atStatementStart()) {
                var j = i + 1
                while (j < n && (src[j].isLetterOrDigit() || src[j] == '_' || src[j] == '$' || src[j] == '.')) j++
                if (j < n && src[j] == '(') {
                    var depth = 0
                    while (j < n) { if (src[j] == '(') depth++ else if (src[j] == ')') { depth--; if (depth == 0) { j++; break } }; j++ }
                }
                while (j < n && src[j].isWhitespace()) j++
                i = j; continue
            }

            // statement-start TS constructs
            if (atStatementStart()) {
                val rest = src.substring(i)

                // enum -> frozen object (the plain member reads keep working)
                val en = Regex("^(export\\s+)?(const\\s+)?enum\\s+([A-Za-z_$][\\w$]*)\\s*\\{").find(rest)
                if (en != null) {
                    var j = i + en.value.length
                    var depth = 1
                    val body = StringBuilder()
                    while (j < n && depth > 0) {
                        val ch = src[j]
                        if (ch == '{') depth++ else if (ch == '}') { depth--; if (depth == 0) { j++; break } }
                        body.append(ch); j++
                    }
                    out.append(en.groupValues[1]).append("const ").append(en.groupValues[3]).append(" = Object.freeze({")
                    var auto = 0
                    for (raw in splitTopLevel(body.toString())) {
                        val m = raw.trim(); if (m.isEmpty()) continue
                        val eq = m.indexOf('=')
                        if (eq >= 0) {
                            val value = m.substring(eq + 1).trim()
                            out.append(" ").append(keyLit(m.substring(0, eq).trim().trim('"', '\''))).append(": ").append(value).append(",")
                            value.toIntOrNull()?.let { auto = it + 1 }
                        } else {
                            out.append(" ").append(keyLit(m.trim('"', '\''))).append(": ").append(auto).append(",")
                            auto++
                        }
                    }
                    out.append(" })")
                    i = j; continue
                }

                val block = Regex("^(export\\s+)?(interface|namespace)\\b").find(rest)
                if (block != null) {
                    var j = i + block.value.length
                    while (j < n && src[j] != '{') j++
                    var depth = 0
                    while (j < n) { if (src[j] == '{') depth++ else if (src[j] == '}') { depth--; if (depth == 0) { j++; break } }; j++ }
                    i = j; continue
                }
                // declare block (declare global {...}) or line (declare const …)
                val decl = Regex("^(export\\s+)?declare\\b").find(rest)
                if (decl != null) {
                    var j = i + decl.value.length
                    while (j < n && src[j] != '{' && src[j] != ';' && src[j] != '\n') j++
                    if (j < n && src[j] == '{') {
                        var depth = 0
                        while (j < n) { if (src[j] == '{') depth++ else if (src[j] == '}') { depth--; if (depth == 0) { j++; break } }; j++ }
                    } else if (j < n) j++
                    i = j; continue
                }
                val impType = Regex("^(export\\s+)?import\\s+type\\b").find(rest)
                if (impType != null) {
                    var j = i + impType.value.length
                    while (j < n && src[j] != ';' && src[j] != '\n') j++
                    if (j < n) j++
                    i = j; continue
                }
                // normal import: drop inline `type` specifiers (`import { type A, b }`)
                if (Regex("^import\\b").containsMatchIn(rest)) {
                    var j = i; var brace = 0
                    while (j < n) {
                        val ch = src[j]
                        if (ch == '{') brace++ else if (ch == '}') brace-- else if ((ch == ';' || ch == '\n') && brace <= 0) { if (ch == ';') j++; break }
                        j++
                    }
                    out.append(src.substring(i, j).replace(Regex("([{,]\\s*)type\\s+"), "$1"))
                    i = j; continue
                }
                val alias = Regex("^(export\\s+)?type\\s+[A-Za-z_$][\\w$]*\\s*(<[^=]*>)?\\s*=").find(rest)
                if (alias != null) {
                    var j = skipType(i + alias.value.length, braceOpens = true)
                    if (j < n && src[j] == ';') j++
                    i = j; continue
                }

                // class header: keep `class Name extends Base`, drop generics + `implements …`
                val cls = Regex("^(export\\s+(default\\s+)?)?(abstract\\s+)?class\\b").find(rest)
                if (cls != null) {
                    out.append(cls.value.replace(Regex("\\babstract\\s+"), ""))
                    var j = i + cls.value.length
                    var depth = 0
                    val h = StringBuilder()
                    while (j < n) {
                        val ch = src[j]
                        if (ch == '<') depth++ else if (ch == '>') { if (depth > 0) depth-- } else if (ch == '{' && depth == 0) break
                        h.append(ch); j++
                    }
                    var header = h.toString()
                    while (Regex("<[^<>]*>").containsMatchIn(header)) header = header.replace(Regex("<[^<>]*>"), "")
                    header = header.replace(Regex("\\bimplements\\b[\\s\\S]*$"), "")
                    out.append(header)
                    pendingClassBody = true
                    i = j; continue
                }
                // leading `override` before a member; `abstract` is left for leftoverTs to refuse,
                // since stripping it from an abstract (body-less) method yields invalid `foo();`.
                val lead = Regex("^override\\s+(?=[A-Za-z_$])").find(rest)
                if (lead != null) { i += lead.value.length; continue }

                if (Regex("^(export\\s+)?(const|let|var)\\b").containsMatchIn(rest)) declAnno = true

                // class-body member modifiers
                if (inClassBody()) {
                    // Strip only modifiers that leave valid members; abstract/declare members have no
                    // body, so leave them for leftoverTs to refuse rather than emit `foo();`.
                    val mod = Regex("^(public|private|protected|readonly|override)\\s+(?=[A-Za-z_$#])").find(rest)
                    if (mod != null) { i += mod.value.length; continue }
                }
            }

            // `as Type` / `satisfies Type` cast
            if (c == 'a' && src.startsWith("as", i) &&
                (i == 0 || (!src[i - 1].isLetterOrDigit() && src[i - 1] != '_' && src[i - 1] != '$')) &&
                i + 2 < n && (src[i + 2] == ' ' || src[i + 2] == '\t')
            ) { i = skipType(i + 2, braceOpens = true); continue }
            if (c == 's' && src.startsWith("satisfies", i) &&
                (i == 0 || (!src[i - 1].isLetterOrDigit() && src[i - 1] != '_' && src[i - 1] != '$')) &&
                i + 9 <= n && (i + 9 == n || (src[i + 9] == ' ' || src[i + 9] == '\t'))
            ) { i = skipType(i + 9, braceOpens = true); continue }

            // non-null assertion `x!`
            if (c == '!') {
                val next = if (i + 1 < n) src[i + 1] else '\u0000'
                if (next == '.' || next == ')' || next == ']' || next == ',' || next == ';' || next == ' ' || next == '\n' || next == '\u0000') {
                    val p = prevNonSpace()
                    if (p.isLetterOrDigit() || p == '_' || p == '$' || p == ')' || p == ']') { i++; continue }
                }
            }

            // generic type arguments on a call / new / decl: Name<...>(   )<...>(   ]<...>(
            if (c == '<') {
                val p = prevNonSpace()
                val nxt = if (i + 1 < n) src[i + 1] else ' '
                if ((p.isLetterOrDigit() || p == '_' || p == '$' || p == ')' || p == ']') && nxt != '=' && nxt != '<' && !nxt.isWhitespace()) {
                    val end = callGenerics(i)
                    if (end > i) { i = end; continue }
                }
            }

            // brackets
            if (c == '(' || c == '[' || c == '{') {
                val classBody = if (c == '{' && pendingClassBody) 1 else 0
                if (c == '{') { declAnno = false; pendingClassBody = false }
                frames.addLast(intArrayOf(c.code, 0, classBody)); out.append(c); i++; continue
            }
            if (c == ')' || c == ']' || c == '}') { if (frames.isNotEmpty()) frames.removeLast(); out.append(c); i++; continue }

            // ternary tracking (so `cond ? a : b` isn't mistaken for an annotation)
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
                val identish = p.isLetterOrDigit() || p == '_' || p == '$' || p == ')' || p == ']' || p == '?'
                val eligible = identish && (afterParen || ((inParen || atDeclTop || inClassBody()) && dangling == 0))
                if (eligible) {
                    var k = out.length - 1
                    while (k >= 0 && (out[k] == ' ' || out[k] == '\t')) k--
                    if (k >= 0 && out[k] == '?') out.deleteCharAt(k)   // optional-param / field `?`
                    i = skipType(i + 1, braceOpens = !afterParen)
                    continue
                } else if (frames.isNotEmpty() && frames.last()[1] > 0) {
                    frames.last()[1]--   // this ':' closed a ternary
                }
            }

            if (c == '=' || c == ';') declAnno = false
            out.append(c); i++
        }
        return out.toString()
    }

    /** Split a `{...}` enum body on top-level commas (ignoring nested brackets and strings). */
    private fun splitTopLevel(s: String): List<String> {
        val parts = ArrayList<String>()
        val sb = StringBuilder()
        var depth = 0; var quote = '\u0000'
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                quote != '\u0000' -> { sb.append(c); if (c == '\\' && i + 1 < s.length) { sb.append(s[i + 1]); i++ } else if (c == quote) quote = '\u0000' }
                c == '\'' || c == '"' || c == '`' -> { quote = c; sb.append(c) }
                c == '(' || c == '[' || c == '{' || c == '<' -> { depth++; sb.append(c) }
                c == ')' || c == ']' || c == '}' || c == '>' -> { depth--; sb.append(c) }
                c == ',' && depth == 0 -> { parts.add(sb.toString()); sb.clear() }
                else -> sb.append(c)
            }
            i++
        }
        if (sb.isNotBlank()) parts.add(sb.toString())
        return parts
    }

    private fun keyLit(key: String) =
        if (key.isNotEmpty() && (key[0].isLetter() || key[0] == '_' || key[0] == '$') && key.all { it.isLetterOrDigit() || it == '_' || it == '$' }) key
        else "\"$key\""

    /**
     * Looks for TS-only syntax the stripper couldn't remove, which would make [code] invalid
     * JavaScript. Returns a short human label for the first one found, or null if it looks clean.
     * String and comment contents are blanked first so matches inside them don't count.
     */
    fun leftoverTs(code: String): String? {
        val sb = StringBuilder(code.length)
        var i = 0; val n = code.length
        while (i < n) {
            val c = code[i]
            if (c == '/' && i + 1 < n && code[i + 1] == '/') { while (i < n && code[i] != '\n') i++; continue }
            if (c == '/' && i + 1 < n && code[i + 1] == '*') { i += 2; while (i < n && !(code[i] == '*' && i + 1 < n && code[i + 1] == '/')) i++; i += 2; continue }
            if (c == '\'' || c == '"' || c == '`') {
                val q = c; sb.append(' '); i++
                while (i < n) { val d = code[i]; i++; if (d == '\\' && i < n) { i++; continue }; if (d == q) break; sb.append(' ') }
                continue
            }
            sb.append(c); i++
        }
        val s = sb.toString()
        return when {
            Regex("(^|[^.\\w])(enum)\\s+[A-Za-z_$]").containsMatchIn(s) -> "an enum"
            Regex("(^|[^.\\w])interface\\s+[A-Za-z_$]").containsMatchIn(s) -> "an interface"
            Regex("(^|[^.\\w])implements\\s+[A-Za-z_$]").containsMatchIn(s) -> "an implements clause"
            Regex("(^|\\s)@[A-Za-z_$][\\w$]*").containsMatchIn(s) -> "a decorator"
            Regex("(^|[^.\\w])(public|private|protected|readonly|abstract)\\s+[A-Za-z_$]").containsMatchIn(s) -> "a class member modifier"
            Regex("[A-Za-z_$][\\w$]*<[^<>()=;{}\\n]+>\\s*\\(").containsMatchIn(s) -> "a generic type argument"
            else -> null
        }
    }
}
