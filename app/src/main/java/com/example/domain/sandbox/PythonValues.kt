package com.example.domain.sandbox

import java.io.File
import java.util.Locale

sealed class PyVal {
    open val typeName: String get() = "object"
}

data object PyNone : PyVal() {
    override val typeName = "NoneType"
}

data class PyBool(val value: Boolean) : PyVal() {
    override val typeName = "bool"
}

data class PyInt(val value: Long) : PyVal() {
    override val typeName = "int"
}

data class PyFloat(val value: Double) : PyVal() {
    override val typeName = "float"
}

data class PyStr(val value: String) : PyVal() {
    override val typeName = "str"
}

class PyList(val items: MutableList<PyVal> = mutableListOf()) : PyVal() {
    override val typeName = "list"
}

class PyTuple(val items: List<PyVal>) : PyVal() {
    override val typeName = "tuple"
}

class PySet(val items: LinkedHashSet<PyKey> = linkedSetOf()) : PyVal() {
    override val typeName = "set"
}

class PyDict(val entries: LinkedHashMap<PyKey, PyVal> = linkedMapOf()) : PyVal() {
    override val typeName = "dict"
}

data class PyRange(val start: Long, val stop: Long, val step: Long) : PyVal() {
    override val typeName = "range"
    fun toList(): List<PyVal> {
        val out = mutableListOf<PyVal>()
        var cur = start
        var guard = 0
        if (step > 0) {
            while (cur < stop && guard++ < 500_000) { out.add(PyInt(cur)); cur += step }
        } else if (step < 0) {
            while (cur > stop && guard++ < 500_000) { out.add(PyInt(cur)); cur += step }
        }
        return out
    }
}

data class PySliceVal(val start: Int?, val stop: Int?, val step: Int?) : PyVal() {
    override val typeName = "slice"
}

class PyBuiltin(
    val name: String,
    val fn: (args: List<PyVal>, kwargs: Map<String, PyVal>) -> PyVal,
) : PyVal() {
    override val typeName = "builtin_function_or_method"
}

class PyFunction(
    val name: String,
    val params: List<PyParam>,
    val body: List<PyStmt>,
    val closure: PyEnv,
    val defaults: List<PyVal?>,
    val isLambdaExpr: PyExpr? = null,
) : PyVal() {
    override val typeName = "function"
}

class PyBoundMethod(val self: PyVal, val func: PyVal) : PyVal() {
    override val typeName = "method"
}

class PyClass(
    val name: String,
    val bases: List<PyClass> = emptyList(),
    val attrs: LinkedHashMap<String, PyVal> = linkedMapOf(),
) : PyVal() {
    override val typeName = "type"
    fun lookup(attr: String): PyVal? {
        attrs[attr]?.let { return it }
        for (b in bases) {
            b.lookup(attr)?.let { return it }
        }
        return null
    }
}

class PyInstance(
    val klass: PyClass,
    val attrs: LinkedHashMap<String, PyVal> = linkedMapOf(),
) : PyVal() {
    override val typeName get() = klass.name
}

class PyModule(
    val name: String,
    val attrs: LinkedHashMap<String, PyVal> = linkedMapOf(),
) : PyVal() {
    override val typeName = "module"
}

class PyIterator(
    private val items: List<PyVal>,
) : PyVal() {
    override val typeName = "iterator"
    private var cursor = 0
    fun hasNext(): Boolean = cursor < items.size
    fun nextOrNull(): PyVal? = if (cursor < items.size) items[cursor++] else null
    fun remaining(): List<PyVal> = if (cursor < items.size) items.subList(cursor, items.size).also { cursor = items.size } else emptyList()
}

class PyFileHandle(
    val file: File,
    val mode: String,
    val buffer: StringBuilder = StringBuilder(),
) : PyVal() {
    override val typeName = "TextIOWrapper"
    var closed: Boolean = false
    private var readCursor: Int = 0

    fun readAll(): String {
        if (closed) throw PyRuntimeError("ValueError: I/O operation on closed file.")
        val content = if (file.exists()) file.readText() else ""
        val rem = if (readCursor <= content.length) content.substring(readCursor) else ""
        readCursor = content.length
        return rem
    }

    fun readLines(): List<String> {
        val text = readAll()
        if (text.isEmpty()) return emptyList()
        return text.splitAfterNewline()
    }

    fun write(s: String): Int {
        if (closed) throw PyRuntimeError("ValueError: I/O operation on closed file.")
        if (!mode.contains("w") && !mode.contains("a") && !mode.contains("+")) {
            throw PyRuntimeError("io.UnsupportedOperation: not writable")
        }
        file.parentFile?.mkdirs()
        if (mode.contains("a")) {
            file.appendText(s)
        } else {
            buffer.append(s)
            file.writeText(buffer.toString())
        }
        return s.length
    }

    fun close() {
        closed = true
    }

    private fun String.splitAfterNewline(): List<String> {
        val out = mutableListOf<String>()
        var start = 0
        for (i in indices) {
            if (this[i] == '\n') {
                out.add(substring(start, i + 1))
                start = i + 1
            }
        }
        if (start < length) out.add(substring(start))
        return out
    }
}

data class PyKey(val value: PyVal) {
    override fun equals(other: Any?): Boolean = other is PyKey && pyEquals(value, other.value)
    override fun hashCode(): Int = when (value) {
        is PyNone -> 0
        is PyBool -> if (value.value) 1 else 0
        is PyInt -> value.value.hashCode()
        is PyFloat -> value.value.let { if (it % 1.0 == 0.0) it.toLong().hashCode() else it.hashCode() }
        is PyStr -> value.value.hashCode()
        is PyTuple -> value.items.map { PyKey(it) }.hashCode()
        else -> System.identityHashCode(value)
    }
}

class PyEnv(val parent: PyEnv? = null) {
    val vars = linkedMapOf<String, PyVal>()
    val globalsDeclared = hashSetOf<String>()
    val nonlocalsDeclared = hashSetOf<String>()

    fun root(): PyEnv = parent?.root() ?: this

    fun get(name: String): PyVal? {
        if (name in globalsDeclared) return root().vars[name]
        vars[name]?.let { return it }
        return parent?.get(name)
    }

    fun set(name: String, value: PyVal) {
        if (name in globalsDeclared) {
            root().vars[name] = value
            return
        }
        if (name in nonlocalsDeclared) {
            var p = parent
            while (p != null) {
                if (p.vars.containsKey(name)) {
                    p.vars[name] = value
                    return
                }
                p = p.parent
            }
        }
        vars[name] = value
    }

    fun delete(name: String): Boolean {
        if (name in globalsDeclared) {
            return root().vars.remove(name) != null
        }
        if (vars.containsKey(name)) {
            vars.remove(name)
            return true
        }
        return false
    }
}

class PyRuntimeError(message: String, val excType: String = "RuntimeError") : RuntimeException(message)
class PyReturnSignal(val value: PyVal) : RuntimeException(null, null, false, false)
class PyBreakSignal : RuntimeException(null, null, false, false)
class PyContinueSignal : RuntimeException(null, null, false, false)
class PyRaisedException(val exception: PyVal) : RuntimeException(pyStr(exception))

fun pyBool(v: PyVal): Boolean = when (v) {
    PyNone -> false
    is PyBool -> v.value
    is PyInt -> v.value != 0L
    is PyFloat -> v.value != 0.0
    is PyStr -> v.value.isNotEmpty()
    is PyList -> v.items.isNotEmpty()
    is PyTuple -> v.items.isNotEmpty()
    is PyDict -> v.entries.isNotEmpty()
    is PySet -> v.items.isNotEmpty()
    is PyRange -> v.toList().isNotEmpty()
    else -> true
}

fun pyNum(v: PyVal): Number = when (v) {
    is PyBool -> if (v.value) 1L else 0L
    is PyInt -> v.value
    is PyFloat -> v.value
    else -> throw PyRuntimeError("TypeError: expected numeric value, got ${v.typeName}", "TypeError")
}

fun pyEquals(a: PyVal, b: PyVal): Boolean = when {
    a is PyNone && b is PyNone -> true
    a is PyBool && b is PyBool -> a.value == b.value
    a is PyBool && b is PyInt -> (if (a.value) 1L else 0L) == b.value
    a is PyInt && b is PyBool -> a.value == (if (b.value) 1L else 0L)
    a is PyInt && b is PyInt -> a.value == b.value
    (a is PyInt || a is PyFloat || a is PyBool) && (b is PyInt || b is PyFloat || b is PyBool) ->
        pyNum(a).toDouble() == pyNum(b).toDouble()
    a is PyStr && b is PyStr -> a.value == b.value
    a is PyList && b is PyList -> a.items.size == b.items.size && a.items.indices.all { pyEquals(a.items[it], b.items[it]) }
    a is PyTuple && b is PyTuple -> a.items.size == b.items.size && a.items.indices.all { pyEquals(a.items[it], b.items[it]) }
    a is PySet && b is PySet -> a.items == b.items
    a is PyDict && b is PyDict -> a.entries.size == b.entries.size && a.entries.all { (k, v) ->
        val bv = b.entries[k]
        bv != null && pyEquals(v, bv)
    }
    a is PyInstance && b is PyInstance -> a === b
    else -> a === b
}

fun pyCompare(a: PyVal, b: PyVal): Int = when {
    (a is PyInt || a is PyFloat || a is PyBool) && (b is PyInt || b is PyFloat || b is PyBool) -> {
        if (a is PyInt && b is PyInt) a.value.compareTo(b.value)
        else pyNum(a).toDouble().compareTo(pyNum(b).toDouble())
    }
    a is PyStr && b is PyStr -> a.value.compareTo(b.value)
    a is PyList && b is PyList -> {
        val min = minOf(a.items.size, b.items.size)
        var res = 0
        for (i in 0 until min) {
            val c = pyCompare(a.items[i], b.items[i])
            if (c != 0) { res = c; break }
        }
        if (res != 0) res else a.items.size.compareTo(b.items.size)
    }
    a is PyTuple && b is PyTuple -> {
        val min = minOf(a.items.size, b.items.size)
        var res = 0
        for (i in 0 until min) {
            val c = pyCompare(a.items[i], b.items[i])
            if (c != 0) { res = c; break }
        }
        if (res != 0) res else a.items.size.compareTo(b.items.size)
    }
    else -> throw PyRuntimeError("TypeError: '<' not supported between instances of '${a.typeName}' and '${b.typeName}'", "TypeError")
}

fun pyStr(v: PyVal): String = when (v) {
    PyNone -> "None"
    is PyBool -> if (v.value) "True" else "False"
    is PyInt -> v.value.toString()
    is PyFloat -> {
        val d = v.value
        if (d.isNaN()) "nan"
        else if (d.isInfinite()) if (d > 0) "inf" else "-inf"
        else if (d % 1.0 == 0.0 && kotlin.math.abs(d) < 1e16) String.format(Locale.US, "%.1f", d)
        else d.toString()
    }
    is PyStr -> v.value
    is PyList -> "[${v.items.joinToString(", ") { pyRepr(it) }}]"
    is PyTuple -> if (v.items.size == 1) "(${pyRepr(v.items[0])},)" else "(${v.items.joinToString(", ") { pyRepr(it) }})"
    is PySet -> if (v.items.isEmpty()) "set()" else "{${v.items.joinToString(", ") { pyRepr(it.value) }}}"
    is PyDict -> "{${v.entries.entries.joinToString(", ") { (k, valItem) -> "${pyRepr(k.value)}: ${pyRepr(valItem)}" }}}"
    is PyRange -> "range(${v.start}, ${v.stop}${if (v.step != 1L) ", ${v.step}" else ""})"
    is PyFunction -> "<function ${v.name}>"
    is PyBuiltin -> "<built-in function ${v.name}>"
    is PyClass -> "<class '${v.name}'>"
    is PyModule -> "<module '${v.name}'>"
    is PyInstance -> {
        val msg = v.attrs["__message__"]
        if (msg != null) pyStr(msg) else "<${v.klass.name} object>"
    }
    is PyFileHandle -> "<_io.TextIOWrapper name='${v.file.name}' mode='${v.mode}'>"
    else -> "<${v.typeName}>"
}

fun pyRepr(v: PyVal): String = when (v) {
    is PyStr -> "'${v.value.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n")}'"
    else -> pyStr(v)
}

fun formatPyValue(v: PyVal, spec: String): String {
    if (spec.isEmpty()) return pyStr(v)
    val clean = spec.trim()
    val floatMatch = Regex("""([<>=^])?(0)?(\d+)?(,)?(?:\.(\d+))?([fdeEgG%xXob])?""").matchEntire(clean)
    if (floatMatch != null) {
        val align = floatMatch.groupValues[1]
        val zeroPad = floatMatch.groupValues[2] == "0"
        val width = floatMatch.groupValues[3].toIntOrNull()
        val comma = floatMatch.groupValues[4] == ","
        val prec = floatMatch.groupValues[5].toIntOrNull()
        val type = floatMatch.groupValues[6]
        var rendered = when (type) {
            "f" -> {
                val p = prec ?: 6
                val fmt = if (comma) "%,.${p}f" else "%.${p}f"
                String.format(Locale.US, fmt, pyNum(v).toDouble())
            }
            "d" -> String.format(Locale.US, if (comma) "%,d" else "%d", pyNum(v).toLong())
            "x" -> pyNum(v).toLong().toString(16)
            "X" -> pyNum(v).toLong().toString(16).uppercase(Locale.US)
            "o" -> pyNum(v).toLong().toString(8)
            "b" -> pyNum(v).toLong().toString(2)
            "%" -> {
                val p = prec ?: 6
                String.format(Locale.US, "%.${p}f%%", pyNum(v).toDouble() * 100.0)
            }
            "e", "E" -> {
                val p = prec ?: 6
                String.format(Locale.US, "%.${p}$type", pyNum(v).toDouble())
            }
            else -> if (prec != null && (v is PyFloat || v is PyInt)) {
                String.format(Locale.US, "%.${prec}g", pyNum(v).toDouble())
            } else {
                pyStr(v)
            }
        }
        if (width != null && rendered.length < width) {
            val padChar = if (zeroPad && align.isEmpty()) '0' else ' '
            val pad = padChar.toString().repeat(width - rendered.length)
            rendered = when (align) {
                "<" -> rendered + pad
                "^" -> {
                    val left = (width - rendered.length) / 2
                    " ".repeat(left) + rendered + " ".repeat(width - rendered.length - left)
                }
                else -> {
                    if (v is PyStr && align.isEmpty()) {
                        rendered + pad
                    } else if (padChar == '0' && (rendered.startsWith("-") || rendered.startsWith("+"))) {
                        rendered.first() + pad + rendered.substring(1)
                    } else {
                        pad + rendered
                    }
                }
            }
        }
        return rendered
    }
    return pyStr(v)
}
