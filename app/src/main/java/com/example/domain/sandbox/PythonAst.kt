package com.example.domain.sandbox

enum class PyTokType {
    NEWLINE, INDENT, DEDENT, EOF,
    IDENT, INT, FLOAT, STRING, FSTRING,
    TRUE, FALSE, NONE,
    AND, AS, ASSERT, BREAK, CLASS, CONTINUE, DEF, DEL, ELIF, ELSE,
    EXCEPT, FINALLY, FOR, FROM, GLOBAL, IF, IMPORT, IN, IS, LAMBDA,
    NONLOCAL, NOT, OR, PASS, RAISE, RETURN, TRY, WHILE, WITH,
    PLUS, MINUS, STAR, SLASH, DSLASH, PERCENT, DSTAR,
    EQ, NE, LT, LE, GT, GE,
    ASSIGN, PLUSEQ, MINUSEQ, STAREQ, SLASHEQ, DSLASHEQ, PERCENTEQ, DSTAREQ,
    AMP, PIPE, CARET, TILDE, LSHIFT, RSHIFT,
    LPAREN, RPAREN, LBRACK, RBRACK, LBRACE, RBRACE,
    COMMA, COLON, DOT, SEMI, AT, ARROW,
}

data class PyToken(
    val type: PyTokType,
    val text: String,
    val line: Int,
)

class PySyntaxError(message: String, val line: Int) : RuntimeException("SyntaxError (line $line): $message")

class PythonLexer(private val src: String) {
    private val len = src.length
    private var pos = 0
    private var line = 1
    private var parenDepth = 0
    private val indents = mutableListOf(0)
    private var atLineStart = true

    fun tokenize(): List<PyToken> {
        val out = mutableListOf<PyToken>()
        while (pos < len) {
            if (atLineStart && parenDepth == 0) {
                var indent = 0
                var temp = pos
                while (temp < len && (src[temp] == ' ' || src[temp] == '\t')) {
                    indent += if (src[temp] == '\t') 4 else 1
                    temp++
                }
                if (temp >= len) {
                    pos = temp
                    break
                }
                val ch = src[temp]
                if (ch == '\r' || ch == '\n') {
                    pos = temp + if (ch == '\r' && temp + 1 < len && src[temp + 1] == '\n') 2 else 1
                    line++
                    continue
                }
                if (ch == '#') {
                    pos = temp
                    while (pos < len && src[pos] != '\n') pos++
                    continue
                }
                pos = temp
                atLineStart = false
                val cur = indents.last()
                if (indent > cur) {
                    indents.add(indent)
                    out.add(PyToken(PyTokType.INDENT, "", line))
                } else if (indent < cur) {
                    while (indents.size > 1 && indents.last() > indent) {
                        indents.removeAt(indents.lastIndex)
                        out.add(PyToken(PyTokType.DEDENT, "", line))
                    }
                    if (indents.last() != indent) {
                        throw PySyntaxError("unindent does not match any outer indentation level", line)
                    }
                }
            }

            if (pos >= len) break
            val ch = src[pos]
            when {
                ch == ' ' || ch == '\t' -> pos++
                ch == '\\' && pos + 1 < len && (src[pos + 1] == '\n' || (src[pos + 1] == '\r' && pos + 2 < len && src[pos + 2] == '\n')) -> {
                    pos += if (src[pos + 1] == '\r') 3 else 2
                    line++
                }
                ch == '#' -> while (pos < len && src[pos] != '\n') pos++
                ch == '\r' || ch == '\n' -> {
                    val step = if (ch == '\r' && pos + 1 < len && src[pos + 1] == '\n') 2 else 1
                    pos += step
                    line++
                    if (parenDepth == 0) {
                        if (out.isNotEmpty() && out.last().type != PyTokType.NEWLINE && out.last().type != PyTokType.INDENT && out.last().type != PyTokType.DEDENT) {
                            out.add(PyToken(PyTokType.NEWLINE, "\n", line - 1))
                        }
                        atLineStart = true
                    }
                }
                isStringPrefix(pos) -> out.add(readString())
                ch == '\'' || ch == '"' -> out.add(readString())
                ch.isDigit() || (ch == '.' && pos + 1 < len && src[pos + 1].isDigit()) -> out.add(readNumber())
                ch.isLetter() || ch == '_' -> out.add(readIdentOrKeyword())
                else -> out.add(readSymbol())
            }
        }
        if (out.isNotEmpty() && out.last().type != PyTokType.NEWLINE && out.last().type != PyTokType.DEDENT) {
            out.add(PyToken(PyTokType.NEWLINE, "\n", line))
        }
        while (indents.size > 1) {
            indents.removeAt(indents.lastIndex)
            out.add(PyToken(PyTokType.DEDENT, "", line))
        }
        out.add(PyToken(PyTokType.EOF, "", line))
        return out
    }

    private fun isStringPrefix(p: Int): Boolean {
        if (p >= len) return false
        val c1 = src[p].lowercaseChar()
        if (c1 in charArrayOf('f', 'r', 'b', 'u')) {
            if (p + 1 < len && (src[p + 1] == '\'' || src[p + 1] == '"')) return true
            if (p + 2 < len && src[p + 1].lowercaseChar() in charArrayOf('f', 'r', 'b', 'u') && (src[p + 2] == '\'' || src[p + 2] == '"')) return true
        }
        return false
    }

    private fun readString(): PyToken {
        val startLine = line
        var isRaw = false
        var isF = false
        while (pos < len && src[pos] != '\'' && src[pos] != '"') {
            val lc = src[pos].lowercaseChar()
            if (lc == 'r') isRaw = true
            if (lc == 'f') isF = true
            pos++
        }
        val quote = src[pos]
        val triple = pos + 2 < len && src[pos + 1] == quote && src[pos + 2] == quote
        pos += if (triple) 3 else 1
        val sb = StringBuilder()
        var exprBraceDepth = 0
        var innerQuote: Char? = null
        while (pos < len) {
            val c = src[pos]
            if (triple) {
                if (pos + 2 < len && c == quote && src[pos + 1] == quote && src[pos + 2] == quote) {
                    pos += 3
                    return PyToken(if (isF) PyTokType.FSTRING else PyTokType.STRING, sb.toString(), startLine)
                }
            } else {
                if (c == quote && exprBraceDepth == 0) {
                    pos++
                    return PyToken(if (isF) PyTokType.FSTRING else PyTokType.STRING, sb.toString(), startLine)
                }
                if (c == '\n') throw PySyntaxError("unterminated string literal", startLine)
            }
            if (isF && innerQuote == null) {
                if (c == '{') {
                    if (exprBraceDepth == 0 && pos + 1 < len && src[pos + 1] == '{') {
                        sb.append("{{")
                        pos += 2
                        continue
                    }
                    exprBraceDepth++
                    sb.append(c)
                    pos++
                    continue
                } else if (c == '}') {
                    if (exprBraceDepth == 0 && pos + 1 < len && src[pos + 1] == '}') {
                        sb.append("}}")
                        pos += 2
                        continue
                    }
                    if (exprBraceDepth > 0) exprBraceDepth--
                    sb.append(c)
                    pos++
                    continue
                } else if (exprBraceDepth > 0 && (c == '\'' || c == '"')) {
                    innerQuote = c
                    sb.append(c)
                    pos++
                    continue
                }
            } else if (isF && innerQuote != null) {
                if (c == '\\' && pos + 1 < len) {
                    val next = src[pos + 1]
                    sb.append(c).append(next)
                    if (next == '\n') line++
                    pos += 2
                    continue
                }
                if (c == innerQuote) {
                    innerQuote = null
                }
                if (c == '\n') line++
                sb.append(c)
                pos++
                continue
            }
            if (c == '\\' && pos + 1 < len) {
                val next = src[pos + 1]
                if (isRaw || (isF && exprBraceDepth > 0 && next in charArrayOf('\'', '"', '\\'))) {
                    sb.append(c).append(next)
                    if (next == '\n') line++
                    pos += 2
                } else {
                    pos += 2
                    when (next) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        '\\' -> sb.append('\\')
                        '\'' -> sb.append('\'')
                        '"' -> sb.append('"')
                        '0' -> sb.append('\u0000')
                        'x' -> {
                            val hex = src.substring(pos, (pos + 2).coerceAtMost(len))
                            val code = hex.toIntOrNull(16)
                            if (code != null) { sb.append(code.toChar()); pos += 2 } else sb.append("\\x")
                        }
                        'u' -> {
                            val hex = src.substring(pos, (pos + 4).coerceAtMost(len))
                            val code = hex.toIntOrNull(16)
                            if (code != null) { sb.append(code.toChar()); pos += 4 } else sb.append("\\u")
                        }
                        '\n' -> line++
                        else -> sb.append('\\').append(next)
                    }
                }
            } else {
                if (c == '\n') line++
                sb.append(c)
                pos++
            }
        }
        throw PySyntaxError("unterminated string literal", startLine)
    }

    private fun readNumber(): PyToken {
        val start = pos
        val startLine = line
        var isFloat = false
        if (src[pos] == '0' && pos + 1 < len && src[pos + 1].lowercaseChar() in charArrayOf('x', 'b', 'o')) {
            pos += 2
            while (pos < len && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
            return PyToken(PyTokType.INT, src.substring(start, pos).replace("_", ""), startLine)
        }
        while (pos < len && (src[pos].isDigit() || src[pos] == '_')) pos++
        if (pos < len && src[pos] == '.' && (pos + 1 >= len || src[pos + 1] != '.')) {
            isFloat = true
            pos++
            while (pos < len && (src[pos].isDigit() || src[pos] == '_')) pos++
        }
        if (pos < len && (src[pos] == 'e' || src[pos] == 'E')) {
            isFloat = true
            pos++
            if (pos < len && (src[pos] == '+' || src[pos] == '-')) pos++
            while (pos < len && (src[pos].isDigit() || src[pos] == '_')) pos++
        }
        val raw = src.substring(start, pos).replace("_", "")
        return PyToken(if (isFloat) PyTokType.FLOAT else PyTokType.INT, raw, startLine)
    }

    private fun readIdentOrKeyword(): PyToken {
        val start = pos
        val startLine = line
        while (pos < len && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
        val text = src.substring(start, pos)
        val type = KEYWORDS[text] ?: PyTokType.IDENT
        return PyToken(type, text, startLine)
    }

    private fun readSymbol(): PyToken {
        val startLine = line
        val c = src[pos]
        val n = if (pos + 1 < len) src[pos + 1] else '\u0000'
        val nn = if (pos + 2 < len) src[pos + 2] else '\u0000'
        if (c == '*' && n == '*' && nn == '=') { pos += 3; return PyToken(PyTokType.DSTAREQ, "**=", startLine) }
        if (c == '/' && n == '/' && nn == '=') { pos += 3; return PyToken(PyTokType.DSLASHEQ, "//=", startLine) }
        val two = "$c$n"
        val twoType = when (two) {
            "**" -> PyTokType.DSTAR
            "//" -> PyTokType.DSLASH
            "==" -> PyTokType.EQ
            "!=" -> PyTokType.NE
            "<=" -> PyTokType.LE
            ">=" -> PyTokType.GE
            "+=" -> PyTokType.PLUSEQ
            "-=" -> PyTokType.MINUSEQ
            "*=" -> PyTokType.STAREQ
            "/=" -> PyTokType.SLASHEQ
            "%=" -> PyTokType.PERCENTEQ
            "<<" -> PyTokType.LSHIFT
            ">>" -> PyTokType.RSHIFT
            "->" -> PyTokType.ARROW
            else -> null
        }
        if (twoType != null) { pos += 2; return PyToken(twoType, two, startLine) }
        pos++
        val oneType = when (c) {
            '+' -> PyTokType.PLUS
            '-' -> PyTokType.MINUS
            '*' -> PyTokType.STAR
            '/' -> PyTokType.SLASH
            '%' -> PyTokType.PERCENT
            '<' -> PyTokType.LT
            '>' -> PyTokType.GT
            '=' -> PyTokType.ASSIGN
            '&' -> PyTokType.AMP
            '|' -> PyTokType.PIPE
            '^' -> PyTokType.CARET
            '~' -> PyTokType.TILDE
            '(' -> { parenDepth++; PyTokType.LPAREN }
            ')' -> { parenDepth = (parenDepth - 1).coerceAtLeast(0); PyTokType.RPAREN }
            '[' -> { parenDepth++; PyTokType.LBRACK }
            ']' -> { parenDepth = (parenDepth - 1).coerceAtLeast(0); PyTokType.RBRACK }
            '{' -> { parenDepth++; PyTokType.LBRACE }
            '}' -> { parenDepth = (parenDepth - 1).coerceAtLeast(0); PyTokType.RBRACE }
            ',' -> PyTokType.COMMA
            ':' -> PyTokType.COLON
            '.' -> PyTokType.DOT
            ';' -> PyTokType.SEMI
            '@' -> PyTokType.AT
            else -> throw PySyntaxError("unexpected character '$c'", startLine)
        }
        return PyToken(oneType, c.toString(), startLine)
    }

    companion object {
        private val KEYWORDS = mapOf(
            "False" to PyTokType.FALSE, "None" to PyTokType.NONE, "True" to PyTokType.TRUE,
            "and" to PyTokType.AND, "as" to PyTokType.AS, "assert" to PyTokType.ASSERT,
            "break" to PyTokType.BREAK, "class" to PyTokType.CLASS, "continue" to PyTokType.CONTINUE,
            "def" to PyTokType.DEF, "del" to PyTokType.DEL, "elif" to PyTokType.ELIF,
            "else" to PyTokType.ELSE, "except" to PyTokType.EXCEPT, "finally" to PyTokType.FINALLY,
            "for" to PyTokType.FOR, "from" to PyTokType.FROM, "global" to PyTokType.GLOBAL,
            "if" to PyTokType.IF, "import" to PyTokType.IMPORT, "in" to PyTokType.IN,
            "is" to PyTokType.IS, "lambda" to PyTokType.LAMBDA, "nonlocal" to PyTokType.NONLOCAL,
            "not" to PyTokType.NOT, "or" to PyTokType.OR, "pass" to PyTokType.PASS,
            "raise" to PyTokType.RAISE, "return" to PyTokType.RETURN, "try" to PyTokType.TRY,
            "while" to PyTokType.WHILE, "with" to PyTokType.WITH,
        )
    }
}

sealed class PyStmt(open val line: Int) {
    data class ExprStmt(val expr: PyExpr, override val line: Int) : PyStmt(line)
    data class Assign(val targets: List<PyExpr>, val value: PyExpr, override val line: Int) : PyStmt(line)
    data class AugAssign(val target: PyExpr, val op: String, val value: PyExpr, override val line: Int) : PyStmt(line)
    data class If(val branches: List<Pair<PyExpr, List<PyStmt>>>, val elseBody: List<PyStmt>, override val line: Int) : PyStmt(line)
    data class While(val cond: PyExpr, val body: List<PyStmt>, val elseBody: List<PyStmt>, override val line: Int) : PyStmt(line)
    data class For(val target: PyExpr, val iter: PyExpr, val body: List<PyStmt>, val elseBody: List<PyStmt>, override val line: Int) : PyStmt(line)
    data class Def(
        val name: String,
        val params: List<PyParam>,
        val body: List<PyStmt>,
        val decorators: List<PyExpr>,
        override val line: Int,
    ) : PyStmt(line)
    data class ClassDef(val name: String, val bases: List<PyExpr>, val body: List<PyStmt>, override val line: Int) : PyStmt(line)
    data class Return(val value: PyExpr?, override val line: Int) : PyStmt(line)
    data class Break(override val line: Int) : PyStmt(line)
    data class Continue(override val line: Int) : PyStmt(line)
    data class Pass(override val line: Int) : PyStmt(line)
    data class Raise(val expr: PyExpr?, override val line: Int) : PyStmt(line)
    data class Assert(val test: PyExpr, val msg: PyExpr?, override val line: Int) : PyStmt(line)
    data class ExceptHandler(val typeExpr: PyExpr?, val alias: String?, val body: List<PyStmt>)
    data class Try(val body: List<PyStmt>, val handlers: List<ExceptHandler>, val elseBody: List<PyStmt>, val finallyBody: List<PyStmt>, override val line: Int) : PyStmt(line)
    data class WithItem(val contextExpr: PyExpr, val alias: String?)
    data class With(val items: List<WithItem>, val body: List<PyStmt>, override val line: Int) : PyStmt(line)
    data class Import(val names: List<Pair<String, String?>>, override val line: Int) : PyStmt(line)
    data class FromImport(val module: String, val names: List<Pair<String, String?>>, override val line: Int) : PyStmt(line)
    data class Global(val names: List<String>, override val line: Int) : PyStmt(line)
    data class Nonlocal(val names: List<String>, override val line: Int) : PyStmt(line)
    data class Del(val target: PyExpr, override val line: Int) : PyStmt(line)
}

data class PyParam(
    val name: String,
    val defaultExpr: PyExpr? = null,
    val isVarArg: Boolean = false,
    val isKwArg: Boolean = false,
)

data class PyCallArg(val name: String?, val value: PyExpr, val isStar: Boolean = false, val isDoubleStar: Boolean = false)
data class CompClause(val target: PyExpr, val iter: PyExpr, val filters: List<PyExpr>)

sealed class PyExpr(open val line: Int) {
    data class IntLit(val value: Long, override val line: Int) : PyExpr(line)
    data class FloatLit(val value: Double, override val line: Int) : PyExpr(line)
    data class StrLit(val value: String, override val line: Int) : PyExpr(line)
    data class FStrLit(val template: String, override val line: Int) : PyExpr(line)
    data class BoolLit(val value: Boolean, override val line: Int) : PyExpr(line)
    data class NoneLit(override val line: Int) : PyExpr(line)
    data class Name(val id: String, override val line: Int) : PyExpr(line)
    data class ListLit(val items: List<PyExpr>, override val line: Int) : PyExpr(line)
    data class TupleLit(val items: List<PyExpr>, override val line: Int) : PyExpr(line)
    data class SetLit(val items: List<PyExpr>, override val line: Int) : PyExpr(line)
    data class DictLit(val entries: List<Pair<PyExpr, PyExpr>>, override val line: Int) : PyExpr(line)
    data class ListComp(val elt: PyExpr, val clauses: List<CompClause>, override val line: Int) : PyExpr(line)
    data class SetComp(val elt: PyExpr, val clauses: List<CompClause>, override val line: Int) : PyExpr(line)
    data class DictComp(val key: PyExpr, val value: PyExpr, val clauses: List<CompClause>, override val line: Int) : PyExpr(line)
    data class Lambda(val params: List<PyParam>, val body: PyExpr, override val line: Int) : PyExpr(line)
    data class IfExp(val test: PyExpr, val body: PyExpr, val elseBody: PyExpr, override val line: Int) : PyExpr(line)
    data class UnaryOp(val op: String, val operand: PyExpr, override val line: Int) : PyExpr(line)
    data class BinOp(val left: PyExpr, val op: String, val right: PyExpr, override val line: Int) : PyExpr(line)
    data class BoolOp(val op: String, val left: PyExpr, val right: PyExpr, override val line: Int) : PyExpr(line)
    data class Compare(val first: PyExpr, val ops: List<Pair<String, PyExpr>>, override val line: Int) : PyExpr(line)
    data class Call(val func: PyExpr, val args: List<PyCallArg>, override val line: Int) : PyExpr(line)
    data class Attr(val obj: PyExpr, val name: String, override val line: Int) : PyExpr(line)
    data class Subscript(val obj: PyExpr, val index: PyExpr, override val line: Int) : PyExpr(line)
    data class Slice(val start: PyExpr?, val stop: PyExpr?, val step: PyExpr?, override val line: Int) : PyExpr(line)
    data class Starred(val value: PyExpr, override val line: Int) : PyExpr(line)
}
