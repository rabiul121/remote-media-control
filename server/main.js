const http = require("node:http");
const https = require("node:https");
const fs = require("node:fs");
const { PORT, HOST, SETUP_PORT, pidFile } = require("./config");
const { json, readBody, localAddresses, serveStatic } = require("./http-util");
const sessions = require("./sessions");
const system = require("./system");
const input = require("./input");
const routes = require("./routes");
const { ensureIdentity } = require("./identity");
const { startDiscovery } = require("./discovery");
const { handleSetupRequest } = require("./local-setup");

// The pid file lets the tray find this process; a second copy that lost the port must not touch it.
let ownsPidFile = false;
process.on("exit", () => {
  system.stop();
  input.stop();
  if (!ownsPidFile) return;
  try { if (fs.readFileSync(pidFile, "utf8").trim() === String(process.pid)) fs.unlinkSync(pidFile); } catch {}
});

async function handleRequest(req, res) {
  let url;
  try { url = new URL(req.url, `https://${req.headers.host || "localhost"}`); } catch { return json(res, 400, { error: "Bad request." }); }
  if (url.pathname === "/passcode" || url.pathname === "/local/passcode")
    return json(res, 404, { error: "Not found." });
  const route = routes.find((r) => r.method === req.method && r.path === url.pathname);
  if (route) {
    if (route.auth && !sessions.isPaired(req)) return json(res, 401, { error: "Pair this device first." });
    try {
      const body = req.method === "POST" ? await readBody(req) : undefined;
      return await route.handler({ req, res, url, body });
    } catch (e) {
      const unreadable = e.message === "Request is too large." || e.message === "Invalid request.";
      return json(res, e.statusCode || (unreadable ? 400 : 500), { error: e.message || "Windows control failed." });
    }
  }
  if (url.pathname.startsWith("/api/")) return sessions.isPaired(req) ? json(res, 404, { error: "Not found." }) : json(res, 401, { error: "Pair this device first." });
  if (req.method !== "GET" && req.method !== "HEAD") return json(res, 405, { error: "Method not allowed." });
  return serveStatic(req, res, url);
}

function requestHandler(handler) {
  return (req, res) => {
    Promise.resolve(handler(req, res)).catch((error) => {
      console.error("Request failed:", error);
      try {
        if (!res.headersSent) json(res, 500, { error: error.message || "Server error." });
        else res.end();
      } catch {}
    });
  };
}

function handleLocalRequest(req, res) {
  let url;
  try { url = new URL(req.url, `http://${req.headers.host || "localhost"}`); }
  catch { return json(res, 400, { error: "Bad request." }); }
  return Promise.resolve(handleSetupRequest(req, res, url)).then((handled) => handled || handleRequest(req, res));
}

function start() {
  if (![PORT, SETUP_PORT].every((port) => Number.isInteger(port) && port > 0 && port <= 65535) ||
      !Number.isInteger(SETUP_PORT) || SETUP_PORT === PORT)
    throw new Error("PORT and SETUP_PORT must be distinct ports from 1 to 65535.");
  const identity = ensureIdentity();
  const server = https.createServer({ pfx: identity.pfx, passphrase: "" }, requestHandler(handleRequest));
  server.requestTimeout = 4 * 60 * 60 * 1000;
  const setupServer = http.createServer(requestHandler(handleLocalRequest));
  const discovery = startDiscovery(identity.fingerprint);
  const onListenerError = (name, port) => (error) => {
    console.error(error.code === "EADDRINUSE"
      ? `\n  ${name} port ${port} is already in use. Is RemoteDeck already running?\n`
      : `\n  Could not start ${name}: ${error.message}\n`);
    process.exit(1);
  };
  server.on("error", onListenerError("HTTPS receiver", PORT));
  setupServer.on("error", onListenerError("loopback setup", SETUP_PORT));
  discovery.on("error", onListenerError("UDP discovery", require("./config").DISCOVERY_PORT));
  server.listen(PORT, HOST, () => {
    try { fs.writeFileSync(pidFile, String(process.pid)); ownsPidFile = true; } catch {}
    system.prewarm();
    console.log("\n  REMOTE MEDIA CONTROL");
    console.log(`  HTTPS receiver: https://localhost:${PORT}`);
    console.log(`  Passcode setup: http://127.0.0.1:${SETUP_PORT}/passcode`);
    for (const ip of localAddresses()) console.log(`  Laptop address: ${ip}:${PORT}`);
    console.log("\n  Keep this window open while using the remote.\n");
  });
  setupServer.listen(SETUP_PORT, "127.0.0.1", () => console.log(`  Loopback setup: 127.0.0.1:${SETUP_PORT}`));
}

module.exports = { start, handleLocalRequest, handleRequest };
