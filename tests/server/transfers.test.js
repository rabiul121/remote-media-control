const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { Readable, Writable } = require("node:stream");
const { mkdtemp, rm } = require("node:fs/promises");
const settingsRoot = fs.mkdtempSync(path.join(os.tmpdir(), "remotedeck-transfer-route-settings-"));
process.env.LOCALAPPDATA = settingsRoot;
const transferRoutes = require("../../server/routes/transfers");
const transferSettings = require("../../server/transfer-settings");

class CapturedResponse extends Writable {
  constructor() {
    super();
    this.headers = {};
    this.chunks = [];
  }
  writeHead(status, headers = {}) {
    this.status = status;
    Object.assign(this.headers, headers);
  }
  _write(chunk, encoding, callback) {
    this.chunks.push(Buffer.from(chunk));
    callback();
  }
  get body() { return Buffer.concat(this.chunks); }
}

const route = (method, pathname) =>
  transferRoutes.find((item) => item.method === method && item.path === pathname);
const makeUrl = (query) => new URL(`https://receiver.test${query}`);

(async () => {
  const directory = await mkdtemp(path.join(os.tmpdir(), "remotedeck-transfer-"));
  try {
    const file = path.join(directory, "clip.mp4");
    const original = Buffer.from("0123456789");
    await fs.promises.writeFile(file, original);

    const fullResponse = new CapturedResponse();
    await route("GET", "/api/transfer/stream").handler({
      req: { headers: {} },
      res: fullResponse,
      url: makeUrl("/api/transfer/stream?path=" + encodeURIComponent(file)),
    });
    assert.equal(fullResponse.status, 200);
    assert.equal(fullResponse.headers["Content-Type"], "video/mp4");
    assert.equal(fullResponse.headers["Accept-Ranges"], "bytes");
    assert.deepEqual(fullResponse.body, original);

    const headResponse = new CapturedResponse();
    await route("HEAD", "/api/transfer/stream").handler({
      req: { method: "HEAD", headers: {} },
      res: headResponse,
      url: makeUrl("/api/transfer/stream?path=" + encodeURIComponent(file)),
    });
    assert.equal(headResponse.status, 200);
    assert.equal(headResponse.headers["Content-Length"], original.length);
    assert.equal(headResponse.headers["Content-Type"], "video/mp4");
    assert.equal(headResponse.body.length, 0);

    for (const [filename, mime] of [
      ["photo.webp", "image/webp"],
      ["report.pdf", "application/pdf"],
      ["sheet.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"],
    ]) {
      const typedFile = path.join(directory, filename);
      await fs.promises.writeFile(typedFile, original);
      const typedResponse = new CapturedResponse();
      await route("HEAD", "/api/transfer/download").handler({
        req: { method: "HEAD", headers: {} },
        res: typedResponse,
        url: makeUrl("/api/transfer/download?path=" + encodeURIComponent(typedFile)),
      });
      assert.equal(typedResponse.headers["Content-Type"], mime);
      assert.equal(typedResponse.body.length, 0);
    }

    const rangeResponse = new CapturedResponse();
    await route("GET", "/api/transfer/stream").handler({
      req: { headers: { range: "bytes=3-6" } },
      res: rangeResponse,
      url: makeUrl("/api/transfer/stream?path=" + encodeURIComponent(file)),
    });
    assert.equal(rangeResponse.status, 206);
    assert.equal(rangeResponse.headers["Content-Range"], "bytes 3-6/10");
    assert.deepEqual(rangeResponse.body, Buffer.from("3456"));

    const badRange = new CapturedResponse();
    await route("GET", "/api/transfer/stream").handler({
      req: { headers: { range: "bytes=50-" } },
      res: badRange,
      url: makeUrl("/api/transfer/stream?path=" + encodeURIComponent(file)),
    });
    assert.equal(badRange.status, 416);
    assert.equal(badRange.headers["Content-Range"], "bytes */10");

    const uploadResponse = new CapturedResponse();
    const uploadBody = Buffer.from("phone file contents");
    const uploadRequest = Readable.from([uploadBody]);
    uploadRequest.headers = { "content-length": String(uploadBody.length) };
    await route("PUT", "/api/transfer/upload").handler({
      req: uploadRequest,
      res: uploadResponse,
      url: makeUrl("/api/transfer/upload?directory=" + encodeURIComponent(directory) + "&name=from-phone.txt"),
    });
    assert.equal(uploadResponse.status, 201);
    assert.deepEqual(await fs.promises.readFile(path.join(directory, "from-phone.txt")), uploadBody);

    const duplicateRequest = Readable.from([Buffer.from("overwrite")]);
    duplicateRequest.headers = { "content-length": "9" };
    await assert.rejects(
      route("PUT", "/api/transfer/upload").handler({
        req: duplicateRequest,
        res: new CapturedResponse(),
        url: makeUrl("/api/transfer/upload?directory=" + encodeURIComponent(directory) + "&name=from-phone.txt"),
      }),
      (error) => error.statusCode === 409,
    );
    assert.deepEqual(await fs.promises.readFile(path.join(directory, "from-phone.txt")), uploadBody);

    const unsafeRequest = Readable.from([]);
    unsafeRequest.headers = { "content-length": "0" };
    await assert.rejects(
      route("PUT", "/api/transfer/upload").handler({
        req: unsafeRequest,
        res: new CapturedResponse(),
        url: makeUrl("/api/transfer/upload?directory=" + encodeURIComponent(directory) + "&name=..%5Coutside.txt"),
      }),
      (error) => error.statusCode === 400,
    );
    assert.equal(await fs.promises.access(path.join(path.dirname(directory), "outside.txt")).then(() => true, () => false), false);

    const originalLink = fs.promises.link;
    fs.promises.link = async () => { const error = new Error("hard links unsupported"); error.code = "EPERM"; throw error; };
    try {
      const fallbackResponse = new CapturedResponse();
      const fallbackBody = Buffer.from("portable file system");
      const fallbackRequest = Readable.from([fallbackBody]);
      fallbackRequest.headers = { "content-length": String(fallbackBody.length) };
      await route("PUT", "/api/transfer/upload").handler({
        req: fallbackRequest,
        res: fallbackResponse,
        url: makeUrl("/api/transfer/upload?directory=" + encodeURIComponent(directory) + "&name=portable.txt"),
      });
      assert.equal(fallbackResponse.status, 201);
      assert.deepEqual(await fs.promises.readFile(path.join(directory, "portable.txt")), fallbackBody);
    } finally {
      fs.promises.link = originalLink;
    }

    let drained = false;
    const invalidLengthRequest = Readable.from([]);
    invalidLengthRequest.headers = { "content-length": String(21 * 1024 * 1024 * 1024) };
    invalidLengthRequest.resume = () => { drained = true; };
    await assert.rejects(
      route("PUT", "/api/transfer/upload").handler({
        req: invalidLengthRequest,
        res: new CapturedResponse(),
        url: makeUrl("/api/transfer/upload?directory=" + encodeURIComponent(directory) + "&name=large.bin"),
      }),
      (error) => error.statusCode === 413,
    );
    assert.equal(drained, true);

    assert.throws(
      () => route("POST", "/api/transfer/settings").handler({
        res: new CapturedResponse(),
        body: { pcShareFolder: "relative\\folder" },
      }),
      (error) => error.statusCode === 400,
    );

    const ping = new CapturedResponse();
    route("GET", "/api/transfer/ping").handler({ res: ping });
    assert.equal(ping.status, 200);
    assert.equal(typeof JSON.parse(ping.body.toString()).at, "number");

    transferSettings.update({ pcShareRead: false, pcShareWrite: false });
    await assert.rejects(
      route("GET", "/api/transfer/stream").handler({
        req: { headers: {} },
        res: new CapturedResponse(),
        url: makeUrl("/api/transfer/stream?path=" + encodeURIComponent(file)),
      }),
      (error) => error.statusCode === 403,
    );
    const deniedUpload = Readable.from([Buffer.from("not allowed")]);
    deniedUpload.headers = { "content-length": "11" };
    await assert.rejects(
      route("PUT", "/api/transfer/upload").handler({
        req: deniedUpload,
        res: new CapturedResponse(),
        url: makeUrl("/api/transfer/upload?directory=" + encodeURIComponent(directory) + "&name=denied.txt"),
      }),
      (error) => error.statusCode === 403,
    );
    transferSettings.update({ pcShareRead: true, pcShareWrite: true });

    const folderRoot = path.join(directory, "Phone Photos");
    const folderCreate = new CapturedResponse();
    await route("POST", "/api/transfer/folder/create").handler({
      req: { resume: () => {} },
      res: folderCreate,
      body: { directory, relativePath: "Phone Photos\\Trip" },
    });
    assert.equal(folderCreate.status, 200);
    assert.equal(await fs.promises.stat(path.join(folderRoot, "Trip")).then((info) => info.isDirectory(), () => false), true);
    await fs.promises.writeFile(path.join(folderRoot, "Trip", "photo.jpg"), Buffer.from("jpeg"));
    const folderManifest = new CapturedResponse();
    await route("GET", "/api/transfer/folder/list").handler({
      req: { headers: {} },
      res: folderManifest,
      url: makeUrl("/api/transfer/folder/list?path=" + encodeURIComponent(folderRoot)),
    });
    const manifest = JSON.parse(folderManifest.body.toString());
    assert.equal(manifest.name, "Phone Photos");
    assert.ok(manifest.folders.includes("Trip"));
    assert.ok(manifest.files.some((file) => file.relativePath === "Trip/photo.jpg"));

    await assert.rejects(
      route("POST", "/api/transfer/open").handler({
        res: new CapturedResponse(),
        body: { path: path.join(directory, "missing.txt") },
      }),
      (error) => error.statusCode === 404,
    );

    await assert.rejects(
      route("POST", "/api/transfer/open").handler({
        res: new CapturedResponse(),
        body: { path: path.join(directory, "program.exe") },
      }),
      (error) => error.statusCode === 400 && /cannot be opened remotely/.test(error.message),
    );

    console.log("25 passed, 0 failed (transfer checks)");
  } finally {
    await rm(directory, { recursive: true, force: true });
    fs.rmSync(settingsRoot, { recursive: true, force: true });
  }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
