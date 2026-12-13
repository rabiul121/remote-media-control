const fs = require("node:fs");
const path = require("node:path");
const { spawnSync } = require("node:child_process");
const http = require("node:http");
const https = require("node:https");
const os = require("node:os");

function createTlsIdentity(directory) {
  fs.mkdirSync(directory, { recursive: true });
  const key = path.join(directory, "test-key.pem");
  const certificate = path.join(directory, "test-certificate.pem");
  const der = path.join(directory, "test-certificate.der");
  const pfx = path.join(directory, "test-identity.pfx");
  const run = (args) => {
    const result = spawnSync("openssl", args, { encoding: "utf8" });
    if (result.error || result.status !== 0)
      throw new Error(`Test certificate generation failed: ${result.stderr || result.error?.message || "openssl failed"}`);
  };
  run(["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", key, "-out", certificate,
    "-days", "2", "-subj", "/CN=RemoteDeck test"]);
  run(["x509", "-in", certificate, "-outform", "DER", "-out", der]);
  run(["pkcs12", "-export", "-out", pfx, "-inkey", key, "-in", certificate, "-passout", "pass:"]);
  return { pfx, certificate: der };
}

function serverEnvironment({ root, fakeDir, localDir, port, setupPort = port + 1, discoveryPort = port + 2, identity }) {
  return {
    ...process.env,
    NODE_ENV: "test",
    PATH: [fakeDir, process.env.PATH].filter(Boolean).join(path.delimiter),
    LOCALAPPDATA: localDir || path.join(os.tmpdir(), `remotedeck-${port}`),
    PORT: String(port),
    SETUP_PORT: String(setupPort),
    DISCOVERY_PORT: String(discoveryPort),
    REMOTE_MEDIA_TLS_PFX: identity.pfx,
    REMOTE_MEDIA_TLS_CERTIFICATE: identity.certificate,
    FAKE_PS_DIR: fakeDir,
  };
}

function requestHttps(port, requestPath, { method = "GET", headers = {}, body } = {}) {
  return new Promise((resolve, reject) => {
    const request = https.request({
      host: "127.0.0.1", port, path: requestPath, method, headers, rejectUnauthorized: false,
    }, (response) => {
      let text = "";
      response.setEncoding("utf8");
      response.on("data", (chunk) => { text += chunk; });
      response.on("end", () => {
        let json;
        try { json = JSON.parse(text); } catch { }
        resolve({ status: response.statusCode, body: text, json, headers: response.headers });
      });
    });
    request.on("error", reject);
    if (body) request.write(body);
    request.end();
  });
}

function requestSetup(port, requestPath, { method = "GET", headers = {}, body } = {}) {
  return new Promise((resolve, reject) => {
    const request = http.request({ host: "127.0.0.1", port, path: requestPath, method, headers }, (response) => {
      let text = "";
      response.setEncoding("utf8");
      response.on("data", (chunk) => { text += chunk; });
      response.on("end", () => {
        let json;
        try { json = JSON.parse(text); } catch { }
        resolve({ status: response.statusCode, body: text, json, headers: response.headers });
      });
    });
    request.on("error", reject);
    if (body) request.write(body);
    request.end();
  });
}

async function setPasscode(port, passcode) {
  const host = `127.0.0.1:${port}`;
  const response = await requestSetup(port, "/local/passcode", {
    method: "POST",
    headers: {
      Host: host,
      Origin: `http://${host}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({ passcode, confirmation: passcode }),
  });
  if (response.status !== 200) throw new Error(response.json?.error || `Passcode setup failed with HTTP ${response.status}`);
}

module.exports = { createTlsIdentity, serverEnvironment, requestHttps, requestSetup, setPasscode };
