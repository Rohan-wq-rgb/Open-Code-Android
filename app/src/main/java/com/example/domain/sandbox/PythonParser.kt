package com.example.domain.sandbox

class PythonParser(private val tokens: List<PyToken>) {
    private var idx = 0

    private fun peek(offset: Int = 0): PyToken = tokens[(idx + offset).coerceAtMost(tokens.lastIndex)]
    private fun match(vararg types: PyTokType): Boolean = peek().type in types
    private fun advance(): PyToken = peek().also { if (idx < tokens.lastIndex) idx++ }
    private fun expect(type: PyTokType, msg: String = "expected $type"): PyToken {
        if (peek().type != type) throw PySyntaxError("$msg, got '${peek().text}'", peek().line)
        return advance()
    }
    private fun skipNewlines() {
        while (match(PyTokType.NEWLINE, PyTokType.SEMI)) advance()
    }

    fun parseModule(): List<PyStmt> {
        val stmts = mutableListOf<PyStmt>()
        skipNewlines()
        while (!match(PyTokType.EOF)) {
            stmts.addAll(parseStatement())
            skipNewlines()
        }
        return stmts
    }

    private fun parseBlock(): List<PyStmt> {
        expect(PyTokType.COLON, "expected ':'")
        if (!match(PyTokType.NEWLINE)) {
            return parseSimpleStatements()
        }
        skipNewlines()
        expect(PyTokType.INDENT, "expected indented block")
        val stmts = mutableListOf<PyStmt>()
        skipNewlines()
        while (!match(PyTokType.DEDENT, PyTokType.EOF)) {
            stmts.addAll(parseStatement())
            skipNewlines()
        }
        if (match(PyTokType.DEDENT)) advance()
        return stmts
    }

    private fun parseStatement(): List<PyStmt> {
        return when (peek().type) {
            PyTokType.IF -> listOf(parseIf())
            PyTokType.WHILE -> listOf(parseWhile())
            PyTokType.FOR -> listOf(parseFor())
            PyTokType.DEF -> listOf(parseDef(emptyList()))
            PyTokType.CLASS -> listOf(parseClass())
            PyTokType.TRY -> listOf(parseTry())
            PyTokType.WITH -> listOf(parseWith())
            PyTokType.AT -> listOf(parseDecorated())
            else -> parseSimpleStatements()
        }
    }

    private fun parseSimpleStatements(): List<PyStmt> {
        val list = mutableListOf<PyStmt>()
        list.add(parseSimpleStmt())
        while (match(PyTokType.SEMI)) {
            advance()
            if (match(PyTokType.NEWLINE, PyTokType.EOF, PyTokType.DEDENT)) break
            list.add(parseSimpleStmt())
        }
        if (match(PyTokType.NEWLINE)) advance()
        return list
    }

    private fun parseSimpleStmt(): PyStmt {
        val tok = peek()
        return when (tok.type) {
            PyTokType.RETURN -> {
                advance()
                val v = if (match(PyTokType.NEWLINE, PyTokType.SEMI, PyTokType.EOF, PyTokType.DEDENT)) null else parseTupleOrExpr()
                PyStmt.Return(v, tok.line)
            }
            PyTokType.BREAK -> { advance(); PyStmt.Break(tok.line) }
            PyTokType.CONTINUE -> { advance(); PyStmt.Continue(tok.line) }
            PyTokType.PASS -> { advance(); PyStmt.Pass(tok.line) }
            PyTokType.RAISE -> {
                advance()
                val v = if (match(PyTokType.NEWLINE, PyTokType.SEMI, PyTokType.EOF, PyTokType.DEDENT)) null else parseExpr()
                PyStmt.Raise(v, tok.line)
            }
            PyTokType.ASSERT -> {
                advance()
                val test = parseExpr()
                val msg = if (match(PyTokType.COMMA)) { advance(); parseExpr() } else null
                PyStmt.Assert(test, msg, tok.line)
            }
            PyTokType.IMPORT -> parseImport()
            PyTokType.FROM -> parseFromImport()
            PyTokType.GLOBAL -> {
                advance()
                val names = mutableListOf(expect(PyTokType.IDENT).text)
                while (match(PyTokType.COMMA)) { advance(); names.add(expect(PyTokType.IDENT).text) }
                PyStmt.Global(names, tok.line)
            }
            PyTokType.NONLOCAL -> {
                advance()
                val names = mutableListOf(expect(PyTokType.IDENT).text)
                while (match(PyTokType.COMMA)) { advance(); names.add(expect(PyTokType.IDENT).text) }
                PyStmt.Nonlocal(names, tok.line)
            }
            PyTokType.DEL -> { advance(); PyStmt.Del(parseTupleOrExpr(), tok.line) }
            else -> parseAssignOrExpr()
        }
    }

    private fun parseAssignOrExpr(): PyStmt {
        val line = peek().line
        val first = parseTupleOrExpr()
        if (match(PyTokType.COLON)) {
            advance()
            parseExpr() // ignore type annotation
            return if (match(PyTokType.ASSIGN)) {
                advance()
                PyStmt.Assign(listOf(first), parseTupleOrExpr(), line)
            } else {
                PyStmt.Pass(line)
            }
        }
        val augOp = when (peek().type) {
            PyTokType.PLUSEQ -> "+"
            PyTokType.MINUSEQ -> "-"
            PyTokType.STAREQ -> "*"
            PyTokType.SLASHEQ -> "/"
            PyTokType.DSLASHEQ -> "//"
            PyTokType.PERCENTEQ -> "%"
            PyTokType.DSTAREQ -> "**"
            else -> null
        }
        if (augOp != null) {
            advance()
            return PyStmt.AugAssign(first, augOp, parseTupleOrExpr(), line)
        }
        if (match(PyTokType.ASSIGN)) {
            val targets = mutableListOf(first)
            while (match(PyTokType.ASSIGN)) {
                advance()
                targets.add(parseTupleOrExpr())
            }
            val value = targets.removeAt(targets.lastIndex)
            return PyStmt.Assign(targets, value, line)
        }
        return PyStmt.ExprStmt(first, line)
    }

    private fun parseIf(): PyStmt {
        val line = expect(PyTokType.IF).line
        val branches = mutableListOf<Pair<PyExpr, List<PyStmt>>>()
        branches.add(parseExpr() to parseBlock())
        skipNewlines()
        while (match(PyTokType.ELIF)) {
            advance()
            branches.add(parseExpr() to parseBlock())
            skipNewlines()
        }
        val elseBody = if (match(PyTokType.ELSE)) { advance(); parseBlock() } else emptyList()
        return PyStmt.If(branches, elseBody, line)
    }

    private fun parseWhile(): PyStmt {
        val line = expect(PyTokType.WHILE).line
        val cond = parseExpr()
        val body = parseBlock()
        skipNewlines()
        val elseBody = if (match(PyTokType.ELSE)) { advance(); parseBlock() } else emptyList()
        return PyStmt.While(cond, body, elseBody, line)
    }

    private fun parseFor(): PyStmt {
        val line = expect(PyTokType.FOR).line
        val target = parseTargetList()
        expect(PyTokType.IN, "expected 'in'")
        val iter = parseTupleOrExpr()
        val body = parseBlock()
        skipNewlines()
        val elseBody = if (match(PyTokType.ELSE)) { advance(); parseBlock() } else emptyList()
        return PyStmt.For(target, iter, body, elseBody, line)
    }

    private fun parseTargetList(): PyExpr {
        val line = peek().line
        val items = mutableListOf(parseExprNoTernary(allowIn = false))
        while (match(PyTokType.COMMA)) {
            advance()
            if (match(PyTokType.IN)) break
            items.add(parseExprNoTernary(allowIn = false))
        }
        return if (items.size == 1) items[0] else PyExpr.TupleLit(items, line)
    }

    private fun parseDecorated(): PyStmt {
        val decorators = mutableListOf<PyExpr>()
        while (match(PyTokType.AT)) {
            advance()
            decorators.add(parseExpr())
            skipNewlines()
        }
        return if (match(PyTokType.DEF)) parseDef(decorators) else parseClass()
    }

    private fun parseDef(decorators: List<PyExpr>): PyStmt {
        val line = expect(PyTokType.DEF).line
        val name = expect(PyTokType.IDENT, "expected function name").text
        expect(PyTokType.LPAREN)
        val params = parseParamList(PyTokType.RPAREN)
        expect(PyTokType.RPAREN)
        if (match(PyTokType.ARROW)) { advance(); parseExpr() } // optional return type hint
        val body = parseBlock()
        return PyStmt.Def(name, params, body, decorators, line)
    }

    private fun parseParamList(stop: PyTokType): List<PyParam> {
        val params = mutableListOf<PyParam>()
        while (!match(stop, PyTokType.EOF)) {
            var isVarArg = false
            var isKwArg = false
            if (match(PyTokType.DSTAR)) { advance(); isKwArg = true }
            else if (match(PyTokType.STAR)) { advance(); isVarArg = true }
            if (match(PyTokType.SLASH, PyTokType.STAR)) {
                advance()
                if (match(PyTokType.COMMA)) advance()
                continue
            }
            val pName = expect(PyTokType.IDENT, "expected parameter name").text
            if (match(PyTokType.COLON)) { advance(); parseExpr() } // skip annotation
            val defExpr = if (match(PyTokType.ASSIGN)) { advance(); parseExpr() } else null
            params.add(PyParam(pName, defExpr, isVarArg, isKwArg))
            if (match(PyTokType.COMMA)) advance() else break
        }
        return params
    }

    private fun parseClass(): PyStmt {
        val line = expect(PyTokType.CLASS).line
        val name = expect(PyTokType.IDENT, "expected class name").text
        val bases = mutableListOf<PyExpr>()
        if (match(PyTokType.LPAREN)) {
            advance()
            while (!match(PyTokType.RPAREN, PyTokType.EOF)) {
                bases.add(parseExpr())
                if (match(PyTokType.COMMA)) advance() else break
            }
            expect(PyTokType.RPAREN)
        }
        val body = parseBlock()
        return PyStmt.ClassDef(name, bases, body, line)
    }

    private fun parseTry(): PyStmt {
        val line = expect(PyTokType.TRY).line
        val body = parseBlock()
        skipNewlines()
        val handlers = mutableListOf<PyStmt.ExceptHandler>()
        while (match(PyTokType.EXCEPT)) {
            advance()
            var typeExpr: PyExpr? = null
            var alias: String? = null
            if (!match(PyTokType.COLON)) {
                typeExpr = parseExpr()
                if (match(PyTokType.AS)) { advance(); alias = expect(PyTokType.IDENT).text }
            }
            handlers.add(PyStmt.ExceptHandler(typeExpr, alias, parseBlock()))
            skipNewlines()
        }
        val elseBody = if (match(PyTokType.ELSE)) { advance(); parseBlock().also { skipNewlines() } } else emptyList()
        val finallyBody = if (match(PyTokType.FINALLY)) { advance(); parseBlock() } else emptyList()
        return PyStmt.Try(body, handlers, elseBody, finallyBody, line)
    }

    private fun parseWith(): PyStmt {
        val line = expect(PyTokType.WITH).line
        val items = mutableListOf<PyStmt.WithItem>()
        while (true) {
            val ctx = parseExpr()
            val alias = if (match(PyTokType.AS)) { advance(); expect(PyTokType.IDENT).text } else null
            items.add(PyStmt.WithItem(ctx, alias))
            if (match(PyTokType.COMMA)) advance() else break
        }
        return PyStmt.With(items, parseBlock(), line)
    }

    private fun parseImport(): PyStmt {
        val line = expect(PyTokType.IMPORT).line
        val names = mutableListOf<Pair<String, String?>>()
        while (true) {
            val parts = mutableListOf(expect(PyTokType.IDENT).text)
            while (match(PyTokType.DOT)) { advance(); parts.add(expect(PyTokType.IDENT).text) }
            val alias = if (match(PyTokType.AS)) { advance(); expect(PyTokType.IDENT).text } else null
            names.add(parts.joinToString(".") to alias)
            if (match(PyTokType.COMMA)) advance() else break
        }
        return PyStmt.Import(names, line)
    }

    private fun parseFromImport(): PyStmt {
        val line = expect(PyTokType.FROM).line
        val modParts = mutableListOf(expect(PyTokType.IDENT).text)
        while (match(PyTokType.DOT)) { advance(); modParts.add(expect(PyTokType.IDENT).text) }
        expect(PyTokType.IMPORT)
        val names = mutableListOf<Pair<String, String?>>()
        val paren = match(PyTokType.LPAREN).also { if (it) advance() }
        if (match(PyTokType.STAR)) {
            advance()
            names.add("*" to null)
        } else {
            while (!match(PyTokType.EOF, PyTokType.NEWLINE, PyTokType.SEMI, PyTokType.RPAREN)) {
                val n = expect(PyTokType.IDENT).text
                val alias = if (match(PyTokType.AS)) { advance(); expect(PyTokType.IDENT).text } else null
                names.add(n to alias)
                if (match(PyTokType.COMMA)) advance() else break
            }
        }
        if (paren) expect(PyTokType.RPAREN)
        return PyStmt.FromImport(modParts.joinToString("."), names, line)
    }

    private fun parseTupleOrExpr(): PyExpr {
        val line = peek().line
        val first = parseExpr()
        if (!match(PyTokType.COMMA)) return first
        val items = mutableListOf(first)
        while (match(PyTokType.COMMA)) {
            advance()
            if (match(PyTokType.NEWLINE, PyTokType.SEMI, PyTokType.EOF, PyTokType.ASSIGN, PyTokType.RPAREN, PyTokType.COLON)) break
            items.add(parseExpr())
        }
        return PyExpr.TupleLit(items, line)
    }

    fun parseExpr(): PyExpr {
        if (match(PyTokType.LAMBDA)) return parseLambda()
        val line = peek().line
        val body = parseOr()
        if (match(PyTokType.IF)) {
            advance()
            val test = parseOr()
            expect(PyTokType.ELSE, "expected 'else' in ternary expression")
            val elseBody = parseExpr()
            return PyExpr.IfExp(test, body, elseBody, line)
        }
        return body
    }

    private fun parseExprNoTernary(allowIn: Boolean = true): PyExpr = parseOr(allowIn)

    private fun parseLambda(): PyExpr {
        val line = expect(PyTokType.LAMBDA).line
        val params = mutableListOf<PyParam>()
        if (!match(PyTokType.COLON)) {
            while (true) {
                var isVar = false
                var isKw = false
                if (match(PyTokType.DSTAR)) { advance(); isKw = true }
                else if (match(PyTokType.STAR)) { advance(); isVar = true }
                val n = expect(PyTokType.IDENT).text
                val def = if (match(PyTokType.ASSIGN)) { advance(); parseExpr() } else null
                params.add(PyParam(n, def, isVar, isKw))
                if (match(PyTokType.COMMA)) advance() else break
            }
        }
        expect(PyTokType.COLON)
        return PyExpr.Lambda(params, parseExpr(), line)
    }

    private fun parseOr(allowIn: Boolean = true): PyExpr {
        var left = parseAnd(allowIn)
        while (match(PyTokType.OR)) {
            val line = advance().line
            left = PyExpr.BoolOp("or", left, parseAnd(allowIn), line)
        }
        return left
    }

    private fun parseAnd(allowIn: Boolean = true): PyExpr {
        var left = parseNot(allowIn)
        while (match(PyTokType.AND)) {
            val line = advance().line
            left = PyExpr.BoolOp("and", left, parseNot(allowIn), line)
        }
        return left
    }

    private fun parseNot(allowIn: Boolean = true): PyExpr {
        if (match(PyTokType.NOT)) {
            val line = advance().line
            return PyExpr.UnaryOp("not", parseNot(allowIn), line)
        }
        return parseCompare(allowIn)
    }

    private fun parseCompare(allowIn: Boolean = true): PyExpr {
        val line = peek().line
        val first = parseBitOr()
        val ops = mutableListOf<Pair<String, PyExpr>>()
        while (true) {
            val op = when {
                match(PyTokType.EQ) -> { advance(); "==" }
                match(PyTokType.NE) -> { advance(); "!=" }
                match(PyTokType.LT) -> { advance(); "<" }
                match(PyTokType.LE) -> { advance(); "<=" }
                match(PyTokType.GT) -> { advance(); ">" }
                match(PyTokType.GE) -> { advance(); ">=" }
                allowIn && match(PyTokType.IN) -> { advance(); "in" }
                allowIn && peek().type == PyTokType.NOT && peek(1).type == PyTokType.IN -> { advance(); advance(); "not in" }
                peek().type == PyTokType.IS && peek(1).type == PyTokType.NOT -> { advance(); advance(); "is not" }
                match(PyTokType.IS) -> { advance(); "is" }
                else -> null
            } ?: break
            ops.add(op to parseBitOr())
        }
        return if (ops.isEmpty()) first else PyExpr.Compare(first, ops, line)
    }

    private fun parseBitOr(): PyExpr {
        var left = parseBitXor()
        while (match(PyTokType.PIPE)) { val line = advance().line; left = PyExpr.BinOp(left, "|", parseBitXor(), line) }
        return left
    }

    private fun parseBitXor(): PyExpr {
        var left = parseBitAnd()
        while (match(PyTokType.CARET)) { val line = advance().line; left = PyExpr.BinOp(left, "^", parseBitAnd(), line) }
        return left
    }

    private fun parseBitAnd(): PyExpr {
        var left = parseShift()
        while (match(PyTokType.AMP)) { val line = advance().line; left = PyExpr.BinOp(left, "&", parseShift(), line) }
        return left
    }

    private fun parseShift(): PyExpr {
        var left = parseAdd()
        while (match(PyTokType.LSHIFT, PyTokType.RSHIFT)) {
            val tok = advance()
            left = PyExpr.BinOp(left, tok.text, parseAdd(), tok.line)
        }
        return left
    }

    private fun parseAdd(): PyExpr {
        var left = parseMul()
        while (match(PyTokType.PLUS, PyTokType.MINUS)) {
            val tok = advance()
            left = PyExpr.BinOp(left, tok.text, parseMul(), tok.line)
        }
        return left
    }

    private fun parseMul(): PyExpr {
        var left = parseUnary()
        while (match(PyTokType.STAR, PyTokType.SLASH, PyTokType.DSLASH, PyTokType.PERCENT, PyTokType.AT)) {
            val tok = advance()
            left = PyExpr.BinOp(left, tok.text, parseUnary(), tok.line)
        }
        return left
    }

    private fun parseUnary(): PyExpr {
        if (match(PyTokType.PLUS, PyTokType.MINUS, PyTokType.TILDE)) {
            val tok = advance()
            return PyExpr.UnaryOp(tok.text, parseUnary(), tok.line)
        }
        return parsePow()
    }

    private fun parsePow(): PyExpr {
        val left = parsePostfix()
        if (match(PyTokType.DSTAR)) {
            val line = advance().line
            return PyExpr.BinOp(left, "**", parseUnary(), line)
        }
        return left
    }

    private fun parsePostfix(): PyExpr {
        var expr = parseAtom()
        while (true) {
            expr = when {
                match(PyTokType.LPAREN) -> {
                    val line = advance().line
                    val args = parseCallArgs()
                    expect(PyTokType.RPAREN)
                    PyExpr.Call(expr, args, line)
                }
                match(PyTokType.LBRACK) -> {
                    val line = advance().line
                    val sub = parseSubscriptIndex()
                    expect(PyTokType.RBRACK)
                    PyExpr.Subscript(expr, sub, line)
                }
                match(PyTokType.DOT) -> {
                    val line = advance().line
                    val attr = expect(PyTokType.IDENT, "expected attribute name").text
                    PyExpr.Attr(expr, attr, line)
                }
                else -> return expr
            }
        }
    }

    private fun parseCallArgs(): List<PyCallArg> {
        val args = mutableListOf<PyCallArg>()
        while (!match(PyTokType.RPAREN, PyTokType.EOF)) {
            when {
                match(PyTokType.DSTAR) -> {
                    advance()
                    args.add(PyCallArg(null, parseExpr(), isDoubleStar = true))
                }
                match(PyTokType.STAR) -> {
                    advance()
                    args.add(PyCallArg(null, parseExpr(), isStar = true))
                }
                peek().type == PyTokType.IDENT && peek(1).type == PyTokType.ASSIGN -> {
                    val k = advance().text
                    advance()
                    args.add(PyCallArg(k, parseExpr()))
                }
                else -> {
                    val expr = parseExpr()
                    if (match(PyTokType.FOR)) {
                        val clauses = parseCompClauses()
                        args.add(PyCallArg(null, PyExpr.ListComp(expr, clauses, expr.line)))
                    } else {
                        args.add(PyCallArg(null, expr))
                    }
                }
            }
            if (match(PyTokType.COMMA)) advance() else break
        }
        return args
    }

    private fun parseSubscriptIndex(): PyExpr {
        val line = peek().line
        val first = if (match(PyTokType.COLON)) null else parseExpr()
        if (!match(PyTokType.COLON)) {
            if (match(PyTokType.COMMA)) {
                val items = mutableListOf(first ?: PyExpr.NoneLit(line))
                while (match(PyTokType.COMMA)) {
                    advance()
                    if (match(PyTokType.RBRACK)) break
                    items.add(parseExpr())
                }
                return PyExpr.TupleLit(items, line)
            }
            return first ?: PyExpr.NoneLit(line)
        }
        advance()
        val stop = if (match(PyTokType.COLON, PyTokType.RBRACK)) null else parseExpr()
        val step = if (match(PyTokType.COLON)) {
            advance()
            if (match(PyTokType.RBRACK)) null else parseExpr()
        } else null
        return PyExpr.Slice(first, stop, step, line)
    }

    private fun parseCompClauses(): List<CompClause> {
        val clauses = mutableListOf<CompClause>()
        while (match(PyTokType.FOR)) {
            advance()
            val target = parseTargetList()
            expect(PyTokType.IN)
            val iter = parseOr()
            val filters = mutableListOf<PyExpr>()
            while (match(PyTokType.IF)) {
                advance()
                filters.add(parseOr())
            }
            clauses.add(CompClause(target, iter, filters))
        }
        return clauses
    }

    private fun parseAtom(): PyExpr {
        val tok = peek()
        return when (tok.type) {
            PyTokType.INT -> {
                advance()
                val v = when {
                    tok.text.startsWith("0x", true) -> tok.text.drop(2).toLong(16)
                    tok.text.startsWith("0b", true) -> tok.text.drop(2).toLong(2)
                    tok.text.startsWith("0o", true) -> tok.text.drop(2).toLong(8)
                    else -> tok.text.toLongOrNull() ?: tok.text.toDouble().toLong()
                }
                PyExpr.IntLit(v, tok.line)
            }
            PyTokType.FLOAT -> { advance(); PyExpr.FloatLit(tok.text.toDouble(), tok.line) }
            PyTokType.STRING -> {
                advance()
                val sb = StringBuilder(tok.text)
                while (match(PyTokType.STRING)) sb.append(advance().text)
                PyExpr.StrLit(sb.toString(), tok.line)
            }
            PyTokType.FSTRING -> { advance(); PyExpr.FStrLit(tok.text, tok.line) }
            PyTokType.TRUE -> { advance(); PyExpr.BoolLit(true, tok.line) }
            PyTokType.FALSE -> { advance(); PyExpr.BoolLit(false, tok.line) }
            PyTokType.NONE -> { advance(); PyExpr.NoneLit(tok.line) }
            PyTokType.IDENT -> { advance(); PyExpr.Name(tok.text, tok.line) }
            PyTokType.STAR -> { advance(); PyExpr.Starred(parseAtom(), tok.line) }
            PyTokType.LPAREN -> {
                advance()
                if (match(PyTokType.RPAREN)) { advance(); return PyExpr.TupleLit(emptyList(), tok.line) }
                val first = parseExpr()
                if (match(PyTokType.FOR)) {
                    val clauses = parseCompClauses()
                    expect(PyTokType.RPAREN)
                    return PyExpr.ListComp(first, clauses, tok.line)
                }
                if (match(PyTokType.COMMA)) {
                    val items = mutableListOf(first)
                    while (match(PyTokType.COMMA)) {
                        advance()
                        if (match(PyTokType.RPAREN)) break
                        items.add(parseExpr())
                    }
                    expect(PyTokType.RPAREN)
                    PyExpr.TupleLit(items, tok.line)
                } else {
                    expect(PyTokType.RPAREN)
                    first
                }
            }
            PyTokType.LBRACK -> {
                advance()
                if (match(PyTokType.RBRACK)) { advance(); return PyExpr.ListLit(emptyList(), tok.line) }
                val first = parseExpr()
                if (match(PyTokType.FOR)) {
                    val clauses = parseCompClauses()
                    expect(PyTokType.RBRACK)
                    return PyExpr.ListComp(first, clauses, tok.line)
                }
                val items = mutableListOf(first)
                while (match(PyTokType.COMMA)) {
                    advance()
                    if (match(PyTokType.RBRACK)) break
                    items.add(parseExpr())
                }
                expect(PyTokType.RBRACK)
                PyExpr.ListLit(items, tok.line)
            }
            PyTokType.LBRACE -> {
                advance()
                if (match(PyTokType.RBRACE)) { advance(); return PyExpr.DictLit(emptyList(), tok.line) }
                val first = parseExpr()
                if (match(PyTokType.COLON)) {
                    advance()
                    val firstVal = parseExpr()
                    if (match(PyTokType.FOR)) {
                        val clauses = parseCompClauses()
                        expect(PyTokType.RBRACE)
                        return PyExpr.DictComp(first, firstVal, clauses, tok.line)
                    }
                    val entries = mutableListOf(first to firstVal)
                    while (match(PyTokType.COMMA)) {
                        advance()
                        if (match(PyTokType.RBRACE)) break
                        val k = parseExpr()
                        expect(PyTokType.COLON)
                        entries.add(k to parseExpr())
                    }
                    expect(PyTokType.RBRACE)
                    PyExpr.DictLit(entries, tok.line)
                } else {
                    if (match(PyTokType.FOR)) {
                        val clauses = parseCompClauses()
                        expect(PyTokType.RBRACE)
                        return PyExpr.SetComp(first, clauses, tok.line)
                    }
                    val items = mutableListOf(first)
                    while (match(PyTokType.COMMA)) {
                        advance()
                        if (match(PyTokType.RBRACE)) break
                        items.add(parseExpr())
                    }
                    expect(PyTokType.RBRACE)
                    PyExpr.SetLit(items, tok.line)
                }
            }
            else -> throw PySyntaxError("unexpected token '${tok.text}'", tok.line)
        }
    }
}
