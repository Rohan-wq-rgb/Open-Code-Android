const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

function sampleChatCreatePayload(uid) {
  const now = new Date(Date.now() - 1000);
  return {
    userId: uid,
    title: "Debug Python re module",
    ts: Date.now(),
    userCount: 2,
    messages: [
      { role: "user", text: "Fix import re" },
      { role: "assistant", text: "Added re to PythonStdlib.kt" },
    ],
    createdAt: now,
    updatedAt: now,
  };
}

function samplePrefsCreatePayload(uid) {
  const now = new Date(Date.now() - 1000);
  return {
    userId: uid,
    selectedModel: "openrouter/free",
    customModel: "",
    freeModelsOnly: true,
    fontSizeSp: 14.0,
    confirmWrites: true,
    brainUrl: "",
    brainModel: "",
    githubAllowedRepos: "",
    agentUrl: "http://10.0.2.2:8765",
    createdAt: now,
    updatedAt: now,
  };
}

test("Unauthenticated users cannot read or write profiles, chats, or settings", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("chats").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("settings").doc("app").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_1").set(sampleChatCreatePayload(ALICE_UID))
  );
});

test("Owner can create, update, list, and delete synced chats; rejects ghost fields & immutable mutations", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const chatRef = aliceDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_1");

  // Create succeeds
  await assertSucceeds(chatRef.set(sampleChatCreatePayload(ALICE_UID)));

  // Partial update succeeds while preserving createdAt and userId
  await assertSucceeds(
    chatRef.update({
      title: "Debug Python re module (resolved)",
      ts: Date.now(),
      userCount: 3,
      messages: [
        { role: "user", text: "Fix import re" },
        { role: "assistant", text: "Resolved!" },
      ],
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // List query matching Kotlin CloudBackupRepository succeeds (even on empty or populated subcollection)
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("chats").get());

  // Reject immutable createdAt mutation
  await assertFails(
    chatRef.update({
      createdAt: new Date(Date.now() - 200),
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Reject ghost field ("id" or extra admin flag)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_2").set({
      ...sampleChatCreatePayload(ALICE_UID),
      id: "chat_2",
    })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("chats").doc("chat_future").set({
      ...sampleChatCreatePayload(ALICE_UID),
      createdAt: new Date(Date.now() + 60000),
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Delete succeeds
  await assertSucceeds(chatRef.delete());
});

test("Owner can create and update profile & non-secret preferences; rejects invalid bounds", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 1000);

  const profileRef = aliceDb.collection("users").doc(ALICE_UID);
  await assertSucceeds(
    profileRef.set({
      userId: ALICE_UID,
      displayName: "Rohan",
      email: "rohan@example.com",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    profileRef.update({
      displayName: "Rohan Mondal",
      email: "rohan@example.com",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  const prefsRef = aliceDb.collection("users").doc(ALICE_UID).collection("settings").doc("app");
  await assertSucceeds(prefsRef.set(samplePrefsCreatePayload(ALICE_UID)));
  await assertSucceeds(
    prefsRef.update({
      selectedModel: "deepseek/deepseek-r1:free",
      fontSizeSp: 16.0,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject out-of-range fontSizeSp
  await assertFails(
    prefsRef.update({
      fontSizeSp: 99.0,
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Cross-user isolation: Bob cannot read, list, create, update, or delete Alice's data", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.firestore();
    await adminDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      email: "alice@example.com",
      createdAt: new Date(Date.now() - 5000),
      updatedAt: new Date(Date.now() - 5000),
    });
    await adminDb.collection("users").doc(ALICE_UID).collection("chats").doc("alice_chat").set(
      sampleChatCreatePayload(ALICE_UID)
    );
    await adminDb.collection("users").doc(ALICE_UID).collection("settings").doc("app").set(
      samplePrefsCreatePayload(ALICE_UID)
    );
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("chats").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("chats").doc("alice_chat").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("settings").doc("app").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("chats").doc("alice_chat").update({
      title: "Hijacked",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("chats").doc("alice_chat").delete());
});
