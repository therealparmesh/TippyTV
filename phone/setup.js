"use strict";
const byId = (id) => document.getElementById(id);
const token = location.hash.slice(1);
const backup = location.pathname === "/backup";
history.replaceState(null, "", location.pathname);
const form = byId("setup");
const method = byId("method");
const submit = form.querySelector('button[type="submit"]');
const pin = byId("pin");
const fileInput = byId("backup");
let restoreFile;
const sourceFields = [
  "name",
  "address",
  "user",
  "password",
  "guide",
  "backup",
  "pin",
].map(byId);
const validPin = (value) => /^[0-9]{4,8}$/.test(value);
function configure() {
  const playlist = method.value === "playlist",
    xtream = method.value === "xtream",
    restore = method.value === "restore";
  for (const [id, visible] of Object.entries({
    address: Boolean(method.value) && !restore,
    name: playlist || xtream,
    guide: playlist,
    user: xtream || method.value === "jellyfin",
    password: xtream || method.value === "jellyfin",
    backup: restore,
    pin: restore && Boolean(restoreFile?.data),
  })) {
    const field = byId(id);
    field.parentElement.hidden = !visible;
    field.disabled = !visible;
    field.required = visible && id !== "guide" && (id !== "password" || xtream);
  }
  submit.disabled = !method.value || (restore && !restoreFile);
  byId("addressLabel").textContent = playlist
    ? "Playlist URL or Gist"
    : xtream
      ? "Server URL (http:// or https://)"
      : "Server address";
  byId("name").placeholder = "Living room";
  byId("address").placeholder = playlist
    ? "https://example.com/channels.m3u"
    : xtream
      ? "https://provider.example:8080"
      : "http://192.168.1.10:8096";
  byId("guide").placeholder = "https://example.com/guide.xml";
}
function validUrl(value, server) {
  const trimmed = value.trim();
  if (!trimmed) return false;
  const candidate =
    server && !trimmed.includes("://") ? "http://" + trimmed : trimmed;
  try {
    const url = new URL(candidate);
    return (
      (url.protocol === "http:" || url.protocol === "https:") &&
      (!server || (!url.username && !url.password && !/[?#]/.test(candidate)))
    );
  } catch {
    return false;
  }
}
function finish(message) {
  form.inert = false;
  form.reset();
  form.replaceChildren(byId("message"));
  byId("message").textContent = message;
}
function download(file) {
  finish("Your backup is ready.");
  const link = document.createElement("a");
  link.href = URL.createObjectURL(file);
  link.download = `tippytv-profiles-${new Date().toISOString().slice(0, 10)}.json`;
  link.textContent = "Download backup";
  form.append(link);
  link.click();
}
async function send(action) {
  const cancel = action === "cancel";
  if (form.inert) return;
  const choice = backup ? "backup" : method.value;
  if (!cancel) {
    const playlist = choice === "playlist";
    if (choice === "backup" || choice === "restore") {
      if (action !== "skip" && !pin.disabled && !validPin(pin.value)) {
        byId("message").textContent = "Enter a 4–8 digit PIN.";
        pin.focus();
        return;
      }
    } else if (!validUrl(byId("address").value, !playlist)) {
      byId("message").textContent = playlist
        ? "Enter an HTTP or HTTPS playlist URL."
        : "Enter an HTTP or HTTPS server address without credentials, a query, or a fragment.";
      byId("address").focus();
      return;
    }
    if (
      playlist &&
      byId("guide").value.trim() &&
      !validUrl(byId("guide").value, false)
    ) {
      byId("message").textContent = "Enter an HTTP or HTTPS guide URL.";
      byId("guide").focus();
      return;
    }
    byId("message").textContent = "";
  }
  const data = { method: cancel ? "cancel" : choice };
  try {
    if (backup && action === "submit") data.pin = pin.value;
    else if (!cancel && !backup)
      for (const field of sourceFields) {
        if (!field.disabled)
          data[field.id] = field.type === "file" ? restoreFile : field.value;
      }
    form.inert = true;
    const response = await fetch("/finish", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: "Bearer " + token,
      },
      body: JSON.stringify(data),
      cache: "no-store",
      credentials: "omit",
      redirect: "error",
    });
    if (response.ok && cancel)
      finish(
        backup
          ? "Backup canceled. You can close this page."
          : "Setup canceled. You can close this page.",
      );
    else if (response.ok && backup) {
      download(await response.blob());
    } else if (response.ok)
      finish("Continue on your TV. You can close this page.");
    else if (response.status === 413)
      byId("message").textContent = "Backup exceeds 4 MiB.";
    else if (response.status === 400)
      byId("message").textContent =
        choice === "restore"
          ? "Check the backup file and PIN, then try again."
          : "Check the required fields and try again.";
    else finish("Scan a new code on your TV to start again.");
  } catch {
    if (backup && !cancel)
      byId("message").textContent =
        "Download interrupted. Try again or scan a new code.";
    else finish("Check your TV. If setup did not continue, scan a new code.");
  } finally {
    form.inert = false;
  }
}
let source = method.value;
method.onchange = () => {
  const selected = method.value;
  const jellyfin = (value) => value === "quick" || value === "jellyfin";
  if (!(jellyfin(source) && jellyfin(selected))) {
    for (const field of sourceFields) field.value = "";
  }
  restoreFile = null;
  byId("message").textContent = "";
  source = selected;
  configure();
};
fileInput.onchange = async () => {
  const file = fileInput.files[0];
  restoreFile = null;
  pin.value = "";
  configure();
  byId("message").textContent = "";
  if (!file) return;
  if (file.size > 4 * 1024 * 1024) {
    byId("message").textContent = "Backup exceeds 4 MiB.";
    return;
  }
  try {
    const parsed = JSON.parse(await file.text());
    if (file !== fileInput.files[0]) return;
    if (
      parsed?.tippytv !== 1 ||
      !(parsed.data || Array.isArray(parsed.profiles))
    )
      throw new Error();
    restoreFile = parsed;
    configure();
    if (!pin.disabled) pin.focus();
  } catch {
    if (file === fileInput.files[0])
      byId("message").textContent = "Choose a TippyTV backup file.";
  }
};
form.onsubmit = (e) => {
  e.preventDefault();
  send("submit");
};
byId("skip").onclick = () => send("skip");
byId("cancel").onclick = () => send("cancel");
configure();
if (backup) {
  byId("title").textContent = "Back up profiles";
  method.parentElement.hidden = method.disabled = true;
  pin.parentElement.hidden = pin.disabled = false;
  byId("pinLabel").textContent = "PIN (4–8 digits)";
  byId("skip").hidden = byId("note").hidden = false;
  submit.textContent = "Download backup";
  pin.oninput = () => (submit.disabled = !validPin(pin.value));
  pin.focus();
}
if (!token) finish("Scan the code on your TV to open a new setup session.");
