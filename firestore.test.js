const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

const CANONICAL_DETECTION_TYPES = [
  "OPTICAL_IR",
  "LENS_GLINT",
  "MAGNETIC_EMF",
  "RF_WIRELESS",
  "AI_VISION",
  "PROXIMITY_SONAR",
  "MANUAL_INSPECTION",
];

const LEGACY_DETECTION_TYPES = [
  "LENS_REFLECTION",
  "AI_OBJECT",
  "MAGNETIC_RF",
  "NETWORK_SIGNAL",
];

const SIGNATURE_CATEGORIES = [
  "SECURITY_CAMERA",
  "HIDDEN_CAMERA",
  "LISTENING_DEVICE",
  "TRACKER_RF_BUG",
  "CONSUMER_ELECTRONICS",
  "NETWORK_INFRASTRUCTURE",
  "SMART_HOME_SENSOR",
];

const SHAPE_GEOMETRIES = [
  "CIRCULAR_APERTURE_DOME",
  "COMPACT_RECT_BLOCK",
  "WIDE_GRILLE_HOUSING",
  "VERTICAL_WALL_PLATE",
];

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

function pastDate(offsetMs = 3000) {
  return new Date(Date.now() - offsetMs);
}

function buildValidLog(userId, overrides = {}) {
  const ts = pastDate();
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
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

function buildValidCustomSignature(userId, overrides = {}) {
  const ts = pastDate();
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
    ...overrides,
  };
}

// =========================================================================
// Section 1: Blueprint <-> Rules Parity & Global Default-Deny (Checks 1-6)
// =========================================================================

test("01-03. Blueprint JSON parity matches canonical ScanLog and CustomDeviceSignature contracts", () => {
  const blueprint = JSON.parse(fs.readFileSync("./firebase-blueprint.json", "utf8"));
  // Check 1: DetectionType enum parity
  assert.deepEqual(blueprint.entities.ScanLog.properties.detectionType.enum, CANONICAL_DETECTION_TYPES);
  // Check 2: Nullable telemetry schema parity
  assert.deepEqual(blueprint.entities.ScanLog.properties.peakMagnitudeUt.type, ["number", "null"]);
  assert.deepEqual(blueprint.entities.ScanLog.properties.signalStrengthDbm.type, ["integer", "null"]);
  assert.deepEqual(blueprint.entities.ScanLog.properties.macOrBssid.type, ["string", "null"]);
  // Check 3: CustomDeviceSignature 7-category parity including SECURITY_CAMERA
  assert.deepEqual(blueprint.entities.CustomDeviceSignature.properties.category.enum, SIGNATURE_CATEGORIES);
});

test("04-06. Global default-deny blocks unknown collections for unauthenticated and authenticated users", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  // Check 4: root collection read denied
  await assertFails(aliceDb.collection("public_logs").doc("x").get());
  // Check 5: root collection write denied
  await assertFails(aliceDb.collection("users").doc(ALICE_UID).set({ role: "admin" }));
  // Check 6: unknown user subcollection denied
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("secrets").doc("k").get());
});

// =========================================================================
// Section 2: Scan Logs Access Control & Auth Isolation (Checks 7-16)
// =========================================================================

test("07-10. Scan Logs: unauthenticated get, list, create, delete all denied", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(ALICE_UID).collection("scan_logs").doc("seed_1").set(buildValidLog(ALICE_UID));
  });
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const col = unauthDb.collection("users").doc(ALICE_UID).collection("scan_logs");
  await assertFails(col.doc("seed_1").get());
  await assertFails(col.get());
  await assertFails(col.doc("new_1").set(buildValidLog(ALICE_UID)));
  await assertFails(col.doc("seed_1").delete());
});

test("11-16. Scan Logs: cross-user get, list, create, update, delete, and spoofed userId denied", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(BOB_UID).collection("scan_logs").doc("bob_1").set(buildValidLog(BOB_UID));
  });
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobCol = aliceDb.collection("users").doc(BOB_UID).collection("scan_logs");
  await assertFails(bobCol.doc("bob_1").get());
  await assertFails(bobCol.get());
  await assertFails(bobCol.doc("alice_inject").set(buildValidLog(ALICE_UID)));
  await assertFails(bobCol.doc("bob_1").update({ status: "RESOLVED", updatedAt: pastDate(500) }));
  await assertFails(bobCol.doc("bob_1").delete());
  // Alice writing under her own path with spoofed userId = BOB_UID
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs").doc("spoof_1").set(buildValidLog(BOB_UID))
  );
});

// =========================================================================
// Section 3: Scan Logs Canonical Enums & Nullable Telemetry (Checks 17-31)
// =========================================================================

test("17-23. Scan Logs: all 7 canonical DetectionType values accepted on create", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs");
  for (const detType of CANONICAL_DETECTION_TYPES) {
    await assertSucceeds(col.doc(`log_${detType}`).set(buildValidLog(ALICE_UID, { detectionType: detType })));
  }
});

test("24-27. Scan Logs: legacy unnormalized DetectionType strings rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs");
  for (const legacyType of LEGACY_DETECTION_TYPES) {
    await assertFails(col.doc(`bad_${legacyType}`).set(buildValidLog(ALICE_UID, { detectionType: legacyType })));
  }
});

test("28-31. Scan Logs: null telemetry and omitted optional telemetry accepted cleanly", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs");

  // Check 28: Explicit nulls for all 3 modality-specific fields (e.g. OPTICAL_IR)
  await assertSucceeds(
    col.doc("opt_nulls").set(
      buildValidLog(ALICE_UID, {
        detectionType: "OPTICAL_IR",
        peakMagnitudeUt: null,
        signalStrengthDbm: null,
        macOrBssid: null,
      })
    )
  );
  // Check 29: Omitted optional fields
  const omitted = buildValidLog(ALICE_UID, { detectionType: "MANUAL_INSPECTION" });
  delete omitted.peakMagnitudeUt;
  delete omitted.signalStrengthDbm;
  delete omitted.macOrBssid;
  await assertSucceeds(col.doc("manual_omitted").set(omitted));
  // Check 30: Magnetic-only telemetry (RF fields null)
  await assertSucceeds(
    col.doc("mag_only").set(
      buildValidLog(ALICE_UID, {
        detectionType: "MAGNETIC_EMF",
        peakMagnitudeUt: 118.4,
        signalStrengthDbm: null,
        macOrBssid: null,
      })
    )
  );
  // Check 31: RF-only telemetry (magnetic field null)
  await assertSucceeds(
    col.doc("rf_only").set(
      buildValidLog(ALICE_UID, {
        detectionType: "RF_WIRELESS",
        peakMagnitudeUt: null,
        signalStrengthDbm: -48,
        macOrBssid: "C0:56:E3:11:22:33",
      })
    )
  );
});

// =========================================================================
// Section 4: Scan Logs Validation Boundaries, Updates & Immutability (Checks 32-44)
// =========================================================================

test("32-39. Scan Logs: boundary, range, ghost field, invalid ID, and future timestamp rejections", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs");

  // Check 32: Ghost field rejected
  await assertFails(col.doc("ghost").set(buildValidLog(ALICE_UID, { isVerifiedAdmin: true })));
  // Check 33: Confidence > 100 rejected
  await assertFails(col.doc("conf_hi").set(buildValidLog(ALICE_UID, { confidenceScore: 101 })));
  // Check 34: Confidence < 0 rejected
  await assertFails(col.doc("conf_lo").set(buildValidLog(ALICE_UID, { confidenceScore: -1 })));
  // Check 35: peakMagnitudeUt out of bounds rejected
  await assertFails(col.doc("mag_neg").set(buildValidLog(ALICE_UID, { peakMagnitudeUt: -0.1 })));
  // Check 36: signalStrengthDbm out of bounds rejected
  await assertFails(col.doc("rssi_lo").set(buildValidLog(ALICE_UID, { signalStrengthDbm: -151 })));
  // Check 37: Empty title rejected
  await assertFails(col.doc("empty_title").set(buildValidLog(ALICE_UID, { title: "" })));
  // Check 38: Invalid document ID containing illegal chars rejected
  await assertFails(col.doc("bad.id!").set(buildValidLog(ALICE_UID)));
  // Check 39: Future createdAt timestamp rejected
  await assertFails(col.doc("future_ts").set(buildValidLog(ALICE_UID, { createdAt: new Date(Date.now() + 60000) })));
});

test("40-44. Scan Logs: owner read/list, valid partial update, immutable field guards, and delete", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const docRef = aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs").doc("log_upd_1");
  await assertSucceeds(docRef.set(buildValidLog(ALICE_UID)));

  // Check 40: Owner get + list succeed
  await assertSucceeds(docRef.get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("scan_logs").get());

  // Check 41: Valid update of status, threatLevel, notes, updatedAt succeeds
  await assertSucceeds(
    docRef.update({
      status: "RESOLVED",
      threatLevel: "LOW",
      notes: "Confirmed harmless smoke detector indicator.",
      updatedAt: pastDate(500),
    })
  );

  // Check 42: Mutating immutable createdAt rejected
  await assertFails(docRef.update({ createdAt: pastDate(200), updatedAt: pastDate(200) }));

  // Check 43: Mutating immutable detectionType rejected
  await assertFails(docRef.update({ detectionType: "RF_WIRELESS", updatedAt: pastDate(200) }));

  // Check 44: Owner delete succeeds
  await assertSucceeds(docRef.delete());
});

// =========================================================================
// Section 5: Custom Device Signatures Access, Categories & Validation (Checks 45-62)
// =========================================================================

test("45-49. Custom Signatures: unauthenticated and cross-user isolation enforced", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection("users")
      .doc(BOB_UID)
      .collection("custom_device_signatures")
      .doc("custom_bob_01")
      .set(buildValidCustomSignature(BOB_UID));
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobColUnauth = unauthDb.collection("users").doc(BOB_UID).collection("custom_device_signatures");
  const bobColAlice = aliceDb.collection("users").doc(BOB_UID).collection("custom_device_signatures");

  // Checks 45-46: Unauthenticated list & create denied
  await assertFails(bobColUnauth.get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("custom_device_signatures").doc("unauth_1").set(buildValidCustomSignature(ALICE_UID))
  );
  // Checks 47-49: Cross-user get, list, delete denied
  await assertFails(bobColAlice.doc("custom_bob_01").get());
  await assertFails(bobColAlice.get());
  await assertFails(bobColAlice.doc("custom_bob_01").delete());
});

test("50-56. Custom Signatures: all 7 categories accepted including SECURITY_CAMERA, NETWORK_INFRASTRUCTURE, SMART_HOME_SENSOR", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("custom_device_signatures");
  for (let i = 0; i < SIGNATURE_CATEGORIES.length; i++) {
    const category = SIGNATURE_CATEGORIES[i];
    const geometry = SHAPE_GEOMETRIES[i % SHAPE_GEOMETRIES.length];
    await assertSucceeds(
      col.doc(`sig_${category}`).set(
        buildValidCustomSignature(ALICE_UID, {
          name: `Profile ${category}`,
          category,
          shapeGeometry: geometry,
        })
      )
    );
  }
});

test("57-62. Custom Signatures: validation guards, partial update, immutable createdAt, and delete", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const col = aliceDb.collection("users").doc(ALICE_UID).collection("custom_device_signatures");
  const sigRef = col.doc("custom_a1b2c3d4");
  await assertSucceeds(sigRef.set(buildValidCustomSignature(ALICE_UID)));

  // Check 57: Valid partial update succeeds
  await assertSucceeds(
    sigRef.update({
      name: "Updated Lamp Pinhole Bug",
      threatLevel: "HIGH",
      activeInDetector: false,
      updatedAt: pastDate(500),
    })
  );

  // Check 58: Mutating immutable createdAt fails
  await assertFails(sigRef.update({ createdAt: pastDate(100), updatedAt: pastDate(100) }));

  // Check 59: Invalid category rejected
  await assertFails(col.doc("bad_cat").set(buildValidCustomSignature(ALICE_UID, { category: "INVALID_CATEGORY" })));

  // Check 60: Inverted aspectRatioMax < aspectRatioMin rejected
  await assertFails(
    col.doc("bad_aspect").set(buildValidCustomSignature(ALICE_UID, { aspectRatioMin: 2.0, aspectRatioMax: 1.0 }))
  );

  // Check 61: Inverted expectedMagneticMaxUt < expectedMagneticMinUt rejected
  await assertFails(
    col.doc("bad_mag").set(buildValidCustomSignature(ALICE_UID, { expectedMagneticMinUt: 200.0, expectedMagneticMaxUt: 100.0 }))
  );

  // Check 62: Owner delete succeeds
  await assertSucceeds(sigRef.delete());
});
