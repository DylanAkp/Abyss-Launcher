const TOKEN_KEY = "abyss_remote_token";
let token = localStorage.getItem(TOKEN_KEY) || "";
let assetTicket = "";
let assetTicketExpiresAt = 0;
let assetTicketPromise = null;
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
const npScrubber = document.getElementById("np-scrubber");
const npSegments = document.getElementById("np-segments");
const npProgress = document.getElementById("np-progress");
const npThumb = document.getElementById("np-thumb");
const npTimes = document.getElementById("np-times");
const npElapsed = document.getElementById("np-elapsed");
const npDuration = document.getElementById("np-duration");
const npTracksRow = document.getElementById("np-tracks-row");
const npAudioBtn = document.getElementById("np-audio-btn");
const npAudioLabel = document.getElementById("np-audio-label");
const npSubBtn = document.getElementById("np-sub-btn");
const npSubLabel = document.getElementById("np-sub-label");
const tracksModal = document.getElementById("tracks-modal");
const tracksSheetTitle = document.getElementById("tracks-sheet-title");
const tracksList = document.getElementById("tracks-list");
const tracksCloseBtn = document.getElementById("tracks-close-btn");
const volMuteBtn = document.getElementById("vol-mute-btn");
const mediaDetailModal = document.getElementById("media-detail-modal");
const detailPoster = document.getElementById("detail-poster");
const detailTitle = document.getElementById("detail-title");
const detailSub = document.getElementById("detail-sub");
const detailBody = document.getElementById("detail-body");
const detailCloseBtn = document.getElementById("detail-close-btn");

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
    volume: "Volume",
    seekSlider: "Seek",
    audioTracks: "Audio Tracks",
    subtitleTracks: "Subtitles",
    audioShort: "Audio",
    subtitlesShort: "Subtitles",
    noTracks: "No tracks available",
    close: "Close",
    backspace: "Backspace",
    enterKey: "Enter",
    typeText: "Type text...",
    send: "Send",
    continueWatching: "Continue Watching",
    watchlist: "Watchlist",
    recentMovies: "Recent Movies",
    recentSeries: "Recent Shows",
    noRecentMedia: "No recent media",
    failedToLoad: "Failed to load",
    noResults: "No results",
    playNow: "Play on TV",
    resumeAt: "Resume",
    restart: "Restart",
    openOnTv: "Open on TV",
    versions: "Versions",
    seasons: "Seasons",
    noEpisodes: "No episodes found",
    playingOnTv: "Starting on TV…"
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
    volume: "Volume",
    seekSlider: "Avancer ou reculer",
    audioTracks: "Pistes audio",
    subtitleTracks: "Sous-titres",
    audioShort: "Audio",
    subtitlesShort: "Sous-titres",
    noTracks: "Aucune piste disponible",
    close: "Fermer",
    backspace: "Effacer",
    enterKey: "Entrée",
    typeText: "Saisir du texte…",
    send: "Envoyer",
    continueWatching: "Reprendre",
    watchlist: "Ma Liste",
    recentMovies: "Films récents",
    recentSeries: "Séries récentes",
    noRecentMedia: "Aucun média récent",
    failedToLoad: "Échec du chargement",
    noResults: "Aucun résultat",
    playNow: "Lire sur la TV",
    resumeAt: "Reprendre",
    restart: "Recommencer",
    openOnTv: "Ouvrir sur la TV",
    versions: "Versions",
    seasons: "Saisons",
    noEpisodes: "Aucun épisode trouvé",
    playingOnTv: "Lancement sur la TV…"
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
let isScrubbing = false;
let scrubTargetMs = 0;
let activeTrackModalKind = null;

function formatMs(ms) {
  const totalSec = Math.max(0, Math.floor((ms || 0) / 1000));
  const h = Math.floor(totalSec / 3600);
  const m = Math.floor((totalSec % 3600) / 60);
  const s = totalSec % 60;
  const pad = n => String(n).padStart(2, "0");
  return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`;
}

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
  assetTicketPromise = null;
  showPair();
}

async function getAssetTicket() {
  if (assetTicket && Date.now() < assetTicketExpiresAt) return assetTicket;
  if (assetTicketPromise) return assetTicketPromise;
  assetTicketPromise = (async () => {
    try {
      const res = await api("/api/ticket");
      const data = await res.json();
      assetTicket = data.ticket;
      assetTicketExpiresAt = Date.now() + 45000;
      return assetTicket;
    } finally {
      assetTicketPromise = null;
    }
  })();
  return assetTicketPromise;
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
    if (eventSource !== es) return;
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

function applyScrubVisual(posMs, durMs) {
  if (durMs <= 0) {
    npProgress.style.width = "0%";
    npThumb.style.left = "0%";
    npScrubber.classList.add("disabled");
    npScrubber.setAttribute("aria-valuenow", "0");
    npTimes.classList.add("hidden");
    return;
  }
  const clamped = Math.min(durMs, Math.max(0, posMs));
  const pct = (clamped / durMs) * 100;
  npProgress.style.width = `${pct}%`;
  npThumb.style.left = `${pct}%`;
  npScrubber.classList.remove("disabled");
  npScrubber.setAttribute("aria-valuenow", String(Math.round(pct)));
  npTimes.classList.remove("hidden");
  npElapsed.textContent = formatMs(clamped);
  npDuration.textContent = formatMs(durMs);
}

function updateProgressBar() {
  if (isScrubbing) return;
  if (progressDurationMs <= 0) {
    applyScrubVisual(0, 0);
    return;
  }
  const elapsed = progressIsPlaying ? Math.max(0, Date.now() - progressBaseAt) : 0;
  const pos = Math.min(progressDurationMs, Math.max(0, progressBaseMs + elapsed));
  applyScrubVisual(pos, progressDurationMs);
}

function renderTrackControls(np) {
  const audioTracks = Array.isArray(np?.audioTracks) ? np.audioTracks : [];
  const subtitleTracks = Array.isArray(np?.subtitleTracks) ? np.subtitleTracks : [];
  const show = !!(np && np.isInternalPlayer && (audioTracks.length > 0 || subtitleTracks.length > 0));
  npTracksRow.classList.toggle("hidden", !show);
  if (!show) {
    if (!tracksModal.classList.contains("hidden")) {
      tracksModal.classList.add("hidden");
      activeTrackModalKind = null;
    }
    return;
  }
  const activeAudio = audioTracks.find(tr => tr.isSelected);
  const activeSub = subtitleTracks.find(tr => tr.isSelected && !tr.isOff);
  npAudioLabel.textContent = activeAudio?.label || t("audioShort");
  npSubLabel.textContent = activeSub?.label || t("subtitlesShort");
  npAudioBtn.classList.toggle("hidden", audioTracks.length === 0);
  npSubBtn.classList.toggle("hidden", subtitleTracks.length === 0);
  if (activeTrackModalKind && !tracksModal.classList.contains("hidden")) {
    renderTrackSheet(activeTrackModalKind);
  }
}

function renderTrackSheet(kind) {
  const np = lastState?.nowPlaying;
  const tracks = kind === "audio" ? (np?.audioTracks || []) : (np?.subtitleTracks || []);
  tracksSheetTitle.textContent = kind === "audio" ? t("audioTracks") : t("subtitleTracks");
  tracksList.innerHTML = "";
  if (!tracks.length) {
    const empty = document.createElement("div");
    empty.className = "media-empty";
    empty.textContent = t("noTracks");
    tracksList.appendChild(empty);
    return;
  }
  tracks.forEach(tr => {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "track-item" + (tr.isSelected ? " selected" : "");
    const meta = document.createElement("div");
    meta.className = "track-meta";
    const title = document.createElement("div");
    title.className = "track-title";
    title.textContent = tr.label;
    meta.appendChild(title);
    if (tr.subLabel) {
      const sub = document.createElement("div");
      sub.className = "track-sub";
      sub.textContent = tr.subLabel;
      meta.appendChild(sub);
    }
    btn.appendChild(meta);
    if (tr.isSelected) {
      const check = document.createElementNS("http://www.w3.org/2000/svg", "svg");
      check.setAttribute("viewBox", "0 0 24 24");
      check.setAttribute("class", "track-check");
      const path = document.createElementNS("http://www.w3.org/2000/svg", "path");
      path.setAttribute("d", "M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z");
      check.appendChild(path);
      btn.appendChild(check);
    }
    btn.onclick = () => {
      haptic();
      const endpoint = kind === "audio" ? "/api/player/audio" : "/api/player/subtitle";
      api(endpoint, { index: tr.index }).catch(() => {});
      tracksModal.classList.add("hidden");
      activeTrackModalKind = null;
    };
    tracksList.appendChild(btn);
  });
}

function renderVolumeState(state) {
  const vol = Math.max(0, state.volume || 0);
  const muted = !!state.isMuted || vol === 0;
  volMuteBtn.classList.toggle("muted", muted);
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
    renderTrackControls(null);
  } else {
    npEl.classList.remove("hidden");
    const sourceLabel = np.sourceApp || t("nowPlaying");
    document.getElementById("np-source").textContent = np.videoResolutionBadge
      ? `${sourceLabel} • ${np.videoResolutionBadge}`
      : sourceLabel;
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
    renderTrackControls(np);
  }

  renderVolumeState(state);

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

// Interactive Now Playing Seek Scrubber
(() => {
  const computeTargetMs = (clientX) => {
    const rect = npScrubber.getBoundingClientRect();
    if (rect.width <= 0 || progressDurationMs <= 0) return 0;
    const ratio = Math.min(1, Math.max(0, (clientX - rect.left) / rect.width));
    return Math.round(ratio * progressDurationMs);
  };
  const endScrub = (commit) => {
    if (!isScrubbing) return;
    isScrubbing = false;
    npScrubber.classList.remove("scrubbing");
    if (commit && progressDurationMs > 0) {
      progressBaseMs = scrubTargetMs;
      progressBaseAt = Date.now();
      applyScrubVisual(scrubTargetMs, progressDurationMs);
      haptic();
      api("/api/seek", { positionMs: scrubTargetMs }).catch(() => {});
    } else {
      updateProgressBar();
    }
  };
  npScrubber.addEventListener("pointerdown", (e) => {
    if (progressDurationMs <= 0) return;
    isScrubbing = true;
    npScrubber.classList.add("scrubbing");
    try { npScrubber.setPointerCapture(e.pointerId); } catch {}
    scrubTargetMs = computeTargetMs(e.clientX);
    applyScrubVisual(scrubTargetMs, progressDurationMs);
  });
  npScrubber.addEventListener("pointermove", (e) => {
    if (!isScrubbing) return;
    scrubTargetMs = computeTargetMs(e.clientX);
    applyScrubVisual(scrubTargetMs, progressDurationMs);
  });
  npScrubber.addEventListener("pointerup", () => endScrub(true));
  npScrubber.addEventListener("pointercancel", () => endScrub(false));
})();

// Audio / Subtitle Track Sheet
npAudioBtn.addEventListener("click", () => {
  haptic();
  activeTrackModalKind = "audio";
  renderTrackSheet("audio");
  tracksModal.classList.remove("hidden");
});
npSubBtn.addEventListener("click", () => {
  haptic();
  activeTrackModalKind = "subtitle";
  renderTrackSheet("subtitle");
  tracksModal.classList.remove("hidden");
});
tracksCloseBtn.addEventListener("click", () => {
  tracksModal.classList.add("hidden");
  activeTrackModalKind = null;
});
tracksModal.addEventListener("click", (e) => {
  if (e.target === tracksModal) {
    tracksModal.classList.add("hidden");
    activeTrackModalKind = null;
  }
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
  const action = btn.dataset.vol;
  const repeatable = action === "UP" || action === "DOWN";
  let pressTimer = null;
  let repeatTimer = null;
  let held = false;
  const clear = () => {
    if (pressTimer) { clearTimeout(pressTimer); pressTimer = null; }
    if (repeatTimer) { clearInterval(repeatTimer); repeatTimer = null; }
  };
  if (repeatable) {
    btn.addEventListener("pointerdown", () => {
      clear();
      held = false;
      pressTimer = setTimeout(() => {
        held = true;
        haptic();
        api("/api/volume", { action }).catch(() => {});
        repeatTimer = setInterval(() => {
          api("/api/volume", { action }).catch(() => {});
        }, 170);
      }, 360);
    });
    ["pointerup", "pointercancel", "pointerleave"].forEach(ev => btn.addEventListener(ev, clear));
  }
  btn.addEventListener("click", () => {
    clear();
    if (held) {
      held = false;
      return;
    }
    haptic();
    api("/api/volume", { action }).catch(() => {});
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
function switchTab(tab) {
  document.querySelectorAll(".seg-btn").forEach(b => b.classList.toggle("active", b.dataset.tab === tab));
  document.getElementById("tab-dpad").classList.toggle("hidden", tab !== "dpad");
  document.getElementById("tab-touchpad").classList.toggle("hidden", tab !== "touchpad");
  document.getElementById("tab-apps").classList.toggle("hidden", tab !== "apps");
  document.getElementById("tab-media").classList.toggle("hidden", tab !== "media");
  document.getElementById("remote-dock").classList.toggle("hidden", tab === "apps" || tab === "media");
  if (tab === "apps") renderApps(appsSearch.value);
  if (tab === "media" && !mediaSearch.value.trim()) loadMediaHome();
}

document.querySelectorAll(".seg-btn").forEach(btn => {
  btn.addEventListener("click", () => {
    haptic();
    switchTab(btn.dataset.tab);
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
touchpad.addEventListener("touchcancel", () => {
  if (padTimer) { clearTimeout(padTimer); padTimer = null; }
  moved = false;
  padLongFired = false;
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
    openMediaDetailSheet(item);
  };
  return card;
}

let activeMediaDetails = null;
let selectedDetailSeason = null;
let selectedDetailVersionId = null;

function closeMediaDetailSheet() {
  mediaDetailModal.classList.add("hidden");
  activeMediaDetails = null;
}

detailCloseBtn.addEventListener("click", closeMediaDetailSheet);
mediaDetailModal.addEventListener("click", (e) => {
  if (e.target === mediaDetailModal) closeMediaDetailSheet();
});

function triggerDirectPlay(payload) {
  haptic();
  showToast(t("playingOnTv"));
  closeMediaDetailSheet();
  api("/api/media/play", payload)
    .then(res => {
      if (res.ok && !payload.openDetails) {
        switchTab("dpad");
      }
    })
    .catch(() => {});
}

function makeSvgIcon(pathD) {
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  svg.setAttribute("viewBox", "0 0 24 24");
  const path = document.createElementNS("http://www.w3.org/2000/svg", "path");
  path.setAttribute("d", pathD);
  svg.appendChild(path);
  return svg;
}

function formatEpCode(seasonNumber, episodeNumber) {
  const s = String(seasonNumber || 0).padStart(2, "0");
  const e = String(episodeNumber || 0).padStart(2, "0");
  return `S${s}E${e}`;
}

function renderMediaDetailBody(details) {
  activeMediaDetails = details;
  detailTitle.textContent = details.title || "";
  const subParts = [details.year, details.rating ? `★ ${details.rating}` : "", details.duration].filter(Boolean);
  detailSub.textContent = subParts.join(" • ");
  if (details.posterUrl) {
    detailPoster.src = details.posterUrl;
    detailPoster.classList.remove("hidden");
  } else {
    detailPoster.classList.add("hidden");
  }

  detailBody.innerHTML = "";

  if (details.synopsis) {
    const syn = document.createElement("div");
    syn.className = "detail-synopsis";
    syn.textContent = details.synopsis;
    detailBody.appendChild(syn);
  }

  const isSeries = details.category === "SERIES" || (details.seasons && details.seasons.length > 0);
  const actions = document.createElement("div");
  actions.className = "detail-actions";

  if (isSeries) {
    const seasons = details.seasons || [];
    const allEps = seasons.flatMap(s => s.episodes || []);
    const resumeEp = allEps.find(e => e.id === details.resumeEpisodeId) || allEps[0] || null;

    if (resumeEp) {
      const code = formatEpCode(resumeEp.seasonNumber, resumeEp.episodeNumber);
      const hasResume = (details.resumePositionMs || resumeEp.savedPositionMs || 0) > 15000;
      const resumePos = details.resumePositionMs || resumeEp.savedPositionMs || 0;
      const playBtn = document.createElement("button");
      playBtn.type = "button";
      playBtn.className = "detail-play-btn";
      playBtn.appendChild(makeSvgIcon(PLAY_PATH));
      const lbl = document.createElement("span");
      lbl.textContent = hasResume
        ? `${t("resumeAt")} ${code} • ${formatMs(resumePos)}`
        : `${t("playNow")} • ${code}`;
      playBtn.appendChild(lbl);
      playBtn.onclick = () => triggerDirectPlay({
        id: details.id,
        episodeId: resumeEp.id,
        startPositionMs: hasResume ? resumePos : 0
      });
      actions.appendChild(playBtn);
    }

    const openTvBtn = document.createElement("button");
    openTvBtn.type = "button";
    openTvBtn.className = "detail-sec-btn";
    openTvBtn.textContent = t("openOnTv");
    openTvBtn.onclick = () => triggerDirectPlay({ id: details.id, openDetails: true });
    actions.appendChild(openTvBtn);
    detailBody.appendChild(actions);

    if (!seasons.length) {
      const empty = document.createElement("div");
      empty.className = "media-empty";
      empty.textContent = t("noEpisodes");
      detailBody.appendChild(empty);
      return;
    }

    if (selectedDetailSeason === null || !seasons.some(s => s.seasonNumber === selectedDetailSeason)) {
      selectedDetailSeason = details.resumeSeasonNumber != null
        ? details.resumeSeasonNumber
        : seasons[0].seasonNumber;
    }

    const seasonLabel = document.createElement("div");
    seasonLabel.className = "detail-section-label";
    seasonLabel.textContent = t("seasons");
    detailBody.appendChild(seasonLabel);

    const pills = document.createElement("div");
    pills.className = "season-pills";
    seasons.forEach(s => {
      const pill = document.createElement("button");
      pill.type = "button";
      pill.className = "season-pill" + (s.seasonNumber === selectedDetailSeason ? " active" : "");
      pill.textContent = `${s.name} (${(s.episodes || []).length})`;
      pill.onclick = () => {
        haptic();
        selectedDetailSeason = s.seasonNumber;
        renderMediaDetailBody(details);
      };
      pills.appendChild(pill);
    });
    detailBody.appendChild(pills);

    const activeSeason = seasons.find(s => s.seasonNumber === selectedDetailSeason) || seasons[0];
    const epList = document.createElement("div");
    epList.className = "episode-list";
    (activeSeason.episodes || []).forEach(ep => {
      const row = document.createElement("div");
      row.className = "episode-card" + (ep.id === details.resumeEpisodeId ? " resume-target" : "");
      row.setAttribute("role", "button");
      row.tabIndex = 0;

      const thumbWrap = document.createElement("div");
      thumbWrap.className = "episode-thumb-wrap";
      if (ep.posterUrl) {
        const img = document.createElement("img");
        img.className = "episode-thumb";
        img.loading = "lazy";
        img.src = ep.posterUrl;
        img.alt = "";
        thumbWrap.appendChild(img);
      }
      const badge = document.createElement("div");
      badge.className = "episode-code-badge";
      badge.textContent = formatEpCode(ep.seasonNumber, ep.episodeNumber);
      thumbWrap.appendChild(badge);
      if (ep.isWatched) {
        const w = document.createElement("div");
        w.className = "episode-watched-badge";
        w.appendChild(makeSvgIcon("M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z"));
        thumbWrap.appendChild(w);
      } else if (ep.progressPct > 0) {
        const trk = document.createElement("div");
        trk.className = "media-prog-track";
        const fl = document.createElement("div");
        fl.className = "media-prog-fill";
        fl.style.width = `${ep.progressPct}%`;
        trk.appendChild(fl);
        thumbWrap.appendChild(trk);
      }
      row.appendChild(thumbWrap);

      const info = document.createElement("div");
      info.className = "episode-info";
      const epTitle = document.createElement("div");
      epTitle.className = "episode-title";
      epTitle.textContent = `${ep.episodeNumber}. ${ep.title}`;
      info.appendChild(epTitle);

      const meta = document.createElement("div");
      meta.className = "episode-meta";
      if (ep.savedPositionMs > 15000 && !ep.isWatched) {
        const resTag = document.createElement("span");
        resTag.className = "episode-resume-tag";
        resTag.textContent = `${t("resumeAt")} ${formatMs(ep.savedPositionMs)}`;
        meta.appendChild(resTag);
      }
      if (ep.duration) {
        const durSpan = document.createElement("span");
        durSpan.textContent = ep.duration;
        meta.appendChild(durSpan);
      }
      info.appendChild(meta);
      row.appendChild(info);

      if (ep.savedPositionMs > 15000 && !ep.isWatched) {
        const restartBtn = document.createElement("button");
        restartBtn.type = "button";
        restartBtn.className = "episode-restart-btn";
        restartBtn.title = t("restart");
        restartBtn.setAttribute("aria-label", t("restart"));
        restartBtn.appendChild(makeSvgIcon("M12 5V1L7 6l5 5V7c3.31 0 6 2.69 6 6s-2.69 6-6 6-6-2.69-6-6H4c0 4.42 3.58 8 8 8s8-3.58 8-8-3.58-8-8-8z"));
        restartBtn.onclick = (e) => {
          e.stopPropagation();
          triggerDirectPlay({ id: details.id, episodeId: ep.id, startPositionMs: 0 });
        };
        row.appendChild(restartBtn);
      }

      row.onclick = () => triggerDirectPlay({
        id: details.id,
        episodeId: ep.id,
        startPositionMs: ep.isWatched ? 0 : (ep.savedPositionMs || 0)
      });
      epList.appendChild(row);
    });
    detailBody.appendChild(epList);
    return;
  }

  // Movie view
  const versions = details.versions || [];
  if (selectedDetailVersionId === null || !versions.some(v => v.id === selectedDetailVersionId)) {
    selectedDetailVersionId = details.selectedVersionId || (versions[0]?.id ?? null);
  }
  const hasResume = (details.savedPositionMs || 0) > 15000;

  const playBtn = document.createElement("button");
  playBtn.type = "button";
  playBtn.className = "detail-play-btn";
  playBtn.appendChild(makeSvgIcon(PLAY_PATH));
  const playLbl = document.createElement("span");
  playLbl.textContent = hasResume
    ? `${t("resumeAt")} • ${formatMs(details.savedPositionMs)}`
    : t("playNow");
  playBtn.appendChild(playLbl);
  playBtn.onclick = () => triggerDirectPlay({
    id: details.id,
    versionId: selectedDetailVersionId,
    startPositionMs: hasResume ? details.savedPositionMs : 0
  });
  actions.appendChild(playBtn);

  if (hasResume) {
    const restartBtn = document.createElement("button");
    restartBtn.type = "button";
    restartBtn.className = "detail-sec-btn";
    restartBtn.textContent = t("restart");
    restartBtn.onclick = () => triggerDirectPlay({
      id: details.id,
      versionId: selectedDetailVersionId,
      startPositionMs: 0
    });
    actions.appendChild(restartBtn);
  }

  const openTvBtn = document.createElement("button");
  openTvBtn.type = "button";
  openTvBtn.className = "detail-sec-btn";
  openTvBtn.textContent = t("openOnTv");
  openTvBtn.onclick = () => triggerDirectPlay({ id: details.id, openDetails: true });
  actions.appendChild(openTvBtn);
  detailBody.appendChild(actions);

  if (versions.length > 1) {
    const vLbl = document.createElement("div");
    vLbl.className = "detail-section-label";
    vLbl.textContent = t("versions");
    detailBody.appendChild(vLbl);

    const vList = document.createElement("div");
    vList.className = "version-list";
    versions.forEach(v => {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "track-item" + (v.id === selectedDetailVersionId ? " selected" : "");
      const meta = document.createElement("div");
      meta.className = "track-meta";
      const nm = document.createElement("div");
      nm.className = "track-title";
      nm.textContent = v.name;
      meta.appendChild(nm);
      const subText = [v.meta, v.size].filter(Boolean).join(" • ");
      if (subText) {
        const sub = document.createElement("div");
        sub.className = "track-sub";
        sub.textContent = subText;
        meta.appendChild(sub);
      }
      btn.appendChild(meta);
      if (v.id === selectedDetailVersionId) {
        const chk = makeSvgIcon("M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z");
        chk.setAttribute("class", "track-check");
        btn.appendChild(chk);
      }
      btn.onclick = () => {
        haptic();
        selectedDetailVersionId = v.id;
        renderMediaDetailBody(details);
      };
      vList.appendChild(btn);
    });
    detailBody.appendChild(vList);
  }
}

function openMediaDetailSheet(item) {
  selectedDetailSeason = null;
  selectedDetailVersionId = null;
  detailTitle.textContent = item.title || "";
  detailSub.textContent = [item.year, item.subtitle].filter(Boolean).join(" • ");
  if (item.posterUrl) {
    detailPoster.src = item.posterUrl;
    detailPoster.classList.remove("hidden");
  } else {
    detailPoster.classList.add("hidden");
  }
  detailBody.innerHTML = '<div class="m3-loader-wrap"><div class="m3-spinner"></div></div>';
  mediaDetailModal.classList.remove("hidden");

  api(`/api/media/details/${encodeURIComponent(item.id)}`)
    .then(r => {
      if (!r.ok) throw new Error("Failed");
      return r.json();
    })
    .then(details => {
      if (!mediaDetailModal.classList.contains("hidden")) {
        renderMediaDetailBody(details);
      }
    })
    .catch(() => {
      if (!mediaDetailModal.classList.contains("hidden")) {
        detailBody.innerHTML = "";
        const err = document.createElement("div");
        err.className = "media-empty";
        err.textContent = t("failedToLoad");
        detailBody.appendChild(err);
      }
    });
}

function renderMediaHome(data) {
  lastMediaHomeData = data;
  mediaContent.innerHTML = "";
  const sections = [
    { label: t("continueWatching"), items: data.continueWatching || [] },
    { label: t("watchlist"), items: data.watchlist || [] },
    { label: t("recentMovies"), items: data.recentMovies || [] },
    { label: t("recentSeries"), items: data.recentSeries || [] }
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
const submitKbdText = () => {
  if (!kbdInput.value) return;
  haptic();
  api("/api/text", { text: kbdInput.value }).catch(() => {});
  kbdInput.value = "";
  kbdModal.classList.add("hidden");
};
document.getElementById("kbd-open-btn").onclick = () => { kbdModal.classList.remove("hidden"); kbdInput.focus(); };
kbdModal.onclick = (e) => { if (e.target === kbdModal) kbdModal.classList.add("hidden"); };
document.getElementById("kbd-send-btn").onclick = submitKbdText;
kbdInput.addEventListener("keydown", (e) => {
  if (e.key === "Enter") {
    e.preventDefault();
    submitKbdText();
  }
});
document.getElementById("kbd-del-btn").onclick = () => {
  haptic();
  api("/api/key", { key: "DEL" }).catch(() => {});
};
document.getElementById("kbd-enter-btn").onclick = () => {
  haptic();
  api("/api/key", { key: "ENTER" }).catch(() => {});
};

pairBtn.onclick = () => pair(pinInput.value.trim());
pinInput.addEventListener("keydown", (e) => {
  if (e.key === "Enter") {
    e.preventDefault();
    pair(pinInput.value.trim());
  }
});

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
