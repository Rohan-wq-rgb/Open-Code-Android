package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.domain.SandboxTerminalManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SandboxFixesRobolectricTest {

    private lateinit var context: Context
    private lateinit var terminal: SandboxTerminalManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        terminal = SandboxTerminalManager(context)
        terminal.resetSession()
        runBlocking {
            val installRes = terminal.runCommand("pkg install python node")
            assertEquals("pkg install failed: ${installRes.output}", 0, installRes.code)
        }
    }

    @Test
    fun `node supports print eval help check fs readdirSync and local require across tmp`() = runBlocking {
        val printRes = terminal.runCommand("""node -p "20 + 22"""")
        assertEquals(printRes.output, 0, printRes.code)
        assertEquals("42", printRes.output.trim())

        val helpRes = terminal.runCommand("node --help")
        assertEquals(0, helpRes.code)
        assertTrue(helpRes.output.contains("node --check"))
        assertTrue(helpRes.output.contains("pure-JS npm"))

        val pkgAliasRes = terminal.runCommand("pkg install nodejs npm")
        assertEquals(pkgAliasRes.output, 0, pkgAliasRes.code)

        val npmRes = terminal.runCommand("npm -v")
        assertEquals(npmRes.output, 0, npmRes.code)
        assertTrue(npmRes.output.contains("pure-JS registry client"))

        val initRes = terminal.runCommand("npm init -y")
        assertEquals(initRes.output, 0, initRes.code)
        assertTrue(initRes.output.contains("Wrote package.json"))

        // Verify bare require() resolves packages inside node_modules/ using package.json main field
        val root = terminal.ensureSession()
        val pkgDir = File(root, "node_modules/tiny-pkg").apply { mkdirs() }
        File(pkgDir, "package.json").writeText("""{"name":"tiny-pkg","version":"1.2.3","main":"lib/entry.js"}""")
        File(pkgDir, "lib").mkdirs()
        File(pkgDir, "lib/entry.js").writeText("module.exports = { answer: 42 };")
        val requirePkgRes = terminal.runCommand("""node -e "console.log(require('tiny-pkg').answer)"""")
        assertEquals(requirePkgRes.output, 0, requirePkgRes.code)
        assertEquals("42", requirePkgRes.output.trim())

        // Verify npm list shows the installed package and npm run executes package.json scripts
        val listRes = terminal.runCommand("npm list")
        assertEquals(listRes.output, 0, listRes.code)
        assertTrue(listRes.output, listRes.output.contains("tiny-pkg@1.2.3"))

        File(root, "package.json").writeText("""{"name":"demo","version":"1.0.0","scripts":{"hello":"node -p \"'from-script'\""}}""")
        val runScriptRes = terminal.runCommand("npm run hello")
        assertEquals(runScriptRes.output, 0, runScriptRes.code)
        assertTrue(runScriptRes.output, runScriptRes.output.contains("from-script"))

        val writeValid = terminal.runCommand("cat << 'EOF' > /tmp/helper.js\nmodule.exports = { greet: function(n) { return 'hi ' + n; } };\nEOF")
        assertEquals(writeValid.output, 0, writeValid.code)

        val checkOk = terminal.runCommand("node --check /tmp/helper.js")
        assertEquals(checkOk.output, 0, checkOk.code)

        val writeBad = terminal.runCommand("cat << 'EOF' > /tmp/bad.js\nfunction broken( { return 1; }\nEOF")
        assertEquals(writeBad.output, 0, writeBad.code)
        val checkBad = terminal.runCommand("node --check /tmp/bad.js")
        assertEquals(1, checkBad.code)
        assertTrue(checkBad.output.contains("Rhino ES6"))

        // Enter a subfolder and verify /tmp still resolves to the exact same sandbox .tmp directory
        val mkSub = terminal.runCommand("mkdir -p app && cd app")
        assertEquals(mkSub.output, 0, mkSub.code)

        val script = """
            const fs = require('fs');
            const path = require('path');
            const helper = require('/tmp/helper.js');
            fs.writeFileSync('a.txt', 'hello');
            const entries = fs.readdirSync('.');
            console.log(helper.greet('nova'), entries.join(','), path.extname('index.html'), fs.existsSync('/tmp/helper.js'));
        """.trimIndent()
        val runRes = terminal.runCommand("""node -e "$script"""")
        assertEquals(runRes.output, 0, runRes.code)
        assertTrue(runRes.output, runRes.output.contains("hi nova"))
        assertTrue(runRes.output, runRes.output.contains("a.txt"))
        assertTrue(runRes.output, runRes.output.contains(".html"))
        assertTrue(runRes.output, runRes.output.contains("true"))
    }

    @Test
    fun `python provides shutil platform normpath and consistent tmp access`() = runBlocking {
        val py = """
            import os, shutil, platform
            os.makedirs('src/sub', exist_ok=True)
            with open('src/a.txt', 'w') as f:
                f.write('abc')
            shutil.copy('src/a.txt', '/tmp/a_copy.txt')
            shutil.move('/tmp/a_copy.txt', 'src/sub/b.txt')
            print('exists_b', os.path.exists('src/sub/b.txt'))
            print('norm', os.path.normpath('src/sub/../a.txt'))
            print('ext', os.path.splitext('app.bundle.js')[1])
            print('sys', platform.system(), platform.python_version())
            print('which_py', shutil.which('python3'))
            shutil.rmtree('src')
            print('removed', not os.path.exists('src'))
        """.trimIndent()
        val res = terminal.runCommand("python3 << 'EOF'\n$py\nEOF")
        assertEquals(res.output, 0, res.code)
        assertTrue(res.output, res.output.contains("exists_b True"))
        assertTrue(res.output, res.output.contains("norm src/a.txt"))
        assertTrue(res.output, res.output.contains("ext .js"))
        assertTrue(res.output, res.output.contains("sys Linux 3.11.9"))
        assertTrue(res.output, res.output.contains("which_py /sandbox/bin/python3"))
        assertTrue(res.output, res.output.contains("removed True"))
    }

    @Test
    fun `redirect writes tmp file even when diff exits with status 1`() = runBlocking {
        val root = terminal.ensureSession()
        File(root, "one.txt").writeText("alpha\n")
        File(root, "two.txt").writeText("beta\n")

        val diffRes = terminal.runCommand("diff -u one.txt two.txt > /tmp/changes.diff")
        assertEquals("diff with differences should exit 1", 1, diffRes.code)

        val checkPy = terminal.runCommand("""python3 -c "import os; print(open('/tmp/changes.diff').read())"""")
        assertEquals(checkPy.output, 0, checkPy.code)
        assertTrue("Expected diff file to contain alpha/beta, got: ${checkPy.output}", checkPy.output.contains("alpha") && checkPy.output.contains("beta"))

        val checkNode = terminal.runCommand("""node -e "console.log(require('fs').existsSync('/tmp/changes.diff'))"""")
        assertEquals(checkNode.output, 0, checkNode.code)
        assertEquals("true", checkNode.output.trim())

        val escapeRes = terminal.runCommand("echo hi > /etc/should_fail.txt")
        assertEquals(1, escapeRes.code)
        assertFalse(escapeRes.output.isEmpty())
    }
}
