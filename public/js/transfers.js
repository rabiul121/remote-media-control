// File transfer and media streaming use the paired HTTPS session.
let transferPath = "";
let transferParent = "";
let transferObjectUrl = "";
let pcShareFolder = "";
let mobileShareLabel = "";
let transferSettingsLoaded = false;
let pcShareRead = true;
let pcShareWrite = true;
let mobileShareWrite = true;
let selectedTransferFiles = new Map();
let transferQueue = null;
let transferQueueCancel = null;
let retryableTransfers = [];
let nativeTransferQueue = null;
let nativeRetryAvailable = false;
let transferFavorites = readTransferList("remotedeck-transfer-favorites");
let recentTransfers = readTransferList("remotedeck-transfer-recent");

const transferCategories = ["Video", "Audio", "Photos", "Documents", "Archives", "Other"];
const transferExtensions = {
  Video: /\.(3g2|3gp|avi|flv|m2ts|m2v|m3u8|m4v|mkv|mov|mp4|mpeg|mpg|ogv|ts|webm|wmv)$/i,
  Audio: /\.(aac|ac3|aif|aiff|amr|ape|flac|m4a|m4b|m4p|mid|midi|mp3|oga|ogg|opus|wav|wma)$/i,
  Photos: /\.(arw|avif|bmp|cr2|dng|gif|heic|heif|jpe?g|nef|orf|png|raw|svg|tiff?|webp)$/i,
  Documents: /\.(csv|docx?|epub|htm|html|json|key|md|numbers|odp|ods|odt|pdf|pptx?|rtf|txt|xml|xlsx?)$/i,
  Archives: /\.(7z|bz2|gz|rar|tar|zip)$/i,
};
const neverOpenOnPc = /\.(appref-ms|application|bat|bash|cmd|com|desktop|exe|hta|jar|js|jse|lnk|msi|msp|ps1|ps1xml|psd1|psm1|py|pyc|pyw|rb|reg|scr|scf|sh|vbe|vbs|wsf|wsh)$/i;

function setTransferStatus(message, error = false) {
  const status = $("#transfer-status");
  status.textContent = message;
  status.classList.toggle("error", error);
}

function transferQuery(path) {
  return path ? "?path=" + encodeURIComponent(path) : "";
}

function readTransferList(key) {
  try {
    const value = JSON.parse(localStorage.getItem(key) || "[]");
    return Array.isArray(value) ? value.filter((item) => item && typeof item.path === "string") : [];
  } catch {
    return [];
  }
}

function rememberTransferFile(item) {
  recentTransfers = [item, ...recentTransfers.filter((entry) => entry.path !== item.path)].slice(0, 20);
  localStorage.setItem("remotedeck-transfer-recent", JSON.stringify(recentTransfers));
  renderTransferShortcuts();
}

function isTransferFavorite(item) {
  return transferFavorites.some((entry) => entry.path === item.path);
}

function toggleTransferFavorite(item) {
  transferFavorites = isTransferFavorite(item)
    ? transferFavorites.filter((entry) => entry.path !== item.path)
    : [item, ...transferFavorites];
  localStorage.setItem("remotedeck-transfer-favorites", JSON.stringify(transferFavorites));
  renderTransferShortcuts();
  loadTransferFolder(transferPath);
}

function renderTransferShortcuts() {
  const host = $("#transfer-shortcut-list");
  if (!host) return;
  host.replaceChildren();
  const entries = [
    ...transferFavorites.map((item) => ({ ...item, shortcut: "★ Starred" })),
    ...recentTransfers.map((item) => ({ ...item, shortcut: "Recent" })),
  ].filter((item, index, list) => list.findIndex((entry) => entry.path === item.path) === index);
  entries.forEach((item) => {
    const row = document.createElement("div");
    row.className = "transfer-row transfer-shortcut";
    const name = document.createElement("span");
    name.className = "transfer-name";
    name.textContent = item.name;
    const detail = document.createElement("span");
    detail.className = "transfer-detail";
    detail.textContent = item.shortcut;
    const actions = document.createElement("div");
    actions.className = "transfer-row-actions";
    actions.append(transferButton("Show folder", () => loadTransferFolder(pcFolderForFile(item.path))));
    if (!neverOpenOnPc.test(item.name)) actions.append(transferButton("Open in PC", () => openPcFile(item)));
    if (secureCredential && secureCredential.openFileOnPhone)
      actions.append(transferButton("Open in Phone", () => openPcFileOnPhone(item)));
    actions.append(transferButton(isTransferFavorite(item) ? "Unstar" : "Star", () => toggleTransferFavorite(item)));
    row.append(name, detail, actions);
    host.append(row);
  });
  if (!entries.length) host.append(Object.assign(document.createElement("div"), {
    className: "file-empty", textContent: "Files you open will appear here.",
  }));
}

function pcFolderForFile(path) {
  const index = Math.max(path.lastIndexOf("\\"), path.lastIndexOf("/"));
  if (index < 0) return "";
  return index === 2 && /^[a-z]:/i.test(path) ? path.slice(0, index + 1) : path.slice(0, index);
}

function fileCategory(item) {
  if (transferCategories.includes(item.category)) return item.category;
  for (const [category, pattern] of Object.entries(transferExtensions)) {
    if (pattern.test(item.name)) return category;
  }
  return "Other";
}

function applyTransferFilters() {
  const search = $("#transfer-search").value.trim().toLocaleLowerCase();
  const category = $("#transfer-category").value;
  $("#transfer-list").querySelectorAll(".transfer-row").forEach((row) => {
    const nameMatches = !search || row.textContent.toLocaleLowerCase().includes(search);
    const categoryMatches = row.classList.contains("transfer-folder") ||
      category === "all" || row.dataset.category === category;
    row.dataset.categoryFiltered = String(!categoryMatches);
    row.dataset.searchFiltered = String(!nameMatches);
  });
}

function renderTransferBreadcrumbs(path) {
  const host = $("#transfer-breadcrumbs");
  host.replaceChildren();
  if (!path) {
    host.textContent = "PC files";
    return;
  }
  const parts = path.split(/[\\/]+/).filter(Boolean);
  host.textContent = parts.join(" › ");
}

function addTransferFolder(item, kind) {
  const row = document.createElement("div");
  row.className = "transfer-row transfer-folder";
  const open = document.createElement("button");
  open.className = "transfer-folder-open";
  open.type = "button";
  const label = document.createElement("span");
  label.className = "transfer-name";
  label.textContent = (kind === "drive" ? "▣ " : "▰ ") + item.name;
  const detail = document.createElement("span");
  detail.className = "transfer-detail";
  detail.textContent = kind === "drive" ? item.path : "Folder";
  open.append(label, detail);
  open.addEventListener("click", () => loadTransferFolder(item.path));
  row.append(open);
  if (kind !== "drive" && secureCredential && secureCredential.saveLaptopFolderToMobile) {
    const actions = document.createElement("div");
    actions.className = "transfer-folder-actions";
    const save = transferButton("Save folder to phone", () => saveLaptopFolderToMobile(item));
    save.disabled = !pcShareRead || !mobileShareWrite;
    actions.append(save);
    row.append(actions);
  }
  row.addEventListener("click", (event) => {
    if (!event.target.closest("button")) loadTransferFolder(item.path);
  });
  $("#transfer-list").append(row);
}

function addPcFile(item) {
  const row = document.createElement("div");
  const category = fileCategory(item);
  row.className = "transfer-row transfer-file";
  row.dataset.category = category;
  const name = document.createElement("span");
  name.className = "transfer-name";
  name.textContent = categoryIcon(category) + " " + item.name;
  const detail = document.createElement("span");
  detail.className = "transfer-detail";
  detail.textContent = category + " · " + formatBytes(item.bytes);
  const heading = document.createElement("div");
  heading.className = "transfer-file-heading";
  const actions = document.createElement("div");
  actions.className = "transfer-row-actions";
  heading.append(makeTransferSelection(item));
  if (!neverOpenOnPc.test(item.name)) {
    const open = transferButton("Open in PC", () => openPcFile(item));
    open.disabled = !pcShareRead;
    actions.append(open);
  }
  if (secureCredential && secureCredential.openFileOnPhone) {
    const open = transferButton("Open in Phone", () => openPcFileOnPhone(item));
    open.disabled = !pcShareRead;
    actions.append(open);
  }
  const save = transferButton("Save to phone", () => downloadLaptopFile(item));
  save.disabled = !pcShareRead || !mobileShareWrite;
  actions.append(save);
  if (secureCredential && secureCredential.saveLaptopFileToMobile && mobileShareLabel && mobileShareWrite) {
    const copy = transferButton("Copy to mobile share", () => saveLaptopFileToMobile(item));
    copy.disabled = !pcShareRead;
    actions.append(copy);
  }
  if (category === "Photos") {
    const preview = transferButton("Preview", () => previewPcPhoto(item));
    preview.disabled = !pcShareRead;
    actions.append(preview);
  }
  if (category === "Video" || category === "Audio") {
    const stream = transferButton("Stream", () => streamLaptopFile(item));
    stream.disabled = !pcShareRead;
    actions.append(stream);
  }
  const star = transferButton(isTransferFavorite(item) ? "★" : "☆", () => toggleTransferFavorite(item));
  star.classList.add("transfer-star");
  star.title = isTransferFavorite(item) ? "Remove from starred files" : "Add to starred files";
  heading.append(name, detail, star);
  row.append(heading, actions);
  $("#transfer-list").append(row);
}

function makeTransferSelection(item) {
  const checkbox = document.createElement("input");
  checkbox.type = "checkbox";
  checkbox.className = "transfer-file-select";
  checkbox.setAttribute("aria-label", "Select " + item.name);
  const key = "pc:" + item.path;
  checkbox.checked = selectedTransferFiles.has(key);
  checkbox.addEventListener("change", () => {
    if (checkbox.checked) selectedTransferFiles.set(key, item);
    else selectedTransferFiles.delete(key);
    updateTransferSelection();
  });
  return checkbox;
}

function updateTransferSelection() {
  const count = selectedTransferFiles.size;
  $("#transfer-selection").classList.toggle("hidden", count === 0);
  $("#transfer-selection-count").textContent = count + (count === 1 ? " file selected" : " files selected");
  const action = $("#transfer-bulk-action");
  action.textContent = "Copy selected to phone";
  action.disabled = !pcShareRead || !mobileShareWrite || !mobileShareLabel || !secureCredential?.saveLaptopFileToMobile;
}

function transferFileJobs(items) {
  return items.map((item) => ({
    name: item.name,
    start: () => secureCredential.saveLaptopFileToMobile(item.path, item.name, ""),
  }));
}

function runTransferQueue(jobs) {
  if (!jobs.length || transferQueue) return;
  transferQueue = { jobs, index: 0, failed: [] };
  transferQueueCancel = null;
  $("#transfer-progress").value = 0;
  $("#transfer-progress-row").classList.remove("hidden");
  $("#transfer-cancel").classList.remove("hidden");
  $("#transfer-retry").classList.add("hidden");
  runNextTransfer();
}

function runNextTransfer() {
  if (!transferQueue) return;
  if (transferQueue.index >= transferQueue.jobs.length) {
    retryableTransfers = transferQueue.failed;
    const completed = transferQueue.jobs.length - transferQueue.failed.length;
    const failed = transferQueue.failed.length;
    transferQueue = null;
    transferQueueCancel = null;
    $("#transfer-cancel").classList.add("hidden");
    $("#transfer-progress").value = 100;
    if (failed) $("#transfer-retry").classList.remove("hidden");
    else $("#transfer-progress-row").classList.add("hidden");
    setTransferStatus(failed
      ? `${completed} transferred; ${failed} failed. Retry failed files or check the connection.`
      : `${completed} file${completed === 1 ? "" : "s"} transferred.`, failed > 0);
    return;
  }
  const job = transferQueue.jobs[transferQueue.index];
  transferQueueCancel = secureCredential?.cancelTransferQueue
    ? () => secureCredential.cancelTransferQueue()
    : null;
  setTransferStatus(`Transferring ${transferQueue.index + 1} of ${transferQueue.jobs.length}: ${job.name}…`);
  try { job.start(); }
  catch (error) { window.remoteTransferFinished(false, error.message); }
}

function transferFinished(success, message) {
  if (!transferQueue) {
    setTransferStatus(message, !success);
    return;
  }
  const job = transferQueue.jobs[transferQueue.index];
  if (!success) transferQueue.failed.push(job);
  transferQueue.index++;
  $("#transfer-progress").value = Math.round(transferQueue.index * 100 / transferQueue.jobs.length);
  setTransferStatus(message, !success);
  runNextTransfer();
}

function transferProgress(name, bytes, totalBytes, speed) {
  const size = totalBytes > 0 ? ` ${formatBytes(bytes)} / ${formatBytes(totalBytes)}` : ` ${formatBytes(bytes)}`;
  const rate = speed > 0 ? ` · ${formatBytes(speed)}/s` : "";
  if (transferQueue && totalBytes > 0) {
    $("#transfer-progress").value = Math.round(
      (transferQueue.index + bytes / totalBytes) * 100 / transferQueue.jobs.length,
    );
  } else if (nativeTransferQueue && totalBytes > 0) {
    $("#transfer-progress").value = Math.round(
      (nativeTransferQueue.finished + bytes / totalBytes) * 100 / nativeTransferQueue.total,
    );
  }
  setTransferStatus((name ? name : "Transferring") + size + rate);
}

async function checkTransferConnection() {
  const label = $("#transfer-connection");
  const started = performance.now();
  try {
    await request("/api/transfer/ping");
    const latency = Math.round(performance.now() - started);
    label.textContent = `LAN ${latency} ms`;
    label.title = latency < 50 ? "Fast local-network response" : latency < 150 ? "Normal local-network response" : "Slow local-network response";
  } catch {
    label.textContent = "Connection unavailable";
    label.title = "Could not reach the paired laptop.";
  }
}

function transferButton(label, action) {
  const button = document.createElement("button");
  button.className = "action-button";
  button.type = "button";
  button.textContent = label;
  button.addEventListener("click", action);
  return button;
}

function categoryIcon(category) {
  return {
    Video: "▶", Audio: "♫", Photos: "▧",
    Documents: "▤", Archives: "▣", Other: "·",
  }[category] || "·";
}

function renderEmptyList(message) {
  $("#transfer-list").replaceChildren(Object.assign(document.createElement("div"), {
    className: "file-empty",
    textContent: message,
  }));
}

async function loadTransferSettings() {
  const data = await request("/api/transfer/settings");
  pcShareFolder = data.pcShareFolder;
  pcShareRead = data.pcShareRead !== false;
  pcShareWrite = data.pcShareWrite !== false;
  $("#transfer-pc-read").checked = pcShareRead;
  $("#transfer-pc-write").checked = pcShareWrite;
  $("#transfer-pc-share-label").textContent = pcShareFolder;
  $("#transfer-destination").textContent = "To PC share: " + pcShareFolder;
  $("#transfer-upload").disabled = !pcShareWrite;
  $("#transfer-folder-upload").disabled = !pcShareWrite;
  $("#transfer-set-pc-share").disabled = false;
  let mobileAccess = {};
  try {
    mobileAccess = secureCredential?.getMobileShareAccess
      ? JSON.parse(secureCredential.getMobileShareAccess() || "{}")
      : JSON.parse(localStorage.getItem("remotedeck-mobile-share-access") || "{}");
  } catch {}
  mobileShareWrite = mobileAccess.write !== false;
  $("#transfer-mobile-write").checked = mobileShareWrite;
  transferSettingsLoaded = true;
  if (secureCredential && secureCredential.getMobileShareLabel) {
    mobileShareLabel = secureCredential.getMobileShareLabel();
    $("#transfer-mobile-share-label").textContent = mobileShareLabel || "Not selected";
  }
  updateTransferSelection();
  renderTransferShortcuts();
}

async function openTransferPage() {
  try {
    if (!transferSettingsLoaded) await loadTransferSettings();
    checkTransferConnection();
    loadTransferFolder();
  } catch (error) {
    setTransferStatus(error.message, true);
  }
}

async function loadTransferFolder(path) {
  if (!transferSettingsLoaded) {
    try { await loadTransferSettings(); }
    catch (error) { setTransferStatus(error.message, true); return; }
  }
  if (path === undefined) path = transferPath || pcShareFolder;
  renderEmptyList("Loading PC files…");
  try {
    const data = await request("/api/files" + transferQuery(path));
    transferPath = data.path || "";
    transferParent = data.parent || "";
    renderTransferBreadcrumbs(transferPath);
    $("#transfer-up").disabled = !transferParent || transferParent === transferPath;
    const list = $("#transfer-list");
    list.replaceChildren();
    const folders = (data.drives || []).concat(data.folders || []);
    folders.sort((a, b) => a.name.localeCompare(b.name));
    folders.forEach((item) => addTransferFolder(item, item.kind));
    (data.files || []).sort((a, b) => a.name.localeCompare(b.name)).forEach(addPcFile);
    if (!list.children.length) renderEmptyList("No files or folders here.");
    applyTransferFilters();
    setTransferStatus(transferPath ? "Choose a file action or folder." : "Choose a PC drive.");
  } catch (error) {
    renderEmptyList(error.message);
    setTransferStatus(error.message, true);
  }
}

function startPhoneFilePicker() {
  if (!pcShareFolder || !pcShareWrite) return;
  if (secureCredential && secureCredential.pickUploadFile) {
    setTransferStatus("Choose a file from your phone…");
    secureCredential.pickUploadFile(pcShareFolder);
    return;
  }
  $("#transfer-file-input").click();
}

function startPhoneFolderPicker() {
  if (!pcShareFolder || !pcShareWrite) return;
  if (secureCredential && secureCredential.pickUploadFolder) {
    setTransferStatus("Choose a folder on your phone…");
    secureCredential.pickUploadFolder(pcShareFolder);
    return;
  }
  $("#transfer-folder-input").click();
}

async function setCurrentPcShare() {
  if (!transferPath) return;
  try {
    const data = await request("/api/transfer/settings", {
      method: "POST",
      body: JSON.stringify({ pcShareFolder: transferPath }),
    });
    pcShareFolder = data.pcShareFolder;
    $("#transfer-pc-share-label").textContent = pcShareFolder;
    $("#transfer-destination").textContent = "To PC share: " + pcShareFolder;
    setTransferStatus("Default PC share folder updated.");
  } catch (error) {
    setTransferStatus(error.message, true);
  }
}

async function savePcShareAccess() {
  const previousRead = pcShareRead;
  const previousWrite = pcShareWrite;
  pcShareRead = $("#transfer-pc-read").checked;
  pcShareWrite = $("#transfer-pc-write").checked;
  try {
    const data = await request("/api/transfer/settings", {
      method: "POST",
      body: JSON.stringify({ pcShareRead, pcShareWrite }),
    });
    pcShareRead = data.pcShareRead;
    pcShareWrite = data.pcShareWrite;
    $("#transfer-upload").disabled = !pcShareWrite;
    updateTransferSelection();
    loadTransferFolder(transferPath);
    setTransferStatus("PC file access updated.");
  } catch (error) {
    pcShareRead = previousRead;
    pcShareWrite = previousWrite;
    $("#transfer-pc-read").checked = previousRead;
    $("#transfer-pc-write").checked = previousWrite;
    setTransferStatus(error.message, true);
  }
}

function saveMobileShareAccess() {
  mobileShareWrite = $("#transfer-mobile-write").checked;
  localStorage.setItem("remotedeck-mobile-share-access", JSON.stringify({
    read: true, write: mobileShareWrite,
  }));
  if (secureCredential?.setMobileShareAccess) {
    secureCredential.setMobileShareAccess(true, mobileShareWrite);
  }
  updateTransferSelection();
  setTransferStatus("Mobile file access updated.");
}

function uploadFromBrowser(files) {
  if (!files.length || !pcShareFolder || !pcShareWrite) return;
  runTransferQueue(Array.from(files).map((file) => ({
    name: file.name,
    start: () => {
      const query = new URLSearchParams({ directory: pcShareFolder, name: file.name });
      const xhr = new XMLHttpRequest();
      const startedAt = performance.now();
      transferQueueCancel = () => xhr.abort();
      xhr.open("PUT", "/api/transfer/upload?" + query);
      xhr.setRequestHeader("Authorization", token ? "Bearer " + token : "");
      xhr.setRequestHeader("Content-Type", "application/octet-stream");
      xhr.upload.onprogress = (event) => {
        const elapsed = Math.max(1, performance.now() - startedAt);
        transferProgress(file.name, event.loaded, event.lengthComputable ? event.total : 0,
          Math.round(event.loaded * 1000 / elapsed));
      };
      xhr.onload = () => {
        let response = {};
        try { response = JSON.parse(xhr.responseText); } catch {}
        window.remoteTransferFinished(xhr.status === 201, xhr.status === 201
          ? `Sent ${file.name} (${formatBytes(response.bytes)}).`
          : (response.error || "File transfer failed."));
      };
      xhr.onerror = () => window.remoteTransferFinished(false, "Network error while sending " + file.name + ".");
      xhr.onabort = () => window.remoteTransferFinished(false, "Transfer cancelled: " + file.name + ".");
      xhr.send(file);
    },
  })));
}

function uploadFolderFromBrowser(files) {
  if (!files.length || !pcShareFolder || !pcShareWrite) return;
  const firstRelative = files[0].webkitRelativePath || files[0].name;
  const rootName = firstRelative.split("/")[0] || "Phone folder";
  const entries = Array.from(files).map((file) => {
    const relative = (file.webkitRelativePath || file.name).replace(/\\/g, "/");
    const parts = relative.split("/").filter(Boolean);
    parts.shift();
    const fileName = parts.pop() || file.name;
    return { file, fileName, relativeFolder: parts.join("\\") };
  });
  runTransferQueue([{
    name: rootName,
    start: async () => {
      try {
        await request("/api/transfer/folder/create", {
          method: "POST",
          body: JSON.stringify({ directory: pcShareFolder, relativePath: rootName }),
        });
        const folderPaths = new Set(entries.map((entry) => entry.relativeFolder).filter(Boolean));
        for (const relativeFolder of folderPaths) {
          await request("/api/transfer/folder/create", {
            method: "POST",
            body: JSON.stringify({
              directory: pcShareFolder,
              relativePath: rootName + "\\" + relativeFolder,
            }),
          });
        }
        for (let index = 0; index < entries.length; index++) {
          const entry = entries[index];
          const directory = folderRelativePath(pcShareFolder, rootName, entry.relativeFolder);
          await uploadBrowserFolderFile(entry.file, directory, entry.fileName);
          transferProgress(entry.fileName, index + 1, entries.length, 0);
        }
        transferFinished(true, `Sent folder ${rootName} (${entries.length} file${entries.length === 1 ? "" : "s"}).`);
      } catch (error) {
        transferFinished(false, error.message);
      }
    },
  }]);
}

function folderRelativePath(base, rootName, relative) {
  return base + (relative ? "\\" + rootName + "\\" + relative : "\\" + rootName);
}

async function uploadBrowserFolderFile(file, directory, fileName) {
  const query = new URLSearchParams({ directory, name: fileName });
  const response = await fetch("/api/transfer/upload?" + query, {
    method: "PUT",
    headers: {
      "Authorization": token ? "Bearer " + token : "",
      "Content-Type": "application/octet-stream",
    },
    body: file,
  });
  if (!response.ok) {
    let message = "File transfer failed.";
    try { message = (await response.json()).error || message; } catch {}
    throw new Error(message);
  }
}

function uploadFinished(success, message) {
  transferFinished(success, message);
  if (success) loadTransferFolder(transferPath);
}

function uploadFilesToDirectory(files, directory) {
  runTransferQueue(Array.from(files).map((file) => ({
    name: file.name,
    start: () => {
      const query = new URLSearchParams({ directory, name: file.name });
      const xhr = new XMLHttpRequest();
      const startedAt = performance.now();
      transferQueueCancel = () => xhr.abort();
      xhr.open("PUT", "/api/transfer/upload?" + query);
      xhr.setRequestHeader("Authorization", token ? "Bearer " + token : "");
      xhr.setRequestHeader("Content-Type", "application/octet-stream");
      xhr.upload.onprogress = (event) => {
        const elapsed = Math.max(1, performance.now() - startedAt);
        transferProgress(file.name, event.loaded, event.lengthComputable ? event.total : 0,
          Math.round(event.loaded * 1000 / elapsed));
      };
      xhr.onload = () => {
        let response = {};
        try { response = JSON.parse(xhr.responseText); } catch {}
        window.remoteTransferFinished(xhr.status === 201, xhr.status === 201
          ? `Sent ${file.name} (${formatBytes(response.bytes)}).`
          : (response.error || "File transfer failed."));
      };
      xhr.onerror = () => window.remoteTransferFinished(false, "Network error while sending " + file.name + ".");
      xhr.onabort = () => window.remoteTransferFinished(false, "Transfer cancelled: " + file.name + ".");
      xhr.send(file);
    },
  })));
}

async function openPcFile(item) {
  rememberTransferFile(item);
  if (!pcShareRead) {
    setTransferStatus("Opening PC files is turned off in Share folders and access.", true);
    return;
  }
  setTransferStatus("Opening " + item.name + " on the PC…");
  try {
    await request("/api/transfer/open", {
      method: "POST",
      body: JSON.stringify({ path: item.path }),
    });
    setTransferStatus("Opened " + item.name + " in its default PC app.");
  } catch (error) {
    setTransferStatus(error.message, true);
  }
}

function openPcFileOnPhone(item) {
  rememberTransferFile(item);
  if (!pcShareRead) {
    setTransferStatus("Opening PC files is turned off in Share folders and access.", true);
    return;
  }
  if (!secureCredential || !secureCredential.openFileOnPhone) {
    setTransferStatus("Open in Phone is available in the Android app.", true);
    return;
  }
  setTransferStatus("Opening " + item.name + " on the phone…");
  secureCredential.openFileOnPhone(item.path);
}

function saveLaptopFileToMobile(item) {
  rememberTransferFile(item);
  if (!pcShareRead || !mobileShareWrite) {
    setTransferStatus("PC reading or mobile saving is turned off in Share folders and access.", true);
    return;
  }
  if (!secureCredential || !secureCredential.saveLaptopFileToMobile || !mobileShareLabel) {
    downloadLaptopFile(item);
    return;
  }
  setTransferStatus("Copying " + item.name + " to the mobile share…");
  secureCredential.saveLaptopFileToMobile(item.path, item.name, "");
}

function saveLaptopFolderToMobile(item) {
  if (!pcShareRead || !mobileShareWrite) {
    setTransferStatus("PC reading or mobile saving is turned off in Share folders and access.", true);
    return;
  }
  if (!secureCredential || !secureCredential.saveLaptopFolderToMobile || !mobileShareLabel) {
    setTransferStatus("Choose a mobile shared folder in the Android app first.", true);
    return;
  }
  setTransferStatus("Copying folder " + item.name + " to the phone…");
  secureCredential.saveLaptopFolderToMobile(item.path, item.name, "");
}

async function downloadLaptopFile(item) {
  rememberTransferFile(item);
  if (!pcShareRead) {
    setTransferStatus("Opening PC files is turned off in Share folders and access.", true);
    return;
  }
  if (secureCredential && secureCredential.downloadFile) {
    setTransferStatus("Preparing phone save location…");
    secureCredential.downloadFile(item.path);
    return;
  }
  const query = new URLSearchParams({ path: item.path });
  setTransferStatus("Downloading file…");
  try {
    const response = await fetch("/api/transfer/download?" + query, { headers: headers() });
    if (!response.ok) {
      const error = await response.json();
      throw new Error(error.error || "Download failed.");
    }
    const blob = await response.blob();
    const link = document.createElement("a");
    transferObjectUrl = URL.createObjectURL(blob);
    link.href = transferObjectUrl;
    link.download = item.name;
    link.click();
    setTransferStatus("Download started: " + item.name);
  } catch (error) {
    setTransferStatus(error.message, true);
  }
}

async function previewPcPhoto(item) {
  rememberTransferFile(item);
  if (!pcShareRead) {
    setTransferStatus("PC file reading is turned off in Share folders and access.", true);
    return;
  }
  stopTransferStream();
  const image = $("#transfer-image-preview");
  image.classList.remove("hidden");
  $("#transfer-player").classList.remove("hidden");
  $("#transfer-playing-name").textContent = item.name;
  const endpoint = "/api/transfer/stream?" + new URLSearchParams({ path: item.path });
  if (secureCredential) image.src = endpoint;
  else {
    try {
      const response = await fetch(endpoint, { headers: headers() });
      if (!response.ok) throw new Error("Could not preview this photo.");
      transferObjectUrl = URL.createObjectURL(await response.blob());
      image.src = transferObjectUrl;
    } catch (error) {
      setTransferStatus(error.message, true);
    }
  }
  setTransferStatus("Photo preview: " + item.name);
}

function mobileShareChanged(label) {
  mobileShareLabel = label || "";
  $("#transfer-mobile-share-label").textContent = mobileShareLabel || "Not selected";
  updateTransferSelection();
}

async function streamLaptopFile(item) {
  rememberTransferFile(item);
  if (!pcShareRead) {
    setTransferStatus("PC file reading is turned off in Share folders and access.", true);
    return;
  }
  stopTransferStream();
  const query = new URLSearchParams({ path: item.path });
  const endpoint = "/api/transfer/stream?" + query;
  const audio = fileCategory(item) === "Audio";
  const player = audio ? $("#transfer-audio") : $("#transfer-video");
  const other = audio ? $("#transfer-video") : $("#transfer-audio");
  other.classList.add("hidden");
  player.classList.remove("hidden");
  $("#transfer-player").classList.remove("hidden");
  $("#transfer-playing-name").textContent = item.name;
  if (secureCredential) {
    player.src = endpoint;
  } else {
    setTransferStatus("Opening stream…");
    try {
      const response = await fetch(endpoint, { headers: headers() });
      if (!response.ok) {
        const error = await response.json();
        throw new Error(error.error || "Could not stream this file.");
      }
      transferObjectUrl = URL.createObjectURL(await response.blob());
      player.src = transferObjectUrl;
    } catch (error) {
      setTransferStatus(error.message, true);
      return;
    }
  }
  player.play().catch(() => {});
  setTransferStatus("Streaming from laptop. Playback support depends on the phone’s media codecs.");
}

function stopTransferStream() {
  for (const selector of ["#transfer-video", "#transfer-audio", "#transfer-image-preview"]) {
    const player = $(selector);
    if (!player) continue;
    if (player.pause) player.pause();
    player.removeAttribute("src");
    if (player.load) player.load();
    player.classList.add("hidden");
  }
  if ($("#transfer-player")) $("#transfer-player").classList.add("hidden");
  if (transferObjectUrl) {
    URL.revokeObjectURL(transferObjectUrl);
    transferObjectUrl = "";
  }
}

window.remoteTransferFinished = uploadFinished;
window.remoteTransferStatus = (message) => setTransferStatus(message);
window.remoteTransferProgress = (name, bytes, totalBytes, speed) =>
  transferProgress(name, bytes, totalBytes, speed);
window.remoteTransferQueueStarted = (total) => {
  nativeTransferQueue = { total, finished: 0 };
  $("#transfer-progress").value = 0;
  $("#transfer-progress-row").classList.remove("hidden");
  $("#transfer-cancel").classList.remove("hidden");
  $("#transfer-retry").classList.add("hidden");
  setTransferStatus(`Preparing ${total} file${total === 1 ? "" : "s"}…`);
};
window.remoteTransferNativeFileFinished = (success, message) => {
  if (!nativeTransferQueue) return;
  nativeTransferQueue.finished++;
  $("#transfer-progress").value = Math.round(nativeTransferQueue.finished * 100 / nativeTransferQueue.total);
  setTransferStatus(message, !success);
};
window.remoteTransferQueueFinished = (successful, failed, cancelled) => {
  nativeTransferQueue = null;
  nativeRetryAvailable = failed > 0;
  $("#transfer-cancel").classList.add("hidden");
  if (!failed) $("#transfer-progress-row").classList.add("hidden");
  if (failed > 0) $("#transfer-retry").classList.remove("hidden");
  setTransferStatus(cancelled
    ? `Transfer cancelled. ${failed} file${failed === 1 ? "" : "s"} can be retried.`
    : `${successful} transferred${failed ? `; ${failed} failed` : ""}.`, failed > 0);
};
window.remoteMobileShareChanged = mobileShareChanged;

$("#transfer-refresh").addEventListener("click", () => loadTransferFolder());
$("#transfer-up").addEventListener("click", () => transferParent && loadTransferFolder(transferParent));
$("#transfer-drives").addEventListener("click", () => loadTransferFolder(""));
$("#transfer-set-pc-share").addEventListener("click", setCurrentPcShare);
$("#transfer-pc-read").addEventListener("change", savePcShareAccess);
$("#transfer-pc-write").addEventListener("change", savePcShareAccess);
$("#transfer-mobile-write").addEventListener("change", saveMobileShareAccess);
$("#transfer-set-mobile-share").addEventListener("click", () => {
  if (secureCredential && secureCredential.chooseMobileShareFolder) secureCredential.chooseMobileShareFolder();
  else setTransferStatus("Choose a mobile shared folder in the Android app.", true);
});
$("#transfer-upload").addEventListener("click", startPhoneFilePicker);
$("#transfer-folder-upload").addEventListener("click", startPhoneFolderPicker);
$("#transfer-bulk-action").addEventListener("click", () => {
  const items = [...selectedTransferFiles.values()];
  if (!items.length) return;
  const jobs = transferFileJobs(items);
  selectedTransferFiles.clear();
  updateTransferSelection();
  runTransferQueue(jobs);
});
$("#transfer-cancel").addEventListener("click", () => {
  if (transferQueueCancel) transferQueueCancel();
  else if (secureCredential?.cancelTransferQueue) secureCredential.cancelTransferQueue();
  if (transferQueue) {
    if (transferQueue.jobs[transferQueue.index]) transferQueue.failed.push(transferQueue.jobs[transferQueue.index]);
    transferQueue.failed.push(...transferQueue.jobs.slice(transferQueue.index + 1));
    transferQueue.index = transferQueue.jobs.length;
    runNextTransfer();
  }
});
$("#transfer-retry").addEventListener("click", () => {
  if (nativeRetryAvailable && secureCredential?.retryFailedUploads) {
    nativeRetryAvailable = false;
    secureCredential.retryFailedUploads();
    $("#transfer-retry").classList.add("hidden");
    return;
  }
  const retry = retryableTransfers;
  retryableTransfers = [];
  $("#transfer-retry").classList.add("hidden");
  runTransferQueue(retry);
});
$("#transfer-search").addEventListener("input", applyTransferFilters);
$("#transfer-category").addEventListener("change", applyTransferFilters);
$("#transfer-file-input").addEventListener("change", (event) => {
  uploadFromBrowser(event.target.files || []);
  event.target.value = "";
});
$("#transfer-folder-input").addEventListener("change", (event) => {
  uploadFolderFromBrowser(event.target.files || []);
  event.target.value = "";
});
renderTransferShortcuts();
