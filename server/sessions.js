// Paired phones: tokens that last a year, plus a limit on wrong pairing codes.
const fs = require("node:fs");
const crypto = require("node:crypto");
const { sessionFile, passcodeFile, runtimeDir } = require("./config");
const { createPasscodeStore, isValidPasscode } = require("./passcode");
const { createAttemptLimiter } = require("./attempt-limiter");

const TTL = 365 * 24 * 60 * 60 * 1000;
const sessions = new Map(); // SHA-256 token hash -> expiry time
const passcodes = createPasscodeStore(passcodeFile);
const attempts = createAttemptLimiter();
const tokenOf = (req) => String(req.headers.authorization || "").replace(/^Bearer\s+/i, "");
const hashToken = (token) => crypto.createHash("sha256").update(token).digest("hex");
fs.mkdirSync(runtimeDir, { recursive: true });
try {
  const stored = JSON.parse(fs.readFileSync(sessionFile, "utf8"));
  if (!Array.isArray(stored)) throw new TypeError("Paired-device data is invalid.");
  let migrated = false;
  for (const [key, expiresAt] of Array.isArray(stored) ? stored : []) {
    if (!Number.isFinite(expiresAt) || expiresAt <= Date.now()) continue;
    if (/^[a-f0-9]{64}$/i.test(key)) sessions.set(key.toLowerCase(), expiresAt);
    else if (/^[a-f0-9]{48}$/i.test(key)) {
      sessions.set(hashToken(key), expiresAt);
      migrated = true;
    }
  }
  if (migrated) save();
} catch (error) {
  if (error.code !== "ENOENT") throw error;
}

function save() {
  const temporary = `${sessionFile}.${process.pid}.tmp`;
  fs.writeFileSync(temporary, JSON.stringify([...sessions]), { mode: 0o600 });
  fs.renameSync(temporary, sessionFile);
}
function isPaired(req) {
  const token = tokenOf(req);
  if (!token || token.length > 128) return false;
  const key = hashToken(token), expires = sessions.get(key);
  if (!expires) return false;
  if (expires < Date.now()) { sessions.delete(key); save(); return false; }
  return true;
}
function issueToken() {
  const token = crypto.randomBytes(32).toString("base64url");
  const key = hashToken(token);
  sessions.set(key, Date.now() + TTL);
  try { save(); }
  catch (error) { sessions.delete(key); throw error; }
  return token;
}
function revoke(req) { if (sessions.delete(hashToken(tokenOf(req)))) save(); }
function revokeOthers(req) {
  const keep = hashToken(tokenOf(req));
  let removed = 0;
  for (const tokenHash of [...sessions.keys()]) if (tokenHash !== keep) { sessions.delete(tokenHash); removed++; }
  if (removed) save();
  return removed;
}

async function setPasscode(value) { await passcodes.set(value); }
const passcodeConfigured = () => passcodes.isConfigured();
const passcodeMatches = (value) => passcodes.matches(value);
const lockRemaining = (ip) => attempts.remaining(ip);
const recordFailure = (ip) => attempts.recordFailure(ip);
const forgive = (ip) => attempts.forgive(ip);
const count = () => sessions.size;

module.exports = {
  isPaired, issueToken, revoke, revokeOthers, setPasscode, passcodeConfigured,
  passcodeMatches, isValidPasscode, lockRemaining, recordFailure, forgive, count,
};
