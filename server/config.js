// Settings that never change while the server runs.
const path = require("node:path");
const os = require("node:os");

const ROOT = path.resolve(__dirname, "..");
const PORT = Number(process.env.PORT || 8765);
const HOST = process.env.HOST || "0.0.0.0";
const SETUP_PORT = Number(process.env.SETUP_PORT || (PORT < 65535 ? PORT + 1 : 0));
const DISCOVERY_PORT = Number(process.env.DISCOVERY_PORT || 18768);
const VERSION = require(path.join(ROOT, "package.json")).version;

const runtimeDir = path.join(process.env.LOCALAPPDATA || os.tmpdir(), "RemoteMediaControl");

module.exports = {
  ROOT, PORT, HOST, SETUP_PORT, DISCOVERY_PORT, VERSION, runtimeDir,
  pidFile: path.join(runtimeDir, "listener.pid"),
  sessionFile: path.join(runtimeDir, "paired-devices.json"),
  passcodeFile: path.join(runtimeDir, "pairing-passcode.json"),
  tlsPfxFile: path.join(runtimeDir, "receiver-identity.pfx"),
  tlsCertificateFile: path.join(runtimeDir, "receiver-certificate.der"),
  settingsFile: path.join(runtimeDir, "settings.json"),
  transferSettingsFile: path.join(runtimeDir, "transfer-settings.json"),
  windowsDir: path.join(ROOT, "windows"),
  publicDir: path.join(ROOT, "public"),
  players: ["vlc", "musicbee", "potplayer", "mpc-hc", "mpc-hc64", "wmplayer"],
  browsers: ["default", "edge", "chrome", "firefox", "brave"],
  mediaExtensions: [
    ".mp3", ".mp4", ".m4a", ".m4v", ".mkv", ".avi", ".mov", ".wmv", ".mpeg", ".mpg",
    ".webm", ".ts", ".flac", ".wav", ".aac", ".ogg", ".opus", ".wma",
  ],
};
