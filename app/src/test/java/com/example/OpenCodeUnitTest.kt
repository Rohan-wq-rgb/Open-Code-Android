package com.example

import com.example.data.model.KeyHealthStatus
import com.example.data.remote.KeyPoolManager
import com.example.domain.ClaudeCodeHelper
import com.example.domain.OfflineBrain
import com.example.domain.SessionFileDiffTracker
import com.example.domain.sandbox.PythonInterpreter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class OpenCodeUnitTest {

    private fun runPy(script: String): Pair<Int, String> {
        val tempDir: File = createTempDirectory("py_test").toFile()
        return try {
            val siteDir = File(tempDir, "site-packages").apply { mkdirs() }
            val res = PythonInterpreter(tempDir, siteDir).execute(script)
            res.exitCode to res.output.trim()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun offlineBrain_evaluatesMathAndReplies() {
        assertEquals(84.0, OfflineBrain.evalMath("12*(3+4)"), 1e-9)
        assertEquals(1024.0, OfflineBrain.evalMath("2^10"), 1e-9)
        assertEquals(-7.5, OfflineBrain.evalMath("-3 * (1 + 1.5)"), 1e-9)
        assertTrue(OfflineBrain.evalMath("1/0").isInfinite())

        val mathReply = OfflineBrain.reply("12*(3+4)", "rate-limited (429)")
        assertTrue(mathReply.contains("84"))
        assertTrue(mathReply.contains("rate or credit limit"))

        val keyReply = OfflineBrain.reply("hello", "401 key rejected")
        assertTrue(keyReply.contains("offline brain"))
        assertTrue(keyReply.contains("/key"))

        val codeReply = OfflineBrain.reply("write a python script", "network error")
        assertTrue(codeReply.contains("cannot write or edit code offline"))
        assertTrue(codeReply.contains("connection problem"))
    }

    @Test
    fun keyPool_rotatesAndCoolsDownFailedKeys() {
        val pool = KeyPoolManager()
        pool.setKeys(listOf("sk-or-key1", "sk-or-key2", "sk-or-key3"))
        assertEquals(listOf(0, 1, 2), pool.orderedAvailableIndices())

        pool.markFailed(0, 429)
        assertEquals(listOf(1, 2), pool.orderedAvailableIndices())
        assertEquals(KeyHealthStatus.RATE_LIMITED, pool.snapshot()[0].status)

        pool.markActive(1)
        assertEquals(KeyHealthStatus.ACTIVE, pool.snapshot()[1].status)
        assertEquals(listOf(1, 2), pool.orderedAvailableIndices())

        pool.markFailed(1, 402)
        assertEquals(KeyHealthStatus.OUT_OF_CREDITS, pool.snapshot()[1].status)
        assertEquals(listOf(2), pool.orderedAvailableIndices())
    }

    @Test
    fun pythonInterpreter_runsClassesComprehensionsAndFStrings() {
        val script = """
            import math
            
            class Accumulator:
                def __init__(self, start=0):
                    self.total = start
                def add(self, x):
                    self.total += x
                    return self.total
            
            acc = Accumulator(10)
            squares = [x * x for x in range(1, 5) if x % 2 == 0]
            for v in squares:
                acc.add(v)
            with open("out.txt", "w") as f:
                f.write(f"{acc.total}-{int(math.sqrt(16))}")
            with open("out.txt", "r") as f:
                data = f.read()
            print(data)
        """.trimIndent()
        val (code, output) = runPy(script)
        assertEquals(output, 0, code)
        assertEquals("30-4", output)
    }

    @Test
    fun pythonInterpreter_tryExceptElseFinallyOrderAndSubclassMatching() {
        val script = """
            log = []
            try:
                log.append("try1")
            except ValueError:
                log.append("except1")
            else:
                log.append("else1")
            finally:
                log.append("finally1")

            class CustomErr(ValueError):
                pass

            try:
                try:
                    raise CustomErr("boom")
                except ValueError as e:
                    log.append(f"caught:{e}")
                    raise
                else:
                    log.append("should_not_run")
                finally:
                    log.append("inner_finally")
            except CustomErr as outer:
                log.append(f"reraised:{outer}")

            print("|".join(log))
        """.trimIndent()
        val (code, output) = runPy(script)
        assertEquals(output, 0, code)
        assertEquals("try1|else1|finally1|caught:boom|inner_finally|reraised:boom", output)
    }

    @Test
    fun pythonInterpreter_keywordOnlyArgsAndTypeErrors() {
        val script = """
            def f(a, *args, b=10, **kwargs):
                return (a, args, b, len(kwargs))

            print(f(1, 2, 3))
            print(f(1, 2, 3, b=99, extra=7))

            def g(x, y=2):
                return x + y

            errors = []
            try:
                g(1, unknown=5)
            except TypeError:
                errors.append("unexpected_kw")

            try:
                g(1, x=2)
            except TypeError:
                errors.append("dup_kw")

            print(",".join(errors))
        """.trimIndent()
        val (code, output) = runPy(script)
        assertEquals(output, 0, code)
        val lines = output.lines()
        assertEquals("(1, (2, 3), 10, 0)", lines[0])
        assertEquals("(1, (2, 3), 99, 1)", lines[1])
        assertEquals("unexpected_kw,dup_kw", lines[2])
    }

    @Test
    fun pythonInterpreter_fstringFormattingAndEscapes() {
        val script = """
            a = f"{5:03d}"
            b = f"{-5:04d}"
            c = f"{255:x}"
            d = f"{12345:,d}"
            e = f"{'a\'b':>5}"
            print(a, b, c, d, e)
        """.trimIndent()
        val (code, output) = runPy(script)
        assertEquals(output, 0, code)
        assertEquals("005 -005 ff 12,345   a'b", output)
    }

    @Test
    fun pythonInterpreter_stringMethodsDictUpdateGlobalDelAndStdlibFixes() {
        val script = """
            import os, re

            # str encode/decode, replace(count), split(maxsplit)
            raw = "hello world".encode("utf-8")
            assert raw.decode("utf-8") == "hello world"
            assert "a-b-c-d".replace("-", ":", 2) == "a:b:c-d"
            assert "one two three four".split(" ", 2) == ["one", "two", "three four"]

            # dict.update with pairs and kwargs
            d = {"a": 1}
            d.update([("b", 2)], c=3)
            assert d == {"a": 1, "b": 2, "c": 3}

            # global + del
            g_var = 42
            def clear_global():
                global g_var
                del g_var
            clear_global()
            deleted = False
            try:
                _ = g_var
            except NameError:
                deleted = True
            assert deleted

            # os.path.join with empty prefix must stay relative inside sandbox
            joined = os.path.join("", "sub", "file.txt")
            assert not joined.startswith("/"), joined

            # re.match anchors whole alternation at index 0 & preserves group indices
            assert re.match("foo|bar", "xxbar") is None
            m = re.match("(foo|bar)", "bar")
            assert m is not None and m.group(1) == "bar"

            # chained comparisons, negative slicing, closures & nonlocal
            x = 3
            assert 1 < x < 5
            assert "abcdef"[::-1] == "fedcba"
            def make_counter():
                n = 0
                def inc():
                    nonlocal n
                    n += 1
                    return n
                return inc
            c = make_counter()
            assert c() == 1 and c() == 2

            print("ALL_PASSED")
        """.trimIndent()
        val (code, output) = runPy(script)
        assertEquals(output, 0, code)
        assertEquals("ALL_PASSED", output)
    }

    @Test
    fun pythonInterpreter_fullReModuleSupport() {
        val script = """
            import re
            from re import compile, IGNORECASE, MULTILINE, DOTALL, VERBOSE, finditer, fullmatch, escape, error, subn

            # Flags, compile, search, match, fullmatch
            p = compile(r"(?P<word>[a-z]+)-(?P<num>\d+)", re.I | MULTILINE)
            assert p.pattern == r"(?P<word>[a-z]+)-(?P<num>\d+)"
            assert p.groups == 2
            assert p.groupindex["word"] == 1

            m = p.search("prefix\nHello-42 suffix")
            assert m is not None
            assert m.group(0) == "Hello-42"
            assert m[0] == "Hello-42"
            assert m["word"] == "Hello"
            assert m.group("num") == "42"
            assert m.group(1, 2) == ("Hello", "42")
            assert m.groupdict() == {"word": "Hello", "num": "42"}
            assert m.span(1) == (7, 12)

            # re.match anchors at start even with MULTILINE
            assert re.match(r"bar", "foo\nbar", MULTILINE) is None
            assert re.search(r"^bar", "foo\nbar", MULTILINE) is not None
            assert fullmatch(r"\d+", "12345") is not None
            assert fullmatch(r"\d+", "123a") is None

            # DOTALL and VERBOSE
            assert re.match(r"a.b", "a\nb", DOTALL) is not None
            vp = compile(r'''\d+  # digits
            -\w+ # word''', VERBOSE)
            assert vp.search("id=99-ok").group() == "99-ok"

            # finditer + next
            it = finditer(r"\d+", "x10y20z30")
            first_m = next(it)
            rest = [x.group() for x in it]
            assert first_m.group() == "10"
            assert rest == ["20", "30"]

            # sub with backreferences, dollar literal, and callable; subn
            assert re.sub(r"(\w+)=(\d+)", r"[\1:$2:\g<2>]", "a=1 b=2") == "[a:$2:1] [b:$2:2]"
            assert re.sub(r"\d+", lambda hit: str(int(hit.group()) * 3), "a2b5", count=1) == "a6b5"
            res_text, count_done = subn(r"[aeiou]", "*", "banana")
            assert res_text == "b*n*n*" and count_done == 3

            # split with capturing group & maxsplit
            assert re.split(r"(,)", "a,b,c", maxsplit=1) == ["a", ",", "b,c"]

            # escape & re.error
            esc = escape("a.b+c(1)")
            assert re.fullmatch(esc, "a.b+c(1)") is not None

            caught_re_err = False
            try:
                compile("[unclosed")
            except error:
                caught_re_err = True
            assert caught_re_err

            print("RE_ALL_OK")
        """.trimIndent()
        val (code, output) = runPy(script)
        assertEquals(output, 0, code)
        assertEquals("RE_ALL_OK", output)
    }

    @Test
    fun sessionFileDiffTracker_computesUnifiedDiffsAndGlobRegex() {
        val tracker = SessionFileDiffTracker()
        tracker.recordBeforeChange("src/main.py", existedBefore = true, originalContent = "a = 1\nb = 2\nc = 3")
        tracker.recordAfterChange("src/main.py", "a = 1\nb = 20\nc = 3")
        tracker.recordBeforeChange("README.md", existedBefore = false, originalContent = null)
        tracker.recordAfterChange("README.md", "# Title\nHello")

        assertEquals(2, tracker.changedFileCount())
        val diff = tracker.renderSessionDiff()
        assertTrue(diff.contains("--- a/src/main.py"))
        assertTrue(diff.contains("-b = 2"))
        assertTrue(diff.contains("+b = 20"))
        assertTrue(diff.contains("--- /dev/null"))
        assertTrue(diff.contains("+# Title"))

        tracker.clear()
        assertEquals(0, tracker.changedFileCount())
        assertEquals("", tracker.renderSessionDiff())

        val pyGlob = SessionFileDiffTracker.globToRegex("**/*.py")
        assertTrue(pyGlob.matches("app.py"))
        assertTrue(pyGlob.matches("src/utils/app.py"))
        assertFalse(pyGlob.matches("src/utils/app.kt"))
    }

    @Test
    fun claudeCodeHelper_handlesSlashFiltersAtMentionsAndClaudeMd() {
        val slashMatches = ClaudeCodeHelper.filterSlashCommands("/co")
        assertEquals(listOf("/compact", "/context"), slashMatches.map { it.command })
        assertTrue(ClaudeCodeHelper.filterSlashCommands("/diff now").isEmpty())

        assertEquals("src/m", ClaudeCodeHelper.findActiveAtQuery("check @src/m"))
        assertNull(ClaudeCodeHelper.findActiveAtQuery("check @src/m "))
        assertEquals("check @src/main.py ", ClaudeCodeHelper.replaceActiveAtQuery("check @src/m", "src/main.py"))

        val extracted = ClaudeCodeHelper.extractMentionedPaths(
            "compare @main.py and @src/util.kt",
            listOf("src/main.py", "src/util.kt", "README.md"),
        )
        assertEquals(listOf("src/main.py", "src/util.kt"), extracted)

        val claudeMd = ClaudeCodeHelper.buildStarterClaudeMd(
            workspaceName = "my-proj",
            files = listOf("app.py", "tests/test_app.py"),
            manifestSnippets = mapOf("requirements.txt" to "pytest\nrequests"),
        )
        assertTrue(claudeMd.contains("# CLAUDE.md — my-proj"))
        assertTrue(claudeMd.contains("Python"))
        assertTrue(claudeMd.contains("requirements.txt"))
        assertEquals("1.5k", ClaudeCodeHelper.formatTokenCount(1500))
    }
}
