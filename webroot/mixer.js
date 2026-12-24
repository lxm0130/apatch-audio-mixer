"use strict";

const cli = "/system/bin/sh /data/adb/modules/apatch_audio_mixer/mixerctl";
const statusLine = document.querySelector("#status");
const master = document.querySelector("#master");
const masterValue = document.querySelector("#master-value");
const apps = document.querySelector("#apps");
const reset = document.querySelector("#reset");
const template = document.querySelector("#app-template");
const rows = new Map();
const labels = new Map();
const pending = new Map();
let busy = false;
let scheduled = 0;
let callbackId = 0;

function request(command) {
  return new Promise((resolve, reject) => {
    const bridge = window.ksu;
    if (!bridge || typeof bridge.exec !== "function") {
      reject(new Error("请在 APatch 管理器中打开此面板。"));
      return;
    }
    const name = "_mixerResult" + (++callbackId);
    const timer = setTimeout(() => {
      delete window[name];
      reject(new Error("混音服务连接超时。"));
    }, 7000);
    window[name] = (code, stdout) => {
      clearTimeout(timer);
      delete window[name];
      if (code !== 0 || !stdout) {
        reject(new Error("混音服务未运行。请确认模块已启用，并在安装后重启手机。"));
        return;
      }
      try {
        const result = JSON.parse(stdout);
        if (result.error) throw new Error(result.error);
        resolve(result);
      } catch (error) {
        reject(error);
      }
    };
    try {
      bridge.exec(cli + " " + command, "{}", name);
    } catch (error) {
      clearTimeout(timer);
      delete window[name];
      reject(error);
    }
  });
}

function makeRow(uid) {
  const element = template.content.firstElementChild.cloneNode(true);
  const title = element.querySelector("h3");
  const meta = element.querySelector("p");
  const input = element.querySelector("input");
  const output = element.querySelector("output");
  const icon = element.querySelector("img");
  input.id = "volume-" + uid;
  title.id = "app-" + uid;
  input.setAttribute("aria-labelledby", title.id);
  output.htmlFor = input.id;
  input.addEventListener("input", () => {
    output.value = input.value + "%";
    enqueue("app " + uid, Number(input.value));
  });
  input.addEventListener("change", () => pump());
  icon.addEventListener("error", () => { icon.hidden = true; });
  apps.append(element);
  return {element, title, meta, input, output, icon};
}

function loadLabels(active) {
  const packages = [...new Set(active.flatMap(app => app.packages))]
    .filter(name => !labels.has(name));
  if (!packages.length || typeof window.ksu.getPackagesInfo !== "function") return;
  packages.forEach(name => labels.set(name, name));
  try {
    const infos = JSON.parse(window.ksu.getPackagesInfo(JSON.stringify(packages)));
    for (const info of infos) {
      if (info.appLabel) labels.set(info.packageName, info.appLabel);
    }
  } catch (_) {
    // Package IDs are valid fallback names.
  }
}

function setMasterValue() {
  const fraction = Number(master.max) ? Number(master.value) / Number(master.max) : 0;
  masterValue.value = Math.round(fraction * 100) + "%";
}

function render(data) {
  master.disabled = data.min === data.max;
  master.min = data.min;
  master.max = data.max;
  if (!pending.has("master")) master.value = data.master;
  setMasterValue();
  reset.disabled = false;
  statusLine.classList.remove("error");
  statusLine.textContent = data.inCall ? "通话期间暂停应用音量控制。"
    : data.apps.length ? "" : "当前没有应用在播放。";
  statusLine.hidden = !statusLine.textContent;

  loadLabels(data.apps);
  const present = new Set();
  for (const app of data.apps) {
    present.add(app.uid);
    if (!rows.has(app.uid)) rows.set(app.uid, makeRow(app.uid));
    const row = rows.get(app.uid);
    row.title.textContent = app.packages.map(name => labels.get(name) || name).join("、");
    const details = app.routes.filter(Boolean);
    if (!details.length) details.push("输出设备未上报");
    if (app.packages.length > 1) details.push("这些应用共用音量");
    if (!app.supported) details.push("此类音轨暂不可调");
    else if (app.supported < app.total) details.push("部分音轨可调");
    row.meta.textContent = details.join(" · ");
    const iconUrl = "ksu://icon/" + encodeURIComponent(app.packages[0]);
    if (row.icon.getAttribute("src") !== iconUrl) {
      row.icon.src = iconUrl;
      row.icon.hidden = false;
    }
    row.input.disabled = !app.supported || data.inCall;
    if (!pending.has("app " + app.uid)) {
      row.input.value = app.volume;
      row.output.value = app.supported ? app.volume + "%" : "—";
    }
  }
  for (const [uid, row] of rows) {
    if (!present.has(uid)) {
      row.element.remove();
      rows.delete(uid);
      pending.delete("app " + uid);
    }
  }
}

function enqueue(key, value) {
  pending.set(key, value);
  if (!scheduled) scheduled = setTimeout(pump, 160);
}

async function pump() {
  clearTimeout(scheduled);
  scheduled = 0;
  if (busy || document.hidden) return;
  busy = true;
  const next = pending.entries().next();
  let command = "status";
  if (!next.done) {
    const [key, value] = next.value;
    pending.delete(key);
    command = value === null ? key : key + " " + value;
  }
  try {
    render(await request(command));
  } catch (error) {
    statusLine.hidden = false;
    statusLine.classList.add("error");
    statusLine.textContent = error.message;
  } finally {
    busy = false;
    if (pending.size) scheduled = setTimeout(pump, 160);
  }
}

master.addEventListener("input", () => {
  setMasterValue();
  enqueue("master", Number(master.value));
});
master.addEventListener("change", () => pump());
reset.addEventListener("click", () => {
  if (confirm("将所有应用的独立音量恢复为 100%？")) {
    for (const key of pending.keys()) if (key.startsWith("app ")) pending.delete(key);
    enqueue("reset", null);
    pump();
  }
});
document.addEventListener("visibilitychange", () => { if (!document.hidden) pump(); });
setInterval(pump, 1800);
pump();
