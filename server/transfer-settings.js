const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { transferSettingsFile } = require("./config");

const DEFAULT_PC_SHARE = path.join(os.homedir(), "Downloads", "RemoteDeck Share");
let configured;

function settingError(statusCode, message) {
  const error = new Error(message);
  error.statusCode = statusCode;
  return error;
}

function save(settings) {
  try {
    fs.mkdirSync(path.dirname(transferSettingsFile), { recursive: true });
    fs.writeFileSync(transferSettingsFile, JSON.stringify(settings), { mode: 0o600 });
  } catch (error) {
    console.error("Could not save transfer settings:", error.message);
    throw settingError(500, "Could not save the PC shared-folder setting.");
  }
}

function get() {
  if (configured) return { ...configured };
  let stored;
  try {
    stored = JSON.parse(fs.readFileSync(transferSettingsFile, "utf8"));
  } catch (error) {
    if (error.code !== "ENOENT") throw settingError(500, "Could not read the PC shared-folder setting.");
  }

  if (stored) {
    if (typeof stored.pcShareFolder !== "string" || !path.isAbsolute(stored.pcShareFolder))
      throw settingError(500, "The saved PC shared-folder setting is invalid.");
    configured = {
      pcShareFolder: path.resolve(stored.pcShareFolder),
      pcShareRead: typeof stored.pcShareRead === "boolean" ? stored.pcShareRead : true,
      pcShareWrite: typeof stored.pcShareWrite === "boolean" ? stored.pcShareWrite : true,
    };
    return { ...configured };
  }

  fs.mkdirSync(DEFAULT_PC_SHARE, { recursive: true });
  configured = { pcShareFolder: DEFAULT_PC_SHARE, pcShareRead: true, pcShareWrite: true };
  save(configured);
  return { ...configured };
}

function update(changes) {
  if (!changes || typeof changes !== "object" || Array.isArray(changes))
    throw settingError(400, "Choose valid PC shared-folder settings.");
  const current = get();
  let folder = current.pcShareFolder;
  if (Object.hasOwn(changes, "pcShareFolder")) {
    if (typeof changes.pcShareFolder !== "string" || changes.pcShareFolder.length > 4096 ||
        !path.isAbsolute(changes.pcShareFolder))
      throw settingError(400, "Choose a valid absolute PC shared-folder path.");
    folder = path.resolve(changes.pcShareFolder);
    let info;
    try {
      info = fs.statSync(folder);
    } catch {
      throw settingError(400, "The selected PC shared folder is not available.");
    }
    if (!info.isDirectory()) throw settingError(400, "The selected PC shared-folder path is not a folder.");
  }
  for (const key of ["pcShareRead", "pcShareWrite"]) {
    if (Object.hasOwn(changes, key) && typeof changes[key] !== "boolean")
      throw settingError(400, "PC share access settings must be on or off.");
  }
  configured = {
    pcShareFolder: folder,
    pcShareRead: Object.hasOwn(changes, "pcShareRead") ? changes.pcShareRead : current.pcShareRead,
    pcShareWrite: Object.hasOwn(changes, "pcShareWrite") ? changes.pcShareWrite : current.pcShareWrite,
  };
  save(configured);
  return get();
}

module.exports = { get, update };
