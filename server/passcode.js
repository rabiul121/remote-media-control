const fs = require("node:fs");
const crypto = require("node:crypto");

const ITERATIONS = 310000;
const SALT_BYTES = 16;
const HASH_BYTES = 32;

function isValidPasscode(value) {
  return typeof value === "string" && value.length >= 4 && value.length <= 8 && !/[^0-9]/.test(value);
}

function derive(passcode, salt) {
  return new Promise((resolve, reject) => {
    crypto.pbkdf2(passcode, salt, ITERATIONS, HASH_BYTES, "sha256", (error, digest) => {
      if (error) reject(error);
      else resolve(digest);
    });
  });
}

function createPasscodeStore(file) {
  let credential = null;
  try {
    const stored = JSON.parse(fs.readFileSync(file, "utf8"));
    if (stored.version !== 1 || stored.iterations !== ITERATIONS ||
        typeof stored.salt !== "string" || !/^[0-9a-f]{32}$/i.test(stored.salt) ||
        typeof stored.digest !== "string" || !/^[0-9a-f]{64}$/i.test(stored.digest))
      throw new Error("Saved passcode data is invalid.");
    const salt = Buffer.from(stored.salt, "hex");
    const digest = Buffer.from(stored.digest, "hex");
    if (salt.length !== SALT_BYTES || digest.length !== HASH_BYTES)
      throw new Error("Saved passcode data is invalid.");
    credential = { salt, digest };
  } catch (error) {
    if (error.code !== "ENOENT") throw error;
  }

  function save(next) {
    const temp = `${file}.${process.pid}.tmp`;
    fs.mkdirSync(require("node:path").dirname(file), { recursive: true });
    fs.writeFileSync(temp, JSON.stringify({
      version: 1,
      iterations: ITERATIONS,
      salt: next.salt.toString("hex"),
      digest: next.digest.toString("hex"),
    }), { mode: 0o600 });
    fs.renameSync(temp, file);
  }

  return {
    isConfigured: () => credential !== null,
    async set(passcode) {
      if (!isValidPasscode(passcode)) throw new TypeError("Passcode must contain 4 to 8 ASCII digits.");
      const next = { salt: crypto.randomBytes(SALT_BYTES) };
      next.digest = await derive(passcode, next.salt);
      save(next);
      credential = next;
    },
    async matches(passcode) {
      if (!credential || !isValidPasscode(passcode)) return false;
      const candidate = await derive(passcode, credential.salt);
      return crypto.timingSafeEqual(candidate, credential.digest);
    },
  };
}

module.exports = { ITERATIONS, createPasscodeStore, isValidPasscode };
