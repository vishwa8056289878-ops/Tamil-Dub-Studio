(function () {
  "use strict";

  const VOICE_OPTIONS = [
    { id: "hero_baritone", label: "Vikram - Mass Hero (Male)", color: "#00F5FF" },
    { id: "heroine_warm", label: "Ananya - Lead Heroine (Female)", color: "#FF00E5" },
    { id: "villain_deep", label: "Karan - Menacing Villain (Male)", color: "#FF4D4D" },
    { id: "narrator_epic", label: "Thatha - Epic Narrator (Male)", color: "#FFB800" },
    { id: "youth_bright", label: "Karthi - Energetic Youth (Male)", color: "#38EF7D" },
    { id: "elder_warm_f", label: "Meenakshi - Graceful Elder (Female)", color: "#B388FF" }
  ];

  let segments = [];
  let speakerMap = {};
  let peaks = [];

  function esc(str) {
    return String(str == null ? "" : str)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function fmtMs(ms) {
    const s = Math.max(0, Math.floor(ms / 1000));
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const rem = s % 60;
    if (h > 0) {
      return h + ":" + String(m).padStart(2, "0") + ":" + String(rem).padStart(2, "0");
    }
    return m + ":" + String(rem).padStart(2, "0");
  }

  function drawWaveform() {
    const canvas = document.getElementById("waveCanvas");
    if (!canvas) return;
    const width = canvas.clientWidth || 320;
    const height = canvas.height || 72;
    canvas.width = width;
    const ctx = canvas.getContext("2d");
    ctx.clearRect(0, 0, width, height);

    const grad = ctx.createLinearGradient(0, 0, width, 0);
    grad.addColorStop(0, "#00F5FF");
    grad.addColorStop(1, "#FF00E5");
    ctx.fillStyle = grad;

    if (!peaks.length) {
      ctx.fillStyle = "rgba(0,245,255,0.22)";
      ctx.fillRect(0, height / 2 - 1, width, 2);
      return;
    }

    const barW = Math.max(2, width / peaks.length);
    for (let i = 0; i < peaks.length; i++) {
      const h = Math.max(3, peaks[i] * (height - 10));
      ctx.fillRect(i * barW, (height - h) / 2, Math.max(1.5, barW - 1.5), h);
    }
  }

  function renderCast() {
    const grid = document.getElementById("castGrid");
    if (!grid) return;

    const speakers = Object.keys(speakerMap);
    if (!speakers.length) {
      grid.innerHTML = '<div class="empty-msg">Detected speakers will appear here after translation.</div>';
      return;
    }

    grid.innerHTML = speakers.map((spk) => {
      const vid = speakerMap[spk];
      const vObj = VOICE_OPTIONS.find((x) => x.id === vid) || VOICE_OPTIONS[0];
      const opts = VOICE_OPTIONS.map((v) =>
        '<option value="' + esc(v.id) + '"' + (v.id === vid ? " selected" : "") + ">" + esc(v.label) + "</option>"
      ).join("");

      return (
        '<div class="cast-item" style="border-left-color:' + esc(vObj.color) + '">' +
          '<div class="cast-top">' +
            '<span class="cast-name">' + esc(spk) + "</span>" +
            '<span class="cast-tag">' + esc(vObj.label) + "</span>" +
          "</div>" +
          '<div class="cast-controls">' +
            '<select data-speaker="' + esc(spk) + '">' + opts + "</select>" +
            '<button class="mini-btn" type="button" data-preview="' + esc(vid) + '">Preview</button>' +
          "</div>" +
        "</div>"
      );
    }).join("");

    grid.querySelectorAll("select[data-speaker]").forEach((sel) => {
      sel.addEventListener("change", function () {
        const spk = this.getAttribute("data-speaker");
        const vid = this.value;
        speakerMap[spk] = vid;
        if (window.AndroidStudioBridge) {
          window.AndroidStudioBridge.onSpeakerVoiceChanged(spk, vid);
        }
      });
    });

    grid.querySelectorAll("button[data-preview]").forEach((btn) => {
      btn.addEventListener("click", function () {
        const vid = this.getAttribute("data-preview");
        if (window.AndroidStudioBridge) {
          window.AndroidStudioBridge.onPreviewVoice(vid);
        }
      });
    });
  }

  function renderTimeline() {
    const list = document.getElementById("timelineList");
    if (!list) return;
    if (!segments.length) {
      list.innerHTML = '<div class="empty-msg">For 2–3 hr movies all lines stream from disk so RAM stays low.</div>';
      return;
    }

    list.innerHTML = segments.map((seg) => (
      '<div class="seg-item">' +
        '<div class="seg-head">' +
          '<strong style="color:' + esc(seg.voice_color || "#00F5FF") + '">' +
            esc(seg.speaker) + " (" + esc(seg.voice_label || seg.voice_id) + ")" +
          "</strong>" +
          '<span class="hint">' + esc(fmtMs(seg.start_ms) + " - " + fmtMs(seg.end_ms)) + "</span>" +
        "</div>" +
        '<div class="seg-orig">' + esc(seg.original_text || "") + "</div>" +
        '<div class="seg-ta">' + esc(seg.tamil_text || "") + "</div>" +
      "</div>"
    )).join("");
  }

  function setPill(id, label, ok) {
    const el = document.getElementById(id);
    if (!el) return;
    el.textContent = label + (ok ? " OK" : " MISSING");
    el.className = "pill " + (ok ? "ok" : "off");
  }

  document.addEventListener("DOMContentLoaded", function () {
    const renderBtn = document.getElementById("renderBtn");
    if (renderBtn) {
      renderBtn.addEventListener("click", function () {
        if (window.AndroidStudioBridge) {
          window.AndroidStudioBridge.onReRenderRequested();
        }
      });
    }
    window.addEventListener("resize", drawWaveform);
    drawWaveform();
  });

  window.TamilDubUI = {
    setReadiness: function (voskOk, mlkitOk, ttsOk) {
      setPill("pillVosk", "STT Vosk:", !!voskOk);
      setPill("pillMlkit", "EN→TA MLKit:", !!mlkitOk);
      setPill("pillTts", "TTS Tamil:", !!ttsOk);
    },
    setMeta: function (text) {
      const el = document.getElementById("metaBadge");
      if (el) el.textContent = text;
    },
    setStatus: function (text) {
      const el = document.getElementById("statusText");
      if (el) el.textContent = text;
    },
    setProgress: function (pct) {
      const el = document.getElementById("progressBar");
      if (el) el.style.width = Math.max(0, Math.min(100, pct)) + "%";
    },
    appendLog: function (line) {
      const el = document.getElementById("consoleLog");
      if (!el) return;
      const ts = new Date().toLocaleTimeString();
      const lines = (el.textContent + "\n[" + ts + "] " + line).split("\n");
      el.textContent = lines.slice(-120).join("\n");
      el.scrollTop = el.scrollHeight;
    },
    setWaveform: function (arr) {
      peaks = Array.isArray(arr) ? arr : [];
      drawWaveform();
    },
    setDubData: function (newSegments, newSpeakerMap) {
      segments = Array.isArray(newSegments) ? newSegments : [];
      speakerMap = newSpeakerMap || {};
      renderCast();
      renderTimeline();
    }
  };
})();
