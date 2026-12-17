import Keycloak from "keycloak-js";
import {
  Room,
  RoomEvent,
  ExternalE2EEKeyProvider,
  Track,
  isE2EESupported,
} from "livekit-client";
const $ = (id) => document.getElementById(id),
  view = $("view");
let auth,
  me,
  config,
  room,
  worker,
  held = false,
  serial = Promise.resolve(),
  device;
const notice = (text) => ($("notice").textContent = text);
function el(parent, tag, text = "") {
  const n = document.createElement(tag);
  n.textContent = text;
  parent.append(n);
  return n;
}
function card(title) {
  const p = el(view, "section");
  el(p, "h2", title);
  return p;
}
function action(p, label, fn) {
  const b = el(p, "button", label);
  b.onclick = async () => {
    b.disabled = true;
    try {
      await fn();
    } catch (e) {
      notice(e.message || "Action failed");
    } finally {
      b.disabled = false;
    }
  };
  return b;
}
function field(p, label, type = "text") {
  const n = el(p, "label", label);
  const input = el(n, "input");
  input.type = type;
  input.autocomplete = "off";
  return input;
}
function select(p, items) {
  const s = el(p, "select");
  for (const v of items) el(s, "option", v);
  return s;
}
function reveal(value) {
  $("value").value = value;
  $("secret").showModal();
}
$("done").onclick = () => $("secret").close();
$("secret").onclose = () => ($("value").value = "");
async function api(path, method = "GET", body) {
  await auth.updateToken(45);
  const r = await fetch("/api/" + path, {
    method,
    headers: {
      Authorization: "Bearer " + auth.token,
      "Content-Type": "application/json",
    },
    body: JSON.stringify(body),
    cache: "no-store",
  });
  if (!r.ok)
    throw Error(
      "Request failed (" +
        r.status +
        "). Check permissions, input and session.",
    );
  return r.json();
}
function leave() {
  held = false;
  const r = room;
  room = null;
  r?.disconnect();
  worker?.terminate();
  worker = null;
  $("voice").hidden = true;
  $("audio").replaceChildren();
  notice("Disconnected");
}
function transmit(on) {
  held = on;
  const r = room;
  serial = serial
    .then(async () => {
      if (r && room === r) {
        await r.localParticipant.setMicrophoneEnabled(held);
        if (!held) await r.localParticipant.setMicrophoneEnabled(false);
      }
    })
    .catch(() => {
      leave();
      notice("Microphone unavailable. Disconnected.");
    });
}
const ptt = $("ptt");
ptt.onpointerdown = (e) => {
  if (e.isPrimary) {
    ptt.setPointerCapture(e.pointerId);
    transmit(true);
  }
};
for (const evt of ["pointerup", "pointercancel", "lostpointercapture", "blur"])
  ptt.addEventListener(evt, () => transmit(false));
ptt.onkeydown = (e) => {
  if (e.code === "Space" && !e.repeat) {
    e.preventDefault();
    transmit(true);
  }
};
ptt.onkeyup = (e) => {
  if (e.code === "Space") transmit(false);
};
window.addEventListener("blur", () => {
  if (held) transmit(false);
});
document.addEventListener("visibilitychange", () => {
  if (document.hidden && held) transmit(false);
});
window.addEventListener("pagehide", leave);
$("leave").onclick = leave;
async function connect(channel, keyInput) {
  if (!device) throw Error("Register or select a device in Account.");
  if (!isE2EESupported())
    throw Error("This browser does not support encrypted WebRTC.");
  const key = keyInput.value.trim();
  if (!/^[0-9a-f]{64}$/i.test(key))
    throw Error("Use the 64-character channel key shared separately.");
  keyInput.value = "";
  leave();
  notice("Connecting…");
  const grant = await api(
    "channels/" + channel.id + "/voice/" + device,
    "POST",
  );
  const provider = new ExternalE2EEKeyProvider();
  await provider.setKey(
    Uint8Array.from(key.match(/../g), (x) => parseInt(x, 16)).buffer,
  );
  worker = new Worker("/worker.js");
  const r = new Room({ encryption: { keyProvider: provider, worker } });
  room = r;
  const status = () =>
    ($("participants").textContent =
      r.remoteParticipants.size +
      " other connections · " +
      (grant.publish ? "Push-to-talk" : "Listen only"));
  r.on(RoomEvent.ParticipantConnected, status)
    .on(RoomEvent.ParticipantDisconnected, status)
    .on(RoomEvent.Disconnected, () => {
      if (room === r) leave();
    })
    .on(RoomEvent.TrackSubscribed, (track, pub) => {
      if (track.kind === Track.Kind.Audio && pub.isEncrypted)
        $("audio").append(track.attach());
    })
    .on(RoomEvent.TrackUnsubscribed, (track) =>
      track.detach().forEach((n) => n.remove()),
    )
    .on(RoomEvent.EncryptionError, () => {
      if (room === r) {
        leave();
        notice("Encryption failed. Check the shared key.");
      }
    });
  try {
    await r.setE2EEEnabled(true);
    await r.connect(grant.url, grant.token);
    await r.startAudio();
    status();
    $("room").textContent = channel.name + " · E2EE";
    ptt.hidden = !grant.publish;
    $("voice").hidden = false;
    notice("Connected to private voice");
  } catch {
    leave();
    throw Error("Voice failed. Check browser encryption support, TLS and ICE.");
  }
}
async function account() {
  me = await api("me");
  view.replaceChildren();
  const p = card("Account");
  el(p, "p", "User ID · " + me.id);
  action(p, "Identity settings", () => auth.accountManagement());
  const name = field(p, "Device label");
  action(p, "Register this browser", async () => {
    device = (await api("devices", "POST", { name: name.value })).id;
    sessionStorage.setItem("device", device);
    await account();
  });
  for (const d of me.devices) {
    const row = el(p, "p", d.name);
    action(row, d.id === device ? "Selected" : "Select", () => {
      device = d.id;
      sessionStorage.setItem("device", device);
      return account();
    }).disabled = d.id === device;
    action(row, "Revoke", async () => {
      await api("devices/" + d.id, "DELETE");
      if (device === d.id) {
        leave();
        sessionStorage.removeItem("device");
        device = null;
      }
      await account();
    });
  }
  el(
    card("Connection grants · most recent first"),
    "pre",
    JSON.stringify(me.history, null, 2),
  );
  action(
    card("Delete local platform account"),
    "Delete account and revoke access",
    async () => {
      if (
        confirm(
          "Delete your RADARIX profile? Delete owned networks first. Identity provider records are separate.",
        )
      ) {
        await api("me", "DELETE");
        leave();
        await auth.logout();
      }
    },
  );
}
async function networks() {
  me = await api("me");
  view.replaceChildren();
  const list = card("Private networks");
  if (!me.networks.length)
    el(list, "p", "Join with a private invitation or create your own network.");
  for (const n of me.networks)
    action(list, n.name + " · " + n.role, () => network(n));
  const p = card("Create network"),
    name = field(p, "Name");
  action(p, "Create", async () => {
    await api("networks", "POST", { name: name.value });
    await networks();
  });
  const j = card("Accept invitation"),
    code = field(j, "One-time invitation", "password");
  action(j, "Join", async () => {
    await api("join", "POST", { invitation: code.value });
    await networks();
  });
}
async function network(n) {
  const root = "networks/" + n.id,
    data = await api(root),
    admin = data.role === "admin";
  view.replaceChildren();
  const p = card(n.name + " · " + data.role);
  el(
    p,
    "p",
    "Use a separate random key per channel. Exchange it outside RADARIX and replace it after membership changes.",
  );
  for (const c of data.channels) {
    const row = card(c.name),
      key = field(row, "Channel key", "password");
    action(row, "Connect", () => connect(c, key));
    if (admin)
      action(row, "Generate new key", () =>
        reveal(
          [...crypto.getRandomValues(new Uint8Array(32))]
            .map((x) => x.toString(16).padStart(2, "0"))
            .join(""),
        ),
      );
  }
  const g = card("Gateway manager");
  action(g, "Refresh status", () => network(n));
  for (const x of data.gateways) {
    el(
      g,
      "p",
      [
        x.name,
        x.protocol,
        x.talkgroup,
        x.enabled
          ? x.heartbeat
            ? "Last heartbeat " + new Date(x.heartbeat * 1000).toLocaleString()
            : "Awaiting heartbeat"
          : "Revoked",
      ].join(" · "),
    );
    if (admin && x.enabled)
      action(g, "Revoke " + x.name, async () => {
        await api(root + "/gateways/" + x.id, "DELETE");
        await network(n);
      });
  }
  if (!admin) return;
  const a = card("Add voice channel"),
    name = field(a, "Channel name");
  action(a, "Add channel", async () => {
    await api(root + "/channels", "POST", { name: name.value });
    await network(n);
  });
  if (data.channels.length) {
    const label = field(g, "Source"),
      talk = field(g, "Approved talkgroup label"),
      channel = select(
        g,
        data.channels.map((x) => x.name),
      ),
      protocol = select(g, config.protocols);
    action(g, "Register publisher", async () => {
      const x = await api(root + "/gateways", "POST", {
        name: label.value,
        talkgroup: talk.value,
        channel: data.channels[channel.selectedIndex].id,
        protocol: protocol.value,
      });
      reveal(x.credential);
      await network(n);
    });
  }
  const m = card("Membership"),
    roles = ["listen", "talk", "admin"],
    grant = select(m, roles);
  action(m, "One-hour invitation", async () =>
    reveal(
      (await api(root + "/invites", "POST", { role: grant.value })).invitation,
    ),
  );
  for (const x of data.members) {
    const row = el(m, "p", x.sub + " · " + x.role);
    if (x.sub === n.owner) continue;
    const change = select(row, roles);
    change.value = x.role;
    const path = root + "/members/" + encodeURIComponent(x.sub);
    action(row, "Apply role", async () => {
      await api(path, "PUT", { role: change.value });
      await network(n);
    });
    action(row, "Remove", async () => {
      if (confirm("Remove this member?")) {
        await api(path, "DELETE");
        await network(n);
      }
    });
  }
  if (n.owner === me.id)
    action(m, "Delete network", async () => {
      if (confirm("Delete this network, its channels and invitations?")) {
        await api(root, "DELETE");
        await networks();
      }
    });
}
async function manage() {
  const data = await api("admin");
  view.replaceChildren();
  for (const [title, value] of Object.entries(data))
    el(card(title), "pre", JSON.stringify(value, null, 2));
  for (const id of data.active)
    action(view, "Revoke " + id, async () => {
      await api("admin/sessions/" + id, "DELETE");
      await manage();
    });
  const p = card("Public directory · approved provider pages only"),
    fields = {};
  for (const key of [
    "name",
    "provider",
    "region",
    "category",
    "url",
    "lat",
    "lon",
    "radius",
    "source",
  ])
    fields[key] = field(p, key);
  el(
    p,
    "p",
    "Coverage fields are optional as a group. Use operator-confirmed coordinates, radius in km and source URL.",
  );
  action(p, "Publish listing", async () => {
    await api(
      "directory",
      "POST",
      Object.fromEntries(
        Object.entries(fields)
          .filter(([, x]) => x.value)
          .map(([k, x]) => [k, x.value]),
      ),
    );
    await manage();
  });
  for (const f of await api("directory"))
    action(p, "Remove " + f.name, async () => {
      await api("directory/" + f.id, "DELETE");
      await manage();
    });
}
async function start() {
  config = await (await fetch("/api/config")).json();
  const issuer = new URL(config.issuer);
  auth = new Keycloak({
    url: issuer.origin,
    realm: issuer.pathname.split("/").pop(),
    clientId: config.client,
  });
  await auth.init({
    onLoad: "login-required",
    pkceMethod: "S256",
    checkLoginIframe: false,
  });
  auth.onAuthLogout = leave;
  auth.onTokenExpired = () => auth.updateToken(45).catch(leave);
  device = sessionStorage.getItem("device");
  const nav = $("nav");
  action(nav, "Networks", networks);
  action(nav, "Account", account);
  if (auth.hasRealmRole("radarix-admin")) action(nav, "Administration", manage);
  action(nav, "Sign out", () => {
    leave();
    return auth.logout();
  });
  notice("Signed in");
  await (location.hash === "#account" ? account() : networks());
}
start().catch(() =>
  notice(
    "Console unavailable. Check your sign-in, TLS and service configuration.",
  ),
);
