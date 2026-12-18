const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");
const { Transform } = require("node:stream");
const { pipeline } = require("node:stream/promises");
const { json } = require("../http-util");
const { ps } = require("../system");
const transferSettings = require("../transfer-settings");

const MAX_UPLOAD_BYTES = 20 * 1024 * 1024 * 1024;
const NEVER_OPEN_ON_PC = new Set([
  ".appref-ms", ".application", ".bat", ".bash", ".cmd", ".com", ".desktop",
  ".exe", ".hta", ".jar", ".js", ".jse", ".lnk", ".msi", ".msp", ".ps1",
  ".ps1xml", ".psd1", ".psm1", ".py", ".pyc", ".pyw", ".rb", ".reg", ".scr",
  ".scf", ".sh", ".vbe", ".vbs", ".wsf", ".wsh",
]);
const MIME_TYPES = {
  ".3g2": "video/3gpp2",
  ".3gp": "video/3gpp",
  ".7z": "application/x-7z-compressed",
  ".aac": "audio/aac",
  ".ac3": "audio/ac3",
  ".aif": "audio/aiff",
  ".aiff": "audio/aiff",
  ".amr": "audio/amr",
  ".ape": "audio/x-monkeys-audio",
  ".arw": "image/x-sony-arw",
  ".avif": "image/avif",
  ".avi": "video/x-msvideo",
  ".bmp": "image/bmp",
  ".bz2": "application/x-bzip2",
  ".cr2": "image/x-canon-cr2",
  ".csv": "text/csv; charset=utf-8",
  ".dng": "image/x-adobe-dng",
  ".doc": "application/msword",
  ".docx": "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
  ".epub": "application/epub+zip",
  ".flac": "audio/flac",
  ".flv": "video/x-flv",
  ".gif": "image/gif",
  ".gz": "application/gzip",
  ".heic": "image/heic",
  ".heif": "image/heif",
  ".htm": "text/html; charset=utf-8",
  ".html": "text/html; charset=utf-8",
  ".jpeg": "image/jpeg",
  ".jpg": "image/jpeg",
  ".json": "application/json",
  ".key": "application/vnd.apple.keynote",
  ".md": "text/markdown; charset=utf-8",
  ".m4a": "audio/mp4",
  ".m4b": "audio/mp4",
  ".m4p": "audio/mp4",
  ".m2ts": "video/mp2t",
  ".m2v": "video/mpeg",
  ".m3u8": "application/vnd.apple.mpegurl",
  ".m4v": "video/mp4",
  ".mkv": "video/x-matroska",
  ".mid": "audio/midi",
  ".midi": "audio/midi",
  ".mp3": "audio/mpeg",
  ".mp4": "video/mp4",
  ".mpg": "video/mpeg",
  ".mov": "video/quicktime",
  ".mpeg": "video/mpeg",
  ".nef": "image/x-nikon-nef",
  ".numbers": "application/vnd.apple.numbers",
  ".odp": "application/vnd.oasis.opendocument.presentation",
  ".ods": "application/vnd.oasis.opendocument.spreadsheet",
  ".odt": "application/vnd.oasis.opendocument.text",
  ".oga": "audio/ogg",
  ".ogg": "audio/ogg",
  ".ogv": "video/ogg",
  ".opus": "audio/ogg",
  ".orf": "image/x-olympus-orf",
  ".pdf": "application/pdf",
  ".png": "image/png",
  ".ppt": "application/vnd.ms-powerpoint",
  ".pptx": "application/vnd.openxmlformats-officedocument.presentationml.presentation",
  ".rar": "application/vnd.rar",
  ".raw": "image/x-panasonic-rw",
  ".rtf": "application/rtf",
  ".svg": "image/svg+xml",
  ".tar": "application/x-tar",
  ".tif": "image/tiff",
  ".tiff": "image/tiff",
  ".ts": "video/mp2t",
  ".txt": "text/plain; charset=utf-8",
  ".webp": "image/webp",
  ".wav": "audio/wav",
  ".webm": "video/webm",
  ".wma": "audio/x-ms-wma",
  ".wmv": "video/x-ms-wmv",
  ".xml": "application/xml",
  ".xls": "application/vnd.ms-excel",
  ".xlsx": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
  ".xz": "application/x-xz",
  ".zip": "application/zip",
};

class TransferError extends Error {
  constructor(status, message) {
    super(message);
    this.statusCode = status;
  }
}

function requireShareAccess(setting, message, req) {
  if (!transferSettings.get()[setting]) {
    if (req) req.resume();
    throw new TransferError(403, message);
  }
}

function safeFilename(name) {
  return typeof name === "string" && name.length > 0 && name.length <= 255 &&
    name !== "." && name !== ".." && !/[<>:"/\\|?*\x00-\x1f]/.test(name) &&
    !/[. ]$/.test(name) && !/^(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\.|$)/i.test(name);
}

function transferFilePath(url) {
  const value = url.searchParams.get("path");
  if (!value || value.length > 4096 || !path.isAbsolute(value))
    throw new TransferError(400, "Choose a valid laptop file.");
  return path.resolve(value);
}

function contentDisposition(filename, disposition) {
  const fallback = filename.replace(/[^\x20-\x7e]|["\\]/g, "_");
  const encoded = encodeURIComponent(filename).replace(/['()*]/g, (character) =>
    `%${character.charCodeAt(0).toString(16).toUpperCase()}`,
  );
  return `${disposition}; filename="${fallback}"; filename*=UTF-8''${encoded}`;
}

function parseRange(value, size) {
  if (!value) return null;
  const match = /^bytes=(\d*)-(\d*)$/.exec(value);
  if (!match || (!match[1] && !match[2]) || size === 0) return false;
  let start, end;
  if (!match[1]) {
    const suffix = Number(match[2]);
    if (!Number.isSafeInteger(suffix) || suffix <= 0) return false;
    start = Math.max(0, size - suffix);
    end = size - 1;
  } else {
    start = Number(match[1]);
    end = match[2] ? Number(match[2]) : size - 1;
  }
  if (!Number.isSafeInteger(start) || !Number.isSafeInteger(end) ||
      start >= size || start > end) return false;
  return { start, end: Math.min(end, size - 1) };
}

async function sendFile(req, res, url, disposition) {
  requireShareAccess("pcShareRead", "PC file sharing is turned off.");
  const file = transferFilePath(url);
  const info = await fs.promises.stat(file).catch(() => null);
  if (!info || !info.isFile()) throw new TransferError(404, "That laptop file is not available.");

  const range = parseRange(req.headers.range, info.size);
  if (range === false) {
    res.writeHead(416, {
      "Accept-Ranges": "bytes",
      "Content-Range": `bytes */${info.size}`,
      "Cache-Control": "no-store",
    });
    return res.end();
  }

  const partial = range !== null;
  const start = partial ? range.start : 0;
  const end = partial ? range.end : info.size - 1;
  const filename = path.basename(file);
  res.writeHead(partial ? 206 : 200, {
    "Accept-Ranges": "bytes",
    "Cache-Control": "no-store",
    "Content-Disposition": contentDisposition(filename, disposition),
    "Content-Length": partial ? end - start + 1 : info.size,
    "Content-Type": MIME_TYPES[path.extname(filename).toLowerCase()] || "application/octet-stream",
    "X-Content-Type-Options": "nosniff",
    ...(partial ? { "Content-Range": `bytes ${start}-${end}/${info.size}` } : {}),
  });
  if (req.method === "HEAD" || !info.size) return res.end();
  await pipeline(fs.createReadStream(file, { start, end }), res);
}

function safeFolderSegment(name) {
  return typeof name === "string" && safeFilename(name);
}

async function createFolder(req, res, body) {
  requireShareAccess("pcShareWrite", "Sending folders to the PC is turned off.", req);
  const directory = typeof body?.directory === "string" ? body.directory : "";
  const relativePath = typeof body?.relativePath === "string" ? body.relativePath : "";
  if (!directory || directory.length > 4096 || !path.isAbsolute(directory) ||
      relativePath.length > 4096) {
    req.resume();
    throw new TransferError(400, "Choose a valid laptop destination folder.");
  }
  const base = path.resolve(directory);
  const baseInfo = await fs.promises.stat(base).catch(() => null);
  if (!baseInfo || !baseInfo.isDirectory()) {
    req.resume();
    throw new TransferError(400, "The selected laptop destination is not a folder.");
  }
  const parts = relativePath.split(/[\\/]+/).filter(Boolean);
  if (parts.length === 0) return json(res, 200, { path: base });
  if (!parts.every(safeFolderSegment)) {
    req.resume();
    throw new TransferError(400, "The phone folder contains an invalid name.");
  }
  const target = path.resolve(base, ...parts);
  if (target !== base && !target.startsWith(base + path.sep)) {
    req.resume();
    throw new TransferError(400, "The phone folder cannot be placed outside the PC share.");
  }
  await fs.promises.mkdir(target, { recursive: true });
  return json(res, 200, { path: target });
}

async function listFolder(req, res, url) {
  requireShareAccess("pcShareRead", "PC folder sharing is turned off.");
  const value = url.searchParams.get("path");
  if (!value || value.length > 4096 || !path.isAbsolute(value))
    throw new TransferError(400, "Choose a valid laptop folder.");
  const root = path.resolve(value);
  const info = await fs.promises.stat(root).catch(() => null);
  if (!info || !info.isDirectory())
    throw new TransferError(404, "That laptop folder is not available.");

  const folders = [];
  const files = [];
  let visited = 0;
  async function walk(current, relative) {
    if (visited++ > 100000) throw new TransferError(413, "This folder has too many items to transfer.");
    const entries = await fs.promises.readdir(current, { withFileTypes: true });
    entries.sort((a, b) => a.name.localeCompare(b.name));
    for (const entry of entries) {
      if (entry.name === "." || entry.name === "..") continue;
      const absolute = path.join(current, entry.name);
      const childRelative = relative ? relative + "/" + entry.name : entry.name;
      if (entry.isDirectory()) {
        folders.push(childRelative);
        await walk(absolute, childRelative);
      } else if (entry.isFile()) {
        const fileInfo = await fs.promises.stat(absolute).catch(() => null);
        if (fileInfo && fileInfo.isFile()) {
          files.push({
            name: entry.name,
            relativePath: childRelative,
            path: absolute,
            bytes: fileInfo.size,
          });
        }
      }
    }
  }
  await walk(root, "");
  return json(res, 200, { name: path.basename(root), folders, files });
}

async function uploadFile(req, res, url) {
  requireShareAccess("pcShareWrite", "Sending files to the PC is turned off.", req);
  const directory = url.searchParams.get("directory");
  const filename = url.searchParams.get("name");
  if (!directory || directory.length > 4096 || !path.isAbsolute(directory) || !safeFilename(filename)) {
    req.resume();
    throw new TransferError(400, "Choose a valid destination folder and filename.");
  }

  const targetDirectory = path.resolve(directory);
  const directoryInfo = await fs.promises.stat(targetDirectory).catch(() => null);
  if (!directoryInfo || !directoryInfo.isDirectory()) {
    req.resume();
    throw new TransferError(400, "The selected laptop destination is not a folder.");
  }

  const contentLength = req.headers["content-length"];
  if (contentLength !== undefined &&
      (!/^\d+$/.test(contentLength) || Number(contentLength) > MAX_UPLOAD_BYTES)) {
    req.resume();
    throw new TransferError(413, "This file exceeds the 20 GB transfer limit.");
  }

  const destination = path.join(targetDirectory, filename);
  try {
    await fs.promises.lstat(destination);
    req.resume();
    throw new TransferError(409, "A file with that name already exists in this folder.");
  } catch (error) {
    if (error.code !== "ENOENT") throw error;
  }
  const temporary = path.join(targetDirectory, `.remotedeck-${crypto.randomBytes(16).toString("hex")}.upload`);
  let received = 0;
  const sizeLimit = new Transform({
    transform(chunk, encoding, callback) {
      received += chunk.length;
      callback(received > MAX_UPLOAD_BYTES
        ? new TransferError(413, "This file exceeds the 20 GB transfer limit.")
        : null, chunk);
    },
  });

  try {
    await pipeline(req, sizeLimit, fs.createWriteStream(temporary, { flags: "wx" }));
    try {
      await fs.promises.link(temporary, destination);
    } catch (error) {
      if (error.code === "EEXIST") throw new TransferError(409, "A file with that name already exists in this folder.");
      if (!["EPERM", "ENOTSUP", "EOPNOTSUPP", "EXDEV"].includes(error.code)) throw error;
      try {
        await fs.promises.copyFile(temporary, destination, fs.constants.COPYFILE_EXCL);
      } catch (copyError) {
        if (copyError.code === "EEXIST") throw new TransferError(409, "A file with that name already exists in this folder.");
        throw copyError;
      }
    }

    return json(res, 201, { name: filename, bytes: received });
  } finally {
    await fs.promises.unlink(temporary).catch(() => {});
  }
}

module.exports = [
  {
    method: "GET", path: "/api/transfer/settings", auth: true,
    handler: ({ res }) => json(res, 200, transferSettings.get()),
  },
  {
    method: "POST", path: "/api/transfer/settings", auth: true,
    handler({ res, body }) {
      try {
        return json(res, 200, transferSettings.update(body));
      } catch (error) {
        if (error.statusCode) throw new TransferError(error.statusCode, error.message);
        throw error;
      }
    },
  },
  {
    method: "GET", path: "/api/transfer/ping", auth: true,
    handler: ({ res }) => json(res, 200, { at: Date.now() }),
  },
  {
    method: "POST", path: "/api/transfer/open", auth: true,
    async handler({ res, body }) {
      requireShareAccess("pcShareRead", "Opening PC files is turned off.");
      const file = typeof body?.path === "string" && body.path.length <= 4096 && path.isAbsolute(body.path)
        ? path.resolve(body.path) : "";
      if (!file) throw new TransferError(400, "Choose a valid laptop file.");
      if (NEVER_OPEN_ON_PC.has(path.extname(file).toLowerCase()))
        throw new TransferError(400, "For safety, executable and script files cannot be opened remotely.");
      const info = await fs.promises.stat(file).catch(() => null);
      if (!info || !info.isFile()) throw new TransferError(404, "That laptop file is not available.");
      await ps("control", { action: "openTransferFile", path: file });
      return json(res, 200, { ok: true });
    },
  },
  {
    method: "POST", path: "/api/transfer/folder/create", auth: true,
    handler: ({ req, res, body }) => createFolder(req, res, body),
  },
  {
    method: "GET", path: "/api/transfer/folder/list", auth: true,
    handler: ({ req, res, url }) => listFolder(req, res, url),
  },
  { method: "HEAD", path: "/api/transfer/download", auth: true, handler: ({ req, res, url }) => sendFile(req, res, url, "attachment") },
  { method: "HEAD", path: "/api/transfer/stream", auth: true, handler: ({ req, res, url }) => sendFile(req, res, url, "inline") },
  { method: "GET", path: "/api/transfer/download", auth: true, handler: ({ req, res, url }) => sendFile(req, res, url, "attachment") },
  { method: "GET", path: "/api/transfer/stream", auth: true, handler: ({ req, res, url }) => sendFile(req, res, url, "inline") },
  { method: "PUT", path: "/api/transfer/upload", auth: true, handler: ({ req, res, url }) => uploadFile(req, res, url) },
];
