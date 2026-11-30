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

function buildValidLog(userId) {
  const now = new Date();
  return {
    userId,
    title: "Pinhole IR Reflection near Smoke Detector",
    detectionType: "OPTICAL_IR",
    threatLevel: "HIGH",
    status: "ACTIVE",
    roomLocation: "Master Bedroom Ceiling",
    sensorSummary: "IR hotspot luminance 98% at (0.42, 0.31)",
    aiAnalysis: "Sub-millimeter circular aperture detected inside housing.",
    confidenceScore: 92,
    peakMagnitudeUt: 88.5,
    signalStrengthDbm: -45,
    macOrBssid: "A4:CF:12:9E:88:01",
    notes: "Inspect physical casing carefully.",
    createdAt: now,
    updatedAt: now,
  };
}

test("Unauthenticated user: cannot read or create scan_logs", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("scan_logs").get()
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("scan_logs").doc("log_1").set(buildValidLog(ALICE_UID))
  );
});

test("Authenticated user: can create and read their own scan_log", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const docRef = aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs").doc("log_1");
  await assertSucceeds(docRef.set(buildValidLog(ALICE_UID)));
  await assertSucceeds(docRef.get());
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs").get()
  );

  // Proximity & Ultrasonic Sonar detectionType is accepted
  const proxRef = aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs").doc("log_prox_1");
  await assertSucceeds(
    proxRef.set({
      ...buildValidLog(ALICE_UID),
      title: "Ultrasonic Cavity & Lux Fluctuation",
      detectionType: "PROXIMITY_SONAR",
    })
  );
});

test("Authenticated user: cannot read or write another user's scan_log", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context
      .firestore()
      .collection("users")
      .doc(BOB_UID)
      .collection("scan_logs")
      .doc("bob_log")
      .set(buildValidLog(BOB_UID));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("scan_logs").doc("bob_log").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("scan_logs").doc("bob_log").delete()
  );
});

test("Shadow Update & Value Poisoning: rejects ghost fields and invalid enums", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const docRef = aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs").doc("log_1");
  await assertSucceeds(docRef.set(buildValidLog(ALICE_UID)));

  // Ghost field on create
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs").doc("log_2").set({
      ...buildValidLog(ALICE_UID),
      isVerifiedAdmin: true,
    })
  );

  // Invalid status on update
  await assertFails(
    docRef.update({
      status: "INVALID_STATUS",
      updatedAt: new Date(),
    })
  );

  // Valid update succeeds
  await assertSucceeds(
    docRef.update({
      status: "RESOLVED",
      notes: "Confirmed LED indicator on smoke detector, covered.",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

function buildValidCustomSignature(userId, ts = new Date(Date.now() - 2000)) {
  return {
    userId,
    name: "Custom Lamp Pinhole Bug",
    category: "HIDDEN_CAMERA",
    threatLevel: "CRITICAL",
    cameraAppearance: "Small 1.5mm dark pinhole hidden near lamp socket seam.",
    irCameraLook: "Faint 940nm violet LED pulse in darkness.",
    glintCameraLook: "Sharp cyan retro-reflective pinpoint glint.",
    shapeGeometry: "CIRCULAR_APERTURE_DOME",
    aspectRatioMin: 0.6,
    aspectRatioMax: 1.6,
    hasDarkApertureCore: true,
    emitsNearIr: true,
    hasRetroReflectiveGlint: true,
    expectedMagneticMinUt: 55.0,
    expectedMagneticMaxUt: 160.0,
    acRippleExpected: true,
    wirelessSignatureHint: "CustomLamp-AP 2.4GHz Wi-Fi",
    commonConcealmentHosts: "Bedside lamp, table fixture",
    inspectionChecklist: "Zoom 5x and strobe sweep seam.",
    activeInDetector: true,
    createdAt: ts,
    updatedAt: ts,
  };
}

test("Custom Signatures: unauthenticated and cross-user access is denied", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context
      .firestore()
      .collection("users")
      .doc(BOB_UID)
      .collection("custom_device_signatures")
      .doc("custom_bob_01")
      .set(buildValidCustomSignature(BOB_UID));
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(
    unauthDb.collection("users").doc(BOB_UID).collection("custom_device_signatures").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("custom_device_signatures")
      .doc("custom_unauth")
      .set(buildValidCustomSignature(ALICE_UID))
  );

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("custom_device_signatures").doc("custom_bob_01").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("custom_device_signatures").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("custom_device_signatures").doc("custom_bob_01").delete()
  );
});

test("Custom Signatures: owner create, partial update, immutable guards, validation, and delete", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const sigRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("custom_device_signatures")
    .doc("custom_a1b2c3d4");

  const createdTs = new Date(Date.now() - 5000);
  await assertSucceeds(sigRef.set(buildValidCustomSignature(ALICE_UID, createdTs)));
  await assertSucceeds(sigRef.get());
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("custom_device_signatures").get()
  );

  // SECURITY_CAMERA category is accepted for visible working security camera signatures
  const secCamRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("custom_device_signatures")
    .doc("custom_sec_cam_01");
  await assertSucceeds(
    secCamRef.set({
      ...buildValidCustomSignature(ALICE_UID, createdTs),
      name: "Custom Turret CCTV Camera",
      category: "SECURITY_CAMERA",
    })
  );

  // Valid partial update (preserves createdAt and userId)
  await assertSucceeds(
    sigRef.update({
      name: "Updated Lamp Pinhole Bug",
      threatLevel: "HIGH",
      activeInDetector: false,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject mutating immutable createdAt
  await assertFails(
    sigRef.update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject ghost field / invalid enum / future timestamp on create
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("custom_device_signatures")
      .doc("custom_bad_enum")
      .set({
        ...buildValidCustomSignature(ALICE_UID),
        category: "INVALID_CATEGORY",
      })
  );
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("custom_device_signatures")
      .doc("custom_future_ts")
      .set({
        ...buildValidCustomSignature(ALICE_UID, new Date(Date.now() + 60000)),
      })
  );

  // Owner delete succeeds
  await assertSucceeds(sigRef.delete());
});
