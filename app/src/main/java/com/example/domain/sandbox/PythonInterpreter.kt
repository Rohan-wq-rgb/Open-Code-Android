package com.example.domain.sandbox

import java.io.File
import kotlin.math.pow

data class PythonRunResult(
    val exitCode: Int,
    val output: String,
)

class PythonInterpreter(
    private val workingDir: File,
    private val sitePackagesDir: File,
    private val argv: List<String> = emptyList(),
    private val sandboxRoot: File = workingDir,
) {
    private val out = StringBuilder()
    private val stdlib = PythonStdlib(this, workingDir, sitePackagesDir, argv, out, sandboxRoot)
    private var stepBudget = 500_000
    private var activeException: PyVal? = null

    fun execute(source: String): PythonRunResult {
        val globalEnv = PyEnv()
        stdlib.installBuiltins(globalEnv)
        globalEnv.set("__name__", PyStr("__main__"))
        if (argv.isNotEmpty()) globalEnv.set("__file__", PyStr(argv[0]))

        return try {
            val tokens = PythonLexer(source).tokenize()
            val stmts = PythonParser(tokens).parseModule()
            execBlock(stmts, globalEnv)
            PythonRunResult(0, out.toString())
        } catch (e: PySystemExit) {
            PythonRunResult(e.code, out.toString())
        } catch (e: PySyntaxError) {
            out.append("SyntaxError: ${e.message}\n")
            PythonRunResult(1, out.toString())
        } catch (e: PyRaisedException) {
            val typeName = e.exception.typeName
            out.append("Traceback (most recent call last):\n$typeName: ${pyStr(e.exception)}\n")
            PythonRunResult(1, out.toString())
        } catch (e: PyRuntimeError) {
            out.append("Traceback (most recent call last):\n${e.message}\n")
            PythonRunResult(1, out.toString())
        } catch (e: Exception) {
            out.append("RuntimeError: ${e.message ?: "execution failed"}\n")
            PythonRunResult(1, out.toString())
        }
    }

    private fun tick() {
        if (--stepBudget <= 0) {
            throw PyRuntimeError("TimeoutError: Python execution exceeded sandbox step limit", "RuntimeError")
        }
    }

    fun execBlock(stmts: List<PyStmt>, env: PyEnv) {
        for (stmt in stmts) execStmt(stmt, env)
    }

    private fun execStmt(stmt: PyStmt, env: PyEnv) {
        tick()
        when (stmt) {
            is PyStmt.Pass -> Unit
            is PyStmt.ExprStmt -> evalExpr(stmt.expr, env)
            is PyStmt.Assign -> {
                val value = evalExpr(stmt.value, env)
                for (target in stmt.targets) assignTarget(target, value, env)
            }
            is PyStmt.AugAssign -> {
                val cur = evalExpr(stmt.target, env)
                val rhs = evalExpr(stmt.value, env)
                val updated = applyBinOp(cur, stmt.op, rhs)
                assignTarget(stmt.target, updated, env)
            }
            is PyStmt.If -> {
                for ((cond, body) in stmt.branches) {
                    if (pyBool(evalExpr(cond, env))) {
                        execBlock(body, env)
                        return
                    }
                }
                execBlock(stmt.elseBody, env)
            }
            is PyStmt.While -> {
                var broke = false
                while (pyBool(evalExpr(stmt.cond, env))) {
                    tick()
                    try {
                        execBlock(stmt.body, env)
                    } catch (_: PyContinueSignal) {
                        continue
                    } catch (_: PyBreakSignal) {
                        broke = true
                        break
                    }
                }
                if (!broke) execBlock(stmt.elseBody, env)
            }
            is PyStmt.For -> {
                val items = toIterable(evalExpr(stmt.iter, env))
                var broke = false
                for (item in items) {
                    tick()
                    assignTarget(stmt.target, item, env)
                    try {
                        execBlock(stmt.body, env)
                    } catch (_: PyContinueSignal) {
                        continue
                    } catch (_: PyBreakSignal) {
                        broke = true
                        break
                    }
                }
                if (!broke) execBlock(stmt.elseBody, env)
            }
            is PyStmt.Def -> {
                val defaults = stmt.params.map { it.defaultExpr?.let { de -> evalExpr(de, env) } }
                var fn: PyVal = PyFunction(stmt.name, stmt.params, stmt.body, env, defaults)
                for (dec in stmt.decorators.reversed()) {
                    val decVal = evalExpr(dec, env)
                    fn = callValue(decVal, listOf(fn), emptyMap())
                }
                env.set(stmt.name, fn)
            }
            is PyStmt.ClassDef -> {
                val bases = stmt.bases.mapNotNull { evalExpr(it, env) as? PyClass }
                val classEnv = PyEnv(env)
                execBlock(stmt.body, classEnv)
                val klass = PyClass(stmt.name, bases, LinkedHashMap(classEnv.vars))
                env.set(stmt.name, klass)
            }
            is PyStmt.Return -> throw PyReturnSignal(stmt.value?.let { evalExpr(it, env) } ?: PyNone)
            is PyStmt.Break -> throw PyBreakSignal()
            is PyStmt.Continue -> throw PyContinueSignal()
            is PyStmt.Raise -> {
                val excVal = stmt.expr?.let { evalExpr(it, env) }
                    ?: activeException
                    ?: PyInstance(stdlib.exceptionClasses.getValue("RuntimeError"))
                throw PyRaisedException(excVal)
            }
            is PyStmt.Assert -> {
                if (!pyBool(evalExpr(stmt.test, env))) {
                    val msg = stmt.msg?.let { pyStr(evalExpr(it, env)) } ?: ""
                    throw PyRuntimeError("AssertionError: $msg", "AssertionError")
                }
            }
            is PyStmt.Try -> {
                try {
                    var noException = false
                    try {
                        execBlock(stmt.body, env)
                        noException = true
                    } catch (e: PyRaisedException) {
                        val prev = activeException
                        activeException = e.exception
                        try {
                            if (handleException(e.exception, e.exception.typeName, stmt.handlers, env) != true) {
                                throw e
                            }
                        } finally {
                            activeException = prev
                        }
                    } catch (e: PyRuntimeError) {
                        val cls = stdlib.exceptionClasses[e.excType] ?: stdlib.exceptionClasses.getValue("Exception")
                        val inst = PyInstance(cls, linkedMapOf("__message__" to PyStr(e.message ?: "")))
                        val prev = activeException
                        activeException = inst
                        try {
                            if (handleException(inst, e.excType, stmt.handlers, env) != true) {
                                throw e
                            }
                        } finally {
                            activeException = prev
                        }
                    }
                    if (noException) {
                        execBlock(stmt.elseBody, env)
                    }
                } finally {
                    execBlock(stmt.finallyBody, env)
                }
            }
            is PyStmt.With -> {
                val entered = mutableListOf<PyVal>()
                try {
                    for (item in stmt.items) {
                        val ctx = evalExpr(item.contextExpr, env)
                        entered.add(ctx)
                        val enterFn = runCatching { getAttr(ctx, "__enter__") }.getOrNull()
                        val bound = if (enterFn != null) callValue(enterFn, emptyList(), emptyMap()) else ctx
                        if (item.alias != null) env.set(item.alias, bound)
                    }
                    execBlock(stmt.body, env)
                } finally {
                    for (ctx in entered.reversed()) {
                        val exitFn = runCatching { getAttr(ctx, "__exit__") }.getOrNull()
                        if (exitFn != null) {
                            callValue(exitFn, listOf(PyNone, PyNone, PyNone), emptyMap())
                        } else if (ctx is PyFileHandle) {
                            ctx.close()
                        }
                    }
                }
            }
            is PyStmt.Import -> {
                for ((modName, alias) in stmt.names) {
                    if (alias != null) {
                        env.set(alias, stdlib.loadModule(modName))
                    } else {
                        val rootName = modName.substringBefore('.')
                        val rootMod = stdlib.loadModule(rootName)
                        if ('.' in modName) stdlib.loadModule(modName)
                        env.set(rootName, rootMod)
                    }
                }
            }
            is PyStmt.FromImport -> {
                val mod = stdlib.loadModule(stmt.module)
                for ((name, alias) in stmt.names) {
                    if (name == "*") {
                        mod.attrs.forEach { (k, v) -> if (!k.startsWith("_")) env.set(k, v) }
                    } else {
                        val target = mod.attrs[name]
                            ?: throw PyRuntimeError("ImportError: cannot import name '$name' from '${stmt.module}'", "ImportError")
                        env.set(alias ?: name, target)
                    }
                }
            }
            is PyStmt.Global -> env.globalsDeclared.addAll(stmt.names)
            is PyStmt.Nonlocal -> env.nonlocalsDeclared.addAll(stmt.names)
            is PyStmt.Del -> deleteTarget(stmt.target, env)
        }
    }

    private fun matchesExceptionClass(excVal: PyVal, excType: String, expected: PyClass): Boolean {
        if (excType == expected.name || expected.name == "Exception" || expected.name == "BaseException") return true
        val instClass = (excVal as? PyInstance)?.klass ?: stdlib.exceptionClasses[excType] ?: return false
        val stack = ArrayDeque<PyClass>()
        stack.add(instClass)
        while (stack.isNotEmpty()) {
            val c = stack.removeFirst()
            if (c === expected || c.name == expected.name) return true
            stack.addAll(c.bases)
        }
        return false
    }

    private fun handleException(
        excVal: PyVal,
        excType: String,
        handlers: List<PyStmt.ExceptHandler>,
        env: PyEnv,
    ): Boolean? {
        for (h in handlers) {
            val matches = if (h.typeExpr == null) {
                true
            } else {
                val expected = evalExpr(h.typeExpr, env)
                when (expected) {
                    is PyClass -> matchesExceptionClass(excVal, excType, expected)
                    is PyTuple -> expected.items.any { it is PyClass && matchesExceptionClass(excVal, excType, it) }
                    else -> false
                }
            }
            if (matches) {
                if (h.alias != null) env.set(h.alias, excVal)
                execBlock(h.body, env)
                return true
            }
        }
        return null
    }

    private fun assignTarget(target: PyExpr, value: PyVal, env: PyEnv) {
        when (target) {
            is PyExpr.Name -> env.set(target.id, value)
            is PyExpr.Attr -> setAttr(evalExpr(target.obj, env), target.name, value)
            is PyExpr.Subscript -> {
                val obj = evalExpr(target.obj, env)
                val key = evalExpr(target.index, env)
                when (obj) {
                    is PyDict -> obj.entries[PyKey(key)] = value
                    is PyList -> {
                        val idx = resolveIndex(pyNum(key).toInt(), obj.items.size)
                        obj.items[idx] = value
                    }
                    else -> throw PyRuntimeError("TypeError: '${obj.typeName}' object does not support item assignment", "TypeError")
                }
            }
            is PyExpr.TupleLit -> unpackInto(target.items, value, env)
            is PyExpr.ListLit -> unpackInto(target.items, value, env)
            else -> throw PyRuntimeError("SyntaxError: cannot assign to target", "SyntaxError")
        }
    }

    private fun unpackInto(targets: List<PyExpr>, value: PyVal, env: PyEnv) {
        val items = toIterable(value)
        val starIdx = targets.indexOfFirst { it is PyExpr.Starred }
        if (starIdx == -1) {
            if (items.size != targets.size) {
                throw PyRuntimeError("ValueError: expected ${targets.size} values to unpack, got ${items.size}", "ValueError")
            }
            targets.indices.forEach { i -> assignTarget(targets[i], items[i], env) }
        } else {
            val tailCount = targets.size - 1 - starIdx
            if (items.size < targets.size - 1) throw PyRuntimeError("ValueError: not enough values to unpack", "ValueError")
            for (i in 0 until starIdx) assignTarget(targets[i], items[i], env)
            val starTarget = (targets[starIdx] as PyExpr.Starred).value
            val midEnd = items.size - tailCount
            assignTarget(starTarget, PyList(items.subList(starIdx, midEnd).toMutableList()), env)
            for (j in 0 until tailCount) assignTarget(targets[starIdx + 1 + j], items[midEnd + j], env)
        }
    }

    private fun deleteTarget(target: PyExpr, env: PyEnv) {
        when (target) {
            is PyExpr.Name -> env.delete(target.id)
            is PyExpr.Subscript -> {
                val obj = evalExpr(target.obj, env)
                val key = evalExpr(target.index, env)
                when (obj) {
                    is PyDict -> obj.entries.remove(PyKey(key))
                    is PyList -> obj.items.removeAt(resolveIndex(pyNum(key).toInt(), obj.items.size))
                    else -> throw PyRuntimeError("TypeError: '${obj.typeName}' does not support item deletion", "TypeError")
                }
            }
            else -> Unit
        }
    }

    fun evalExpr(expr: PyExpr, env: PyEnv): PyVal {
        tick()
        return when (expr) {
            is PyExpr.IntLit -> PyInt(expr.value)
            is PyExpr.FloatLit -> PyFloat(expr.value)
            is PyExpr.StrLit -> PyStr(expr.value)
            is PyExpr.FStrLit -> PyStr(evalFString(expr.template, env, expr.line))
            is PyExpr.BoolLit -> PyBool(expr.value)
            is PyExpr.NoneLit -> PyNone
            is PyExpr.Name -> env.get(expr.id)
                ?: throw PyRuntimeError("NameError: name '${expr.id}' is not defined", "NameError")
            is PyExpr.ListLit -> PyList(evalSpreadList(expr.items, env).toMutableList())
            is PyExpr.TupleLit -> PyTuple(evalSpreadList(expr.items, env))
            is PyExpr.SetLit -> PySet(evalSpreadList(expr.items, env).map { PyKey(it) }.toCollection(linkedSetOf()))
            is PyExpr.DictLit -> PyDict(linkedMapOf<PyKey, PyVal>().apply {
                for ((k, v) in expr.entries) put(PyKey(evalExpr(k, env)), evalExpr(v, env))
            })
            is PyExpr.ListComp -> PyList(evalComp(expr.clauses, env) { e -> evalExpr(expr.elt, e) }.toMutableList())
            is PyExpr.SetComp -> PySet(evalComp(expr.clauses, env) { e -> evalExpr(expr.elt, e) }.map { PyKey(it) }.toCollection(linkedSetOf()))
            is PyExpr.DictComp -> {
                val map = linkedMapOf<PyKey, PyVal>()
                forEachComp(expr.clauses, 0, env) { ce ->
                    map[PyKey(evalExpr(expr.key, ce))] = evalExpr(expr.value, ce)
                }
                PyDict(map)
            }
            is PyExpr.Lambda -> {
                val defs = expr.params.map { it.defaultExpr?.let { de -> evalExpr(de, env) } }
                PyFunction("<lambda>", expr.params, emptyList(), env, defs, isLambdaExpr = expr.body)
            }
            is PyExpr.IfExp -> if (pyBool(evalExpr(expr.test, env))) evalExpr(expr.body, env) else evalExpr(expr.elseBody, env)
            is PyExpr.UnaryOp -> applyUnary(expr.op, evalExpr(expr.operand, env))
            is PyExpr.BinOp -> applyBinOp(evalExpr(expr.left, env), expr.op, evalExpr(expr.right, env))
            is PyExpr.BoolOp -> {
                val l = evalExpr(expr.left, env)
                if (expr.op == "and") if (!pyBool(l)) l else evalExpr(expr.right, env)
                else if (pyBool(l)) l else evalExpr(expr.right, env)
            }
            is PyExpr.Compare -> {
                var prev = evalExpr(expr.first, env)
                var ok = true
                for ((op, rhsExpr) in expr.ops) {
                    val rhs = evalExpr(rhsExpr, env)
                    if (!applyCompare(prev, op, rhs)) { ok = false; break }
                    prev = rhs
                }
                PyBool(ok)
            }
            is PyExpr.Call -> {
                val fn = evalExpr(expr.func, env)
                val posArgs = mutableListOf<PyVal>()
                val kwArgs = linkedMapOf<String, PyVal>()
                for (a in expr.args) {
                    when {
                        a.isDoubleStar -> {
                            val d = evalExpr(a.value, env) as? PyDict
                                ?: throw PyRuntimeError("TypeError: argument after ** must be a mapping", "TypeError")
                            d.entries.forEach { (k, v) -> kwArgs[pyStr(k.value)] = v }
                        }
                        a.isStar -> posArgs.addAll(toIterable(evalExpr(a.value, env)))
                        a.name != null -> kwArgs[a.name] = evalExpr(a.value, env)
                        else -> posArgs.add(evalExpr(a.value, env))
                    }
                }
                callValue(fn, posArgs, kwArgs)
            }
            is PyExpr.Attr -> getAttr(evalExpr(expr.obj, env), expr.name)
            is PyExpr.Subscript -> applySubscript(evalExpr(expr.obj, env), evalExpr(expr.index, env))
            is PyExpr.Slice -> PySliceVal(
                expr.start?.let { pyNum(evalExpr(it, env)).toInt() },
                expr.stop?.let { pyNum(evalExpr(it, env)).toInt() },
                expr.step?.let { pyNum(evalExpr(it, env)).toInt() },
            )
            is PyExpr.Starred -> evalExpr(expr.value, env)
        }
    }

    private fun evalSpreadList(items: List<PyExpr>, env: PyEnv): List<PyVal> {
        val out = mutableListOf<PyVal>()
        for (it in items) {
            if (it is PyExpr.Starred) out.addAll(toIterable(evalExpr(it.value, env)))
            else out.add(evalExpr(it, env))
        }
        return out
    }

    private fun evalComp(clauses: List<CompClause>, env: PyEnv, mapper: (PyEnv) -> PyVal): List<PyVal> {
        val out = mutableListOf<PyVal>()
        forEachComp(clauses, 0, env) { ce -> out.add(mapper(ce)) }
        return out
    }

    private fun forEachComp(clauses: List<CompClause>, depth: Int, env: PyEnv, onLeaf: (PyEnv) -> Unit) {
        if (depth >= clauses.size) { onLeaf(env); return }
        val c = clauses[depth]
        val items = toIterable(evalExpr(c.iter, env))
        val subEnv = PyEnv(env)
        for (item in items) {
            assignTarget(c.target, item, subEnv)
            if (c.filters.all { pyBool(evalExpr(it, subEnv)) }) {
                forEachComp(clauses, depth + 1, subEnv, onLeaf)
            }
        }
    }

    private fun evalFString(template: String, env: PyEnv, line: Int): String {
        val sb = StringBuilder()
        var i = 0
        while (i < template.length) {
            val ch = template[i]
            if (ch == '{') {
                if (i + 1 < template.length && template[i + 1] == '{') { sb.append('{'); i += 2; continue }
                var depth = 1
                var j = i + 1
                var quote: Char? = null
                while (j < template.length && depth > 0) {
                    val cj = template[j]
                    if (quote != null) {
                        if (cj == '\\' && j + 1 < template.length) { j += 2; continue }
                        if (cj == quote) quote = null
                    } else {
                        if (cj == '\'' || cj == '"') quote = cj
                        else if (cj == '{') depth++
                        else if (cj == '}') depth--
                    }
                    j++
                }
                if (depth != 0) throw PySyntaxError("f-string: expecting '}'", line)
                val inner = template.substring(i + 1, j - 1)
                val colonIdx = findTopLevelColon(inner)
                val exprSrc = if (colonIdx >= 0) inner.substring(0, colonIdx) else inner
                val spec = if (colonIdx >= 0) inner.substring(colonIdx + 1) else ""
                val valObj = evalExpr(PythonParser(PythonLexer(exprSrc.trim()).tokenize()).parseExpr(), env)
                sb.append(formatPyValue(valObj, spec))
                i = j
            } else if (ch == '}' && i + 1 < template.length && template[i + 1] == '}') {
                sb.append('}'); i += 2
            } else {
                sb.append(ch); i++
            }
        }
        return sb.toString()
    }

    private fun findTopLevelColon(s: String): Int {
        var depth = 0
        var q: Char? = null
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (q != null) {
                if (c == '\\' && i + 1 < s.length) {
                    i += 2
                    continue
                }
                if (c == q) q = null
            } else {
                if (c == '\'' || c == '"') q = c
                else if (c in "([{") depth++
                else if (c in ")]}") depth--
                else if (c == ':' && depth == 0) return i
            }
            i++
        }
        return -1
    }

    fun callValue(fn: PyVal, posArgs: List<PyVal>, kwArgs: Map<String, PyVal>): PyVal {
        tick()
        return when (fn) {
            is PyBuiltin -> fn.fn(posArgs, kwArgs)
            is PyBoundMethod -> callValue(fn.func, listOf(fn.self) + posArgs, kwArgs)
            is PyFunction -> invokeFunction(fn, posArgs, kwArgs)
            is PyClass -> {
                val inst = PyInstance(fn)
                if (fn.lookup("__init__") != null) {
                    val initFn = fn.lookup("__init__")!!
                    callValue(initFn, listOf(inst) + posArgs, kwArgs)
                } else if (isExceptionClass(fn)) {
                    inst.attrs["args"] = PyTuple(posArgs)
                    if (posArgs.isNotEmpty()) {
                        inst.attrs["__message__"] = PyStr(pyStr(posArgs[0]))
                    }
                }
                inst
            }
            else -> throw PyRuntimeError("TypeError: '${fn.typeName}' object is not callable", "TypeError")
        }
    }

    private fun isExceptionClass(klass: PyClass): Boolean {
        if (klass.name in stdlib.exceptionClasses) return true
        return klass.bases.any { isExceptionClass(it) }
    }

    private fun invokeFunction(fn: PyFunction, posArgs: List<PyVal>, kwArgs: Map<String, PyVal>): PyVal {
        val local = PyEnv(fn.closure)
        val extraPos = mutableListOf<PyVal>()
        val extraKw = linkedMapOf<PyKey, PyVal>()
        kwArgs.forEach { (k, v) -> extraKw[PyKey(PyStr(k))] = v }

        var posCursor = 0
        var varArgName: String? = null
        var kwArgName: String? = null
        var seenVarArg = false
        for ((idx, param) in fn.params.withIndex()) {
            when {
                param.isVarArg -> {
                    varArgName = param.name
                    seenVarArg = true
                }
                param.isKwArg -> kwArgName = param.name
                else -> {
                    val kwKey = PyKey(PyStr(param.name))
                    val v = if (!seenVarArg && posCursor < posArgs.size) {
                        if (extraKw.containsKey(kwKey)) {
                            throw PyRuntimeError("TypeError: ${fn.name}() got multiple values for argument '${param.name}'", "TypeError")
                        }
                        posArgs[posCursor++]
                    } else if (extraKw.containsKey(kwKey)) {
                        extraKw.remove(kwKey)!!
                    } else {
                        fn.defaults[idx] ?: throw PyRuntimeError("TypeError: ${fn.name}() missing required argument: '${param.name}'", "TypeError")
                    }
                    local.set(param.name, v)
                }
            }
        }
        while (posCursor < posArgs.size) extraPos.add(posArgs[posCursor++])
        if (varArgName != null) local.set(varArgName, PyTuple(extraPos))
        else if (extraPos.isNotEmpty()) throw PyRuntimeError("TypeError: ${fn.name}() takes fewer positional arguments", "TypeError")
        if (kwArgName != null) {
            local.set(kwArgName, PyDict(extraKw))
        } else if (extraKw.isNotEmpty()) {
            val unexpected = pyStr(extraKw.keys.first().value)
            throw PyRuntimeError("TypeError: ${fn.name}() got an unexpected keyword argument '$unexpected'", "TypeError")
        }

        if (fn.isLambdaExpr != null) return evalExpr(fn.isLambdaExpr, local)
        return try {
            execBlock(fn.body, local)
            PyNone
        } catch (ret: PyReturnSignal) {
            ret.value
        }
    }

    fun getAttr(obj: PyVal, name: String): PyVal = when (obj) {
        is PyModule -> obj.attrs[name] ?: throw PyRuntimeError("AttributeError: module '${obj.name}' has no attribute '$name'", "AttributeError")
        is PyClass -> obj.lookup(name) ?: throw PyRuntimeError("AttributeError: type object '${obj.name}' has no attribute '$name'", "AttributeError")
        is PyInstance -> {
            obj.attrs[name]?.let { return it }
            val classAttr = obj.klass.lookup(name)
                ?: throw PyRuntimeError("AttributeError: '${obj.klass.name}' object has no attribute '$name'", "AttributeError")
            if (classAttr is PyFunction || classAttr is PyBuiltin) PyBoundMethod(obj, classAttr) else classAttr
        }
        is PyStr -> strMethod(obj, name)
        is PyList -> listMethod(obj, name)
        is PyDict -> dictMethod(obj, name)
        is PySet -> setMethod(obj, name)
        is PyFileHandle -> fileMethod(obj, name)
        else -> throw PyRuntimeError("AttributeError: '${obj.typeName}' object has no attribute '$name'", "AttributeError")
    }

    fun setAttr(obj: PyVal, name: String, value: PyVal) {
        when (obj) {
            is PyInstance -> obj.attrs[name] = value
            is PyClass -> obj.attrs[name] = value
            is PyModule -> obj.attrs[name] = value
            else -> throw PyRuntimeError("AttributeError: '${obj.typeName}' object attribute '$name' is read-only", "AttributeError")
        }
    }

    private fun strMethod(s: PyStr, name: String): PyVal = PyBuiltin(name) { a, _ ->
        when (name) {
            "upper" -> PyStr(s.value.uppercase())
            "lower" -> PyStr(s.value.lowercase())
            "strip" -> PyStr(if (a.isEmpty()) s.value.trim() else s.value.trim { it in pyStr(a[0]) })
            "lstrip" -> PyStr(if (a.isEmpty()) s.value.trimStart() else s.value.trimStart { it in pyStr(a[0]) })
            "rstrip" -> PyStr(if (a.isEmpty()) s.value.trimEnd() else s.value.trimEnd { it in pyStr(a[0]) })
            "split" -> {
                val sep = a.firstOrNull()?.takeIf { it !is PyNone }?.let { pyStr(it) }
                val maxSplit = a.getOrNull(1)?.let { pyNum(it).toInt() } ?: -1
                val parts = if (sep == null) {
                    val trimmed = s.value.trim()
                    if (trimmed.isEmpty()) emptyList()
                    else if (maxSplit >= 0) trimmed.split(Regex("\\s+"), limit = maxSplit + 1)
                    else trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
                } else {
                    if (maxSplit >= 0) s.value.split(sep, limit = maxSplit + 1) else s.value.split(sep)
                }
                PyList(parts.map { PyStr(it) }.toMutableList())
            }
            "splitlines" -> PyList(s.value.lines().map { PyStr(it) }.toMutableList())
            "join" -> PyStr(toIterable(a[0]).joinToString(s.value) { pyStr(it) })
            "replace" -> {
                val old = pyStr(a[0]); val new = pyStr(a[1])
                val count = a.getOrNull(2)?.let { pyNum(it).toInt() }
                if (count == null || count < 0) {
                    PyStr(s.value.replace(old, new))
                } else {
                    var res = s.value; var done = 0; var idx = 0
                    while (done < count && old.isNotEmpty()) {
                        val hit = res.indexOf(old, idx)
                        if (hit < 0) break
                        res = res.substring(0, hit) + new + res.substring(hit + old.length)
                        idx = hit + new.length
                        done++
                    }
                    PyStr(res)
                }
            }
            "startswith" -> PyBool(s.value.startsWith(pyStr(a[0])))
            "endswith" -> PyBool(s.value.endsWith(pyStr(a[0])))
            "find" -> PyInt(s.value.indexOf(pyStr(a[0])).toLong())
            "count" -> {
                val sub = pyStr(a[0])
                var c = 0; var i = 0
                while (sub.isNotEmpty()) { val hit = s.value.indexOf(sub, i); if (hit < 0) break; c++; i = hit + sub.length }
                PyInt(c.toLong())
            }
            "isdigit" -> PyBool(s.value.isNotEmpty() && s.value.all { it.isDigit() })
            "isalpha" -> PyBool(s.value.isNotEmpty() && s.value.all { it.isLetter() })
            "isalnum" -> PyBool(s.value.isNotEmpty() && s.value.all { it.isLetterOrDigit() })
            "capitalize" -> PyStr(s.value.lowercase().replaceFirstChar { it.uppercase() })
            "title" -> PyStr(s.value.split(" ").joinToString(" ") { w -> w.lowercase().replaceFirstChar { it.uppercase() } })
            "encode", "decode" -> s
            "format" -> {
                var res = s.value
                a.forEachIndexed { idx, v -> res = res.replaceFirst("{}", pyStr(v)).replace("{$idx}", pyStr(v)) }
                PyStr(res)
            }
            else -> throw PyRuntimeError("AttributeError: 'str' object has no attribute '$name'", "AttributeError")
        }
    }

    private fun listMethod(l: PyList, name: String): PyVal = PyBuiltin(name) { a, kw ->
        when (name) {
            "append" -> { l.items.add(a[0]); PyNone }
            "extend" -> { l.items.addAll(toIterable(a[0])); PyNone }
            "insert" -> { l.items.add(pyNum(a[0]).toInt().coerceIn(0, l.items.size), a[1]); PyNone }
            "pop" -> {
                val idx = a.firstOrNull()?.let { resolveIndex(pyNum(it).toInt(), l.items.size) } ?: (l.items.size - 1)
                l.items.removeAt(idx)
            }
            "remove" -> {
                val idx = l.items.indexOfFirst { pyEquals(it, a[0]) }
                if (idx < 0) throw PyRuntimeError("ValueError: list.remove(x): x not in list", "ValueError")
                l.items.removeAt(idx); PyNone
            }
            "clear" -> { l.items.clear(); PyNone }
            "copy" -> PyList(l.items.toMutableList())
            "reverse" -> { l.items.reverse(); PyNone }
            "sort" -> {
                val keyFn = kw["key"]; val rev = kw["reverse"]?.let { pyBool(it) } ?: false
                l.items.sortWith { x, y ->
                    val kx = if (keyFn != null && keyFn !is PyNone) callValue(keyFn, listOf(x), emptyMap()) else x
                    val ky = if (keyFn != null && keyFn !is PyNone) callValue(keyFn, listOf(y), emptyMap()) else y
                    val cmp = pyCompare(kx, ky); if (rev) -cmp else cmp
                }; PyNone
            }
            "index" -> PyInt(l.items.indexOfFirst { pyEquals(it, a[0]) }.also { if (it < 0) throw PyRuntimeError("ValueError: not in list", "ValueError") }.toLong())
            "count" -> PyInt(l.items.count { pyEquals(it, a[0]) }.toLong())
            else -> throw PyRuntimeError("AttributeError: 'list' object has no attribute '$name'", "AttributeError")
        }
    }

    private fun dictMethod(d: PyDict, name: String): PyVal = PyBuiltin(name) { a, kw ->
        when (name) {
            "get" -> d.entries[PyKey(a[0])] ?: a.getOrNull(1) ?: PyNone
            "keys" -> PyList(d.entries.keys.map { it.value }.toMutableList())
            "values" -> PyList(d.entries.values.toMutableList())
            "items" -> PyList(d.entries.entries.map { PyTuple(listOf(it.key.value, it.value)) }.toMutableList())
            "pop" -> d.entries.remove(PyKey(a[0])) ?: a.getOrNull(1) ?: throw PyRuntimeError("KeyError", "KeyError")
            "setdefault" -> d.entries.getOrPut(PyKey(a[0])) { a.getOrNull(1) ?: PyNone }
            "update" -> {
                a.firstOrNull()?.let { first ->
                    when (first) {
                        is PyDict -> d.entries.putAll(first.entries)
                        else -> toIterable(first).forEach { pair ->
                            val kv = toIterable(pair)
                            if (kv.size == 2) d.entries[PyKey(kv[0])] = kv[1]
                        }
                    }
                }
                kw.forEach { (k, v) -> d.entries[PyKey(PyStr(k))] = v }
                PyNone
            }
            "clear" -> { d.entries.clear(); PyNone }
            "copy" -> PyDict(LinkedHashMap(d.entries))
            else -> throw PyRuntimeError("AttributeError: 'dict' object has no attribute '$name'", "AttributeError")
        }
    }

    private fun setMethod(s: PySet, name: String): PyVal = PyBuiltin(name) { a, _ ->
        when (name) {
            "add" -> { s.items.add(PyKey(a[0])); PyNone }
            "remove" -> { if (!s.items.remove(PyKey(a[0]))) throw PyRuntimeError("KeyError", "KeyError"); PyNone }
            "discard" -> { s.items.remove(PyKey(a[0])); PyNone }
            "clear" -> { s.items.clear(); PyNone }
            "copy" -> PySet(LinkedHashSet(s.items))
            else -> throw PyRuntimeError("AttributeError: 'set' object has no attribute '$name'", "AttributeError")
        }
    }

    private fun fileMethod(f: PyFileHandle, name: String): PyVal = PyBuiltin(name) { a, _ ->
        when (name) {
            "read" -> PyStr(f.readAll())
            "readlines" -> PyList(f.readLines().map { PyStr(it) }.toMutableList())
            "write" -> PyInt(f.write(pyStr(a[0])).toLong())
            "close" -> { f.close(); PyNone }
            "__enter__" -> f
            "__exit__" -> { f.close(); PyBool(false) }
            else -> throw PyRuntimeError("AttributeError: file has no attribute '$name'", "AttributeError")
        }
    }

    private fun applyUnary(op: String, v: PyVal): PyVal = when (op) {
        "not" -> PyBool(!pyBool(v))
        "-" -> when (v) { is PyInt -> PyInt(-v.value); is PyFloat -> PyFloat(-v.value); else -> PyInt(-pyNum(v).toLong()) }
        "+" -> v
        "~" -> PyInt(pyNum(v).toLong().inv())
        else -> throw PyRuntimeError("TypeError: unsupported unary op '$op'", "TypeError")
    }

    fun applyBinOp(l: PyVal, op: String, r: PyVal): PyVal {
        if (op == "+" && l is PyStr && r is PyStr) return PyStr(l.value + r.value)
        if (op == "+" && l is PyList && r is PyList) return PyList((l.items + r.items).toMutableList())
        if (op == "+" && l is PyTuple && r is PyTuple) return PyTuple(l.items + r.items)
        if (op == "*" && l is PyStr && (r is PyInt || r is PyBool)) return PyStr(l.value.repeat(pyNum(r).toInt().coerceAtLeast(0)))
        if (op == "*" && (l is PyInt || l is PyBool) && r is PyStr) return PyStr(r.value.repeat(pyNum(l).toInt().coerceAtLeast(0)))
        if (op == "*" && l is PyList && (r is PyInt || r is PyBool)) {
            val n = pyNum(r).toInt().coerceAtLeast(0)
            return PyList(MutableList(n) { l.items }.flatten().toMutableList())
        }
        val useFloat = (l is PyFloat || r is PyFloat || op == "/")
        return if (useFloat) {
            val a = pyNum(l).toDouble(); val b = pyNum(r).toDouble()
            when (op) {
                "+" -> PyFloat(a + b); "-" -> PyFloat(a - b); "*" -> PyFloat(a * b)
                "/" -> { if (b == 0.0) throw PyRuntimeError("ZeroDivisionError: float division by zero", "ZeroDivisionError"); PyFloat(a / b) }
                "//" -> { if (b == 0.0) throw PyRuntimeError("ZeroDivisionError: float floor division by zero", "ZeroDivisionError"); PyFloat(kotlin.math.floor(a / b)) }
                "%" -> PyFloat(((a % b) + b) % b)
                "**" -> PyFloat(a.pow(b))
                else -> throw PyRuntimeError("TypeError: unsupported operand type(s) for $op", "TypeError")
            }
        } else {
            val a = pyNum(l).toLong(); val b = pyNum(r).toLong()
            when (op) {
                "+" -> PyInt(a + b); "-" -> PyInt(a - b); "*" -> PyInt(a * b)
                "//" -> { if (b == 0L) throw PyRuntimeError("ZeroDivisionError: integer division by zero", "ZeroDivisionError"); PyInt(Math.floorDiv(a, b)) }
                "%" -> { if (b == 0L) throw PyRuntimeError("ZeroDivisionError: integer modulo by zero", "ZeroDivisionError"); PyInt(Math.floorMod(a, b)) }
                "**" -> if (b < 0) PyFloat(a.toDouble().pow(b.toDouble())) else PyInt(a.toDouble().pow(b.toDouble()).toLong())
                "&" -> PyInt(a and b); "|" -> PyInt(a or b); "^" -> PyInt(a xor b)
                "<<" -> PyInt(a shl b.toInt()); ">>" -> PyInt(a shr b.toInt())
                else -> throw PyRuntimeError("TypeError: unsupported operand type(s) for $op", "TypeError")
            }
        }
    }

    private fun applyCompare(l: PyVal, op: String, r: PyVal): Boolean = when (op) {
        "==" -> pyEquals(l, r)
        "!=" -> !pyEquals(l, r)
        "<" -> pyCompare(l, r) < 0
        "<=" -> pyCompare(l, r) <= 0
        ">" -> pyCompare(l, r) > 0
        ">=" -> pyCompare(l, r) >= 0
        "is" -> l === r || (l is PyNone && r is PyNone) || (l is PyBool && r is PyBool && l.value == r.value)
        "is not" -> !applyCompare(l, "is", r)
        "in" -> contains(r, l)
        "not in" -> !contains(r, l)
        else -> false
    }

    private fun contains(container: PyVal, item: PyVal): Boolean = when (container) {
        is PyStr -> container.value.contains(pyStr(item))
        is PyList -> container.items.any { pyEquals(it, item) }
        is PyTuple -> container.items.any { pyEquals(it, item) }
        is PySet -> PyKey(item) in container.items
        is PyDict -> PyKey(item) in container.entries
        is PyRange -> container.toList().any { pyEquals(it, item) }
        else -> throw PyRuntimeError("TypeError: argument of type '${container.typeName}' is not iterable", "TypeError")
    }

    private fun applySubscript(obj: PyVal, idx: PyVal): PyVal {
        if (idx is PySliceVal) {
            return when (obj) {
                is PyStr -> PyStr(sliceList(obj.value.toList(), idx).joinToString(""))
                is PyList -> PyList(sliceList(obj.items, idx).toMutableList())
                is PyTuple -> PyTuple(sliceList(obj.items, idx))
                else -> throw PyRuntimeError("TypeError: '${obj.typeName}' object is not subscriptable", "TypeError")
            }
        }
        return when (obj) {
            is PyDict -> obj.entries[PyKey(idx)] ?: throw PyRuntimeError("KeyError: ${pyRepr(idx)}", "KeyError")
            is PyList -> obj.items[resolveIndex(pyNum(idx).toInt(), obj.items.size)]
            is PyTuple -> obj.items[resolveIndex(pyNum(idx).toInt(), obj.items.size)]
            is PyStr -> PyStr(obj.value[resolveIndex(pyNum(idx).toInt(), obj.value.length)].toString())
            is PyInstance, is PyModule -> {
                val getItemFn = runCatching { getAttr(obj, "__getitem__") }.getOrNull()
                    ?: throw PyRuntimeError("TypeError: '${obj.typeName}' object is not subscriptable", "TypeError")
                callValue(getItemFn, listOf(idx), emptyMap())
            }
            else -> throw PyRuntimeError("TypeError: '${obj.typeName}' object is not subscriptable", "TypeError")
        }
    }

    private fun <T> sliceList(items: List<T>, s: PySliceVal): List<T> {
        val step = s.step ?: 1
        if (step == 0) throw PyRuntimeError("ValueError: slice step cannot be zero", "ValueError")
        val n = items.size
        val out = mutableListOf<T>()
        if (step > 0) {
            val start = (s.start?.let { if (it < 0) n + it else it } ?: 0).coerceIn(0, n)
            val stop = (s.stop?.let { if (it < 0) n + it else it } ?: n).coerceIn(0, n)
            var i = start; while (i < stop) { out.add(items[i]); i += step }
        } else {
            val start = (s.start?.let { if (it < 0) n + it else it } ?: (n - 1)).coerceIn(-1, n - 1)
            val stop = (s.stop?.let { if (it < 0) n + it else it } ?: -1).coerceIn(-1, n - 1)
            var i = start; while (i > stop) { out.add(items[i]); i += step }
        }
        return out
    }

    private fun resolveIndex(raw: Int, size: Int): Int {
        val i = if (raw < 0) size + raw else raw
        if (i < 0 || i >= size) throw PyRuntimeError("IndexError: index out of range", "IndexError")
        return i
    }

    fun pyLen(v: PyVal): Int = when (v) {
        is PyStr -> v.value.length
        is PyList -> v.items.size
        is PyTuple -> v.items.size
        is PyDict -> v.entries.size
        is PySet -> v.items.size
        is PyRange -> v.toList().size
        is PyInstance, is PyModule -> {
            val lenFn = runCatching { getAttr(v, "__len__") }.getOrNull()
                ?: throw PyRuntimeError("TypeError: object of type '${v.typeName}' has no len()", "TypeError")
            pyNum(callValue(lenFn, emptyList(), emptyMap())).toInt()
        }
        else -> throw PyRuntimeError("TypeError: object of type '${v.typeName}' has no len()", "TypeError")
    }

    fun toIterable(v: PyVal): List<PyVal> = when (v) {
        is PyList -> v.items.toList()
        is PyTuple -> v.items
        is PySet -> v.items.map { it.value }
        is PyDict -> v.entries.keys.map { it.value }
        is PyStr -> v.value.map { PyStr(it.toString()) }
        is PyRange -> v.toList()
        is PyIterator -> v.remaining()
        is PyFileHandle -> v.readLines().map { PyStr(it) }
        else -> throw PyRuntimeError("TypeError: '${v.typeName}' object is not iterable", "TypeError")
    }
}
