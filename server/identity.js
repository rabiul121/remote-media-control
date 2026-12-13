const fs = require("node:fs");
const path = require("node:path");
const { spawnSync } = require("node:child_process");
const crypto = require("node:crypto");
const { runtimeDir, tlsPfxFile, tlsCertificateFile } = require("./config");

function ensureIdentity() {
  const testPfx = process.env.NODE_ENV === "test" && process.env.REMOTE_MEDIA_TLS_PFX;
  const testCertificate = process.env.NODE_ENV === "test" && process.env.REMOTE_MEDIA_TLS_CERTIFICATE;
  if ((testPfx || testCertificate) &&
      (!process.env.REMOTE_MEDIA_TLS_PFX || !process.env.REMOTE_MEDIA_TLS_CERTIFICATE))
    throw new Error("Both test TLS identity file paths must be supplied.");
  if (testPfx) {
    const certificate = fs.readFileSync(testCertificate);
    return {
      pfx: fs.readFileSync(testPfx),
      fingerprint: crypto.createHash("sha256").update(certificate).digest("hex"),
    };
  }
  fs.mkdirSync(runtimeDir, { recursive: true });
  if (!fs.existsSync(tlsPfxFile) || !fs.existsSync(tlsCertificateFile)) createIdentity();
  const certificate = fs.readFileSync(tlsCertificateFile);
  if (certificate.length === 0 || !fs.existsSync(tlsPfxFile))
    throw new Error("The receiver TLS identity is incomplete.");
  return {
    pfx: fs.readFileSync(tlsPfxFile),
    fingerprint: crypto.createHash("sha256").update(certificate).digest("hex"),
  };
}

function createIdentity() {
  if (process.platform !== "win32") throw new Error("A receiver TLS identity is required; run the Windows receiver to create it.");
  const tempPfx = `${tlsPfxFile}.${process.pid}.tmp`;
  const tempCertificate = `${tlsCertificateFile}.${process.pid}.tmp`;
  const script = path.join(__dirname, "create-identity.ps1");
  const result = spawnSync("powershell.exe", [
    "-NoLogo", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script,
    "-PfxPath", tempPfx, "-CertificatePath", tempCertificate,
  ], { encoding: "utf8", windowsHide: true, timeout: 30000 });
  if (result.error || result.status !== 0) {
    throw new Error(`Could not create the receiver TLS identity: ${(result.stderr || result.error?.message || result.stdout || "PowerShell failed").trim()}`);
  }
  fs.renameSync(tempPfx, tlsPfxFile);
  fs.renameSync(tempCertificate, tlsCertificateFile);
}

module.exports = { ensureIdentity };
