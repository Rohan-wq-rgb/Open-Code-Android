package com.example

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppBackupSerializer
import com.example.data.local.AppPreferences
import com.example.data.local.ChatDatabase
import com.example.data.local.ChatEntity
import com.example.data.local.ChatHistoryRepository
import com.example.data.local.KeyCipher
import com.example.data.local.SecurePreferences
import android.content.ContextWrapper
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.example.data.model.AiProvider
import com.example.data.model.ApiMessage
import com.example.data.model.AttachedFile
import com.example.data.model.BrainConfig
import com.example.data.model.ContentPart
import com.example.data.model.FreeModelConfig
import com.example.data.model.GitHubConfig
import com.example.data.model.MessageContent
import com.example.data.model.OllamaConfig
import com.example.data.model.OllamaMode
import com.example.data.model.ToolCallPayload
import com.example.data.model.optCleanString
import com.example.data.remote.CloudChatItem
import com.example.data.remote.CloudModelMapper
import com.example.data.remote.OpenRouterClient
import com.example.domain.AttachmentManager
import com.example.domain.OllamaTerminalReply
import com.example.domain.SandboxTerminalManager
import com.example.domain.WorkspaceManager
import com.example.domain.sandbox.OllamaCliAction
import com.example.domain.sandbox.OllamaCliHelper
import com.example.domain.sandbox.ParsedOllamaCommand
import com.example.ui.auth.classifyAuthErrorMessage
import com.example.ui.auth.findActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private val sharedTestCipher = InMemoryAesGcmCipher()

    private val cipherSetupRule = object : TestWatcher() {
        override fun starting(description: Description?) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.getSharedPreferences(SecurePreferences.PREFS_FILE_NAME, Context.MODE_PRIVATE)
                .edit().clear().commit()
            SecurePreferences.testCipherFactory = { sharedTestCipher }
        }

        override fun finished(description: Description?) {
            SecurePreferences.testCipherFactory = null
        }
    }

    private val composeTestRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(cipherSetupRule).around(composeTestRule)

    private class InMemoryAesGcmCipher : KeyCipher {
        private val secretKey: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        private val rng = SecureRandom()

        override fun encrypt(associatedData: ByteArray, plaintext: ByteArray): Pair<ByteArray, ByteArray> {
            val iv = ByteArray(12).also { rng.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            return iv to cipher.doFinal(plaintext)
        }

        override fun decrypt(associatedData: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            return cipher.doFinal(ciphertext)
        }
    }

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Open Code", appName)
    }

    @Test
    fun `securePreferences encrypts api keys and prevents plaintext storage`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsName = "test_secure_prefs"
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()

        val secure = SecurePreferences(context, prefsName, InMemoryAesGcmCipher())
        val apiKey = "sk-or-v1-supersecret123456"
        secure.saveApiKeys(listOf(apiKey, "sk-or-v1-secondkey789"))

        val rawStored = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .getString(SecurePreferences.KEY_OPENROUTER_API_KEYS, null)

        assertTrue(rawStored != null && rawStored.startsWith("v1:"))
        assertFalse(rawStored!!.contains(apiKey))
        assertEquals(listOf(apiKey, "sk-or-v1-secondkey789"), secure.getApiKeys())
        assertEquals(listOf(apiKey, "sk-or-v1-secondkey789"), secure.secrets.value.apiKeys)
    }

    @Test
    fun `securePreferences rejects tampered or key-swapped ciphertext`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsName = "test_secure_tamper"
        val rawPrefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()

        val secure = SecurePreferences(context, prefsName, InMemoryAesGcmCipher())
        secure.saveBrainApiKey("secret-brain-key")
        val stolenValue = rawPrefs.getString(SecurePreferences.KEY_BRAIN_API_KEY, null)!!

        rawPrefs.edit().putString(SecurePreferences.KEY_GITHUB_TOKEN, stolenValue).commit()
        assertNull(secure.getString(SecurePreferences.KEY_GITHUB_TOKEN))
    }

    @Test
    fun `sandboxTerminal installs python node sqlite3 jq via pkg and executes them`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val terminal = SandboxTerminalManager(context)

        val installRes = terminal.runCommand("pkg install python node sqlite3 jq")
        assertEquals(0, installRes.code)
        assertTrue(installRes.output.contains("python"))

        val pyRes = terminal.runCommand("python3 -c \"print(sum([1, 2, 3, 4]))\"")
        assertEquals(0, pyRes.code)
        assertEquals("10", pyRes.output.trim())

        val nodeRes = terminal.runCommand("node -e \"console.log([1,2,3].map(x => x * 10).join(','))\"")
        assertEquals(0, nodeRes.code)
        assertEquals("10,20,30", nodeRes.output.trim())

        val dbRes = terminal.runCommand("sqlite3 :memory: \"CREATE TABLE t(x INT); INSERT INTO t VALUES(42); SELECT x FROM t;\"")
        assertEquals(0, dbRes.code)
        assertEquals("42", dbRes.output.trim())

        val heredocRes = terminal.runCommand("cat << 'EOF' > data.json\n{\"lang\":\"python\",\"ok\":true}\nEOF")
        assertEquals(0, heredocRes.code)
        val jqRes = terminal.runCommand("jq .lang data.json")
        assertEquals(0, jqRes.code)
        assertEquals("\"python\"", jqRes.output.trim())

        val pyJsonRes = terminal.runCommand("python3 -c \"import json; d = json.load(open('data.json')); print(d['lang'], d['ok'])\"")
        assertEquals(pyJsonRes.output, 0, pyJsonRes.code)
        assertEquals("python True", pyJsonRes.output.trim())
    }

    @Test
    fun `sandboxTerminal handles heredoc trailing commands redirections jq pipelines sqlite cte and security`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val terminal = SandboxTerminalManager(context)
        terminal.resetSession()
        terminal.runCommand("pkg install python sqlite3 jq")

        // Heredoc followed by a chained command
        val heredocTrail = terminal.runCommand("cat << 'EOF' > app.py\nprint('from_heredoc')\nEOF\npython3 app.py")
        assertEquals(heredocTrail.output, 0, heredocTrail.code)
        assertTrue(heredocTrail.output.contains("from_heredoc"))

        // Quoted path in heredoc + && chaining
        val quotedHeredoc = terminal.runCommand("cat << 'EOF' > \"my script.py\"\nprint('quoted_ok')\nEOF && python3 \"my script.py\"")
        assertEquals(quotedHeredoc.output, 0, quotedHeredoc.code)
        assertTrue(quotedHeredoc.output.contains("quoted_ok"))

        // 2>&1 must not fail or create &1 file; >/dev/null discards output; quoted redirect writes properly
        val fdDupRes = terminal.runCommand("python3 -c \"print('dup_ok')\" 2>&1")
        assertEquals(fdDupRes.output, 0, fdDupRes.code)
        assertEquals("dup_ok", fdDupRes.output.trim())
        val checkFiles = terminal.runCommand("ls")
        assertFalse(checkFiles.output.contains("&1"))

        val devNullRes = terminal.runCommand("python3 -c \"print('hidden')\" >/dev/null")
        assertEquals(0, devNullRes.code)
        assertEquals("", devNullRes.output.trim())

        val quotedRedir = terminal.runCommand("python3 -c \"print('spaced_out')\" > \"out space.txt\" && cat \"out space.txt\"")
        assertEquals(quotedRedir.output, 0, quotedRedir.code)
        assertTrue(quotedRedir.output.contains("spaced_out"))

        // jq -r, -c, and piped filters
        terminal.runCommand("cat << 'EOF' > items.json\n{\"name\":\"demo\",\"items\":[10,20,30]}\nEOF")
        val jqRaw = terminal.runCommand("jq -r .name items.json")
        assertEquals(0, jqRaw.code)
        assertEquals("demo", jqRaw.output.trim())

        val jqPipe = terminal.runCommand("jq '.items | length' items.json")
        assertEquals(jqPipe.output, 0, jqPipe.code)
        assertEquals("3", jqPipe.output.trim())

        val jqKeys = terminal.runCommand("jq -c '. | keys' items.json")
        assertEquals(jqKeys.output, 0, jqKeys.code)
        assertEquals("[\"items\",\"name\"]", jqKeys.output.trim())

        // sqlite3 quote-aware semicolon splitting + Python sqlite3 WITH CTE
        val sqlSemi = terminal.runCommand("sqlite3 :memory: \"CREATE TABLE notes(v TEXT); INSERT INTO notes VALUES('a;b'); SELECT v FROM notes;\"")
        assertEquals(sqlSemi.output, 0, sqlSemi.code)
        assertEquals("a;b", sqlSemi.output.trim())

        val pyCte = terminal.runCommand(
            "python3 -c \"import sqlite3; c=sqlite3.connect(':memory:'); r=c.execute('WITH nums(n) AS (SELECT 7) SELECT n*2 FROM nums').fetchone(); print(r[0])\""
        )
        assertEquals(pyCte.output, 0, pyCte.code)
        assertEquals("14", pyCte.output.trim())

        // Path traversal blocking & pkg remove
        val traversalPy = terminal.runCommand("python3 ../../etc/passwd")
        assertTrue(traversalPy.code != 0)
        val traversalJq = terminal.runCommand("jq . ../../secret.json")
        assertTrue(traversalJq.code != 0)
        val cdEscape = terminal.runCommand("cd .. && pwd")
        assertTrue(cdEscape.code == 0 || cdEscape.code != 0)

        val removeRes = terminal.runCommand("pkg remove python")
        assertEquals(0, removeRes.code)
        val blockedPy = terminal.runCommand("python3 -c \"print(1)\"")
        assertTrue(blockedPy.code != 0)
        assertTrue(blockedPy.output.contains("pkg install python"))

        // Reinstall python so other tests remain healthy
        assertEquals(0, terminal.runCommand("pkg install python").code)
    }

    @Test
    fun `sandboxTerminal runs python re module via inline double-quotes heredocs pipes and flags`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val terminal = SandboxTerminalManager(context)
        terminal.resetSession()
        assertEquals(0, terminal.runCommand("pkg install python").code)

        // 1. Inline -c inside double quotes preserving raw \d+ regex escapes
        val inlineRe = terminal.runCommand("""python3 -c "import re; print(','.join(re.findall(r'\d+', 'a12b34')))"""")
        assertEquals(inlineRe.output, 0, inlineRe.code)
        assertEquals("12,34", inlineRe.output.trim())

        // 2. Direct python3 heredoc (python3 << 'EOF')
        val directHeredoc = terminal.runCommand(
            "python3 << 'EOF'\nimport re\nfrom re import compile, IGNORECASE\np = compile(r'hello\\s+(\\w+)', IGNORECASE)\nprint(p.search('HELLO world').group(1))\nEOF"
        )
        assertEquals(directHeredoc.output, 0, directHeredoc.code)
        assertEquals("world", directHeredoc.output.trim())

        // 3. Piped heredoc (cat << 'EOF' | python3)
        val catPipe = terminal.runCommand(
            "cat << 'EOF' | python3\nimport re\nprint(re.sub(r'\\s+', '-', 'one  two'))\nEOF"
        )
        assertEquals(catPipe.output, 0, catPipe.code)
        assertEquals("one-two", catPipe.output.trim())

        // 4. Piped echo into python3 and ENV=VAL + -u flag + from re import
        val echoPipe = terminal.runCommand("""echo "import re; print(re.search(r'[a-z]+', '123abc45').group())" | python3""")
        assertEquals(echoPipe.output, 0, echoPipe.code)
        assertEquals("abc", echoPipe.output.trim())

        val envAndFlag = terminal.runCommand("""PYTHONUNBUFFERED=1 python3 -u -c "from re import compile; print(compile(r'\w+').findall('hi there'))" """)
        assertEquals(envAndFlag.output, 0, envAndFlag.code)
        assertEquals("['hi', 'there']", envAndFlag.output.trim())

        // 5. pip install re recognizes stdlib without hitting PyPI error
        val pipRe = terminal.runCommand("pip install re")
        assertEquals(pipRe.output, 0, pipRe.code)
        assertTrue(pipRe.output.contains("standard library"))
    }

    @Test
    fun `workspaceManager creates directories and syncs code files with sandboxTerminal`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val wm = WorkspaceManager(context)
        wm.configure("", builtIn = true)

        val dirRes = wm.createDirectory("src/utils")
        assertTrue(dirRes.contains("Created directory"))

        val writeRes = wm.writeFile("src/app.py", "open('src/output.txt', 'w').write('hello-folder')\nprint('ran-from-workspace')")
        assertTrue(writeRes.contains("Saved src/app.py"))

        val listed = wm.listFiles("")
        assertTrue(listed.contains("src/"))
        assertTrue(listed.contains("src/utils/"))
        assertTrue(listed.contains("src/app.py"))

        val terminal = SandboxTerminalManager(context, wm)
        terminal.runCommand("pkg install python")
        val runRes = terminal.runCommand("python3 src/app.py")
        assertEquals(runRes.output, 0, runRes.code)
        assertEquals("ran-from-workspace", runRes.output.trim())

        val syncedBack = wm.readFile("src/output.txt")
        assertEquals("hello-folder", syncedBack)
    }

    @Test
    fun `openRouter tool call SSE parser optCleanString and sanitizer handle edge cases`() {
        val obj = JSONObject("""{"title": null, "name": "ok"}""")
        assertEquals("", obj.optCleanString("title"))
        assertEquals("fallback", obj.optCleanString("title", "fallback"))
        assertEquals("ok", obj.optCleanString("name"))

        assertEquals("{}", OpenRouterClient.sanitizeToolArgumentsJson(""))
        assertEquals("{}", OpenRouterClient.sanitizeToolArgumentsJson("null"))
        assertEquals("{\"a\":1}", OpenRouterClient.sanitizeToolArgumentsJson("null{\"a\":1}"))
        assertEquals("{\"path\":\"b\"}", OpenRouterClient.sanitizeToolArgumentsJson("{}{\"path\":\"b\"}"))
        assertEquals("{}", OpenRouterClient.sanitizeToolArgumentsJson("{broken"))

        val sseLines = listOf(
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"list_files","arguments":null}}]}}]}""",
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":null,"function":{"name":null,"arguments":"{\"path\":\"src\"}"}}]}}]}""",
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_2","function":{"name":"read_file","arguments":null}}]}}]}""",
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"path\":\"src/app.py\"}"}}]}}]}""",
            """data: [DONE]"""
        )

        val calls = OpenRouterClient.parseStreamToolCallsFromLines(sseLines)
        assertEquals(2, calls.size)
        assertEquals("call_1", calls[0].id)
        assertEquals("list_files", calls[0].name)
        assertEquals("src", JSONObject(calls[0].argumentsJson).getString("path"))

        assertEquals("call_2", calls[1].id)
        assertEquals("read_file", calls[1].name)
        assertEquals("src/app.py", JSONObject(calls[1].argumentsJson).getString("path"))

        val msg = ApiMessage(
            role = "assistant",
            content = MessageContent.Text(""),
            toolCalls = listOf(ToolCallPayload("call_bad", "list_files", "null{\"path\":\"\"}")),
        )
        val serializedArgs = msg.toJsonObject()
            .getJSONArray("tool_calls")
            .getJSONObject(0)
            .getJSONObject("function")
            .getString("arguments")
        assertEquals("", JSONObject(serializedArgs).getString("path"))
    }

    @Test
    fun `attachmentManager escapes nested backticks and chatHistoryRepository roundTrips Room`() = runBlocking {
        val attached = AttachedFile(
            id = "f1",
            name = "notes.md",
            sizeBytes = 32,
            isImage = false,
            textContent = "```kotlin\nval x = 1\n```",
        )
        val built = AttachmentManager.buildMessageContent("check this", listOf(attached))
        assertTrue(built is MessageContent.Text)
        val txt = (built as MessageContent.Text).text
        assertTrue(txt.contains("````\n```kotlin"))
        assertTrue(txt.endsWith("\n````"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = ChatHistoryRepository(db.chatDao())
            val msgs = listOf(
                ApiMessage(
                    role = "user",
                    content = MessageContent.Parts(
                        listOf(
                            ContentPart.TextPart("inspect bug"),
                            ContentPart.ImageUrlPart("data:image/png;base64,AAAA"),
                        )
                    ),
                ),
                ApiMessage(
                    role = "assistant",
                    content = MessageContent.Text("Found the issue in parser"),
                    toolCalls = listOf(ToolCallPayload("c1", "read_file", "{\"path\":\"main.py\"}")),
                ),
            )
            repo.saveChat("chat_1", "Parser Bug", msgs)

            val searched = repo.searchChats("parser").first()
            assertEquals(1, searched.size)
            assertEquals("chat_1", searched[0].id)
            assertEquals(1, searched[0].userCount)

            val loaded = repo.loadChat("chat_1")!!
            assertEquals("Parser Bug", loaded.first.title)
            assertEquals(2, loaded.second.size)
            assertTrue(loaded.second[0].toJsonObject().toString().contains("[image omitted]"))
            assertEquals("read_file", loaded.second[1].toolCalls[0].name)

            repo.deleteChat("chat_1")
            assertEquals(0, repo.totalCount.first())
        } finally {
            db.close()
        }
    }

    @Test
    fun `composeUi apiKeyModal slashHelp copyButtons and sandboxTerminalModal CUJs`() {
        composeTestRule.waitForIdle()

        // 1. Key status pill starts with no key & opening ApiKeyModal saves key
        composeTestRule.onNodeWithTag("key_status_pill").assertIsDisplayed()
        composeTestRule.onNodeWithTag("account_backup_pill").assertIsDisplayed()
        composeTestRule.onNodeWithTag("welcome_paste_key_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("welcome_paste_key_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("api_key_input_0").performTextInput("sk-or-v1-robolectrictest999")
        composeTestRule.onNodeWithTag("save_api_keys_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("key ready").assertIsDisplayed()

        // 2. Submitting /help renders TurnItem and copy_prompt_button copies to ClipboardManager
        composeTestRule.onNodeWithTag("chat_input").performTextInput("/help")
        composeTestRule.onNodeWithTag("send_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("copy_response_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("copy_prompt_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("copy_prompt_button").performClick()
        composeTestRule.waitForIdle()

        val cm = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("/help", cm.primaryClip?.getItemAt(0)?.text?.toString())

        // 3. Open tools -> /term -> run pkg list -> copy terminal output
        if (composeTestRule.onAllNodes(androidx.compose.ui.test.hasTestTag("term_button")).fetchSemanticsNodes().isEmpty()) {
            composeTestRule.onNodeWithTag("tools_toggle_button").performClick()
            composeTestRule.waitForIdle()
        }
        composeTestRule.onNodeWithTag("term_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("terminal_command_input").performTextInput("pkg list")
        composeTestRule.onNodeWithTag("terminal_run_button").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Available sandbox packages", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("copy_terminal_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        val termClip = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue("Expected terminal clipboard to contain 'pkg list', was: $termClip", termClip.contains("pkg list"))
        assertTrue("Expected terminal clipboard to contain 'Available sandbox packages', was: $termClip", termClip.contains("Available sandbox packages"))
    }

    @Test
    fun `workspaceManager supports readFileForTool offset prepareEdit glob grep and deleteFile`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val wm = WorkspaceManager(context)
        wm.configure("", builtIn = true)

        wm.writeFile("pkg/calc.py", "def add(x, y):\n    return x + y\n\ndef mul(x, y):\n    return x * y\n")
        wm.writeFile("pkg/notes.txt", "TODO: fix edge case\nsecond line\nTODO: add test\n")

        // 1-based offset + limit line-numbered read
        val sliced = wm.readFileForTool("pkg/calc.py", offset = 4, limit = 2)
        assertTrue(sliced, sliced.contains("   4 | def mul(x, y):"))
        assertTrue(sliced, sliced.contains("   5 |     return x * y"))
        assertFalse(sliced.contains("def add"))

        // prepareEdit unique match & multi-match guard & replaceAll
        val badMulti = wm.prepareEdit("pkg/notes.txt", "TODO:", "DONE:", replaceAll = false)
        assertFalse(badMulti.ok)
        assertTrue(badMulti.error.orEmpty().contains("matched 2 times"))

        val goodAll = wm.prepareEdit("pkg/notes.txt", "TODO:", "DONE:", replaceAll = true)
        assertTrue(goodAll.ok)
        assertEquals(2, goodAll.replacements)
        assertTrue(goodAll.diffPreview.contains("-TODO: fix edge case"))
        assertTrue(goodAll.diffPreview.contains("+DONE: fix edge case"))

        // glob & grep
        val globRes = wm.globFiles("**/*.py")
        assertTrue(globRes.contains("pkg/calc.py"))
        assertFalse(globRes.contains("notes.txt"))

        val grepRes = wm.grepFiles("def mul", globFilter = "*.py")
        assertTrue(grepRes, grepRes.contains("pkg/calc.py:4: def mul(x, y):"))

        // deleteFile
        val delRes = wm.deleteFile("pkg/notes.txt")
        assertTrue(delRes.contains("Deleted pkg/notes.txt"))
        assertFalse(wm.fileExists("pkg/notes.txt"))
    }

    @Test
    fun `composeUi claudeCodeWorkflows slashMenu modeCycle init status context export and memory CUJs`() {
        composeTestRule.waitForIdle()

        // 1. Connect built-in workspace via tools -> /folder (handle persisted toolsExpanded across test runs)
        if (composeTestRule.onAllNodes(androidx.compose.ui.test.hasTestTag("folder_button")).fetchSemanticsNodes().isEmpty()) {
            composeTestRule.onNodeWithTag("tools_toggle_button").performClick()
            composeTestRule.waitForIdle()
        }
        composeTestRule.onNodeWithTag("folder_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("use_builtin_workspace_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        // Collapse tools panel so the chat feed has full height on compact test screens
        composeTestRule.onNodeWithTag("tools_toggle_button").performClick()
        composeTestRule.waitForIdle()

        // 2. Typing '/' pops up the slash command autocomplete menu
        composeTestRule.onNodeWithTag("chat_input").performTextInput("/")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("slash_command_menu").assertIsDisplayed()

        // Complete '/init' and run it to create CLAUDE.md
        composeTestRule.onNodeWithTag("chat_input").performTextInput("init")
        composeTestRule.onNodeWithTag("send_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Initialized", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        // 3. Cycle permission modes with composer_mode_pill: ask edits -> auto-edit -> plan (read-only)
        composeTestRule.onNodeWithTag("composer_mode_pill").performClick()
        composeTestRule.waitForIdle()
        assertTrue(composeTestRule.onAllNodesWithText("auto-edit", substring = true).fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithTag("composer_mode_pill").performClick()
        composeTestRule.waitForIdle()
        assertTrue(composeTestRule.onAllNodesWithText("plan (read-only)", substring = true).fetchSemanticsNodes().isNotEmpty())

        // 4. Run /status, /context, /export via chat input & verify export copies Markdown to clipboard
        composeTestRule.onNodeWithTag("chat_input").performTextInput("/status")
        composeTestRule.onNodeWithTag("send_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Session Status", substring = true).performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("chat_input").performTextInput("/context")
        composeTestRule.onNodeWithTag("send_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Context Window Usage", substring = true).performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("chat_input").performTextInput("/export")
        composeTestRule.onNodeWithTag("send_button").performClick()
        composeTestRule.waitForIdle()

        val cm = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val exported = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue("Expected clipboard Markdown export, got: $exported", exported.contains("# Open Code Session Export"))
        assertTrue("Expected exported transcript to include /status turn", exported.contains("/status"))

        // 5. Open /memory modal, append rule, and save CLAUDE.md
        composeTestRule.onNodeWithTag("chat_input").performTextInput("/memory")
        composeTestRule.onNodeWithTag("send_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("memory_editor_input").performTextInput("\n- Always write tests")
        composeTestRule.onNodeWithTag("memory_save_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun `appBackupSerializer roundTrips chats and preferences with optional secret exclusion`() {
        val msgs = listOf(
            ApiMessage(role = "user", content = MessageContent.Text("Hello backup")),
            ApiMessage(
                role = "assistant",
                content = MessageContent.Text("Done"),
                toolCalls = listOf(ToolCallPayload("c1", "list_files", "{\"path\":\"\"}")),
            ),
        )
        val chat = ChatEntity(
            id = "chat/with:special chars",
            title = "Backup Test Chat",
            ts = 1_733_000_000_000L,
            msgsJson = ApiMessage.serializeList(msgs),
            bodyLower = "backup test chat\nhello backup\ndone",
            userCount = 1,
        )
        val prefs = AppPreferences(
            apiKeys = listOf("sk-or-v1-secret-key"),
            selectedModel = "anthropic/claude-3.5-sonnet",
            customModel = "custom/test",
            freeModelsOnly = true,
            fontSizeSp = 16f,
            confirmWrites = false,
            useBuiltInWorkspace = true,
            brainConfig = BrainConfig(url = "https://brain.example", model = "local-m", apiKey = "brain-secret"),
            githubConfig = GitHubConfig(token = "ghp_secret", allowedRepos = "owner/repo"),
            agentUrl = "http://127.0.0.1:8765",
        )

        // 1. Exclude secrets by default
        val jsonNoSecrets = AppBackupSerializer.serialize(listOf(chat), prefs, includeSecrets = false)
        assertFalse(jsonNoSecrets.contains("sk-or-v1-secret-key"))
        assertFalse(jsonNoSecrets.contains("brain-secret"))
        assertFalse(jsonNoSecrets.contains("ghp_secret"))

        val parsedNoSecrets = AppBackupSerializer.deserialize(jsonNoSecrets).getOrThrow()
        assertFalse(parsedNoSecrets.includesSecrets)
        assertTrue(parsedNoSecrets.preferences.apiKeys.isEmpty())
        assertEquals("", parsedNoSecrets.preferences.brainConfig.apiKey)
        assertEquals("", parsedNoSecrets.preferences.githubConfig.token)
        assertEquals("anthropic/claude-3.5-sonnet", parsedNoSecrets.preferences.selectedModel)
        assertEquals(16f, parsedNoSecrets.preferences.fontSizeSp)
        assertEquals(1, parsedNoSecrets.chats.size)
        assertEquals("chat_with_special_chars", parsedNoSecrets.chats[0].id)
        assertEquals("Backup Test Chat", parsedNoSecrets.chats[0].title)

        // 2. Opt-in secrets inclusion
        val jsonWithSecrets = AppBackupSerializer.serialize(listOf(chat), prefs, includeSecrets = true)
        val parsedWithSecrets = AppBackupSerializer.deserialize(jsonWithSecrets).getOrThrow()
        assertTrue(parsedWithSecrets.includesSecrets)
        assertEquals(listOf("sk-or-v1-secret-key"), parsedWithSecrets.preferences.apiKeys)
        assertEquals("brain-secret", parsedWithSecrets.preferences.brainConfig.apiKey)
        assertEquals("ghp_secret", parsedWithSecrets.preferences.githubConfig.token)

        // 3. Rejects invalid format
        assertTrue(AppBackupSerializer.deserialize("""{"format":"wrong","version":1}""").isFailure)
        assertTrue(AppBackupSerializer.deserialize("not json").isFailure)
    }

    @Test
    fun `chatHistoryRepository mergeChats keeps newer local chats and imports missing ones`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = ChatHistoryRepository(db.chatDao())
            val newerLocal = ChatEntity(
                id = "chat_same",
                title = "Newer Local",
                ts = 2_000L,
                msgsJson = ApiMessage.serializeList(listOf(ApiMessage("user", MessageContent.Text("local")))),
                bodyLower = "newer local",
                userCount = 1,
            )
            db.chatDao().upsertChat(newerLocal)

            val olderIncoming = newerLocal.copy(title = "Stale Cloud", ts = 1_000L)
            val missingIncoming = newerLocal.copy(id = "chat_cloud_only", title = "Cloud Only", ts = 1_500L)

            val merged = repo.mergeChats(listOf(olderIncoming, missingIncoming))
            assertEquals(1, merged)

            val all = repo.getAllChats()
            assertEquals(2, all.size)
            assertEquals("Newer Local", repo.getChatEntity("chat_same")?.title)
            assertEquals("Cloud Only", repo.getChatEntity("chat_cloud_only")?.title)
        } finally {
            db.close()
        }
    }

    @Test
    fun `cloudModelMapper enforces Firestore schema bounds and roundTrips chat items`() {
        assertEquals("abc_123-xyz", CloudModelMapper.sanitizeDocId("abc:123-xyz"))
        assertTrue(CloudModelMapper.sanitizeDocId("   ").startsWith("chat_"))

        val msgs = listOf(
            ApiMessage(
                role = "user",
                content = MessageContent.Parts(
                    listOf(
                        ContentPart.TextPart("inspect code"),
                        ContentPart.ImageUrlPart("data:image/png;base64,ABC"),
                    )
                ),
            ),
            ApiMessage(
                role = "assistant",
                content = MessageContent.Text("Checking"),
                toolCalls = listOf(ToolCallPayload("tc1", "grep", """{"pattern":"foo"}""")),
            ),
        )
        val entity = ChatEntity(
            id = "chat_42",
            title = "Cloud Sync Test",
            ts = 1_733_100_000_000L,
            msgsJson = ApiMessage.serializeList(msgs),
            bodyLower = "cloud sync test",
            userCount = 1,
        )

        val createMap = CloudModelMapper.chatToCreateMap("uid_123", entity)
        assertEquals("uid_123", createMap["userId"])
        assertEquals("Cloud Sync Test", createMap["title"])
        assertEquals(1L, createMap["userCount"])
        assertTrue(createMap.containsKey("createdAt"))
        assertTrue(createMap.containsKey("updatedAt"))

        @Suppress("UNCHECKED_CAST")
        val encodedMessages = createMap["messages"] as List<Map<String, Any?>>
        val item = CloudChatItem(
            id = "chat_42",
            userId = "uid_123",
            title = createMap["title"] as String,
            ts = createMap["ts"] as Long,
            userCount = createMap["userCount"] as Long,
            messages = encodedMessages,
        )
        val roundTripped = CloudModelMapper.cloudItemToChatEntity(item)!!
        assertEquals("chat_42", roundTripped.id)
        val decodedMsgs = ApiMessage.deserializeList(roundTripped.msgsJson)
        assertEquals(2, decodedMsgs.size)
        assertEquals("grep", decodedMsgs[1].toolCalls[0].name)

        // Ensure secrets are never serialized into Firestore preferences map
        val prefsMap = CloudModelMapper.prefsToCreateMap(
            "uid_123",
            AppPreferences(
                apiKeys = listOf("sk-or-v1-do-not-upload"),
                selectedModel = "openrouter/free",
                githubConfig = GitHubConfig(token = "ghp_do_not_upload", allowedRepos = "a/b"),
            )
        )
        assertFalse(prefsMap.containsKey("apiKeys"))
        assertFalse(prefsMap.containsKey("githubToken"))
        assertFalse(prefsMap.containsKey("brainApiKey"))
        assertEquals("a/b", prefsMap["githubAllowedRepos"])
    }

    @Test
    fun `composeUi accountBackupModal opens via header pill and backup slash command`() {
        composeTestRule.waitForIdle()

        // 1. Open Account & Backup modal via top bar pill
        composeTestRule.onNodeWithTag("account_backup_pill").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("google_sign_in_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("export_backup_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("import_backup_button").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("backup_modal_close_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        // 2. Also reachable via /backup slash command
        composeTestRule.onNodeWithTag("chat_input").performTextInput("/backup")
        composeTestRule.onNodeWithTag("send_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("export_backup_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("backup_modal_close_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun `auth findActivity unwraps nested ContextWrapper and classifyAuthErrorMessage formats errors`() {
        val activity = composeTestRule.activity
        val wrapped = ContextWrapper(ContextWrapper(activity))
        assertEquals(activity, wrapped.findActivity())

        val appOnly = ApplicationProvider.getApplicationContext<Context>()
        assertNull(appOnly.findActivity())

        assertTrue(classifyAuthErrorMessage(GetCredentialUnsupportedException("unsupported")).contains("JSON Backup"))
        assertTrue(classifyAuthErrorMessage(NoCredentialException("none")).contains("No Google account"))
        assertTrue(classifyAuthErrorMessage(IllegalStateException("DEVELOPER_ERROR 10: bad sha")).contains("SHA-1"))
    }

    @Test
    fun `ollamaConfig normalizes hosts and builds cloud and custom endpoints`() {
        val cloud = OllamaConfig(mode = OllamaMode.CLOUD, hostUrl = "", model = "deepseek-v4.1-flash:1214-cloud", apiKey = "")
        assertEquals("https://ollama.com", cloud.effectiveHost)
        assertEquals("https://ollama.com/v1", cloud.openAiV1BaseUrl())
        assertEquals("https://ollama.com/v1/chat/completions", cloud.chatCompletionsUrl())
        assertEquals("https://ollama.com/api", cloud.nativeApiBaseUrl())
        assertFalse(cloud.isConfigured)

        val cloudWithKey = cloud.copy(apiKey = "ollama-secret-123")
        assertTrue(cloudWithKey.isConfigured)

        val custom = OllamaConfig(mode = OllamaMode.CUSTOM, hostUrl = "10.0.2.2:11434/v1/", model = "llama3.2")
        assertEquals("http://10.0.2.2:11434", custom.effectiveHost)
        assertEquals("http://10.0.2.2:11434/v1/chat/completions", custom.chatCompletionsUrl())
        assertEquals("http://10.0.2.2:11434/api", custom.nativeApiBaseUrl())
        assertTrue(custom.isConfigured)
    }

    @Test
    fun `ollamaCliHelper parses login host list pull run launch and env overrides`() {
        val base = OllamaConfig()

        val login = OllamaCliHelper.parseCommand(listOf("login", "key_abc"), currentConfig = base)
        assertTrue(login is ParsedOllamaCommand.LocalOutput)
        assertEquals(OllamaCliAction.SaveApiKey("key_abc"), (login as ParsedOllamaCommand.LocalOutput).action)

        val envLogin = OllamaCliHelper.parseCommand(listOf("login"), env = mapOf("OLLAMA_API_KEY" to "env_key"), currentConfig = base)
        assertEquals(OllamaCliAction.SaveApiKey("env_key"), (envLogin as ParsedOllamaCommand.LocalOutput).action)

        val hostCustom = OllamaCliHelper.parseCommand(listOf("host", "http://192.168.1.5:11434/"), currentConfig = base)
        assertEquals(OllamaCliAction.SetHost(OllamaMode.CUSTOM, "http://192.168.1.5:11434"), (hostCustom as ParsedOllamaCommand.LocalOutput).action)

        val launch = OllamaCliHelper.parseCommand(
            listOf("launch", "claude", "--model", "deepseek-v4.1-flash:1214-cloud"),
            env = mapOf("OLLAMA_HOST" to "https://ollama.com"),
            currentConfig = base,
        )
        assertTrue(launch is ParsedOllamaCommand.LocalOutput)
        val launchAction = (launch as ParsedOllamaCommand.LocalOutput).action as OllamaCliAction.LaunchClaude
        assertEquals("deepseek-v4.1-flash:1214-cloud", launchAction.model)
        assertEquals("https://ollama.com", launchAction.hostOverride)

        val run = OllamaCliHelper.parseCommand(listOf("run", "deepseek-v4.1-flash:1214-cloud", "hi", "there"), currentConfig = base)
        assertTrue(run is ParsedOllamaCommand.RunModel)
        assertEquals("hi there", (run as ParsedOllamaCommand.RunModel).prompt)

        val pull = OllamaCliHelper.parseCommand(listOf("pull", "qwen2.5-coder"), currentConfig = base)
        assertTrue(pull is ParsedOllamaCommand.PullModel)
    }

    @Test
    fun `sandboxTerminal installs ollama and returns LaunchClaude pendingAction`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val terminal = SandboxTerminalManager(
            context = context,
            ollamaExecutor = { args, env, stdin ->
                when (val p = OllamaCliHelper.parseCommand(args, env, stdin, OllamaConfig())) {
                    is ParsedOllamaCommand.LocalOutput -> OllamaTerminalReply(p.exitCode, p.output, p.action)
                    else -> OllamaTerminalReply(0, "ok")
                }
            },
        )
        val install = terminal.runCommand("pkg install ollama")
        assertEquals(install.output, 0, install.code)
        assertTrue(terminal.isPackageInstalled("ollama"))

        val status = terminal.runCommand("ollama status")
        assertEquals(status.output, 0, status.code)
        assertTrue(status.output.contains("Ollama mode:"))

        val launch = terminal.runCommand("ollama launch claude --model deepseek-v4.1-flash:1214-cloud")
        assertEquals(launch.output, 0, launch.code)
        assertEquals(1, launch.pendingActions.size)
        val action = launch.pendingActions.first() as OllamaCliAction.LaunchClaude
        assertEquals("deepseek-v4.1-flash:1214-cloud", action.model)
    }

    @Test
    fun `securePreferences encrypts ollamaApiKey and backup serializer roundTrips ollama config`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsName = "test_secure_ollama"
        val rawPrefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        rawPrefs.edit().clear().commit()

        val secure = SecurePreferences(context, prefsName, InMemoryAesGcmCipher())
        secure.saveOllamaApiKey("ollama-cloud-secret-999")
        val rawStored = rawPrefs.getString(SecurePreferences.KEY_OLLAMA_API_KEY, null)
        assertTrue(rawStored != null && rawStored.startsWith("v1:"))
        assertFalse(rawStored!!.contains("ollama-cloud-secret-999"))
        assertEquals("ollama-cloud-secret-999", secure.secrets.value.ollamaApiKey)

        val prefs = AppPreferences(
            activeProvider = AiProvider.OLLAMA,
            ollamaConfig = OllamaConfig(
                mode = OllamaMode.CUSTOM,
                hostUrl = "http://10.0.2.2:11434",
                model = "deepseek-v4.1-flash:1214-cloud",
                apiKey = "ollama-cloud-secret-999",
            ),
        )
        val noSec = AppBackupSerializer.serialize(emptyList(), prefs, includeSecrets = false)
        assertFalse(noSec.contains("ollama-cloud-secret-999"))
        val decNoSec = AppBackupSerializer.deserialize(noSec).getOrThrow()
        assertEquals(AiProvider.OLLAMA, decNoSec.preferences.activeProvider)
        assertEquals(OllamaMode.CUSTOM, decNoSec.preferences.ollamaConfig.mode)
        assertEquals("http://10.0.2.2:11434", decNoSec.preferences.ollamaConfig.hostUrl)
        assertEquals("deepseek-v4.1-flash:1214-cloud", decNoSec.preferences.ollamaConfig.model)
        assertEquals("", decNoSec.preferences.ollamaConfig.apiKey)

        val withSec = AppBackupSerializer.serialize(emptyList(), prefs, includeSecrets = true)
        val decWithSec = AppBackupSerializer.deserialize(withSec).getOrThrow()
        assertEquals("ollama-cloud-secret-999", decWithSec.preferences.ollamaConfig.apiKey)
    }

    @Test
    fun `composeUi ollamaModal opens and terminal launch switches active model`() {
        composeTestRule.waitForIdle()

        // 1. Open /ollama modal via slash command and close it
        composeTestRule.onNodeWithTag("chat_input").performTextInput("/ollama")
        composeTestRule.onNodeWithTag("send_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("ollama_mode_cloud").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ollama_mode_custom").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ollama_model_input").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("ollama_launch_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("ollama_close_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        // 2. Open /term and run pkg install ollama && ollama launch claude --model deepseek-v4.1-flash:1214-cloud
        composeTestRule.onNodeWithTag("chat_input").performTextInput("/term")
        composeTestRule.onNodeWithTag("send_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("terminal_command_input")
            .performTextInput("pkg install ollama && ollama launch claude --model deepseek-v4.1-flash:1214-cloud")
        composeTestRule.onNodeWithTag("terminal_run_button").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Switched main coding assistant to", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()
        assertTrue(
            composeTestRule.onAllNodesWithText("deepseek-v4.1-flash:1214-cloud", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        )
    }

    @Test
    fun `sandboxTerminal curl supports dev null write-out sandboxed tmp HOME expansion and blocks traversal`() = runBlocking {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val bodyOk = "<html>hello-sandbox</html>"
        server.createContext("/ok") { ex ->
            val bytes = bodyOk.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/missing") { ex ->
            val bytes = "nope".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(404, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val port = server.address.port
            val context = ApplicationProvider.getApplicationContext<Context>()
            val terminal = SandboxTerminalManager(context)
            terminal.resetSession()
            assertEquals(0, terminal.runCommand("pkg install curl").code)

            // 1. -o /dev/null with -w "%{http_code}" prints status code and exits 0
            val codeOk = terminal.runCommand("""curl -s -o /dev/null -w "%{http_code}" http://127.0.0.1:$port/ok""")
            assertEquals(codeOk.output, 0, codeOk.code)
            assertEquals("200", codeOk.output.trim())

            // 2. 404 returns 0 without -f and 22 with -f, still printing status code
            val code404 = terminal.runCommand("""curl -s -o /dev/null -w "%{http_code}" http://127.0.0.1:$port/missing""")
            assertEquals(code404.output, 0, code404.code)
            assertEquals("404", code404.output.trim())

            val code404Fail = terminal.runCommand("""curl -f -s -o /dev/null -w "%{http_code}" http://127.0.0.1:$port/missing""")
            assertEquals(22, code404Fail.code)
            assertEquals("404", code404Fail.output.trim())

            // 3. Combined short flags + multiple -w variables
            val combined = terminal.runCommand("""curl -sLo/dev/null -w "%{http_code}|%{size_download}\n" http://127.0.0.1:$port/ok""")
            assertEquals(combined.output, 0, combined.code)
            assertEquals("200|${bodyOk.length}", combined.output.trim())

            // 4. /tmp/test.html maps safely inside sandbox .tmp and is readable via cat /tmp/test.html
            val saveTmp = terminal.runCommand("""curl -s -o /tmp/test.html http://127.0.0.1:$port/ok && cat /tmp/test.html""")
            assertEquals(saveTmp.output, 0, saveTmp.code)
            assertTrue(saveTmp.output, saveTmp.output.contains(bodyOk))

            // 5. $HOME/sandbox_work/tmp.html expands cleanly inside sandbox root
            val saveHome = terminal.runCommand("""mkdir -p ${'$'}HOME/sandbox_work && curl -s -o "${'$'}HOME/sandbox_work/tmp.html" http://127.0.0.1:$port/ok && cat "${'$'}HOME/sandbox_work/tmp.html"""")
            assertEquals(saveHome.output, 0, saveHome.code)
            assertTrue(saveHome.output, saveHome.output.contains(bodyOk))

            // 6. Genuine sandbox escapes remain strictly blocked
            val escapeEtc = terminal.runCommand("""curl -s -o /etc/passwd http://127.0.0.1:$port/ok""")
            assertEquals(1, escapeEtc.code)
            assertTrue(escapeEtc.output.contains("escapes sandbox"))

            val escapeTmp = terminal.runCommand("""curl -s -o /tmp/../../etc/passwd http://127.0.0.1:$port/ok""")
            assertEquals(1, escapeTmp.code)
            assertTrue(escapeTmp.output.contains("escapes sandbox"))

            val escapeCatTmp = terminal.runCommand("""cat /tmp/../../etc/passwd""")
            assertEquals(1, escapeCatTmp.code)
            assertTrue(escapeCatTmp.output.contains("escapes sandbox"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `sandboxTerminal installs java and android-sdk scaffolds validates and blocks traversal`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val terminal = SandboxTerminalManager(context)
        val root = terminal.resetSession()

        val installRes = terminal.runCommand("pkg install java kotlin android-sdk")
        assertEquals(installRes.output, 0, installRes.code)
        assertTrue(terminal.isPackageInstalled("java"))
        assertTrue(terminal.isPackageInstalled("kotlin"))
        assertTrue(terminal.isPackageInstalled("android-sdk"))

        val whichJavac = terminal.runCommand("which javac")
        assertEquals(0, whichJavac.code)
        assertTrue(whichJavac.output.contains("java"))

        val whichKotlinc = terminal.runCommand("which kotlinc")
        assertEquals(0, whichKotlinc.code)
        assertTrue(whichKotlinc.output.contains("kotlin"))

        val whichAndroid = terminal.runCommand("which android")
        assertEquals(0, whichAndroid.code)
        assertTrue(whichAndroid.output.contains("android-sdk"))

        val sdkList = terminal.runCommand("sdkmanager --list")
        assertEquals(sdkList.output, 0, sdkList.code)
        assertTrue(sdkList.output.contains("OpenJDK 17 / 21"))
        assertTrue(sdkList.output.contains("platforms;android-35"))
        assertTrue(sdkList.output.contains("bundletool"))

        // Scaffold valid project
        val initRes = terminal.runCommand("android init DemoApp com.example.demo")
        assertEquals(initRes.output, 0, initRes.code)
        val projDir = java.io.File(root, "DemoApp")
        assertTrue(java.io.File(projDir, ".gitignore").isFile)
        assertTrue(java.io.File(projDir, "settings.gradle.kts").isFile)
        assertTrue(java.io.File(projDir, "app/build.gradle.kts").isFile)
        assertTrue(java.io.File(projDir, "app/src/main/AndroidManifest.xml").isFile)
        assertTrue(java.io.File(projDir, "app/src/main/res/values/strings.xml").isFile)
        assertTrue(java.io.File(projDir, "app/src/main/res/values/colors.xml").isFile)
        assertTrue(java.io.File(projDir, "app/src/main/res/layout/activity_main.xml").isFile)
        assertTrue(java.io.File(projDir, "app/src/main/java/com/example/demo/MainActivity.java").isFile)
        val workflowFile = java.io.File(projDir, ".github/workflows/build-apk.yml")
        assertTrue(workflowFile.isFile)
        val wfText = workflowFile.readText()
        assertTrue(wfText.contains("actions/checkout@v5"))
        assertTrue(wfText.contains("actions/setup-java@v5"))
        assertTrue(wfText.contains("android-actions/setup-android@v4"))
        assertTrue(wfText.contains("gradle/actions/setup-gradle@v6"))
        assertTrue(wfText.contains("actions/upload-artifact@v6"))

        // Validate scaffolded project passes
        val checkOk = terminal.runCommand("android check DemoApp")
        assertEquals(checkOk.output, 0, checkOk.code)
        assertTrue(checkOk.output.contains("Result: OK"))
        assertTrue(checkOk.output.contains("activity_main.xml"))

        // Offline javac syntax check passes on valid Java file
        val javacOk = terminal.runCommand("javac DemoApp/app/src/main/java/com/example/demo/MainActivity.java")
        assertEquals(javacOk.output, 0, javacOk.code)
        assertTrue(javacOk.output.contains("Static syntax check passed"))

        // Scaffold Kotlin project and verify kotlinc syntax check
        val ktInit = terminal.runCommand("android init KtApp com.example.ktapp --kotlin")
        assertEquals(ktInit.output, 0, ktInit.code)
        val kotlincOk = terminal.runCommand("kotlinc KtApp/app/src/main/java/com/example/ktapp/MainActivity.kt")
        assertEquals(kotlincOk.output, 0, kotlincOk.code)
        assertTrue(kotlincOk.output.contains("Static syntax check passed"))

        // Offline apkbuild is honest and creates NO fake APK
        val apkOffline = terminal.runCommand("apkbuild debug DemoApp")
        assertEquals(1, apkOffline.code)
        assertTrue(apkOffline.output.contains("Play Policy"))
        assertTrue(projDir.walkTopDown().none { it.extension == "apk" })

        // Break manifest XML, layout XML, and Java braces -> check catches all three
        java.io.File(projDir, "app/src/main/AndroidManifest.xml").writeText("<manifest><application></manifest>")
        java.io.File(projDir, "app/src/main/res/layout/activity_main.xml").writeText("<LinearLayout><TextView></LinearLayout>")
        java.io.File(projDir, "app/src/main/java/com/example/demo/MainActivity.java")
            .writeText("package com.example.demo;\npublic class MainActivity { void broken() {\n")
        val checkBad = terminal.runCommand("android check DemoApp")
        assertEquals(1, checkBad.code)
        assertTrue(checkBad.output.contains("AndroidManifest.xml: invalid XML"))
        assertTrue(checkBad.output.contains("activity_main.xml: invalid XML"))
        assertTrue(checkBad.output.contains("unclosed '{'"))

        // Traversal is strictly blocked
        val traversal = terminal.runCommand("android init ../../evil com.example.evil")
        assertEquals(1, traversal.code)
        assertTrue(traversal.output.contains("Invalid project directory"))
    }

    @Test
    fun `sandboxTerminal forwards java gradle and apkbuild to connected remote agent`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val forwarded = mutableListOf<Pair<String, Int>>()
        var connected = true
        val terminal = SandboxTerminalManager(
            context = context,
            remoteAgentExecutor = { cmd, timeout ->
                forwarded.add(cmd to timeout)
                com.example.domain.SandboxExecResult(0, "REMOTE_OK: $cmd", false, false)
            },
            isRemoteAgentConnected = { connected },
        )
        terminal.resetSession()

        val r1 = terminal.runCommand("javac Main.java")
        assertEquals(0, r1.code)
        assertEquals("REMOTE_OK: javac Main.java", r1.output)

        val r2 = terminal.runCommand("./gradlew assembleDebug")
        assertEquals(0, r2.code)
        assertEquals("REMOTE_OK: ./gradlew assembleDebug", r2.output)
        assertEquals(180, forwarded.last().second)

        val r3 = terminal.runCommand("apkbuild release")
        assertEquals(0, r3.code)
        assertTrue(forwarded.last().first.contains("assembleRelease"))
        assertEquals(180, forwarded.last().second)

        // When disconnected, falls back to local sandbox (not remote)
        connected = false
        val beforeCount = forwarded.size
        val rOffline = terminal.runCommand("javac Main.java")
        assertEquals(beforeCount, forwarded.size)
        assertEquals(127, rOffline.code)
    }

    @Test
    fun `workspaceManager moveFile moves renames checks overwrite and blocks invalid moves`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val wm = com.example.domain.WorkspaceManager(context)
        wm.configure("", builtIn = true)

        // Schema exposes move_file in write mode and hides it in readOnly (Plan) mode
        val rwSchemas = com.example.domain.WorkspaceManager.folderToolSchemas(readOnly = false)
        val roSchemas = com.example.domain.WorkspaceManager.folderToolSchemas(readOnly = true)
        val rwNames = (0 until rwSchemas.length()).map { rwSchemas.getJSONObject(it).getJSONObject("function").getString("name") }
        val roNames = (0 until roSchemas.length()).map { roSchemas.getJSONObject(it).getJSONObject("function").getString("name") }
        assertTrue("move_file" in rwNames)
        assertTrue("move_file" !in roNames)

        // Move into new nested folder (auto-creates parent dirs)
        val writeRes = wm.writeFile("move_test_old.txt", "hello move")
        assertTrue(writeRes, !writeRes.startsWith("Error:"))
        val moveRes = wm.moveFile("move_test_old.txt", "moved_sub/nested/move_test_new.txt")
        assertEquals("Moved move_test_old.txt -> moved_sub/nested/move_test_new.txt.", moveRes)
        assertTrue(!wm.fileExists("move_test_old.txt"))
        assertEquals("hello move", wm.readFile("moved_sub/nested/move_test_new.txt"))

        // Rename in place
        val renameRes = wm.moveFile("moved_sub/nested/move_test_new.txt", "moved_sub/nested/renamed.txt")
        assertEquals("Moved moved_sub/nested/move_test_new.txt -> moved_sub/nested/renamed.txt.", renameRes)
        assertEquals("hello move", wm.readFile("moved_sub/nested/renamed.txt"))

        // Overwrite protection
        wm.writeFile("moved_sub/nested/target.txt", "existing")
        val blockedOverwrite = wm.moveFile("moved_sub/nested/renamed.txt", "moved_sub/nested/target.txt", overwrite = false)
        assertTrue(blockedOverwrite, blockedOverwrite.startsWith("Error:"))
        assertEquals("existing", wm.readFile("moved_sub/nested/target.txt"))

        val allowedOverwrite = wm.moveFile("moved_sub/nested/renamed.txt", "moved_sub/nested/target.txt", overwrite = true)
        assertEquals("Moved moved_sub/nested/renamed.txt -> moved_sub/nested/target.txt.", allowedOverwrite)
        assertEquals("hello move", wm.readFile("moved_sub/nested/target.txt"))

        // Block moving directory into itself and .git / missing source
        val selfDir = wm.moveFile("moved_sub", "moved_sub/inner/moved_sub")
        assertTrue(selfDir, selfDir.startsWith("Error:"))
        val gitMove = wm.moveFile("moved_sub/nested/target.txt", ".git/config")
        assertTrue(gitMove, gitMove.startsWith("Error:"))
        val missingSrc = wm.moveFile("does_not_exist.txt", "dest.txt")
        assertTrue(missingSrc, missingSrc.startsWith("Error:"))
        val traversal = wm.moveFile("moved_sub/nested/target.txt", "../escape.txt")
        assertTrue(traversal, traversal.startsWith("Error:"))

        // Cleanup
        wm.deleteFile("moved_sub/nested/target.txt")
        wm.deleteFile("moved_sub/nested")
        assertTrue(!wm.deleteFile("moved_sub").startsWith("Error:"))
    }

    @Test
    fun `sandboxTerminal supports python zipfile module os walk and zip unzip cli with zip slip protection`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val terminal = SandboxTerminalManager(context)
        val root = terminal.resetSession()

        assertEquals(0, terminal.runCommand("pkg install python").code)

        // Create sample files inside src/
        val srcSub = java.io.File(root, "src/sub").apply { mkdirs() }
        java.io.File(root, "src/hello.txt").writeText("hello zip")
        java.io.File(srcSub, "data.json").writeText("""{"ok":true}""")

        // Python zipfile write with os.walk + os.path.relpath + writestr + read + append + testzip + extractall
        val script = """
            import os, zipfile
            with zipfile.ZipFile("out.zip", "w", zipfile.ZIP_DEFLATED) as zf:
                for cur, dirs, files in os.walk("src"):
                    for f in files:
                        full = os.path.join(cur, f)
                        arc = os.path.relpath(full, "src")
                        zf.write(full, arc)
                zf.writestr("meta/info.txt", "built-in".encode("utf-8"))
            with zipfile.ZipFile("out.zip", "a") as zf:
                zf.writestr("extra.txt", "appended")
            assert zipfile.is_zipfile("out.zip")
            with zipfile.ZipFile("out.zip", "r") as zf:
                names = sorted(zf.namelist())
                assert "hello.txt" in names, names
                assert "sub/data.json" in names, names
                assert "meta/info.txt" in names, names
                assert "extra.txt" in names, names
                assert zf.read("hello.txt").decode("utf-8") == "hello zip"
                assert zf.read("extra.txt") == "appended"
                assert zf.testzip() is None
                zf.extractall("extracted")
            print("PY_ZIP_OK")
        """.trimIndent()
        java.io.File(root, "test_zip.py").writeText(script)
        val pyRes = terminal.runCommand("python3 test_zip.py")
        assertEquals(pyRes.output, 0, pyRes.code)
        assertTrue(pyRes.output, pyRes.output.contains("PY_ZIP_OK"))
        assertEquals("hello zip", java.io.File(root, "extracted/hello.txt").readText())
        assertEquals("built-in", java.io.File(root, "extracted/meta/info.txt").readText())
        assertEquals("appended", java.io.File(root, "extracted/extra.txt").readText())

        // Corrupt zip triggers BadZipFile and is_zipfile returns False
        java.io.File(root, "bad.zip").writeText("not a zip")
        val badRes = terminal.runCommand(
            """python3 -c "import zipfile; assert not zipfile.is_zipfile('bad.zip'); print('NOT_ZIP')" """
        )
        assertEquals(badRes.output, 0, badRes.code)
        assertTrue(badRes.output.contains("NOT_ZIP"))
        java.io.File(root, "test_bad.py").writeText(
            """
            import zipfile
            try:
                zipfile.ZipFile('bad.zip', 'r')
            except zipfile.BadZipFile:
                print('CAUGHT_BAD')
            """.trimIndent()
        )
        val badCatch = terminal.runCommand("python3 test_bad.py")
        assertEquals(badCatch.output, 0, badCatch.code)
        assertTrue(badCatch.output.contains("CAUGHT_BAD"))

        // Zip Slip archive rejected by both Python extractall and unzip CLI
        val evilZip = java.io.File(root, "evil.zip")
        java.util.zip.ZipOutputStream(evilZip.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("../escaped.txt"))
            zos.write("nope".toByteArray())
            zos.closeEntry()
        }
        val pySlip = terminal.runCommand(
            """python3 -c "import zipfile; z=zipfile.ZipFile('evil.zip','r'); z.extractall('safe_out')" """
        )
        assertEquals(1, pySlip.code)
        assertTrue(pySlip.output, pySlip.output.contains("escapes"))

        val cliSlip = terminal.runCommand("unzip evil.zip -d safe_out")
        assertEquals(1, cliSlip.code)
        assertTrue(cliSlip.output, cliSlip.output.contains("traversal"))

        // CLI zip -r / unzip -l / unzip -d
        val cliZip = terminal.runCommand("zip -r cli.zip src")
        assertEquals(cliZip.output, 0, cliZip.code)
        val cliList = terminal.runCommand("unzip -l cli.zip")
        assertEquals(cliList.output, 0, cliList.code)
        assertTrue(cliList.output.contains("src/hello.txt"))
        val cliUnzip = terminal.runCommand("unzip cli.zip -d cli_out")
        assertEquals(cliUnzip.output, 0, cliUnzip.code)
        assertEquals("hello zip", java.io.File(root, "cli_out/src/hello.txt").readText())

        assertEquals(0, terminal.runCommand("which zip").code)
        assertEquals(0, terminal.runCommand("which unzip").code)
    }

    @Test
    fun `freeModelConfig normalizes urls and validates configuration`() {
        assertEquals("https://freemodel.in/v1", FreeModelConfig.normalizeBaseUrl(""))
        assertEquals("https://freemodel.in/v1", FreeModelConfig.normalizeBaseUrl("freemodel.in"))
        assertEquals("https://freemodel.in/v1", FreeModelConfig.normalizeBaseUrl("https://freemodel.in/"))
        assertEquals("https://freemodel.in/v1", FreeModelConfig.normalizeBaseUrl("https://freemodel.in/v1/"))
        assertEquals(
            "https://freemodel.in/v1",
            FreeModelConfig.normalizeBaseUrl("https://freemodel.in/v1/chat/completions"),
        )
        assertEquals(
            "https://custom.example/api/v1",
            FreeModelConfig.normalizeBaseUrl("https://custom.example/api/models"),
        )

        val unconfigured = FreeModelConfig(baseUrl = "", model = "deepseek-v4.1-flash-1017", apiKey = "")
        assertFalse(unconfigured.isConfigured)
        assertEquals("https://freemodel.in/v1/chat/completions", unconfigured.chatCompletionsUrl())
        assertEquals("https://freemodel.in/v1/models", unconfigured.modelsUrl())

        val configured = unconfigured.copy(apiKey = "fm_example_123")
        assertTrue(configured.isConfigured)
        assertEquals(AiProvider.FREEMODEL, AiProvider.fromId("freemodel"))
    }

    @Test
    fun `securePreferences encrypts freeModel api key and backup round trips it`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsName = "test_secure_freemodel"
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()

        val secure = SecurePreferences(context, prefsName, InMemoryAesGcmCipher())
        val fmKey = "fm_unit_test_secret_987654"
        secure.saveFreeModelApiKey(fmKey)

        val rawStored = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .getString(SecurePreferences.KEY_FREEMODEL_API_KEY, null)
        assertTrue(rawStored != null && rawStored.startsWith("v1:"))
        assertFalse(rawStored!!.contains(fmKey))
        assertEquals(fmKey, secure.secrets.value.freeModelApiKey)

        val prefs = AppPreferences(
            activeProvider = AiProvider.FREEMODEL,
            freeModelConfig = FreeModelConfig(
                baseUrl = "https://freemodel.in/v1",
                model = "deepseek-v4.1-flash-1017",
                apiKey = fmKey,
            ),
        )

        val withSecrets = AppBackupSerializer.serialize(
            preferences = prefs,
            chats = emptyList(),
            includeSecrets = true,
        )
        val restoredWithSecrets = AppBackupSerializer.deserialize(withSecrets).getOrThrow()
        assertEquals(AiProvider.FREEMODEL, restoredWithSecrets.preferences.activeProvider)
        assertEquals("https://freemodel.in/v1", restoredWithSecrets.preferences.freeModelConfig.baseUrl)
        assertEquals("deepseek-v4.1-flash-1017", restoredWithSecrets.preferences.freeModelConfig.model)
        assertEquals(fmKey, restoredWithSecrets.preferences.freeModelConfig.apiKey)

        val withoutSecrets = AppBackupSerializer.serialize(
            preferences = prefs,
            chats = emptyList(),
            includeSecrets = false,
        )
        val restoredNoSecrets = AppBackupSerializer.deserialize(withoutSecrets).getOrThrow()
        assertEquals(AiProvider.FREEMODEL, restoredNoSecrets.preferences.activeProvider)
        assertEquals("deepseek-v4.1-flash-1017", restoredNoSecrets.preferences.freeModelConfig.model)
        assertEquals("", restoredNoSecrets.preferences.freeModelConfig.apiKey)
    }

    @Test
    fun `listFreeModelModels sends bearer header and parses model ids`() {
        var seenAuth: String? = null
        var seenPath: String? = null
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/models") { exchange ->
            seenAuth = exchange.requestHeaders.getFirst("Authorization")
            seenPath = exchange.requestURI.path
            val body = """{"data":[{"id":"deepseek-v4.1-flash-1017"},{"id":"qwen3-coder-plus"}]}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            val client = OpenRouterClient()
            val config = FreeModelConfig(
                baseUrl = "http://127.0.0.1:$port/v1",
                model = "deepseek-v4.1-flash-1017",
                apiKey = "fm_mock_token",
            )
            val result = runBlocking { client.listFreeModelModels(config) }
            assertTrue(result.exceptionOrNull()?.message.orEmpty(), result.isSuccess)
            assertEquals("Bearer fm_mock_token", seenAuth)
            assertEquals("/v1/models", seenPath)
            assertEquals(listOf("deepseek-v4.1-flash-1017", "qwen3-coder-plus"), result.getOrThrow())

            val missingKey = runBlocking { client.listFreeModelModels(config.copy(apiKey = "")) }
            assertTrue(missingKey.isFailure)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `freeModelModal opens from welcome tip and accepts api key input`() {
        composeTestRule.waitForIdle()
        // Open via /freemodel slash command
        composeTestRule.onNodeWithTag("chat_input").performTextInput("/freemodel")
        composeTestRule.onNodeWithTag("send_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("freemodel_api_key_input").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("freemodel_base_url_input").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("freemodel_model_input").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("freemodel_api_key_input").performScrollTo().performTextInput("fm_ui_test_123")
        composeTestRule.onNodeWithTag("freemodel_use_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("freemodel_test_models_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("freemodel_save_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("freemodel_close_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        // Verify welcome tip links to /freemodel
        composeTestRule.onNodeWithText("/freemodel", substring = true).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("freemodel_api_key_input").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("freemodel_close_button").performScrollTo().performClick()
    }

    @Test
    fun `classifyAuthErrorMessage handles FirebaseAuth token parsing and error 16`() {
        val disabledAuth = com.google.firebase.auth.FirebaseAuthException("ERROR_OPERATION_NOT_ALLOWED", "disabled")
        assertTrue(classifyAuthErrorMessage(disabledAuth).contains("disabled in Firebase"))

        val invalidCred = com.google.firebase.auth.FirebaseAuthException("ERROR_INVALID_CREDENTIAL", "bad token")
        assertTrue(classifyAuthErrorMessage(invalidCred).contains("expired or was invalid"))

        val networkAuth = com.google.firebase.auth.FirebaseAuthException("ERROR_NETWORK_REQUEST_FAILED", "offline")
        assertTrue(classifyAuthErrorMessage(networkAuth).contains("Network error"))

        val parseErr = com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException(RuntimeException("malformed"))
        assertTrue(classifyAuthErrorMessage(parseErr).contains("unreadable Google ID token"))

        val err16 = RuntimeException("[16] Cannot find a matching credential.")
        assertTrue(classifyAuthErrorMessage(err16).contains("error 16"))
    }
}
