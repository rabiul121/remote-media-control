# Architecture

RemoteDeck is a small Node.js HTTPS receiver on the Windows PC and a web page in the Android app. The server turns authenticated requests into Windows actions through long-running PowerShell helpers.

```
phone (Android WebView)                      Windows PC
  UDP broadcast discovery  ------------------>  server/discovery.js
  HTTPS + pinned certificate ---------------->  server.js -> server/*
  Android external player -- loopback HTTP --> PlayerProxyService -- pinned HTTPS --> server/routes/transfers.js
                                                   |-- windows/host.ps1          (system host: volume, windows, files, apps, power)
                                                   |-- windows/host.ps1 (2nd)    (slow requests: browse, apps, diagnostics)
                                                   `-- windows/input-worker.ps1  (mouse, keys, text)
  local browser setup (127.0.0.1 only) ------>  server/local-setup.js
```

## Why long-running helpers

Starting PowerShell and compiling the native C# costs 1-3 seconds. Each helper starts once, compiles once, then answers one JSON request per line, so an action takes milliseconds. Mouse, key and text input have their own helper so a slow request (listing apps, opening a browser) can never delay a keystroke. If the system host cannot start, `server/system.js` falls back to `windows/once.ps1` (one process per action).

## Server (`server/`)

| File | Responsibility |
|---|---|
| `main.js` | HTTPS LAN listener, loopback HTTP listener, routing, pid file |
| `identity.js` | persistent self-signed TLS identity and SHA-256 fingerprint |
| `discovery.js` | versioned UDP discovery response and receiver addresses |
| `local-setup.js` | loopback-only passcode page/API and Host/Origin checks |
| `passcode.js` | salted PBKDF2-HMAC-SHA256 passcode storage |
| `attempt-limiter.js` | per-address pairing lockout |
| `config.js` | listener ports, paths, player and browser lists |
| `transfer-settings.js` | persistent PC shared-folder location and read/write policy |
| `json-worker.js` | `JsonLineWorker`: start, queue, time out, restart a PowerShell helper |
| `system.js` | `ps(action, payload)` for the system hosts, with the one-shot fallback |
| `input.js` | mouse/keys/text helper, drag release safety net, last error |
| `sessions.js` | hashed paired-phone credentials, passcode verification, and revocation |
| `settings.js` | how keys/text are delivered (`settings.json`) |
| `apps.js` | installed-apps cache; the phone only sees short ids |
| `runtime.js` | which window each page controls |
| `http-util.js` | JSON replies, static files, and local IPv4 interface addresses |
| `routes/*.js` | `pair`, `state`, `library` (files, apps), `transfers` (shared-folder settings/access, connection ping, open, upload, download, range streaming), `control`, `admin` |

A route is `{ method, path, auth, handler({ req, res, url, body }) }`. LAN control and pairing use HTTPS; the passcode setup page and update endpoint are served only from `127.0.0.1`. Errors thrown by a handler become a JSON error reply.

## Windows layer (`windows/`)

| File | Responsibility |
|---|---|
| `Native.cs` | audio (all outputs), windows, elevation, power. **C# 5 only** (see below) |
| `Input.cs` | mouse, keys (SendInput with scan codes, legacy fallback), Unicode text, clipboard paste |
| `common.ps1` | loads `Native.cs`; helpers for browsers, MPC-HC web interface, volume keys, seeking |
| `actions.ps1` | `Invoke-Action <name> <payload>`: browse, apps, state, diagnostics, control |
| `host.ps1` | the long-running loop around `Invoke-Action` |
| `once.ps1` | one-shot fallback |
| `input-worker.ps1` | the input loop and key-name table |
| `self-test.ps1` | types into its own window with every method and reports what works |

Protocol, one JSON object per line. Host: `{"id","action","payload"}` -> `{"id","ok":true,"result":"<text>"}` or `{"id","ok":false,"error"}`. Input worker: `{"id","action",...fields}` -> `{"id","ok"}`.

**C# 5:** Windows PowerShell 5.1 compiles `Add-Type` code with C# 5. No `?.`, `$"..."`, `=>` members, `out var` or expression-bodied code. `tests/windows/syntax.test.ps1` enforces this.

## Phone UI (`public/js/`)

Plain scripts that share one global scope and load in the order listed in `index.html`: `core` (state, pages, requests), `paint` (state to screen), `session` (polling, commands), then one file per page (`keyboard`, `mouse`, `playback`, `files`, `transfers`, `apps`, `browser`, `tools`), `ui` (chrome, lifecycle), `main` (start). Android's secure bridge saves laptop files into an Android Storage Access Framework tree selected by the user; its persisted write permission is scoped to that app and selected tree. The Windows share path and access toggles are persisted separately in receiver settings and enforced by transfer routes. Transfer queues move one file at a time, report progress/speed, and support cancel/retry; recent and starred PC file paths are stored locally in the phone WebView. In-app media requests use pinned HTTPS with byte ranges. External PC-file opens use `PlayerProxyService`, which binds an ephemeral HTTP listener to `127.0.0.1`; it forwards only GET/HEAD and Range over the same pinned HTTPS connection, adds the paired credential internally, and stops when the activity returns or after an idle timeout. The random local URL is not a LAN listener and does not expose the receiver credential.

## Adding a control

1. Add the action name to a group in `server/routes/control.js`.
2. Handle it in `windows/actions.ps1` (or, for input, `windows/input-worker.ps1` and `Input.cs`).
3. Add a button and a handler on the phone.
4. Add tests (below).

## Tests

`npm test` (after `cd tests && npm install`) runs everything it can on the current machine and skips the rest:

- `tests/client`: the real page in jsdom against a simulated PC.
- `tests/server`: the real listener against `tests/fake-powershell` (Linux, macOS, WSL).
- `tests/windows`: the real PowerShell and C# on PowerShell 7: syntax and C# 5 compatibility, key sequences, the persistent host, the input worker against a stub `user32` (needs gcc), and `state`/`control`/power against a mock of the native layer (needs python3).

These cannot prove behaviour on a real Windows PC (window focus, elevation, the actual audio mixer), so the Tools page has a typing test and diagnostics for that.
