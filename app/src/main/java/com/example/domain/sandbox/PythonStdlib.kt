package com.example.domain.sandbox

import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import kotlin.math.PI
import kotlin.math.E
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.random.Random

class PythonStdlib(
    private val runtime: PythonInterpreter,
    private val workingDir: File,
    private val sitePackagesDir: File,
    private val argv: List<String>,
    private val out: StringBuilder,
    private val sandboxRoot: File = workingDir,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    val exceptionClasses: Map<String, PyClass> = buildExceptionHierarchy()
    private val modules = mutableMapOf<String, PyModule>()

    private fun buildExceptionHierarchy(): Map<String, PyClass> {
        val base = PyClass("BaseException")
        val exc = PyClass("Exception", listOf(base))
        val names = listOf(
            "ValueError", "TypeError", "KeyError", "IndexError", "AttributeError",
            "NameError", "ZeroDivisionError", "RuntimeError", "FileNotFoundError",
            "OSError", "ImportError", "ModuleNotFoundError", "AssertionError",
            "StopIteration", "EOFError", "SyntaxError", "NotImplementedError",
        )
        val map = linkedMapOf("BaseException" to base, "Exception" to exc)
        names.forEach { n -> map[n] = PyClass(n, listOf(exc)) }
        map["re.error"] = PyClass("error", listOf(exc))
        map["zipfile.BadZipFile"] = PyClass("BadZipFile", listOf(exc))
        map["zipfile.LargeZipFile"] = PyClass("LargeZipFile", listOf(exc))
        return map
    }

    fun installBuiltins(env: PyEnv) {
        exceptionClasses.forEach { (k, v) -> if ('.' !in k) env.set(k, v) }
        env.set("print", PyBuiltin("print") { args, kwargs ->
            val sep = kwargs["sep"]?.let { pyStr(it) } ?: " "
            val end = kwargs["end"]?.let { pyStr(it) } ?: "\n"
            val line = args.joinToString(sep) { pyStr(it) } + end
            val fileArg = kwargs["file"]
            if (fileArg is PyFileHandle) fileArg.write(line) else out.append(line)
            PyNone
        })
        env.set("len", PyBuiltin("len") { args, _ -> PyInt(runtime.pyLen(args.first()).toLong()) })
        env.set("range", PyBuiltin("range") { args, _ ->
            when (args.size) {
                1 -> PyRange(0L, pyNum(args[0]).toLong(), 1L)
                2 -> PyRange(pyNum(args[0]).toLong(), pyNum(args[1]).toLong(), 1L)
                3 -> {
                    val step = pyNum(args[2]).toLong()
                    if (step == 0L) throw PyRuntimeError("ValueError: range() arg 3 must not be zero", "ValueError")
                    PyRange(pyNum(args[0]).toLong(), pyNum(args[1]).toLong(), step)
                }
                else -> throw PyRuntimeError("TypeError: range expected 1 to 3 arguments", "TypeError")
            }
        })
        env.set("enumerate", PyBuiltin("enumerate") { args, kwargs ->
            val start = (kwargs["start"] ?: args.getOrNull(1))?.let { pyNum(it).toLong() } ?: 0L
            val items = runtime.toIterable(args[0]).mapIndexed { idx, v -> PyTuple(listOf(PyInt(start + idx), v)) }
            PyList(items.toMutableList())
        })
        env.set("zip", PyBuiltin("zip") { args, _ ->
            if (args.isEmpty()) return@PyBuiltin PyList()
            val iters = args.map { runtime.toIterable(it) }
            val minSize = iters.minOf { it.size }
            val res = (0 until minSize).map<Int, PyVal> { i -> PyTuple(iters.map { it[i] }) }.toMutableList()
            PyList(res)
        })
        env.set("map", PyBuiltin("map") { args, _ ->
            val fn = args[0]
            val iters = args.drop(1).map { runtime.toIterable(it) }
            val minSize = iters.minOfOrNull { it.size } ?: 0
            val res = (0 until minSize).map { i -> runtime.callValue(fn, iters.map { it[i] }, emptyMap()) }
            PyList(res.toMutableList())
        })
        env.set("filter", PyBuiltin("filter") { args, _ ->
            val fn = args[0]
            val items = runtime.toIterable(args[1])
            val res = items.filter { item ->
                if (fn is PyNone) pyBool(item) else pyBool(runtime.callValue(fn, listOf(item), emptyMap()))
            }
            PyList(res.toMutableList())
        })
        env.set("sorted", PyBuiltin("sorted") { args, kwargs ->
            val items = runtime.toIterable(args[0]).toMutableList()
            val keyFn = kwargs["key"]
            val reverse = kwargs["reverse"]?.let { pyBool(it) } ?: false
            items.sortWith { a, b ->
                val ka = if (keyFn != null && keyFn !is PyNone) runtime.callValue(keyFn, listOf(a), emptyMap()) else a
                val kb = if (keyFn != null && keyFn !is PyNone) runtime.callValue(keyFn, listOf(b), emptyMap()) else b
                val cmp = pyCompare(ka, kb)
                if (reverse) -cmp else cmp
            }
            PyList(items)
        })
        env.set("reversed", PyBuiltin("reversed") { args, _ ->
            PyList(runtime.toIterable(args[0]).reversed().toMutableList())
        })
        env.set("sum", PyBuiltin("sum") { args, _ ->
            val items = runtime.toIterable(args[0])
            var acc: PyVal = args.getOrNull(1) ?: PyInt(0)
            for (x in items) acc = runtime.applyBinOp(acc, "+", x)
            acc
        })
        env.set("min", PyBuiltin("min") { args, kwargs -> minOrMax(args, kwargs, isMax = false) })
        env.set("max", PyBuiltin("max") { args, kwargs -> minOrMax(args, kwargs, isMax = true) })
        env.set("abs", PyBuiltin("abs") { args, _ ->
            when (val v = args[0]) {
                is PyInt -> PyInt(abs(v.value))
                is PyFloat -> PyFloat(abs(v.value))
                is PyBool -> PyInt(if (v.value) 1L else 0L)
                else -> throw PyRuntimeError("TypeError: bad operand type for abs()", "TypeError")
            }
        })
        env.set("round", PyBuiltin("round") { args, _ ->
            val num = pyNum(args[0]).toDouble()
            val digits = args.getOrNull(1)?.let { pyNum(it).toInt() }
            if (digits == null) PyInt(round(num).toLong())
            else {
                val factor = 10.0.pow(digits)
                PyFloat(round(num * factor) / factor)
            }
        })
        env.set("pow", PyBuiltin("pow") { args, _ ->
            val res = runtime.applyBinOp(args[0], "**", args[1])
            if (args.size >= 3) runtime.applyBinOp(res, "%", args[2]) else res
        })
        env.set("divmod", PyBuiltin("divmod") { args, _ ->
            val a = args[0]; val b = args[1]
            PyTuple(listOf(runtime.applyBinOp(a, "//", b), runtime.applyBinOp(a, "%", b)))
        })
        env.set("all", PyBuiltin("all") { args, _ -> PyBool(runtime.toIterable(args[0]).all { pyBool(it) }) })
        env.set("any", PyBuiltin("any") { args, _ -> PyBool(runtime.toIterable(args[0]).any { pyBool(it) }) })
        env.set("int", PyBuiltin("int") { args, _ ->
            if (args.isEmpty()) return@PyBuiltin PyInt(0)
            val base = args.getOrNull(1)?.let { pyNum(it).toInt() }
            when (val v = args[0]) {
                is PyInt -> v
                is PyFloat -> PyInt(v.value.toLong())
                is PyBool -> PyInt(if (v.value) 1L else 0L)
                is PyStr -> {
                    val s = v.value.trim()
                    try {
                        PyInt(if (base != null) s.toLong(base) else s.toLong())
                    } catch (_: Exception) {
                        throw PyRuntimeError("ValueError: invalid literal for int(): '${v.value}'", "ValueError")
                    }
                }
                else -> throw PyRuntimeError("TypeError: int() argument must be a string or number", "TypeError")
            }
        })
        env.set("float", PyBuiltin("float") { args, _ ->
            if (args.isEmpty()) return@PyBuiltin PyFloat(0.0)
            when (val v = args[0]) {
                is PyFloat -> v
                is PyInt -> PyFloat(v.value.toDouble())
                is PyBool -> PyFloat(if (v.value) 1.0 else 0.0)
                is PyStr -> PyFloat(v.value.trim().toDoubleOrNull()
                    ?: throw PyRuntimeError("ValueError: could not convert string to float: '${v.value}'", "ValueError"))
                else -> throw PyRuntimeError("TypeError: float() argument must be a string or real number", "TypeError")
            }
        })
        env.set("str", PyBuiltin("str") { args, _ -> PyStr(if (args.isEmpty()) "" else pyStr(args[0])) })
        env.set("bool", PyBuiltin("bool") { args, _ -> PyBool(if (args.isEmpty()) false else pyBool(args[0])) })
        env.set("list", PyBuiltin("list") { args, _ ->
            if (args.isEmpty()) PyList() else PyList(runtime.toIterable(args[0]).toMutableList())
        })
        env.set("tuple", PyBuiltin("tuple") { args, _ ->
            if (args.isEmpty()) PyTuple(emptyList()) else PyTuple(runtime.toIterable(args[0]))
        })
        env.set("set", PyBuiltin("set") { args, _ ->
            val s = linkedSetOf<PyKey>()
            if (args.isNotEmpty()) runtime.toIterable(args[0]).forEach { s.add(PyKey(it)) }
            PySet(s)
        })
        env.set("dict", PyBuiltin("dict") { args, kwargs ->
            val d = linkedMapOf<PyKey, PyVal>()
            if (args.isNotEmpty()) {
                when (val a0 = args[0]) {
                    is PyDict -> d.putAll(a0.entries)
                    else -> runtime.toIterable(a0).forEach { pair ->
                        val items = runtime.toIterable(pair)
                        if (items.size != 2) throw PyRuntimeError("ValueError: dictionary update sequence element has length ${items.size}", "ValueError")
                        d[PyKey(items[0])] = items[1]
                    }
                }
            }
            kwargs.forEach { (k, v) -> d[PyKey(PyStr(k))] = v }
            PyDict(d)
        })
        env.set("chr", PyBuiltin("chr") { args, _ -> PyStr(pyNum(args[0]).toInt().toChar().toString()) })
        env.set("ord", PyBuiltin("ord") { args, _ ->
            val s = (args[0] as? PyStr)?.value ?: throw PyRuntimeError("TypeError: ord() expected string", "TypeError")
            if (s.length != 1) throw PyRuntimeError("TypeError: ord() expected a character", "TypeError")
            PyInt(s[0].code.toLong())
        })
        env.set("hex", PyBuiltin("hex") { args, _ -> PyStr("0x" + pyNum(args[0]).toLong().toString(16)) })
        env.set("bin", PyBuiltin("bin") { args, _ -> PyStr("0b" + pyNum(args[0]).toLong().toString(2)) })
        env.set("oct", PyBuiltin("oct") { args, _ -> PyStr("0o" + pyNum(args[0]).toLong().toString(8)) })
        env.set("repr", PyBuiltin("repr") { args, _ -> PyStr(pyRepr(args[0])) })
        env.set("format", PyBuiltin("format") { args, _ ->
            PyStr(formatPyValue(args[0], args.getOrNull(1)?.let { pyStr(it) } ?: ""))
        })
        env.set("type", PyBuiltin("type") { args, _ -> PyStr("<class '${args[0].typeName}'>") })
        env.set("isinstance", PyBuiltin("isinstance") { args, _ -> PyBool(checkIsInstance(args[0], args[1])) })
        env.set("hasattr", PyBuiltin("hasattr") { args, _ ->
            val attr = (args[1] as? PyStr)?.value ?: ""
            PyBool(runCatching { runtime.getAttr(args[0], attr) }.isSuccess)
        })
        env.set("getattr", PyBuiltin("getattr") { args, _ ->
            val attr = (args[1] as? PyStr)?.value ?: ""
            runCatching { runtime.getAttr(args[0], attr) }.getOrElse {
                args.getOrNull(2) ?: throw it
            }
        })
        env.set("setattr", PyBuiltin("setattr") { args, _ ->
            runtime.setAttr(args[0], (args[1] as PyStr).value, args[2])
            PyNone
        })
        env.set("callable", PyBuiltin("callable") { args, _ ->
            val v = args[0]
            PyBool(v is PyBuiltin || v is PyFunction || v is PyBoundMethod || v is PyClass)
        })
        env.set("dir", PyBuiltin("dir") { args, _ ->
            val names = when (val v = args.firstOrNull()) {
                is PyModule -> v.attrs.keys.toList()
                is PyInstance -> (v.attrs.keys + v.klass.attrs.keys).distinct()
                is PyClass -> v.attrs.keys.toList()
                is PyDict -> listOf("clear", "copy", "get", "items", "keys", "pop", "setdefault", "update", "values")
                is PyList -> listOf("append", "clear", "copy", "count", "extend", "index", "insert", "pop", "remove", "reverse", "sort")
                is PyStr -> listOf("capitalize", "count", "endswith", "find", "format", "isalpha", "isdigit", "join", "lower", "lstrip", "replace", "rstrip", "split", "splitlines", "startswith", "strip", "title", "upper")
                null -> env.vars.keys.toList()
                else -> emptyList()
            }
            PyList(names.sorted().map { PyStr(it) }.toMutableList())
        })
        env.set("open", PyBuiltin("open") { args, kwargs ->
            val path = pyStr(args[0])
            val mode = args.getOrNull(1)?.let { pyStr(it) } ?: kwargs["mode"]?.let { pyStr(it) } ?: "r"
            val file = resolveSandboxPath(path)
            if (mode.contains("r") && !mode.contains("+") && !file.exists()) {
                throw PyRuntimeError("FileNotFoundError: [Errno 2] No such file or directory: '$path'", "FileNotFoundError")
            }
            if (mode.contains("w")) {
                file.parentFile?.mkdirs()
                file.writeText("")
            }
            PyFileHandle(file, mode)
        })
        env.set("input", PyBuiltin("input") { args, _ ->
            args.firstOrNull()?.let { out.append(pyStr(it)) }
            throw PyRuntimeError("EOFError: EOF when reading a line (non-interactive sandbox)", "EOFError")
        })
        env.set("eval", PyBuiltin("eval") { args, _ ->
            val expr = PythonParser(PythonLexer(pyStr(args[0])).tokenize()).parseExpr()
            runtime.evalExpr(expr, env)
        })
        env.set("exec", PyBuiltin("exec") { args, _ ->
            val stmts = PythonParser(PythonLexer(pyStr(args[0])).tokenize()).parseModule()
            runtime.execBlock(stmts, env)
            PyNone
        })
        env.set("id", PyBuiltin("id") { args, _ -> PyInt(System.identityHashCode(args[0]).toLong()) })
        env.set("iter", PyBuiltin("iter") { args, _ ->
            val v = args[0]
            if (v is PyIterator) v else PyIterator(runtime.toIterable(v))
        })
        env.set("next", PyBuiltin("next") { args, _ ->
            val it = args[0] as? PyIterator
                ?: throw PyRuntimeError("TypeError: '${args[0].typeName}' object is not an iterator", "TypeError")
            it.nextOrNull()
                ?: if (args.size >= 2) args[1] else throw PyRuntimeError("StopIteration", "StopIteration")
        })
    }

    private fun minOrMax(args: List<PyVal>, kwargs: Map<String, PyVal>, isMax: Boolean): PyVal {
        val items = if (args.size == 1) runtime.toIterable(args[0]) else args
        if (items.isEmpty()) throw PyRuntimeError("ValueError: arg is an empty sequence", "ValueError")
        val keyFn = kwargs["key"]
        var best = items[0]
        var bestKey = if (keyFn != null && keyFn !is PyNone) runtime.callValue(keyFn, listOf(best), emptyMap()) else best
        for (i in 1 until items.size) {
            val cand = items[i]
            val candKey = if (keyFn != null && keyFn !is PyNone) runtime.callValue(keyFn, listOf(cand), emptyMap()) else cand
            val cmp = pyCompare(candKey, bestKey)
            if ((isMax && cmp > 0) || (!isMax && cmp < 0)) {
                best = cand; bestKey = candKey
            }
        }
        return best
    }

    private fun checkIsInstance(obj: PyVal, target: PyVal): Boolean {
        if (target is PyTuple) return target.items.any { checkIsInstance(obj, it) }
        if (target is PyClass && obj is PyInstance) {
            var cur: PyClass? = obj.klass
            val stack = ArrayDeque<PyClass>()
            if (cur != null) stack.add(cur)
            while (stack.isNotEmpty()) {
                val c = stack.removeFirst()
                if (c === target) return true
                stack.addAll(c.bases)
            }
            return false
        }
        val expectedName = (target as? PyClass)?.name ?: return false
        return obj.typeName == expectedName
    }

    fun resolveSandboxPath(raw: String): File {
        val trimmed = raw.trim()
        val canonRoot = sandboxRoot.canonicalFile
        val canonWork = workingDir.canonicalFile
        val tmpRoot = File(canonRoot, ".tmp")
        val isAlreadyInsideRoot = trimmed == canonRoot.path || trimmed.startsWith("${canonRoot.path}${File.separator}")
        val isTmpVirtual = !isAlreadyInsideRoot && (trimmed == "/tmp" || trimmed.startsWith("/tmp/"))
        val target = when {
            isTmpVirtual -> {
                val rel = trimmed.removePrefix("/tmp").removePrefix("/")
                if (rel.isEmpty()) tmpRoot else File(tmpRoot, rel)
            }
            trimmed == "~" -> canonRoot
            trimmed.startsWith("~/") -> File(canonRoot, trimmed.removePrefix("~/"))
            trimmed.startsWith("/") -> File(trimmed)
            else -> File(canonWork, trimmed)
        }
        val canonTarget = target.canonicalFile
        val allowedRoot = if (isTmpVirtual) tmpRoot.canonicalFile else canonRoot
        val allowedPath = allowedRoot.path
        if (canonTarget.path != allowedPath && !canonTarget.path.startsWith("$allowedPath${File.separator}")) {
            throw PyRuntimeError("PermissionError: path escapes sandbox directory: $raw", "OSError")
        }
        return canonTarget
    }

    fun loadModule(name: String): PyModule {
        modules[name]?.let { return it }
        val built = buildStdlibModule(name)
        if (built != null) {
            built.attrs.putIfAbsent("__name__", PyStr(name))
            modules[name] = built
            return built
        }
        // Try local .py module or pip site-packages .py module
        val relPath = name.replace('.', '/')
        val candidates = listOf(
            File(workingDir, "$relPath.py"),
            File(workingDir, "$relPath/__init__.py"),
            File(sitePackagesDir, "$relPath.py"),
            File(sitePackagesDir, "$relPath/__init__.py"),
        )
        val found = candidates.firstOrNull { it.exists() && it.isFile }
            ?: throw PyRuntimeError("ModuleNotFoundError: No module named '$name'", "ModuleNotFoundError")

        val mod = PyModule(name)
        modules[name] = mod
        val modEnv = PyEnv()
        installBuiltins(modEnv)
        modEnv.set("__name__", PyStr(name))
        modEnv.set("__file__", PyStr(found.absolutePath))
        val stmts = PythonParser(PythonLexer(found.readText()).tokenize()).parseModule()
        runtime.execBlock(stmts, modEnv)
        mod.attrs.putAll(modEnv.vars)
        return mod
    }

    private fun buildStdlibModule(name: String): PyModule? = when (name) {
        "math" -> PyModule("math").apply {
            attrs["pi"] = PyFloat(PI); attrs["e"] = PyFloat(E); attrs["tau"] = PyFloat(2 * PI)
            attrs["inf"] = PyFloat(Double.POSITIVE_INFINITY); attrs["nan"] = PyFloat(Double.NaN)
            attrs["sqrt"] = PyBuiltin("sqrt") { a, _ -> PyFloat(sqrt(pyNum(a[0]).toDouble())) }
            attrs["sin"] = PyBuiltin("sin") { a, _ -> PyFloat(sin(pyNum(a[0]).toDouble())) }
            attrs["cos"] = PyBuiltin("cos") { a, _ -> PyFloat(cos(pyNum(a[0]).toDouble())) }
            attrs["tan"] = PyBuiltin("tan") { a, _ -> PyFloat(tan(pyNum(a[0]).toDouble())) }
            attrs["asin"] = PyBuiltin("asin") { a, _ -> PyFloat(asin(pyNum(a[0]).toDouble())) }
            attrs["acos"] = PyBuiltin("acos") { a, _ -> PyFloat(acos(pyNum(a[0]).toDouble())) }
            attrs["atan"] = PyBuiltin("atan") { a, _ -> PyFloat(atan(pyNum(a[0]).toDouble())) }
            attrs["atan2"] = PyBuiltin("atan2") { a, _ -> PyFloat(atan2(pyNum(a[0]).toDouble(), pyNum(a[1]).toDouble())) }
            attrs["exp"] = PyBuiltin("exp") { a, _ -> PyFloat(exp(pyNum(a[0]).toDouble())) }
            attrs["log"] = PyBuiltin("log") { a, _ ->
                val x = pyNum(a[0]).toDouble()
                if (a.size > 1) PyFloat(ln(x) / ln(pyNum(a[1]).toDouble())) else PyFloat(ln(x))
            }
            attrs["log10"] = PyBuiltin("log10") { a, _ -> PyFloat(log10(pyNum(a[0]).toDouble())) }
            attrs["log2"] = PyBuiltin("log2") { a, _ -> PyFloat(log2(pyNum(a[0]).toDouble())) }
            attrs["ceil"] = PyBuiltin("ceil") { a, _ -> PyInt(ceil(pyNum(a[0]).toDouble()).toLong()) }
            attrs["floor"] = PyBuiltin("floor") { a, _ -> PyInt(floor(pyNum(a[0]).toDouble()).toLong()) }
            attrs["fabs"] = PyBuiltin("fabs") { a, _ -> PyFloat(abs(pyNum(a[0]).toDouble())) }
            attrs["pow"] = PyBuiltin("pow") { a, _ -> PyFloat(pyNum(a[0]).toDouble().pow(pyNum(a[1]).toDouble())) }
            attrs["factorial"] = PyBuiltin("factorial") { a, _ ->
                val n = pyNum(a[0]).toLong().coerceIn(0, 20)
                var r = 1L; for (i in 2..n) r *= i; PyInt(r)
            }
            attrs["gcd"] = PyBuiltin("gcd") { a, _ -> PyInt(gcd(abs(pyNum(a[0]).toLong()), abs(pyNum(a[1]).toLong()))) }
            attrs["radians"] = PyBuiltin("radians") { a, _ -> PyFloat(Math.toRadians(pyNum(a[0]).toDouble())) }
            attrs["degrees"] = PyBuiltin("degrees") { a, _ -> PyFloat(Math.toDegrees(pyNum(a[0]).toDouble())) }
        }
        "json" -> PyModule("json").apply {
            attrs["dumps"] = PyBuiltin("dumps") { a, kw ->
                val indent = kw["indent"]?.takeIf { it !is PyNone }?.let { pyNum(it).toInt() }
                PyStr(toJsonString(a[0], indent))
            }
            attrs["loads"] = PyBuiltin("loads") { a, _ -> fromJsonString(pyStr(a[0])) }
            attrs["dump"] = PyBuiltin("dump") { a, kw ->
                val indent = kw["indent"]?.takeIf { it !is PyNone }?.let { pyNum(it).toInt() }
                (a[1] as PyFileHandle).write(toJsonString(a[0], indent))
                PyNone
            }
            attrs["load"] = PyBuiltin("load") { a, _ -> fromJsonString((a[0] as PyFileHandle).readAll()) }
        }
        "sys" -> PyModule("sys").apply {
            attrs["version"] = PyStr("3.11.9 (OpenCode Android Sandbox)")
            attrs["platform"] = PyStr("linux-android")
            attrs["argv"] = PyList(argv.map { PyStr(it) }.toMutableList())
            attrs["path"] = PyList(mutableListOf(PyStr(workingDir.absolutePath), PyStr(sitePackagesDir.absolutePath)))
            attrs["exit"] = PyBuiltin("exit") { a, _ ->
                val code = a.firstOrNull()?.let { pyNum(it).toInt() } ?: 0
                throw PySystemExit(code)
            }
        }
        "os" -> PyModule("os").apply {
            attrs["getcwd"] = PyBuiltin("getcwd") { _, _ -> PyStr(workingDir.absolutePath) }
            attrs["listdir"] = PyBuiltin("listdir") { a, _ ->
                val dir = a.firstOrNull()?.let { resolveSandboxPath(pyStr(it)) } ?: workingDir
                PyList((dir.listFiles()?.map { PyStr(it.name) } ?: emptyList()).toMutableList())
            }
            attrs["makedirs"] = PyBuiltin("makedirs") { a, kw ->
                val dir = resolveSandboxPath(pyStr(a[0]))
                val existOk = kw["exist_ok"]?.let { pyBool(it) } ?: false
                if (dir.exists() && !existOk) {
                    throw PyRuntimeError("FileExistsError: [Errno 17] File exists: '${pyStr(a[0])}'", "OSError")
                }
                dir.mkdirs()
                PyNone
            }
            attrs["mkdir"] = PyBuiltin("mkdir") { a, _ -> resolveSandboxPath(pyStr(a[0])).mkdir(); PyNone }
            attrs["remove"] = PyBuiltin("remove") { a, _ -> resolveSandboxPath(pyStr(a[0])).delete(); PyNone }
            attrs["unlink"] = attrs["remove"]!!
            attrs["rename"] = PyBuiltin("rename") { a, _ ->
                val src = resolveSandboxPath(pyStr(a[0]))
                val dst = resolveSandboxPath(pyStr(a[1]))
                if (!src.exists()) throw PyRuntimeError("FileNotFoundError: '${pyStr(a[0])}'", "FileNotFoundError")
                dst.parentFile?.mkdirs()
                if (!src.renameTo(dst)) {
                    src.copyTo(dst, overwrite = true)
                    src.delete()
                }
                PyNone
            }
            attrs["replace"] = attrs["rename"]!!
            attrs["rmdir"] = PyBuiltin("rmdir") { a, _ ->
                val d = resolveSandboxPath(pyStr(a[0]))
                if (!d.isDirectory) throw PyRuntimeError("NotADirectoryError: '${pyStr(a[0])}'", "OSError")
                if (!d.delete()) throw PyRuntimeError("OSError: Directory not empty: '${pyStr(a[0])}'", "OSError")
                PyNone
            }
            attrs["walk"] = PyBuiltin("walk") { a, kw ->
                val top = resolveSandboxPath(pyStr(a.getOrNull(0) ?: PyStr(".")))
                val topdown = kw["topdown"]?.let { pyBool(it) } ?: true
                val rows = mutableListOf<PyVal>()
                fun visit(dir: File) {
                    if (!dir.isDirectory) return
                    val children = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
                    val dirNames = children.filter { it.isDirectory }.mapTo(mutableListOf<PyVal>()) { PyStr(it.name) }
                    val fileNames = children.filter { it.isFile }.mapTo(mutableListOf<PyVal>()) { PyStr(it.name) }
                    val relRoot = dir.canonicalFile.relativeToOrSelf(workingDir.canonicalFile).path.ifEmpty { "." }
                    val tuple = PyTuple(listOf(PyStr(relRoot), PyList(dirNames), PyList(fileNames)))
                    if (topdown) rows.add(tuple)
                    for (sub in children.filter { it.isDirectory }) visit(sub)
                    if (!topdown) rows.add(tuple)
                }
                visit(top)
                PyList(rows)
            }
            attrs["environ"] = PyDict(
                linkedMapOf(
                    PyKey(PyStr("HOME")) to PyStr(sandboxRoot.absolutePath),
                    PyKey(PyStr("TMPDIR")) to PyStr(File(sandboxRoot, ".tmp").apply { mkdirs() }.absolutePath),
                    PyKey(PyStr("TERM")) to PyStr("dumb"),
                )
            )
            attrs["sep"] = PyStr("/")
            attrs["path"] = loadModule("os.path")
        }
        "os.path" -> PyModule("os.path").apply {
            attrs["join"] = PyBuiltin("join") { a, _ ->
                var acc = ""
                for (arg in a) {
                    val part = pyStr(arg)
                    if (part.isEmpty()) continue
                    acc = when {
                        part.startsWith("/") -> part
                        acc.isEmpty() || acc.endsWith("/") -> acc + part
                        else -> "$acc/$part"
                    }
                }
                PyStr(acc)
            }
            attrs["exists"] = PyBuiltin("exists") { a, _ -> PyBool(runCatching { resolveSandboxPath(pyStr(a[0])).exists() }.getOrDefault(false)) }
            attrs["isfile"] = PyBuiltin("isfile") { a, _ -> PyBool(runCatching { resolveSandboxPath(pyStr(a[0])).isFile }.getOrDefault(false)) }
            attrs["isdir"] = PyBuiltin("isdir") { a, _ -> PyBool(runCatching { resolveSandboxPath(pyStr(a[0])).isDirectory }.getOrDefault(false)) }
            attrs["basename"] = PyBuiltin("basename") { a, _ -> PyStr(File(pyStr(a[0])).name) }
            attrs["dirname"] = PyBuiltin("dirname") { a, _ -> PyStr(File(pyStr(a[0])).parent ?: "") }
            attrs["normpath"] = PyBuiltin("normpath") { a, _ ->
                val raw = pyStr(a[0]).replace('\\', '/')
                if (raw.isEmpty()) return@PyBuiltin PyStr(".")
                val abs = raw.startsWith("/")
                val parts = mutableListOf<String>()
                for (seg in raw.split('/')) {
                    when {
                        seg.isEmpty() || seg == "." -> Unit
                        seg == ".." -> {
                            if (parts.isNotEmpty() && parts.last() != "..") parts.removeAt(parts.lastIndex)
                            else if (!abs) parts.add("..")
                        }
                        else -> parts.add(seg)
                    }
                }
                val joined = parts.joinToString("/")
                PyStr(if (abs) "/$joined" else joined.ifEmpty { "." })
            }
            attrs["splitext"] = PyBuiltin("splitext") { a, _ ->
                val p = pyStr(a[0])
                val slash = p.lastIndexOf('/')
                val dot = p.lastIndexOf('.')
                if (dot > slash + 1) PyTuple(listOf(PyStr(p.substring(0, dot)), PyStr(p.substring(dot))))
                else PyTuple(listOf(PyStr(p), PyStr("")))
            }
            attrs["abspath"] = PyBuiltin("abspath") { a, _ -> PyStr(resolveSandboxPath(pyStr(a[0])).absolutePath) }
            attrs["relpath"] = PyBuiltin("relpath") { a, kw ->
                val target = resolveSandboxPath(pyStr(a[0]))
                val startRaw = (a.getOrNull(1) ?: kw["start"])?.let { pyStr(it) } ?: "."
                val start = resolveSandboxPath(startRaw)
                val rel = target.canonicalFile.relativeToOrSelf(start.canonicalFile).path.replace('\\', '/')
                PyStr(rel.ifEmpty { "." })
            }
            attrs["getsize"] = PyBuiltin("getsize") { a, _ -> PyInt(resolveSandboxPath(pyStr(a[0])).length()) }
        }
        "shutil" -> PyModule("shutil").apply {
            attrs["SameFileError"] = exceptionClasses.getValue("OSError")
            attrs["Error"] = exceptionClasses.getValue("OSError")
            fun copyFileImpl(srcRaw: String, dstRaw: String): String {
                val src = resolveSandboxPath(srcRaw)
                if (!src.exists() || !src.isFile) {
                    throw PyRuntimeError("FileNotFoundError: [Errno 2] No such file or directory: '$srcRaw'", "FileNotFoundError")
                }
                val dstCand = resolveSandboxPath(dstRaw)
                val dst = if (dstCand.isDirectory) File(dstCand, src.name) else dstCand
                if (src.canonicalFile == dst.canonicalFile) {
                    throw PyRuntimeError("SameFileError: '$srcRaw' and '$dstRaw' are the same file", "OSError")
                }
                dst.parentFile?.mkdirs()
                src.copyTo(dst, overwrite = true)
                return dst.absolutePath
            }
            attrs["copyfile"] = PyBuiltin("copyfile") { a, _ -> PyStr(copyFileImpl(pyStr(a[0]), pyStr(a[1]))) }
            attrs["copy"] = PyBuiltin("copy") { a, _ -> PyStr(copyFileImpl(pyStr(a[0]), pyStr(a[1]))) }
            attrs["copy2"] = PyBuiltin("copy2") { a, _ -> PyStr(copyFileImpl(pyStr(a[0]), pyStr(a[1]))) }
            attrs["copytree"] = PyBuiltin("copytree") { a, kw ->
                val src = resolveSandboxPath(pyStr(a[0]))
                val dst = resolveSandboxPath(pyStr(a[1]))
                val dirsExistOk = kw["dirs_exist_ok"]?.let { pyBool(it) } ?: false
                if (!src.isDirectory) {
                    throw PyRuntimeError("FileNotFoundError: '${pyStr(a[0])}' is not a directory", "FileNotFoundError")
                }
                if (dst.exists() && !dirsExistOk) {
                    throw PyRuntimeError("FileExistsError: '${pyStr(a[1])}' already exists", "OSError")
                }
                src.copyRecursively(dst, overwrite = dirsExistOk)
                PyStr(dst.absolutePath)
            }
            attrs["move"] = PyBuiltin("move") { a, _ ->
                val src = resolveSandboxPath(pyStr(a[0]))
                val dstCand = resolveSandboxPath(pyStr(a[1]))
                if (!src.exists()) {
                    throw PyRuntimeError("FileNotFoundError: '${pyStr(a[0])}'", "FileNotFoundError")
                }
                val dst = if (dstCand.isDirectory) File(dstCand, src.name) else dstCand
                dst.parentFile?.mkdirs()
                if (!src.renameTo(dst)) {
                    src.copyRecursively(dst, overwrite = true)
                    src.deleteRecursively()
                }
                PyStr(dst.absolutePath)
            }
            attrs["rmtree"] = PyBuiltin("rmtree") { a, kw ->
                val target = resolveSandboxPath(pyStr(a[0]))
                val ignoreErrors = kw["ignore_errors"]?.let { pyBool(it) } ?: false
                if (!target.exists()) {
                    if (!ignoreErrors) {
                        throw PyRuntimeError("FileNotFoundError: '${pyStr(a[0])}'", "FileNotFoundError")
                    }
                } else {
                    target.deleteRecursively()
                }
                PyNone
            }
            attrs["which"] = PyBuiltin("which") { a, _ ->
                val name = pyStr(a[0])
                if (name in setOf("python", "python3", "pip", "zip", "unzip", "node", "curl", "sqlite3", "jq", "pkg")) {
                    PyStr("/sandbox/bin/$name")
                } else PyNone
            }
            attrs["disk_usage"] = PyBuiltin("disk_usage") { a, _ ->
                val target = resolveSandboxPath(a.firstOrNull()?.let { pyStr(it) } ?: ".")
                PyTuple(listOf(PyInt(target.totalSpace), PyInt(target.totalSpace - target.freeSpace), PyInt(target.usableSpace)))
            }
        }
        "platform" -> PyModule("platform").apply {
            val arch = System.getProperty("os.arch").orEmpty().ifEmpty { "aarch64" }
            val osVer = System.getProperty("os.version").orEmpty().ifEmpty { "android" }
            attrs["system"] = PyBuiltin("system") { _, _ -> PyStr("Linux") }
            attrs["release"] = PyBuiltin("release") { _, _ -> PyStr(osVer) }
            attrs["version"] = PyBuiltin("version") { _, _ -> PyStr("Android Sandbox") }
            attrs["machine"] = PyBuiltin("machine") { _, _ -> PyStr(arch) }
            attrs["processor"] = PyBuiltin("processor") { _, _ -> PyStr(arch) }
            attrs["node"] = PyBuiltin("node") { _, _ -> PyStr("opencode-android") }
            attrs["platform"] = PyBuiltin("platform") { _, _ -> PyStr("Linux-$osVer-$arch-android") }
            attrs["python_version"] = PyBuiltin("python_version") { _, _ -> PyStr("3.11.9") }
            attrs["python_version_tuple"] = PyBuiltin("python_version_tuple") { _, _ ->
                PyTuple(listOf(PyStr("3"), PyStr("11"), PyStr("9")))
            }
            attrs["python_implementation"] = PyBuiltin("python_implementation") { _, _ -> PyStr("CPython-compat") }
            attrs["architecture"] = PyBuiltin("architecture") { _, _ ->
                PyTuple(listOf(PyStr("64bit"), PyStr("ELF")))
            }
            attrs["uname"] = PyBuiltin("uname") { _, _ ->
                PyTuple(listOf(PyStr("Linux"), PyStr("opencode-android"), PyStr(osVer), PyStr("Android Sandbox"), PyStr(arch)))
            }
        }
        "re" -> buildReModule()
        "random" -> PyModule("random").apply {
            attrs["random"] = PyBuiltin("random") { _, _ -> PyFloat(Random.nextDouble()) }
            attrs["randint"] = PyBuiltin("randint") { a, _ -> PyInt(Random.nextLong(pyNum(a[0]).toLong(), pyNum(a[1]).toLong() + 1)) }
            attrs["uniform"] = PyBuiltin("uniform") { a, _ -> PyFloat(Random.nextDouble(pyNum(a[0]).toDouble(), pyNum(a[1]).toDouble())) }
            attrs["choice"] = PyBuiltin("choice") { a, _ ->
                val items = runtime.toIterable(a[0])
                items[Random.nextInt(items.size)]
            }
            attrs["shuffle"] = PyBuiltin("shuffle") { a, _ ->
                (a[0] as PyList).items.shuffle(); PyNone
            }
            attrs["sample"] = PyBuiltin("sample") { a, _ ->
                val items = runtime.toIterable(a[0]).shuffled().take(pyNum(a[1]).toInt())
                PyList(items.toMutableList())
            }
        }
        "time" -> PyModule("time").apply {
            attrs["time"] = PyBuiltin("time") { _, _ -> PyFloat(System.currentTimeMillis() / 1000.0) }
            attrs["sleep"] = PyBuiltin("sleep") { a, _ -> Thread.sleep((pyNum(a[0]).toDouble() * 1000).toLong().coerceIn(0, 5000)); PyNone }
        }
        "datetime" -> PyModule("datetime").apply {
            val dtClass = PyClass("datetime").apply {
                attrs["now"] = PyBuiltin("now") { _, _ -> PyStr(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())) }
                attrs["utcnow"] = PyBuiltin("utcnow") { _, _ -> PyStr(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())) }
            }
            attrs["datetime"] = dtClass
        }
        "hashlib" -> PyModule("hashlib").apply {
            fun hashMod(alg: String) = PyBuiltin(alg) { a, _ ->
                val digest = MessageDigest.getInstance(alg).digest(pyStr(a[0]).toByteArray())
                PyModule(alg).apply {
                    attrs["hexdigest"] = PyBuiltin("hexdigest") { _, _ -> PyStr(digest.joinToString("") { "%02x".format(it) }) }
                }
            }
            attrs["sha256"] = hashMod("SHA-256")
            attrs["md5"] = hashMod("MD5")
            attrs["sha1"] = hashMod("SHA-1")
        }
        "base64" -> PyModule("base64").apply {
            attrs["b64encode"] = PyBuiltin("b64encode") { a, _ ->
                PyStr(Base64.encodeToString(pyStr(a[0]).toByteArray(), Base64.NO_WRAP))
            }
            attrs["b64decode"] = PyBuiltin("b64decode") { a, _ ->
                PyStr(String(Base64.decode(pyStr(a[0]), Base64.DEFAULT)))
            }
        }
        "statistics" -> PyModule("statistics").apply {
            attrs["mean"] = PyBuiltin("mean") { a, _ ->
                val nums = runtime.toIterable(a[0]).map { pyNum(it).toDouble() }
                PyFloat(nums.average())
            }
            attrs["median"] = PyBuiltin("median") { a, _ ->
                val nums = runtime.toIterable(a[0]).map { pyNum(it).toDouble() }.sorted()
                val n = nums.size
                PyFloat(if (n % 2 == 1) nums[n / 2] else (nums[n / 2 - 1] + nums[n / 2]) / 2.0)
            }
        }
        "string" -> PyModule("string").apply {
            attrs["ascii_lowercase"] = PyStr("abcdefghijklmnopqrstuvwxyz")
            attrs["ascii_uppercase"] = PyStr("ABCDEFGHIJKLMNOPQRSTUVWXYZ")
            attrs["ascii_letters"] = PyStr("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ")
            attrs["digits"] = PyStr("0123456789")
            attrs["punctuation"] = PyStr("!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~")
        }
        "collections" -> PyModule("collections").apply {
            attrs["Counter"] = PyBuiltin("Counter") { a, _ ->
                val counts = linkedMapOf<PyKey, PyVal>()
                a.firstOrNull()?.let { arg ->
                    runtime.toIterable(arg).forEach { item ->
                        val k = PyKey(item)
                        val prev = (counts[k] as? PyInt)?.value ?: 0L
                        counts[k] = PyInt(prev + 1L)
                    }
                }
                PyDict(counts).apply { }
            }
        }
        "urllib" -> PyModule("urllib").apply { attrs["request"] = loadModule("urllib.request") }
        "urllib.request" -> PyModule("urllib.request").apply {
            attrs["urlopen"] = PyBuiltin("urlopen") { a, _ ->
                val url = pyStr(a[0])
                val req = Request.Builder().url(url).get().build()
                val resp = http.newCall(req).execute()
                val body = resp.body?.string().orEmpty()
                val status = resp.code
                resp.close()
                PyModule("http_response").apply {
                    attrs["status"] = PyInt(status.toLong())
                    attrs["read"] = PyBuiltin("read") { _, _ -> PyStr(body) }
                    attrs["__enter__"] = PyBuiltin("__enter__") { _, _ -> this }
                    attrs["__exit__"] = PyBuiltin("__exit__") { _, _ -> PyBool(false) }
                }
            }
        }
        "sqlite3" -> PyModule("sqlite3").apply {
            attrs["connect"] = PyBuiltin("connect") { a, _ ->
                val path = pyStr(a[0])
                val db = if (path == ":memory:") SQLiteDatabase.create(null)
                else SQLiteDatabase.openOrCreateDatabase(resolveSandboxPath(path), null)
                PyModule("sqlite_conn").apply {
                    attrs["execute"] = PyBuiltin("execute") { qa, _ ->
                        val sql = pyStr(qa[0]).trim()
                        val bind = (qa.getOrNull(1)?.let { runtime.toIterable(it).map { v -> pyStr(v) }.toTypedArray() }) ?: emptyArray()
                        val rows = mutableListOf<PyVal>()
                        val upper = sql.uppercase(Locale.US)
                        if (upper.startsWith("SELECT") || upper.startsWith("PRAGMA") || upper.startsWith("WITH")) {
                            db.rawQuery(sql, bind).use { c ->
                                while (c.moveToNext()) {
                                    val tuple = (0 until c.columnCount).map { idx ->
                                        when (c.getType(idx)) {
                                            android.database.Cursor.FIELD_TYPE_NULL -> PyNone
                                            android.database.Cursor.FIELD_TYPE_INTEGER -> PyInt(c.getLong(idx))
                                            android.database.Cursor.FIELD_TYPE_FLOAT -> PyFloat(c.getDouble(idx))
                                            else -> PyStr(c.getString(idx) ?: "")
                                        }
                                    }
                                    rows.add(PyTuple(tuple))
                                }
                            }
                        } else {
                            if (bind.isEmpty()) db.execSQL(sql) else db.execSQL(sql, bind)
                        }
                        PyModule("cursor").apply {
                            attrs["fetchall"] = PyBuiltin("fetchall") { _, _ -> PyList(rows.toMutableList()) }
                            attrs["fetchone"] = PyBuiltin("fetchone") { _, _ -> rows.firstOrNull() ?: PyNone }
                        }
                    }
                    attrs["commit"] = PyBuiltin("commit") { _, _ -> PyNone }
                    attrs["close"] = PyBuiltin("close") { _, _ -> db.close(); PyNone }
                }
            }
        }
        "zipfile" -> PythonZipModule.buildModule(
            workingDir = workingDir,
            out = out,
            badZipFileClass = exceptionClasses.getValue("zipfile.BadZipFile"),
            largeZipFileClass = exceptionClasses.getValue("zipfile.LargeZipFile"),
            resolveSandboxPath = ::resolveSandboxPath,
            toIterable = runtime::toIterable,
        )
        else -> null
    }

    private val rePatternClass = PyClass("Pattern")
    private val reMatchClass = PyClass("Match")

    private data class CompiledRePattern(
        val rawPattern: String,
        val flags: Int,
        val pattern: Pattern,
        val namedGroups: LinkedHashMap<String, Int>,
        val groupCount: Int,
        val pyObject: PyInstance,
    )

    private fun buildReModule(): PyModule = PyModule("re").apply {
        attrs["error"] = exceptionClasses.getValue("re.error")
        attrs["Pattern"] = rePatternClass
        attrs["Match"] = reMatchClass

        attrs["NOFLAG"] = PyInt(0L)
        attrs["I"] = PyInt(2L); attrs["IGNORECASE"] = PyInt(2L)
        attrs["L"] = PyInt(4L); attrs["LOCALE"] = PyInt(4L)
        attrs["M"] = PyInt(8L); attrs["MULTILINE"] = PyInt(8L)
        attrs["S"] = PyInt(16L); attrs["DOTALL"] = PyInt(16L)
        attrs["U"] = PyInt(32L); attrs["UNICODE"] = PyInt(32L)
        attrs["X"] = PyInt(64L); attrs["VERBOSE"] = PyInt(64L)
        attrs["A"] = PyInt(256L); attrs["ASCII"] = PyInt(256L)

        fun resolvePatternArg(patVal: PyVal, flagsVal: PyVal?): CompiledRePattern {
            if (patVal is PyInstance && patVal.klass === rePatternClass) {
                val extraFlags = flagsVal?.let { pyNum(it).toInt() } ?: 0
                val raw = pyStr(patVal.attrs["pattern"] ?: PyStr(""))
                val baseFlags = (patVal.attrs["flags"] as? PyInt)?.value?.toInt() ?: 0
                if (extraFlags != 0) {
                    throw PyRuntimeError("ValueError: cannot process flags argument with a compiled pattern", "ValueError")
                }
                return compileRePattern(raw, baseFlags)
            }
            val flags = flagsVal?.let { pyNum(it).toInt() } ?: 0
            return compileRePattern(pyStr(patVal), flags)
        }

        attrs["compile"] = PyBuiltin("compile") { a, kw ->
            val pat = a.getOrNull(0) ?: kw["pattern"]
                ?: throw PyRuntimeError("TypeError: compile() missing 1 required positional argument: 'pattern'", "TypeError")
            val flags = a.getOrNull(1) ?: kw["flags"]
            resolvePatternArg(pat, flags).pyObject
        }

        attrs["search"] = PyBuiltin("search") { a, kw ->
            val pat = a.getOrNull(0) ?: kw["pattern"]
                ?: throw PyRuntimeError("TypeError: search() missing required argument: 'pattern'", "TypeError")
            val str = a.getOrNull(1) ?: kw["string"]
                ?: throw PyRuntimeError("TypeError: search() missing required argument: 'string'", "TypeError")
            val flags = a.getOrNull(2) ?: kw["flags"]
            reSearchImpl(resolvePatternArg(pat, flags), pyStr(str), 0, null)
        }

        attrs["match"] = PyBuiltin("match") { a, kw ->
            val pat = a.getOrNull(0) ?: kw["pattern"]
                ?: throw PyRuntimeError("TypeError: match() missing required argument: 'pattern'", "TypeError")
            val str = a.getOrNull(1) ?: kw["string"]
                ?: throw PyRuntimeError("TypeError: match() missing required argument: 'string'", "TypeError")
            val flags = a.getOrNull(2) ?: kw["flags"]
            reMatchImpl(resolvePatternArg(pat, flags), pyStr(str), 0, null)
        }

        attrs["fullmatch"] = PyBuiltin("fullmatch") { a, kw ->
            val pat = a.getOrNull(0) ?: kw["pattern"]
                ?: throw PyRuntimeError("TypeError: fullmatch() missing required argument: 'pattern'", "TypeError")
            val str = a.getOrNull(1) ?: kw["string"]
                ?: throw PyRuntimeError("TypeError: fullmatch() missing required argument: 'string'", "TypeError")
            val flags = a.getOrNull(2) ?: kw["flags"]
            reFullMatchImpl(resolvePatternArg(pat, flags), pyStr(str), 0, null)
        }

        attrs["findall"] = PyBuiltin("findall") { a, kw ->
            val pat = a.getOrNull(0) ?: kw["pattern"]
                ?: throw PyRuntimeError("TypeError: findall() missing required argument: 'pattern'", "TypeError")
            val str = a.getOrNull(1) ?: kw["string"]
                ?: throw PyRuntimeError("TypeError: findall() missing required argument: 'string'", "TypeError")
            val flags = a.getOrNull(2) ?: kw["flags"]
            reFindAllImpl(resolvePatternArg(pat, flags), pyStr(str), 0, null)
        }

        attrs["finditer"] = PyBuiltin("finditer") { a, kw ->
            val pat = a.getOrNull(0) ?: kw["pattern"]
                ?: throw PyRuntimeError("TypeError: finditer() missing required argument: 'pattern'", "TypeError")
            val str = a.getOrNull(1) ?: kw["string"]
                ?: throw PyRuntimeError("TypeError: finditer() missing required argument: 'string'", "TypeError")
            val flags = a.getOrNull(2) ?: kw["flags"]
            reFindIterImpl(resolvePatternArg(pat, flags), pyStr(str), 0, null)
        }

        attrs["sub"] = PyBuiltin("sub") { a, kw ->
            val pat = a.getOrNull(0) ?: kw["pattern"]
                ?: throw PyRuntimeError("TypeError: sub() missing required argument: 'pattern'", "TypeError")
            val repl = a.getOrNull(1) ?: kw["repl"]
                ?: throw PyRuntimeError("TypeError: sub() missing required argument: 'repl'", "TypeError")
            val str = a.getOrNull(2) ?: kw["string"]
                ?: throw PyRuntimeError("TypeError: sub() missing required argument: 'string'", "TypeError")
            val count = (a.getOrNull(3) ?: kw["count"])?.let { pyNum(it).toInt() } ?: 0
            val flags = a.getOrNull(4) ?: kw["flags"]
            reSubImpl(resolvePatternArg(pat, flags), repl, pyStr(str), count).first
        }

        attrs["subn"] = PyBuiltin("subn") { a, kw ->
            val pat = a.getOrNull(0) ?: kw["pattern"]
                ?: throw PyRuntimeError("TypeError: subn() missing required argument: 'pattern'", "TypeError")
            val repl = a.getOrNull(1) ?: kw["repl"]
                ?: throw PyRuntimeError("TypeError: subn() missing required argument: 'repl'", "TypeError")
            val str = a.getOrNull(2) ?: kw["string"]
                ?: throw PyRuntimeError("TypeError: subn() missing required argument: 'string'", "TypeError")
            val count = (a.getOrNull(3) ?: kw["count"])?.let { pyNum(it).toInt() } ?: 0
            val flags = a.getOrNull(4) ?: kw["flags"]
            val (res, n) = reSubImpl(resolvePatternArg(pat, flags), repl, pyStr(str), count)
            PyTuple(listOf(res, PyInt(n.toLong())))
        }

        attrs["split"] = PyBuiltin("split") { a, kw ->
            val pat = a.getOrNull(0) ?: kw["pattern"]
                ?: throw PyRuntimeError("TypeError: split() missing required argument: 'pattern'", "TypeError")
            val str = a.getOrNull(1) ?: kw["string"]
                ?: throw PyRuntimeError("TypeError: split() missing required argument: 'string'", "TypeError")
            val maxsplit = (a.getOrNull(2) ?: kw["maxsplit"])?.let { pyNum(it).toInt() } ?: 0
            val flags = a.getOrNull(3) ?: kw["flags"]
            reSplitImpl(resolvePatternArg(pat, flags), pyStr(str), maxsplit)
        }

        attrs["escape"] = PyBuiltin("escape") { a, kw ->
            val raw = pyStr(a.getOrNull(0) ?: kw["pattern"] ?: PyStr(""))
            val special = setOf('(', ')', '[', ']', '{', '}', '?', '*', '+', '-', '=', '|', '^', '$', '\\', '.', '#', '&', '~', ' ', '\t', '\n', '\r')
            val sb = StringBuilder(raw.length * 2)
            for (ch in raw) {
                when (ch) {
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    in special -> sb.append('\\').append(ch)
                    else -> sb.append(ch)
                }
            }
            PyStr(sb.toString())
        }

        attrs["purge"] = PyBuiltin("purge") { _, _ -> PyNone }
    }

    private fun compileRePattern(rawPattern: String, pyFlags: Int): CompiledRePattern {
        val (translated, namedGroups, groupCount) = translatePythonRegex(rawPattern)
        var jFlags = 0
        if ((pyFlags and 2) != 0) jFlags = jFlags or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
        if ((pyFlags and 8) != 0) jFlags = jFlags or Pattern.MULTILINE
        if ((pyFlags and 16) != 0) jFlags = jFlags or Pattern.DOTALL
        if ((pyFlags and 64) != 0) jFlags = jFlags or Pattern.COMMENTS

        val compiledPattern = try {
            Pattern.compile(translated, jFlags)
        } catch (e: PatternSyntaxException) {
            throw PyRuntimeError("re.error: ${e.description ?: e.message ?: "invalid pattern"}", "re.error")
        }

        lateinit var compiledHolder: CompiledRePattern
        val patObj = PyInstance(rePatternClass).apply {
            attrs["pattern"] = PyStr(rawPattern)
            attrs["flags"] = PyInt(pyFlags.toLong())
            attrs["groups"] = PyInt(groupCount.toLong())
            attrs["groupindex"] = PyDict(LinkedHashMap<PyKey, PyVal>().apply {
                namedGroups.forEach { (k, v) -> put(PyKey(PyStr(k)), PyInt(v.toLong())) }
            })
            attrs["search"] = PyBuiltin("search") { a, kw ->
                val str = pyStr(a.getOrNull(0) ?: kw["string"] ?: PyStr(""))
                val pos = (a.getOrNull(1) ?: kw["pos"])?.let { pyNum(it).toInt() } ?: 0
                val endpos = (a.getOrNull(2) ?: kw["endpos"])?.takeIf { it !is PyNone }?.let { pyNum(it).toInt() }
                reSearchImpl(compiledHolder, str, pos, endpos)
            }
            attrs["match"] = PyBuiltin("match") { a, kw ->
                val str = pyStr(a.getOrNull(0) ?: kw["string"] ?: PyStr(""))
                val pos = (a.getOrNull(1) ?: kw["pos"])?.let { pyNum(it).toInt() } ?: 0
                val endpos = (a.getOrNull(2) ?: kw["endpos"])?.takeIf { it !is PyNone }?.let { pyNum(it).toInt() }
                reMatchImpl(compiledHolder, str, pos, endpos)
            }
            attrs["fullmatch"] = PyBuiltin("fullmatch") { a, kw ->
                val str = pyStr(a.getOrNull(0) ?: kw["string"] ?: PyStr(""))
                val pos = (a.getOrNull(1) ?: kw["pos"])?.let { pyNum(it).toInt() } ?: 0
                val endpos = (a.getOrNull(2) ?: kw["endpos"])?.takeIf { it !is PyNone }?.let { pyNum(it).toInt() }
                reFullMatchImpl(compiledHolder, str, pos, endpos)
            }
            attrs["findall"] = PyBuiltin("findall") { a, kw ->
                val str = pyStr(a.getOrNull(0) ?: kw["string"] ?: PyStr(""))
                val pos = (a.getOrNull(1) ?: kw["pos"])?.let { pyNum(it).toInt() } ?: 0
                val endpos = (a.getOrNull(2) ?: kw["endpos"])?.takeIf { it !is PyNone }?.let { pyNum(it).toInt() }
                reFindAllImpl(compiledHolder, str, pos, endpos)
            }
            attrs["finditer"] = PyBuiltin("finditer") { a, kw ->
                val str = pyStr(a.getOrNull(0) ?: kw["string"] ?: PyStr(""))
                val pos = (a.getOrNull(1) ?: kw["pos"])?.let { pyNum(it).toInt() } ?: 0
                val endpos = (a.getOrNull(2) ?: kw["endpos"])?.takeIf { it !is PyNone }?.let { pyNum(it).toInt() }
                reFindIterImpl(compiledHolder, str, pos, endpos)
            }
            attrs["sub"] = PyBuiltin("sub") { a, kw ->
                val repl = a.getOrNull(0) ?: kw["repl"]
                    ?: throw PyRuntimeError("TypeError: sub() missing required argument: 'repl'", "TypeError")
                val str = pyStr(a.getOrNull(1) ?: kw["string"]
                    ?: throw PyRuntimeError("TypeError: sub() missing required argument: 'string'", "TypeError"))
                val count = (a.getOrNull(2) ?: kw["count"])?.let { pyNum(it).toInt() } ?: 0
                reSubImpl(compiledHolder, repl, str, count).first
            }
            attrs["subn"] = PyBuiltin("subn") { a, kw ->
                val repl = a.getOrNull(0) ?: kw["repl"]
                    ?: throw PyRuntimeError("TypeError: subn() missing required argument: 'repl'", "TypeError")
                val str = pyStr(a.getOrNull(1) ?: kw["string"]
                    ?: throw PyRuntimeError("TypeError: subn() missing required argument: 'string'", "TypeError"))
                val count = (a.getOrNull(2) ?: kw["count"])?.let { pyNum(it).toInt() } ?: 0
                val (res, n) = reSubImpl(compiledHolder, repl, str, count)
                PyTuple(listOf(res, PyInt(n.toLong())))
            }
            attrs["split"] = PyBuiltin("split") { a, kw ->
                val str = pyStr(a.getOrNull(0) ?: kw["string"]
                    ?: throw PyRuntimeError("TypeError: split() missing required argument: 'string'", "TypeError"))
                val maxsplit = (a.getOrNull(1) ?: kw["maxsplit"])?.let { pyNum(it).toInt() } ?: 0
                reSplitImpl(compiledHolder, str, maxsplit)
            }
        }
        compiledHolder = CompiledRePattern(
            rawPattern = rawPattern,
            flags = pyFlags,
            pattern = compiledPattern,
            namedGroups = namedGroups,
            groupCount = compiledPattern.matcher("").groupCount().coerceAtLeast(groupCount),
            pyObject = patObj,
        )
        return compiledHolder
    }

    private fun translatePythonRegex(raw: String): Triple<String, LinkedHashMap<String, Int>, Int> {
        val sb = StringBuilder(raw.length)
        val namedGroups = linkedMapOf<String, Int>()
        var groupIndex = 0
        var inCharClass = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                sb.append(c).append(raw[i + 1])
                i += 2
                continue
            }
            if (inCharClass) {
                sb.append(c)
                if (c == ']') inCharClass = false
                i++
                continue
            }
            if (c == '[') {
                inCharClass = true
                sb.append(c)
                if (i + 1 < raw.length && raw[i + 1] == '^') {
                    sb.append('^')
                    i += 2
                    if (i < raw.length && raw[i] == ']') { sb.append(']'); i++ }
                } else {
                    i++
                    if (i < raw.length && raw[i] == ']') { sb.append(']'); i++ }
                }
                continue
            }
            if (c == '(') {
                if (raw.startsWith("(?#", i)) {
                    val close = raw.indexOf(')', i + 3)
                    if (close >= 0) {
                        i = close + 1
                        continue
                    }
                }
                if (raw.startsWith("(?P<", i)) {
                    val close = raw.indexOf('>', i + 4)
                    if (close > i + 4) {
                        val name = raw.substring(i + 4, close)
                        groupIndex++
                        namedGroups[name] = groupIndex
                        sb.append("(?<").append(name).append('>')
                        i = close + 1
                        continue
                    }
                }
                if (raw.startsWith("(?P=", i)) {
                    val close = raw.indexOf(')', i + 4)
                    if (close > i + 4) {
                        val name = raw.substring(i + 4, close)
                        sb.append("\\k<").append(name).append('>')
                        i = close + 1
                        continue
                    }
                }
                if (raw.startsWith("(?<", i) &&
                    !raw.startsWith("(?<=", i) &&
                    !raw.startsWith("(?<!", i)
                ) {
                    val close = raw.indexOf('>', i + 3)
                    if (close > i + 3) {
                        val name = raw.substring(i + 3, close)
                        groupIndex++
                        namedGroups[name] = groupIndex
                        sb.append("(?<").append(name).append('>')
                        i = close + 1
                        continue
                    }
                }
                val isNonCapturing = i + 1 < raw.length && raw[i + 1] == '?'
                if (!isNonCapturing) {
                    groupIndex++
                }
                sb.append(c)
                i++
                continue
            }
            sb.append(c)
            i++
        }
        return Triple(sb.toString(), namedGroups, groupIndex)
    }

    private fun boundedRegion(input: String, pos: Int, endpos: Int?): Pair<Int, Int> {
        val len = input.length
        val start = pos.coerceIn(0, len)
        val end = (endpos ?: len).coerceIn(start, len)
        return start to end
    }

    private fun reSearchImpl(compiled: CompiledRePattern, input: String, pos: Int, endpos: Int?): PyVal {
        val (s, e) = boundedRegion(input, pos, endpos)
        val matcher = compiled.pattern.matcher(input).region(s, e)
        return if (matcher.find()) buildMatchObject(compiled, input, matcher, s, e) else PyNone
    }

    private fun reMatchImpl(compiled: CompiledRePattern, input: String, pos: Int, endpos: Int?): PyVal {
        val (s, e) = boundedRegion(input, pos, endpos)
        val matcher = compiled.pattern.matcher(input).region(s, e)
        return if (matcher.lookingAt()) buildMatchObject(compiled, input, matcher, s, e) else PyNone
    }

    private fun reFullMatchImpl(compiled: CompiledRePattern, input: String, pos: Int, endpos: Int?): PyVal {
        val (s, e) = boundedRegion(input, pos, endpos)
        val matcher = compiled.pattern.matcher(input).region(s, e)
        return if (matcher.matches()) buildMatchObject(compiled, input, matcher, s, e) else PyNone
    }

    private fun reFindAllImpl(compiled: CompiledRePattern, input: String, pos: Int, endpos: Int?): PyList {
        val (s, e) = boundedRegion(input, pos, endpos)
        val matcher = compiled.pattern.matcher(input).region(s, e)
        val gc = matcher.groupCount()
        val out = mutableListOf<PyVal>()
        while (matcher.find()) {
            when {
                gc == 0 -> out.add(PyStr(matcher.group(0) ?: ""))
                gc == 1 -> out.add(PyStr(matcher.group(1) ?: ""))
                else -> out.add(PyTuple((1..gc).map { idx -> PyStr(matcher.group(idx) ?: "") }))
            }
        }
        return PyList(out)
    }

    private fun reFindIterImpl(compiled: CompiledRePattern, input: String, pos: Int, endpos: Int?): PyIterator {
        val (s, e) = boundedRegion(input, pos, endpos)
        val matcher = compiled.pattern.matcher(input).region(s, e)
        val matches = mutableListOf<PyVal>()
        while (matcher.find()) {
            matches.add(buildMatchObject(compiled, input, matcher, s, e))
        }
        return PyIterator(matches)
    }

    private fun reSubImpl(compiled: CompiledRePattern, repl: PyVal, input: String, count: Int): Pair<PyStr, Int> {
        val matcher = compiled.pattern.matcher(input)
        val isCallable = repl is PyBuiltin || repl is PyFunction || repl is PyBoundMethod || repl is PyClass
        val replTemplate = if (!isCallable) pyStr(repl) else ""
        val sb = StringBuilder(input.length)
        var lastEnd = 0
        var numSubs = 0
        while (matcher.find()) {
            if (count > 0 && numSubs >= count) break
            sb.append(input, lastEnd, matcher.start())
            val replacement = if (isCallable) {
                val matchObj = buildMatchObject(compiled, input, matcher, 0, input.length)
                pyStr(runtime.callValue(repl, listOf(matchObj), emptyMap()))
            } else {
                expandRegexReplacement(replTemplate, compiled, matcher)
            }
            sb.append(replacement)
            lastEnd = matcher.end()
            numSubs++
        }
        sb.append(input, lastEnd, input.length)
        return PyStr(sb.toString()) to numSubs
    }

    private fun reSplitImpl(compiled: CompiledRePattern, input: String, maxsplit: Int): PyList {
        val matcher = compiled.pattern.matcher(input)
        val out = mutableListOf<PyVal>()
        val gc = matcher.groupCount()
        var lastEnd = 0
        var splits = 0
        while (matcher.find()) {
            if (maxsplit > 0 && splits >= maxsplit) break
            out.add(PyStr(input.substring(lastEnd, matcher.start())))
            for (g in 1..gc) {
                val gv = matcher.group(g)
                out.add(if (gv != null) PyStr(gv) else PyNone)
            }
            lastEnd = matcher.end()
            splits++
        }
        out.add(PyStr(input.substring(lastEnd)))
        return PyList(out)
    }

    private fun expandRegexReplacement(template: String, compiled: CompiledRePattern, matcher: Matcher): String {
        val gc = matcher.groupCount()
        val sb = StringBuilder(template.length)
        var i = 0
        while (i < template.length) {
            val c = template[i]
            if (c == '\\' && i + 1 < template.length) {
                val next = template[i + 1]
                when {
                    next == 'n' -> { sb.append('\n'); i += 2 }
                    next == 't' -> { sb.append('\t'); i += 2 }
                    next == 'r' -> { sb.append('\r'); i += 2 }
                    next == '\\' -> { sb.append('\\'); i += 2 }
                    next == 'g' && i + 2 < template.length && template[i + 2] == '<' -> {
                        val close = template.indexOf('>', i + 3)
                        if (close > i + 3) {
                            val ref = template.substring(i + 3, close)
                            val idx = ref.toIntOrNull() ?: compiled.namedGroups[ref]
                                ?: throw PyRuntimeError("IndexError: unknown group name '$ref'", "IndexError")
                            if (idx < 0 || idx > gc) {
                                throw PyRuntimeError("IndexError: invalid group reference $idx", "IndexError")
                            }
                            sb.append(matcher.group(idx) ?: "")
                            i = close + 1
                        } else {
                            sb.append(c); i++
                        }
                    }
                    next.isDigit() -> {
                        var end = i + 2
                        if (end < template.length && template[end].isDigit()) {
                            val two = template.substring(i + 1, end + 1).toInt()
                            if (two in 1..gc) {
                                sb.append(matcher.group(two) ?: "")
                                i = end + 1
                                continue
                            }
                        }
                        val one = next - '0'
                        if (one in 0..gc) {
                            sb.append(matcher.group(one) ?: "")
                        } else {
                            throw PyRuntimeError("IndexError: invalid group reference $one", "IndexError")
                        }
                        i += 2
                    }
                    else -> { sb.append(c).append(next); i += 2 }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun buildMatchObject(
        compiled: CompiledRePattern,
        input: String,
        matcher: Matcher,
        pos: Int,
        endpos: Int,
    ): PyInstance {
        val gc = matcher.groupCount()
        val groupTexts = Array<String?>(gc + 1) { idx -> matcher.group(idx) }
        val groupStarts = IntArray(gc + 1) { idx -> matcher.start(idx) }
        val groupEnds = IntArray(gc + 1) { idx -> matcher.end(idx) }
        var lastIdx: Int? = null
        for (idx in gc downTo 1) {
            if (groupTexts[idx] != null) {
                lastIdx = idx
                break
            }
        }
        val lastGroupName = lastIdx?.let { li -> compiled.namedGroups.entries.firstOrNull { it.value == li }?.key }

        fun resolveGroupIndex(arg: PyVal?): Int {
            if (arg == null) return 0
            return when (arg) {
                is PyStr -> compiled.namedGroups[arg.value]
                    ?: throw PyRuntimeError("IndexError: no such group '${arg.value}'", "IndexError")
                else -> {
                    val idx = pyNum(arg).toInt()
                    if (idx < 0 || idx > gc) throw PyRuntimeError("IndexError: no such group", "IndexError")
                    idx
                }
            }
        }

        fun groupVal(idx: Int): PyVal = groupTexts[idx]?.let { PyStr(it) } ?: PyNone

        return PyInstance(reMatchClass).apply {
            attrs["string"] = PyStr(input)
            attrs["re"] = compiled.pyObject
            attrs["pos"] = PyInt(pos.toLong())
            attrs["endpos"] = PyInt(endpos.toLong())
            attrs["lastindex"] = lastIdx?.let { PyInt(it.toLong()) } ?: PyNone
            attrs["lastgroup"] = lastGroupName?.let { PyStr(it) } ?: PyNone

            attrs["group"] = PyBuiltin("group") { a, _ ->
                if (a.isEmpty()) groupVal(0)
                else if (a.size == 1) groupVal(resolveGroupIndex(a[0]))
                else PyTuple(a.map { groupVal(resolveGroupIndex(it)) })
            }
            attrs["__getitem__"] = PyBuiltin("__getitem__") { a, _ ->
                groupVal(resolveGroupIndex(a.firstOrNull()))
            }
            attrs["groups"] = PyBuiltin("groups") { a, kw ->
                val defaultVal = a.firstOrNull() ?: kw["default"] ?: PyNone
                PyTuple((1..gc).map { idx -> groupTexts[idx]?.let { PyStr(it) } ?: defaultVal })
            }
            attrs["groupdict"] = PyBuiltin("groupdict") { a, kw ->
                val defaultVal = a.firstOrNull() ?: kw["default"] ?: PyNone
                val map = linkedMapOf<PyKey, PyVal>()
                compiled.namedGroups.forEach { (name, idx) ->
                    map[PyKey(PyStr(name))] = groupTexts[idx]?.let { PyStr(it) } ?: defaultVal
                }
                PyDict(map)
            }
            attrs["start"] = PyBuiltin("start") { a, _ ->
                PyInt(groupStarts[resolveGroupIndex(a.firstOrNull())].toLong())
            }
            attrs["end"] = PyBuiltin("end") { a, _ ->
                PyInt(groupEnds[resolveGroupIndex(a.firstOrNull())].toLong())
            }
            attrs["span"] = PyBuiltin("span") { a, _ ->
                val idx = resolveGroupIndex(a.firstOrNull())
                PyTuple(listOf(PyInt(groupStarts[idx].toLong()), PyInt(groupEnds[idx].toLong())))
            }
            attrs["expand"] = PyBuiltin("expand") { a, _ ->
                val tpl = pyStr(a[0])
                // Expand using snapshot via temporary matcher or simple helper
                val sb = StringBuilder(tpl.length)
                var i = 0
                while (i < tpl.length) {
                    val c = tpl[i]
                    if (c == '\\' && i + 1 < tpl.length) {
                        val n = tpl[i + 1]
                        when {
                            n == 'n' -> { sb.append('\n'); i += 2 }
                            n == 't' -> { sb.append('\t'); i += 2 }
                            n == 'r' -> { sb.append('\r'); i += 2 }
                            n == '\\' -> { sb.append('\\'); i += 2 }
                            n == 'g' && i + 2 < tpl.length && tpl[i + 2] == '<' -> {
                                val close = tpl.indexOf('>', i + 3)
                                if (close > i + 3) {
                                    val ref = tpl.substring(i + 3, close)
                                    val gIdx = ref.toIntOrNull() ?: compiled.namedGroups[ref]
                                        ?: throw PyRuntimeError("IndexError: unknown group '$ref'", "IndexError")
                                    sb.append(groupTexts.getOrNull(gIdx) ?: "")
                                    i = close + 1
                                } else { sb.append(c); i++ }
                            }
                            n.isDigit() -> {
                                val gIdx = n - '0'
                                sb.append(groupTexts.getOrNull(gIdx) ?: "")
                                i += 2
                            }
                            else -> { sb.append(c).append(n); i += 2 }
                        }
                    } else { sb.append(c); i++ }
                }
                PyStr(sb.toString())
            }
        }
    }

    private fun toJsonString(v: PyVal, indent: Int?): String {
        val raw = toJavaJson(v)
        return when (raw) {
            is JSONObject -> if (indent != null) raw.toString(indent) else raw.toString()
            is JSONArray -> if (indent != null) raw.toString(indent) else raw.toString()
            is String -> JSONObject.quote(raw)
            null, JSONObject.NULL -> "null"
            else -> raw.toString()
        }
    }

    private fun toJavaJson(v: PyVal): Any? = when (v) {
        PyNone -> JSONObject.NULL
        is PyBool -> v.value
        is PyInt -> v.value
        is PyFloat -> v.value
        is PyStr -> v.value
        is PyList -> JSONArray().apply { v.items.forEach { put(toJavaJson(it)) } }
        is PyTuple -> JSONArray().apply { v.items.forEach { put(toJavaJson(it)) } }
        is PyDict -> JSONObject().apply { v.entries.forEach { (k, valItem) -> put(pyStr(k.value), toJavaJson(valItem)) } }
        else -> pyStr(v)
    }

    private fun fromJsonString(text: String): PyVal {
        val trimmed = text.trim()
        return when {
            trimmed.startsWith("{") -> fromJsonObject(JSONObject(trimmed))
            trimmed.startsWith("[") -> fromJsonArray(JSONArray(trimmed))
            trimmed == "null" -> PyNone
            trimmed == "true" -> PyBool(true)
            trimmed == "false" -> PyBool(false)
            trimmed.startsWith("\"") -> PyStr(JSONObject("{\"v\":$trimmed}").getString("v"))
            else -> trimmed.toLongOrNull()?.let { PyInt(it) }
                ?: trimmed.toDoubleOrNull()?.let { PyFloat(it) }
                ?: throw PyRuntimeError("json.JSONDecodeError: Invalid JSON", "ValueError")
        }
    }

    private fun fromJsonObject(obj: JSONObject): PyDict {
        val map = linkedMapOf<PyKey, PyVal>()
        for (k in obj.keys()) {
            map[PyKey(PyStr(k))] = convertJsonAny(obj.get(k))
        }
        return PyDict(map)
    }

    private fun fromJsonArray(arr: JSONArray): PyList {
        val list = mutableListOf<PyVal>()
        for (i in 0 until arr.length()) list.add(convertJsonAny(arr.get(i)))
        return PyList(list)
    }

    private fun convertJsonAny(v: Any?): PyVal = when (v) {
        null, JSONObject.NULL -> PyNone
        is Boolean -> PyBool(v)
        is Int -> PyInt(v.toLong())
        is Long -> PyInt(v)
        is Double -> PyFloat(v)
        is String -> PyStr(v)
        is JSONObject -> fromJsonObject(v)
        is JSONArray -> fromJsonArray(v)
        else -> PyStr(v.toString())
    }

    private fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
}

class PySystemExit(val code: Int) : RuntimeException("SystemExit($code)")
