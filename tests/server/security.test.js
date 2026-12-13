const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const assert = require("node:assert/strict");

const temp = fs.mkdtempSync(path.join(os.tmpdir(), "remotedeck-security-"));
process.env.LOCALAPPDATA = temp;

const { createPasscodeStore, isValidPasscode, ITERATIONS } = require("../../server/passcode");
const { createAttemptLimiter } = require("../../server/attempt-limiter");
const { discoveryPayload, TYPE, VERSION } = require("../../server/discovery");
const { addressesFromInterfaces } = require("../../server/http-util");
const legacyToken = "a".repeat(48);
const sessionFile = path.join(temp, "RemoteMediaControl", "paired-devices.json");
fs.mkdirSync(path.dirname(sessionFile), { recursive: true });
fs.writeFileSync(sessionFile, JSON.stringify([[legacyToken, Date.now() + 86400000]]));
const sessions = require("../../server/sessions");
const { expectedHost, expectedOrigin, handleSetupRequest, isAllowedSetupRequest, isAllowedPasscodeUpdate } = require("../../server/local-setup");
const pairRoute = require("../../server/routes/pair")[0];
const { handleRequest } = require("../../server/main");

let passed = 0;
const check = (condition, name) => {
  assert.ok(condition, name);
  passed++;
  console.log(`PASS ${name}`);
};

function fakeResponse() {
  return {
    headers: {},
    setHeader(name, value) { this.headers[name] = value; },
    writeHead(status, headers = {}) { this.status = status; Object.assign(this.headers, headers); },
    end(body = "") { this.body = body; try { this.json = JSON.parse(body); } catch { } },
  };
}

(async () => {
  const migratedSessions = JSON.parse(fs.readFileSync(sessionFile, "utf8"));
  const legacyHash = require("node:crypto").createHash("sha256").update(legacyToken).digest("hex");
  check(migratedSessions.length === 1 && migratedSessions[0][0] === legacyHash &&
    sessions.isPaired({ headers: { authorization: `Bearer ${legacyToken}` } }),
    "legacy paired-device tokens migrate to hashes during startup");

  for (const [value, expected] of [
    ["1234", true], ["00000000", true], ["123", false], ["123456789", false],
    ["１２３４", false], ["12a4", false], ["1234\n", false], [1234, false],
  ]) check(isValidPasscode(value) === expected, `server passcode validation for ${JSON.stringify(value)}`);

  const file = path.join(temp, "passcode-hash.json");
  const store = createPasscodeStore(file);
  check(!store.isConfigured(), "passcode starts unset");
  await store.set("001234");
  const stored = JSON.parse(fs.readFileSync(file, "utf8"));
  check(stored.iterations === ITERATIONS && /^[0-9a-f]{32}$/.test(stored.salt) &&
    /^[0-9a-f]{64}$/.test(stored.digest) && !JSON.stringify(stored).includes("001234"),
    "passcode storage contains only a salted PBKDF2 hash");
  check(await store.matches("001234"), "correct passcode verifies");
  check(!(await store.matches("001235")), "incorrect passcode fails");

  const limiterTime = { value: 1000 };
  const limiter = createAttemptLimiter({ now: () => limiterTime.value });
  for (let i = 0; i < 4; i++) {
    limiter.remaining("phone");
    check(limiter.recordFailure("phone") === 0, `incorrect attempt ${i + 1} is not locked`);
  }
  limiter.remaining("phone");
  check(limiter.recordFailure("phone") === 60000, "fifth incorrect attempt starts a 60-second lock");
  check(limiter.remaining("phone") === 60000, "locked attempts report the full retry interval");
  limiterTime.value += 60000;
  check(limiter.remaining("phone") === 0, "lock expires after 60 seconds");

  const fingerprint = "ab".repeat(32);
  const discovery = discoveryPayload({
    port: 8765,
    fingerprint,
    hosts: ["192.168.1.12", "10.0.0.8", "127.0.0.1", "invalid"],
  });
  check(discovery.type === TYPE && discovery.version === VERSION && discovery.port === 8765 &&
    discovery.fingerprint === fingerprint && discovery.hosts.join(",") === "192.168.1.12,10.0.0.8",
    "discovery response has version, HTTPS port, certificate fingerprint, and usable IPv4 hosts");
  const addresses = addressesFromInterfaces({
    "Wi-Fi": [
      { address: "192.168.1.12", family: "IPv4", internal: false },
      { address: "169.254.1.2", family: "IPv4", internal: false },
      { address: "127.0.0.1", family: "IPv4", internal: true },
    ],
    Ethernet: [{ address: "10.0.0.8", family: "IPv4", internal: false }],
    "vEthernet (Default Switch)": [{ address: "172.20.0.1", family: "IPv4", internal: false }],
  });
  check(addresses.join(",") === "192.168.1.12,10.0.0.8,172.20.0.1",
    "address discovery returns usable interface addresses and prioritizes Wi-Fi and Ethernet");

  const localRequest = {
    headers: { host: expectedHost, origin: expectedOrigin },
    socket: { remoteAddress: "127.0.0.1" },
  };
  check(isAllowedSetupRequest(localRequest), "loopback setup request with exact Host is allowed");
  check(isAllowedPasscodeUpdate(localRequest), "passcode change requires the exact loopback Origin");
  check(!isAllowedSetupRequest({ ...localRequest, headers: { ...localRequest.headers, host: "attacker.test" } }),
    "setup rejects an untrusted Host header");
  check(!isAllowedPasscodeUpdate({ ...localRequest, headers: { ...localRequest.headers, origin: "http://attacker.test" } }),
    "passcode update rejects an untrusted Origin");
  check(!isAllowedSetupRequest({ ...localRequest, socket: { remoteAddress: "192.168.1.50" } }),
    "setup rejects non-loopback clients");
  const remoteSetup = fakeResponse();
  await handleSetupRequest({
    method: "GET",
    headers: { host: expectedHost },
    socket: { remoteAddress: "192.168.1.50" },
  }, remoteSetup, new URL(`${expectedOrigin}/passcode`));
  check(remoteSetup.status === 403, "setup page handler rejects LAN requests");
  const remoteUpdate = fakeResponse();
  await handleSetupRequest({
    method: "POST",
    headers: { host: expectedHost, origin: expectedOrigin },
    socket: { remoteAddress: "192.168.1.50" },
  }, remoteUpdate, new URL(`${expectedOrigin}/local/passcode`));
  check(remoteUpdate.status === 403, "passcode update handler rejects LAN requests");
  for (const pathname of ["/passcode", "/local/passcode"]) {
    const response = fakeResponse();
    await handleRequest({ method: "GET", url: pathname, headers: { host: "192.168.1.10:8765" } }, response);
    check(response.status === 404, `LAN HTTPS service does not expose ${pathname}`);
  }
  for (const [method, pathname] of [
    ["GET", "/api/transfer/download"],
    ["GET", "/api/transfer/stream"],
    ["PUT", "/api/transfer/upload"],
  ]) {
    const response = fakeResponse();
    await handleRequest({ method, url: pathname, headers: { host: "192.168.1.10:8765" } }, response);
    check(response.status === 401, `${method} ${pathname} requires a paired credential`);
  }

  await sessions.setPasscode("2468");
  const request = (ip, passcode) => ({
    req: { headers: {}, socket: { remoteAddress: ip } },
    res: fakeResponse(),
    body: { passcode },
  });
  let pair = request("192.168.1.20", "0000");
  await pairRoute.handler(pair);
  check(pair.res.status === 401, "failed pairing rejects an incorrect passcode");
  const malformedPair = request("192.168.1.23", "2468");
  malformedPair.body = null;
  await pairRoute.handler(malformedPair);
  check(malformedPair.res.status === 401, "malformed pairing body is rejected without a server error");
  pair = request("192.168.1.20", "2468");
  await pairRoute.handler(pair);
  const token = pair.res.json.token;
  check(pair.res.status === 200 && typeof token === "string" && token.length >= 40,
    "successful pairing issues a unique random phone credential");
  check(sessions.isPaired({ headers: { authorization: `Bearer ${token}` } }),
    "issued credential authorizes subsequent requests");
  const secondPair = request("192.168.1.22", "2468");
  await pairRoute.handler(secondPair);
  const secondToken = secondPair.res.json.token;
  check(secondPair.res.status === 200 && secondToken !== token &&
    sessions.isPaired({ headers: { authorization: `Bearer ${secondToken}` } }),
    "each successful phone pairing receives its own credential");
  const serializedSessions = fs.readFileSync(sessionFile, "utf8");
  check(!serializedSessions.includes(token) && !serializedSessions.includes(secondToken) &&
    JSON.parse(serializedSessions).every(([hash]) => /^[a-f0-9]{64}$/i.test(hash)),
    "receiver persists only the paired credential hash");

  let locked;
  for (let i = 0; i < 5; i++) {
    locked = request("192.168.1.21", "9999");
    await pairRoute.handler(locked);
  }
  check(locked.res.status === 429 && locked.res.headers["Retry-After"],
    `pairing route locks out the fifth incorrect attempt (status ${locked.res.status})`);

  console.log(`\n${passed} passed, 0 failed (security checks)`);
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
}).finally(() => {
  fs.rmSync(temp, { recursive: true, force: true });
});
