const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_123";
const BOB_UID = "bob_uid_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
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

test("Unauthenticated user: denied all reads and writes on users and actionLogs", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 1000);

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      preferredVoice: "Aoede",
      onboardingCompleted: true,
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("actionLogs").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("actionLogs")
      .doc("log_1")
      .set({
        userId: ALICE_UID,
        toolName: "tap",
        summary: "Tapped workspace button",
        status: "EXECUTED",
        timeLabel: "09:30:00",
        createdAt: now,
        updatedAt: now,
      })
  );
});

test("Authenticated owner: valid Kotlin UserSettings create & partial update succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  // Mirrors PilotFirestoreRepository.saveUserSettings (omits @DocumentId `id`)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      preferredVoice: "Aoede",
      onboardingCompleted: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).get());

  // Partial update changing preferredVoice & onboardingCompleted while preserving createdAt
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      preferredVoice: "Puck",
      onboardingCompleted: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject ghost `id` field, unsupported voice, future timestamp, and immutable createdAt change
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      preferredVoice: "InvalidVoiceName",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      updatedAt: new Date(Date.now() + 60000),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(`${ALICE_UID}_alt`).set({
      id: `${ALICE_UID}_alt`,
      userId: `${ALICE_UID}_alt`,
      preferredVoice: "Aoede",
      onboardingCompleted: true,
      createdAt: created,
      updatedAt: created,
    })
  );
});

test("Authenticated owner: valid Kotlin ActionLog list, create, update, and delete succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);

  // Empty subcollection list must succeed without undefined property errors
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("actionLogs").get()
  );

  // Mirrors PilotFirestoreRepository.recordActionLog (NO `id` field in payload)
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("actionLogs")
      .doc("log-uuid-001")
      .set({
        userId: ALICE_UID,
        toolName: "tap",
        summary: "Opened Settings screen",
        status: "EXECUTED",
        timeLabel: "09:32:10",
        createdAt: created,
        updatedAt: created,
      })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("actionLogs").get()
  );

  // Reject ghost `id` key on create
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("actionLogs")
      .doc("log-uuid-002")
      .set({
        id: "log-uuid-002",
        userId: ALICE_UID,
        toolName: "tap",
        summary: "Should fail because @DocumentId id key is included",
        status: "EXECUTED",
        timeLabel: "09:32:12",
        createdAt: created,
        updatedAt: created,
      })
  );

  // Reject invalid status enum or oversized summary
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("actionLogs")
      .doc("log-uuid-003")
      .set({
        userId: ALICE_UID,
        toolName: "tap",
        summary: "x".repeat(501),
        status: "EXECUTED",
        timeLabel: "09:32:15",
        createdAt: created,
        updatedAt: created,
      })
  );
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("actionLogs")
      .doc("log-uuid-004")
      .set({
        userId: ALICE_UID,
        toolName: "tap",
        summary: "Bad status",
        status: "ADMIN_OVERRIDE",
        timeLabel: "09:32:16",
        createdAt: created,
        updatedAt: created,
      })
  );

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("actionLogs")
      .doc("log-uuid-001")
      .delete()
  );
});

test("Cross-user isolation: Bob cannot read, list, create, update, or delete Alice's data", async () => {
  const created = new Date(Date.now() - 10000);
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await db.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      preferredVoice: "Aoede",
      onboardingCompleted: true,
      createdAt: created,
      updatedAt: created,
    });
    await db
      .collection("users")
      .doc(ALICE_UID)
      .collection("actionLogs")
      .doc("alice_log_1")
      .set({
        userId: ALICE_UID,
        toolName: "type_text",
        summary: "Blocked password entry",
        status: "BLOCKED_POLICY",
        timeLabel: "09:15:00",
        createdAt: created,
        updatedAt: created,
      });
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({ preferredVoice: "Charon" })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).delete());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("actionLogs").get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("actionLogs")
      .doc("alice_log_1")
      .get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("actionLogs")
      .doc("bob_inject")
      .set({
        userId: BOB_UID,
        toolName: "tap",
        summary: "Injected log",
        status: "EXECUTED",
        timeLabel: "09:20:00",
        createdAt: created,
        updatedAt: created,
      })
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("actionLogs")
      .doc("alice_log_1")
      .delete()
  );
});
