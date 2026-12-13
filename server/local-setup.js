const fs = require("node:fs");
const path = require("node:path");
const { SETUP_PORT, ROOT } = require("./config");
const { json, readBody, isLoopback } = require("./http-util");
const sessions = require("./sessions");

const pageFile = path.join(ROOT, "server", "passcode-setup.html");
const expectedHost = `127.0.0.1:${SETUP_PORT}`;
const expectedOrigin = `http://${expectedHost}`;

function isAllowedSetupRequest(req) {
  return isLoopback(req) && req.headers.host === expectedHost;
}

function isAllowedPasscodeUpdate(req) {
  return isAllowedSetupRequest(req) && req.headers.origin === expectedOrigin;
}

async function handleSetupRequest(req, res, url) {
  if (req.method === "GET" && url.pathname === "/passcode") {
    if (!isAllowedSetupRequest(req)) return json(res, 403, { error: "Passcode setup is available only on this laptop." });
    const body = await fs.promises.readFile(pageFile);
    res.writeHead(200, {
      "Content-Type": "text/html; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
      "X-Frame-Options": "DENY",
      "Content-Security-Policy": "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'",
    });
    return res.end(body);
  }
  if (req.method === "POST" && url.pathname === "/local/passcode") {
    if (!isAllowedPasscodeUpdate(req))
      return json(res, 403, { error: "Passcode setup is available only on this laptop." });
    if (!String(req.headers["content-type"] || "").toLowerCase().startsWith("application/json"))
      return json(res, 415, { error: "Expected a JSON request." });
    const body = await readBody(req);
    const passcode = body && typeof body === "object" ? body.passcode : undefined;
    const confirmation = body && typeof body === "object" ? body.confirmation : undefined;
    if (!sessions.isValidPasscode(passcode) || !sessions.isValidPasscode(confirmation))
      return json(res, 400, { error: "Passcode must contain 4 to 8 ASCII digits." });
    const supplied = Buffer.from(passcode, "ascii");
    const confirmed = Buffer.from(confirmation, "ascii");
    if (supplied.length !== confirmed.length || !require("node:crypto").timingSafeEqual(supplied, confirmed))
      return json(res, 400, { error: "The passcodes do not match." });
    await sessions.setPasscode(passcode);
    return json(res, 200, { ok: true });
  }
  return false;
}

module.exports = {
  expectedHost, expectedOrigin, handleSetupRequest, isAllowedSetupRequest, isAllowedPasscodeUpdate,
};
