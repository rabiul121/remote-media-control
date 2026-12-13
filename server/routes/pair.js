const { json, clientIp } = require("../http-util");
const sessions = require("../sessions");

module.exports = [
  {
    method: "POST", path: "/api/pair", auth: false,
    async handler({ req, res, body }) {
      const ip = clientIp(req);
      if (!sessions.passcodeConfigured())
        return json(res, 503, { error: "Set a passcode on this laptop before pairing." });
      const locked = sessions.lockRemaining(ip);
      if (locked > 0) {
        res.setHeader("Retry-After", String(Math.ceil(locked / 1000)));
        return json(res, 429, { error: `Too many incorrect attempts. Try again in ${Math.ceil(locked / 1000)} seconds.` });
      }
      if (!await sessions.passcodeMatches(body && typeof body === "object" ? body.passcode : undefined)) {
        const remaining = sessions.recordFailure(ip);
        if (remaining > 0) {
          res.setHeader("Retry-After", String(Math.ceil(remaining / 1000)));
          return json(res, 429, { error: "Too many incorrect attempts. Try again in 60 seconds." });
        }
        return json(res, 401, { error: "That passcode did not match." });
      }
      sessions.forgive(ip);
      return json(res, 200, { token: sessions.issueToken() });
    },
  },
  { method: "POST", path: "/api/unpair", auth: true, handler: ({ req, res }) => (sessions.revoke(req), json(res, 200, { ok: true })) },
  { method: "POST", path: "/api/unpair-others", auth: true, handler: ({ req, res }) => json(res, 200, { ok: true, removed: sessions.revokeOthers(req) }) },
];
