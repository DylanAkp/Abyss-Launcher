const TOKEN_KEY = "abyss_remote_token";
let token = localStorage.getItem(TOKEN_KEY) || "";
let assetTicket = "";
let assetTicketExpiresAt = 0;
let eventSource = null;
let sseRetryTimer = null;
let sseRetryDelayMs = 800;
let lastState = null;

const pairScreen = document.getElementById("pair-screen");
const remoteScreen = document.getElementById("remote-screen");
const pinInput = document.getElementById("pin-input");
const pairBtn = document.getElementById("pair-btn");
const pairError = document.getElementById("pair-error");
const connDot = document.getElementById("conn-dot");
const connLabel = document.getElementById("conn-label");
const ringBtn = document.getElementById("ring-remote-btn");
const powerBtn = document.getElementById("power-btn");
const sleepBanner = document.getElementById("sleep-banner");
const sleepText = document.getElementById("sleep-text");
const wakeBtn = document.getElementById("wake-btn");
const remoteToast = document.getElementById("remote-toast");
const npSkipBtn = document.getElementById("np-skip-btn");
const npSkipLabel = document.getElementById("np-skip-label");
const npSegments = document.getElementById("np-segments");
const npProgress = document.getElementById("np-progress");

const PLAY_PATH = "M8 5v14l11-7z";
const PAUSE_PATH = "M6 19h4V5H6v14zm8-14v14h4V5h-4z";
const I18N = {
  en: {
    pageTitle: "Abyss TV Remote",
    pairTitle: "Pair Phone",
    pairHint: "Settings → Web Remote PIN",
    connect: "Connect",
    invalidPin: "Invalid PIN",
    pinExpired: "PIN expired — check TV",
    rateLimited: "Too many attempts",
    connectionFailed: "Connection failed",
    connection: "Connection",
    connecting: "Connecting",
    connected: "Connected",
    reconnecting: "Reconnecting",
    tabDpad: "D-Pad",
    tabTouchpad: "Touchpad",
    tabApps: "Apps",
    tabMedia: "Media",
    ringRemote: "Ring Physical Remote",
    sleepTv: "Sleep TV",
    wakeTv: "Wake TV",
    powerTooltip: "Tap to sleep/wake • Hold for power menu",
    tvAsleep: "TV is asleep",
    screensaverActive: "Screensaver active",
    wakeBtn: "Wake TV",
    sleepRequiresAccessibility: "Enable Accessibility in TV Settings to sleep TV",
    nowPlaying: "Now Playing",
    playPause: "Play/Pause",
    previous: "Previous",
    rewind10: "Rewind 10s",
    forward10: "Forward 10s",
    next: "Next",
    skipDefault: "Skip",
    skipINTRO: "Skip Intro",
    skipRECAP: "Skip Recap",
    skipCREDITS: "Skip Credits",
    skipPREVIEW: "Skip Preview",
    dpadUp: "Up",
    dpadDown: "Down",
    dpadLeft: "Left",
    dpadRight: "Right",
    touchpadAria: "Swipe touchpad",
    searchApps: "Search...",
    searchMedia: "Movies & shows...",
    back: "Back",
    home: "Home",
    keyboard: "Keyboard",
    volumeDown: "Volume Down",
    mute: "Mute",
    volumeUp: "Volume Up",
    typeText: "Type text...",
    send: "Send",
    continueWatching: "Continue Watching",
    watchlist: "Watchlist",
    noRecentMedia: "No recent media",
    failedToLoad: "Failed to load",
    noResults: "No results"
  },
  fr: {
    pageTitle: "Télécommande Abyss TV",
    pairTitle: "Associer le téléphone",
    pairHint: "Paramètres → Code PIN Télécommande Web",
    connect: "Connecter",
    invalidPin: "Code PIN invalide",
    pinExpired: "Code PIN expiré — vérifiez la TV",
    rateLimited: "Trop de tentatives",
    connectionFailed: "Échec de connexion",
    connection: "Connexion",
    connecting: "Connexion…",
    connected: "Connecté",
    reconnecting: "Reconnexion…",
    tabDpad: "Croix directionnelle",
    tabTouchpad: "Pavé tactile",
    tabApps: "Applications",
    tabMedia: "Médias",
    ringRemote: "Localiser la télécommande",
    sleepTv: "Mettre la TV en veille",
    wakeTv: "Réveiller la TV",
    powerTooltip: "Appuyer : veille/réveil • Maintenir : menu d'alimentation",
    tvAsleep: "TV en veille",
    screensaverActive: "Économiseur d'écran actif",
    wakeBtn: "Réveiller",
    sleepRequiresAccessibility: "Activez l'Accessibilité dans les paramètres TV pour mettre en veille",
    nowPlaying: "Lecture en cours",
    playPause: "Lecture/Pause",
    previous: "Précédent",
    rewind10: "Reculer de 10 s",
    forward10: "Avancer de 10 s",
    next: "Suivant",
    skipDefault: "Passer",
    skipINTRO: "Passer l'intro",
    skipRECAP: "Passer le récapitulatif",
    skipCREDITS: "Passer le générique",
    skipPREVIEW: "Passer l'aperçu",
    dpadUp: "Haut",
    dpadDown: "Bas",
    dpadLeft: "Gauche",
    dpadRight: "Droite",
    touchpadAria: "Pavé tactile",
    searchApps: "Rechercher…",
    searchMedia: "Films & séries…",
    back: "Retour",
    home: "Accueil",
    keyboard: "Clavier",
    volumeDown: "Baisser le volume",
    mute: "Muet",
    volumeUp: "Monter le volume",
    typeText: "Saisir du texte…",
    send: "Envoyer",
    continueWatching: "Reprendre",
    watchlist: "Ma Liste",
    noRecentMedia: "Aucun média récent",
    failedToLoad: "Échec du chargement",
    noResults: "Aucun résultat"
  }
};

let currentLang = "en";
let lastConnKey = "connecting";
let lastMediaHomeData = null;
let skipPending = false;
let powerPending = false;
let toastTimer = null;
let lastSegmentsKey = "";
let progressBaseMs = 0;
let progressBaseAt = 0;
let progressDurationMs = 0;
let progressIsPlaying = false;
let progressTimer = null;

function resolveLanguage(tvLang) {
  const normalized = (tvLang || "auto").toLowerCase();
  if (normalized === "fr" || normalized === "en") return normalized;
  const browserLangs = navigator.languages?.length ? navigator.languages : [navigator.language || "en"];
  return browserLangs.some(l => (l || "").toLowerCase().startsWith("fr")) ? "fr" : "en";
}

function t(key) {
  return (I18N[currentLang] && I18N[currentLang][key]) || I18N.en[key] || key;
}

function applyLanguage(tvLang) {
  const next = resolveLanguage(tvLang);
  const changed = next !== currentLang || document.documentElement.lang !== next;
  currentLang = next;
  if (!changed) return;
  document.documentElement.lang = currentLang;
  document.title = t("pageTitle");
  document.querySelectorAll("[data-i18n]").forEach(el => {
    el.textContent = t(el.dataset.i18n);
  });
  document.querySelectorAll("[data-i18n-placeholder]").forEach(el => {
    el.placeholder = t(el.dataset.i18nPlaceholder);
  });
  document.querySelectorAll("[data-i18n-aria]").forEach(el => {
    el.setAttribute("aria-label", t(el.dataset.i18nAria));
  });
  document.querySelectorAll("[data-i18n-title]").forEach(el => {
    el.title = t(el.dataset.i18nTitle);
  });
  connLabel.textContent = t(lastConnKey);
  if (lastMediaHomeData && !mediaSearch.value.trim() && !document.getElementById("tab-media").classList.contains("hidden")) {
    renderMediaHome(lastMediaHomeData);
  }
}

function haptic() {
  if (navigator.vibrate) navigator.vibrate(15);
}

function showToast(message) {
  if (!message) return;
  remoteToast.textContent = message;
  remoteToast.classList.remove("hidden");
  if (toastTimer) clearTimeout(toastTimer);
  toastTimer = setTimeout(() => {
    remoteToast.classList.add("hidden");
    toastTimer = null;
  }, 3000);
}

async function api(path, body) {
  const res = await fetch(path, {
    method: body !== undefined ? "POST" : "GET",
    headers: {
      "Content-Type": "application/json",
      "X-Remote-Token": token
    },
    body: body !== undefined ? JSON.stringify(body) : undefined
  });
  if (res.status === 401) {
    clearToken();
    throw new Error("Unauthorized");
  }
  return res;
}

function clearToken() {
  localStorage.removeItem(TOKEN_KEY);
  token = "";
  assetTicket = "";
  assetTicketExpiresAt = 0;
  showPair();
}

async function getAssetTicket() {
  if (assetTicket && Date.now() < assetTicketExpiresAt) return assetTicket;
  const res = await api("/api/ticket");
  const data = await res.json();
  assetTicket = data.ticket;
  assetTicketExpiresAt = Date.now() + 45000;
  return assetTicket;
}

async function pair(pin) {
  pairError.textContent = "";
  try {
    const res = await fetch("/api/pair", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ pin, deviceName: navigator.platform || "Phone" })
    });
    if (!res.ok) {
      let errCode = "";
      try { errCode = (await res.json()).error || ""; } catch {}
      pairError.textContent = errCode === "pin_expired"
        ? t("pinExpired")
        : errCode === "rate_limited"
          ? t("rateLimited")
          : t("invalidPin");
      return false;
    }
    const data = await res.json();
    token = data.token;
    localStorage.setItem(TOKEN_KEY, token);
    assetTicket = "";
    assetTicketExpiresAt = 0;
    showRemote();
    return true;
  } catch {
    pairError.textContent = t("connectionFailed");
    return false;
  }
}

function clearSseReconnect() {
  if (sseRetryTimer) {
    clearTimeout(sseRetryTimer);
    sseRetryTimer = null;
  }
}

function scheduleSseReconnect() {
  clearSseReconnect();
  if (!token || document.visibilityState !== "visible") return;
  const delay = sseRetryDelayMs;
  sseRetryDelayMs = Math.min(5000, Math.round(sseRetryDelayMs * 1.6));
  sseRetryTimer = setTimeout(() => {
    sseRetryTimer = null;
    connectSse();
  }, delay);
}

function showPair() {
  clearSseReconnect();
  if (eventSource) { eventSource.close(); eventSource = null; }
  assetTicket = "";
  assetTicketExpiresAt = 0;
  sseRetryDelayMs = 800;
  progressIsPlaying = false;
  progressDurationMs = 0;
  syncProgressTimer();
  pairScreen.classList.remove("hidden");
  remoteScreen.classList.add("hidden");
}

function showRemote() {
  pairScreen.classList.add("hidden");
  remoteScreen.classList.remove("hidden");
  connectSse();
  api("/api/state").then(r => r.json()).then(renderState).catch(() => {});
}

async function connectSse() {
  clearSseReconnect();
  if (!token || document.visibilityState !== "visible") return;
  if (eventSource) { eventSource.close(); eventSource = null; }
  connDot.classList.remove("online");
  lastConnKey = "connecting";
  connLabel.textContent = t("connecting");
  let ticket;
  try {
    assetTicket = "";
    assetTicketExpiresAt = 0;
    ticket = await getAssetTicket();
  } catch {
    if (token) scheduleSseReconnect();
    return;
  }
  if (!token) return;
  const es = new EventSource(`/api/events?ticket=${encodeURIComponent(ticket)}`);
  eventSource = es;
  es.onopen = () => {
    if (eventSource !== es) return;
    sseRetryDelayMs = 800;
    connDot.classList.add("online");
    lastConnKey = "connected";
    connLabel.textContent = t("connected");
  };
  es.onmessage = (e) => {
    try { renderState(JSON.parse(e.data)); } catch {}
  };
  es.onerror = async () => {
    if (eventSource !== es) return;
    connDot.classList.remove("online");
    lastConnKey = "reconnecting";
    connLabel.textContent = t("reconnecting");
    es.close();
    eventSource = null;
    assetTicket = "";
    assetTicketExpiresAt = 0;
    try {
      const res = await fetch("/api/state", { headers: { "X-Remote-Token": token } });
      if (res.status === 401) { clearToken(); return; }
      if (res.ok) {
        res.json().then(renderState).catch(() => {});
      }
    } catch {}
    scheduleSseReconnect();
  };
}

function updateProgressBar() {
  if (progressDurationMs <= 0) {
    npProgress.style.width = "0%";
    return;
  }
  const elapsed = progressIsPlaying ? Math.max(0, Date.now() - progressBaseAt) : 0;
  const pos = Math.min(progressDurationMs, Math.max(0, progressBaseMs + elapsed));
  npProgress.style.width = `${(pos / progressDurationMs) * 100}%`;
}

function syncProgressTimer() {
  const shouldRun = progressIsPlaying && progressDurationMs > 0 && document.visibilityState === "visible";
  if (shouldRun && !progressTimer) {
    progressTimer = setInterval(updateProgressBar, 1000);
  } else if (!shouldRun && progressTimer) {
    clearInterval(progressTimer);
    progressTimer = null;
  }
}

function renderSkipSegments(segments, durationMs, activeSeg) {
  const list = Array.isArray(segments) ? segments : [];
  const activeKey = activeSeg ? `${activeSeg.type}:${activeSeg.startMs}:${activeSeg.endMs ?? ""}` : "";
  const key = durationMs > 0 && list.length > 0
    ? `${durationMs}|${activeKey}|${list.map(s => `${s.type}:${s.startMs}:${s.endMs ?? ""}`).join(",")}`
    : "";
  if (key === lastSegmentsKey) return;
  lastSegmentsKey = key;
  npSegments.innerHTML = "";
  if (!key) return;
  list.forEach(seg => {
    const start = Math.max(0, seg.startMs || 0);
    const end = seg.endMs != null ? Math.min(durationMs, seg.endMs) : durationMs;
    if (end <= start) return;
    const mark = document.createElement("div");
    mark.className = "np-segment-mark";
    if (activeSeg && activeSeg.type === seg.type && activeSeg.startMs === seg.startMs) {
      mark.classList.add("active");
    }
    mark.style.left = `${(start / durationMs) * 100}%`;
    mark.style.width = `${((end - start) / durationMs) * 100}%`;
    npSegments.appendChild(mark);
  });
}

function renderSkipButton(activeSeg) {
  if (!activeSeg) {
    npSkipBtn.classList.add("hidden");
    skipPending = false;
    npSkipBtn.disabled = false;
    return;
  }
  const key = `skip${activeSeg.type}`;
  const label = (I18N[currentLang] && I18N[currentLang][key]) || t("skipDefault");
  npSkipLabel.textContent = label;
  npSkipBtn.setAttribute("aria-label", label);
  npSkipBtn.classList.remove("hidden");
  if (!skipPending) {
    npSkipBtn.disabled = false;
  }
}

function renderState(state) {
  applyLanguage(state.language);
  const appsChanged = !lastState || (lastState.apps?.length !== state.apps?.length);
  lastState = state;
  ringBtn.classList.toggle("hidden", !state.canRingRemote);

  const isAsleep = state.isScreenOn === false;
  const isDreaming = !isAsleep && !!state.isDreaming;
  const isInactive = isAsleep || isDreaming;
  powerBtn.classList.toggle("sleeping", isInactive);
  powerBtn.classList.toggle("needs-perm", !isInactive && state.accessibilityEnabled === false);
  powerBtn.setAttribute("aria-label", isInactive ? t("wakeTv") : t("sleepTv"));
  sleepBanner.classList.toggle("hidden", !isInactive);
  if (isInactive) {
    sleepText.textContent = isAsleep ? t("tvAsleep") : t("screensaverActive");
  }

  const np = state.nowPlaying;
  const npEl = document.getElementById("now-playing");
  if (!np) {
    npEl.classList.add("hidden");
    progressIsPlaying = false;
    progressDurationMs = 0;
    syncProgressTimer();
    renderSkipSegments([], 0, null);
    renderSkipButton(null);
  } else {
    npEl.classList.remove("hidden");
    document.getElementById("np-source").textContent = np.sourceApp || t("nowPlaying");
    document.getElementById("np-title").textContent = np.title || "";
    document.getElementById("np-sub").textContent = np.subtitle || "";
    document.querySelector("#np-play-icon path").setAttribute("d", np.isPlaying ? PAUSE_PATH : PLAY_PATH);
    const art = document.getElementById("np-art");
    if (np.artworkUrl) { art.src = np.artworkUrl; art.classList.remove("hidden"); }
    else { art.classList.add("hidden"); }
    progressBaseMs = np.positionMs || 0;
    progressBaseAt = Date.now();
    progressDurationMs = np.durationMs || 0;
    progressIsPlaying = !!np.isPlaying;
    updateProgressBar();
    syncProgressTimer();
    renderSkipSegments(np.skipSegments, progressDurationMs, np.activeSkipSegment);
    renderSkipButton(np.activeSkipSegment);
  }

  if (appsChanged && !document.getElementById("tab-apps").classList.contains("hidden")) {
    renderApps(appsSearch.value);
  }
}

const REPEAT_KEYS = new Set(["DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT", "DEL"]);

document.querySelectorAll("[data-key]").forEach(btn => {
  let pressTimer = null;
  let repeatTimer = null;
  let longPressFired = false;
  const key = btn.dataset.key;
  const clearPress = () => {
    if (pressTimer) { clearTimeout(pressTimer); pressTimer = null; }
    if (repeatTimer) { clearInterval(repeatTimer); repeatTimer = null; }
  };
  btn.addEventListener("pointerdown", () => {
    clearPress();
    longPressFired = false;
    if (REPEAT_KEYS.has(key)) {
      pressTimer = setTimeout(() => {
        longPressFired = true;
        haptic();
        api("/api/key", { key }).catch(() => {});
        repeatTimer = setInterval(() => {
          api("/api/key", { key }).catch(() => {});
        }, 130);
      }, 380);
    } else {
      pressTimer = setTimeout(() => {
        longPressFired = true;
        haptic();
        api("/api/key", { key, longPress: true }).catch(() => {});
      }, 450);
    }
  });
  ["pointerup", "pointercancel", "pointerleave"].forEach(ev => {
    btn.addEventListener(ev, clearPress);
  });
  btn.addEventListener("click", () => {
    clearPress();
    if (longPressFired) {
      longPressFired = false;
      return;
    }
    haptic();
    api("/api/key", { key }).catch(() => {});
  });
});

document.getElementById("np-play").addEventListener("click", () => {
  haptic();
  api("/api/key", { key: "PLAY_PAUSE" }).catch(() => {});
});

npSkipBtn.addEventListener("click", () => {
  const seg = lastState?.nowPlaying?.activeSkipSegment;
  if (!seg || skipPending) return;
  haptic();
  skipPending = true;
  npSkipBtn.disabled = true;
  api("/api/skip", { type: seg.type, startMs: seg.startMs })
    .then(res => {
      if (res.status === 404 || (res.ok && (!eventSource || eventSource.readyState !== EventSource.OPEN))) {
        return api("/api/state").then(r => r.json()).then(renderState);
      }
    })
    .catch(() => {})
    .finally(() => {
      skipPending = false;
      npSkipBtn.disabled = false;
    });
});

document.querySelectorAll("[data-vol]").forEach(btn => {
  btn.addEventListener("click", () => {
    haptic();
    api("/api/volume", { action: btn.dataset.vol }).catch(() => {});
  });
});

ringBtn.addEventListener("click", () => {
  haptic();
  api("/api/remote/ring", {}).catch(() => {});
});

function sendPower(action) {
  if (powerPending) return;
  haptic();
  powerPending = true;
  powerBtn.disabled = true;
  wakeBtn.disabled = true;
  api("/api/power", { action })
    .then(res => {
      if (res.status === 409) {
        showToast(t("sleepRequiresAccessibility"));
        return;
      }
      if (res.ok && (!eventSource || eventSource.readyState !== EventSource.OPEN)) {
        return api("/api/state").then(r => r.json()).then(renderState);
      }
    })
    .catch(() => {})
    .finally(() => {
      powerPending = false;
      powerBtn.disabled = false;
      wakeBtn.disabled = false;
    });
}

(() => {
  let pressTimer = null;
  let longPressFired = false;
  const clearPress = () => {
    if (pressTimer) { clearTimeout(pressTimer); pressTimer = null; }
  };
  powerBtn.addEventListener("pointerdown", () => {
    clearPress();
    longPressFired = false;
    pressTimer = setTimeout(() => {
      longPressFired = true;
      sendPower("DIALOG");
    }, 450);
  });
  ["pointerup", "pointercancel", "pointerleave"].forEach(ev => {
    powerBtn.addEventListener(ev, clearPress);
  });
  powerBtn.addEventListener("click", () => {
    clearPress();
    if (longPressFired) {
      longPressFired = false;
      return;
    }
    sendPower("TOGGLE");
  });
})();

wakeBtn.addEventListener("click", () => sendPower("WAKE"));

// Segmented tab switcher
document.querySelectorAll(".seg-btn").forEach(btn => {
  btn.addEventListener("click", () => {
    haptic();
    const tab = btn.dataset.tab;
    document.querySelectorAll(".seg-btn").forEach(b => b.classList.toggle("active", b === btn));
    document.getElementById("tab-dpad").classList.toggle("hidden", tab !== "dpad");
    document.getElementById("tab-touchpad").classList.toggle("hidden", tab !== "touchpad");
    document.getElementById("tab-apps").classList.toggle("hidden", tab !== "apps");
    document.getElementById("tab-media").classList.toggle("hidden", tab !== "media");
    document.getElementById("remote-dock").classList.toggle("hidden", tab === "apps" || tab === "media");
    if (tab === "apps") renderApps(appsSearch.value);
    if (tab === "media" && !mediaSearch.value.trim()) loadMediaHome();
  });
});

// Swipe-threshold D-pad (56px) + tap/hold for OK
const touchpad = document.getElementById("touchpad");
let startX = 0, startY = 0, moved = false, padTimer = null, padLongFired = false;
touchpad.addEventListener("touchstart", (e) => {
  const t = e.touches[0];
  startX = t.clientX;
  startY = t.clientY;
  moved = false;
  padLongFired = false;
  if (padTimer) clearTimeout(padTimer);
  padTimer = setTimeout(() => {
    if (!moved) {
      padLongFired = true;
      haptic();
      api("/api/key", { key: "DPAD_CENTER", longPress: true }).catch(() => {});
    }
  }, 450);
});
touchpad.addEventListener("touchmove", (e) => {
  e.preventDefault();
  const t = e.touches[0];
  const dx = t.clientX - startX;
  const dy = t.clientY - startY;
  if (Math.hypot(dx, dy) >= 56) {
    moved = true;
    if (padTimer) { clearTimeout(padTimer); padTimer = null; }
    const key = Math.abs(dx) > Math.abs(dy)
      ? (dx > 0 ? "DPAD_RIGHT" : "DPAD_LEFT")
      : (dy > 0 ? "DPAD_DOWN" : "DPAD_UP");
    startX = t.clientX;
    startY = t.clientY;
    haptic();
    api("/api/key", { key }).catch(() => {});
  }
}, { passive: false });
touchpad.addEventListener("touchend", () => {
  if (padTimer) { clearTimeout(padTimer); padTimer = null; }
  if (!moved && !padLongFired) {
    haptic();
    api("/api/key", { key: "DPAD_CENTER" }).catch(() => {});
  }
});

// Apps grid
const appsGrid = document.getElementById("apps-grid");
const appsSearch = document.getElementById("apps-search");
function renderApps(filter = "") {
  const apps = (lastState?.apps || []).filter(a => a.label.toLowerCase().includes(filter.toLowerCase()));
  appsGrid.innerHTML = "";
  apps.forEach(a => {
    const tile = document.createElement("button");
    tile.className = "m3-app-tile";
    const img = document.createElement("img");
    img.className = "m3-app-icon";
    img.loading = "lazy";
    getAssetTicket().then(t => {
      img.src = `/api/app-icon/${encodeURIComponent(a.packageName)}?ticket=${encodeURIComponent(t)}`;
    }).catch(() => {});
    img.alt = "";
    const name = document.createElement("span");
    name.className = "m3-app-name";
    name.textContent = a.label;
    tile.appendChild(img);
    tile.appendChild(name);
    tile.onclick = () => {
      haptic();
      api("/api/launch", { packageName: a.packageName }).catch(() => {});
    };
    appsGrid.appendChild(tile);
  });
}
appsSearch.oninput = (e) => renderApps(e.target.value);

// Media tab (Continue Watching, Watchlist, Search)
const mediaContent = document.getElementById("media-content");
const mediaSearch = document.getElementById("media-search");
let searchTimer = null;

function createMediaCard(item) {
  const card = document.createElement("button");
  card.className = "media-card";
  const wrap = document.createElement("div");
  wrap.className = "media-poster-wrap";
  if (item.posterUrl) {
    const img = document.createElement("img");
    img.className = "media-poster";
    img.loading = "lazy";
    img.src = item.posterUrl;
    img.alt = "";
    wrap.appendChild(img);
  }
  if (item.progressPct > 0) {
    const track = document.createElement("div");
    track.className = "media-prog-track";
    const fill = document.createElement("div");
    fill.className = "media-prog-fill";
    fill.style.width = `${item.progressPct}%`;
    track.appendChild(fill);
    wrap.appendChild(track);
  }
  const title = document.createElement("div");
  title.className = "media-card-title";
  title.textContent = item.title;
  card.appendChild(wrap);
  card.appendChild(title);
  card.onclick = () => {
    haptic();
    api("/api/media/play", { id: item.id }).catch(() => {});
  };
  return card;
}

function renderMediaHome(data) {
  lastMediaHomeData = data;
  mediaContent.innerHTML = "";
  const sections = [
    { label: t("continueWatching"), items: data.continueWatching || [] },
    { label: t("watchlist"), items: data.watchlist || [] }
  ].filter(s => s.items.length > 0);

  if (sections.length === 0) {
    const empty = document.createElement("div");
    empty.className = "media-empty";
    empty.textContent = t("noRecentMedia");
    mediaContent.appendChild(empty);
    return;
  }
  sections.forEach(s => {
    const h = document.createElement("div");
    h.className = "media-section-title";
    h.textContent = s.label;
    const row = document.createElement("div");
    row.className = "media-grid";
    s.items.forEach(item => row.appendChild(createMediaCard(item)));
    mediaContent.appendChild(h);
    mediaContent.appendChild(row);
  });
}

function showMediaLoading() {
  mediaContent.innerHTML = '<div class="m3-loader-wrap"><div class="m3-spinner"></div></div>';
}

function loadMediaHome() {
  showMediaLoading();
  api("/api/media/home").then(r => r.json()).then(renderMediaHome).catch(() => {
    mediaContent.innerHTML = "";
    const empty = document.createElement("div");
    empty.className = "media-empty";
    empty.textContent = t("failedToLoad");
    mediaContent.appendChild(empty);
  });
}

mediaSearch.oninput = (e) => {
  clearTimeout(searchTimer);
  const q = e.target.value.trim();
  if (q.length < 2) {
    loadMediaHome();
    return;
  }
  showMediaLoading();
  searchTimer = setTimeout(() => {
    api(`/api/media/search?q=${encodeURIComponent(q)}`)
      .then(r => r.json())
      .then(items => {
        mediaContent.innerHTML = "";
        if (!items.length) {
          const empty = document.createElement("div");
          empty.className = "media-empty";
          empty.textContent = t("noResults");
          mediaContent.appendChild(empty);
          return;
        }
        const grid = document.createElement("div");
        grid.className = "media-grid";
        items.forEach(item => grid.appendChild(createMediaCard(item)));
        mediaContent.appendChild(grid);
      })
      .catch(() => {});
  }, 300);
};

// Keyboard modal
const kbdModal = document.getElementById("kbd-modal");
const kbdInput = document.getElementById("kbd-input");
document.getElementById("kbd-open-btn").onclick = () => { kbdModal.classList.remove("hidden"); kbdInput.focus(); };
kbdModal.onclick = (e) => { if (e.target === kbdModal) kbdModal.classList.add("hidden"); };
document.getElementById("kbd-send-btn").onclick = () => {
  if (!kbdInput.value) return;
  haptic();
  api("/api/text", { text: kbdInput.value }).catch(() => {});
  kbdInput.value = "";
  kbdModal.classList.add("hidden");
};

pairBtn.onclick = () => pair(pinInput.value.trim());

document.addEventListener("visibilitychange", () => {
  syncProgressTimer();
  if (document.visibilityState === "visible" && token) {
    sseRetryDelayMs = 800;
    connectSse();
    api("/api/state").then(r => r.json()).then(renderState).catch(() => {});
  } else {
    clearSseReconnect();
  }
});

window.addEventListener("online", () => {
  if (token && document.visibilityState === "visible") {
    sseRetryDelayMs = 800;
    connectSse();
    api("/api/state").then(r => r.json()).then(renderState).catch(() => {});
  }
});

(async function init() {
  applyLanguage("auto");
  const params = new URLSearchParams(window.location.search);
  const qrPin = params.get("pair");
  if (qrPin) {
    history.replaceState({}, "", window.location.pathname);
    if (await pair(qrPin)) return;
  }
  if (token) showRemote();
  else showPair();
})();
