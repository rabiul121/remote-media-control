const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");

const original = {
  localAppData: process.env.LOCALAPPDATA,
  userProfile: process.env.USERPROFILE,
  home: process.env.HOME,
};
const temporary = fs.mkdtempSync(path.join(os.tmpdir(), "remotedeck-transfer-settings-"));
const profile = path.join(temporary, "profile");
process.env.LOCALAPPDATA = path.join(temporary, "local");
process.env.USERPROFILE = profile;
process.env.HOME = profile;

try {
  const settingsPath = require.resolve("../../server/transfer-settings");
  delete require.cache[settingsPath];
  const settings = require(settingsPath);
  const expectedDefault = path.join(profile, "Downloads", "RemoteDeck Share");
  assert.equal(settings.get().pcShareFolder, expectedDefault);
  assert.equal(fs.statSync(expectedDefault).isDirectory(), true);

  const customFolder = path.join(profile, "Shared");
  fs.mkdirSync(customFolder, { recursive: true });
  assert.equal(settings.update({ pcShareFolder: customFolder }).pcShareFolder, customFolder);
  assert.deepEqual(
    { pcShareRead: settings.get().pcShareRead, pcShareWrite: settings.get().pcShareWrite },
    { pcShareRead: true, pcShareWrite: true },
  );
  assert.equal(settings.update({ pcShareWrite: false }).pcShareWrite, false);
  delete require.cache[settingsPath];
  const restored = require(settingsPath);
  assert.equal(restored.get().pcShareFolder, customFolder);
  assert.equal(restored.get().pcShareWrite, false);

  assert.throws(() => restored.update({ pcShareFolder: "relative\\folder" }), (error) => error.statusCode === 400);
  assert.throws(() => restored.update({ pcShareRead: "false" }), (error) => error.statusCode === 400);
  const notFolder = path.join(profile, "not-a-folder");
  fs.writeFileSync(notFolder, "file");
  assert.throws(() => restored.update({ pcShareFolder: notFolder }), (error) => error.statusCode === 400);

  console.log("5 passed, 0 failed (transfer settings checks)");
} finally {
  if (original.localAppData === undefined) delete process.env.LOCALAPPDATA;
  else process.env.LOCALAPPDATA = original.localAppData;
  if (original.userProfile === undefined) delete process.env.USERPROFILE;
  else process.env.USERPROFILE = original.userProfile;
  if (original.home === undefined) delete process.env.HOME;
  else process.env.HOME = original.home;
  fs.rmSync(temporary, { recursive: true, force: true });
}
