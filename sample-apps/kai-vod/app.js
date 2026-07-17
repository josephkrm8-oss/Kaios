(function () {
  "use strict";

  var BASE = "https://xxxparodyhd.net";
  var SCENES_BASE = "https://scenes.xxxparodyhd.net";
  var state = {
    tab: "movies",
    page: 1,
    year: null,
    items: [],
    selected: 0,
    favorites: load("kai-vod-favorites", []),
    current: null,
    sourceIndex: 0,
    playbackToken: 0,
    historyView: "browse"
  };

  var browse = byId("browse");
  var detail = byId("detail");
  var list = byId("content-list");
  var empty = byId("empty");
  var pagination = byId("pagination");
  var search = byId("search");
  var yearPicker = byId("year-picker");
  var player = byId("player");
  var playerFrame = byId("player-frame");
  var toastTimer = 0;

  function byId(id) { return document.getElementById(id); }

  function load(key, fallback) {
    try { var v = JSON.parse(localStorage.getItem(key)); return v === null ? fallback : v; }
    catch (_) { return fallback; }
  }

  function save(key, value) {
    try { localStorage.setItem(key, JSON.stringify(value)); } catch (_) {}
  }

  function text(v, fb) { return v === undefined || v === null || v === "" ? (fb || "") : String(v); }

  function notify(msg) {
    clearTimeout(toastTimer);
    var t = byId("toast");
    t.textContent = msg;
    t.hidden = false;
    toastTimer = setTimeout(function () { t.hidden = true; }, 2200);
  }

  function pushView(view) {
    if (state.historyView === view) return;
    history.pushState({ kaiVod: view }, "");
    state.historyView = view;
  }

  function showStatus(html) {
    list.innerHTML = html;
    empty.hidden = true;
    pagination.hidden = true;
  }

  function cleanNode(node) {
    return node ? node.textContent.replace(/\s+/g, " ").trim() : "";
  }

  function absoluteUrl(value, base) {
    if (!value) return "";
    try { return new URL(value, base).href; } catch (_) { return ""; }
  }

  function extractMovies(html, pageUrl) {
    var doc = new DOMParser().parseFromString(html, "text/html");
    var cards = doc.querySelectorAll(".movies-list.movies-list-full .ml-item[data-movie-id], .movies-list-full .ml-item");
    var items = [];
    for (var i = 0; i < cards.length; i++) {
      var card = cards[i];
      var anchor = card.querySelector("a.ml-mask[href]");
      if (!anchor) continue;
      var image = anchor.querySelector("img");
      var title = cleanNode(card.querySelector(".mli-info h2")) ||
                  text(anchor.getAttribute("oldtitle")).trim() ||
                  cleanNode(card.querySelector(".qtip-title"));
      var link = absoluteUrl(anchor.getAttribute("href"), pageUrl);
      var thumb = image ? absoluteUrl(
        image.getAttribute("data-src") || image.getAttribute("data-lazy-src") ||
        image.getAttribute("data-original") || image.getAttribute("src"), pageUrl
      ) : "";
      if (!title || !link) continue;
      items.push({
        id: card.getAttribute("data-movie-id") || "v-" + items.length,
        title: title,
        link: link,
        thumb: thumb,
        duration: cleanNode(card.querySelector(".mli-info1")),
        year: cleanNode(card.querySelector(".jtip-top .jt-info a[rel='tag']"))
      });
    }
    return items;
  }

  function extractFallback(html, pageUrl) {
    var items = [];
    var re = /<a[^>]*class="[^"]*ml-mask[^"]*"[^>]*href="([^"]+)"[^>]*[\s\S]*?<h2[^>]*>([\s\S]*?)<\/h2>/gi;
    var seen = {};
    var match;
    while ((match = re.exec(html)) !== null) {
      var link = absoluteUrl(match[1], pageUrl);
      var title = match[2].replace(/<[^>]+>/g, "").trim();
      if (link && !seen[link] && title) {
        seen[link] = true;
        items.push({ id: "v-" + items.length, title: title, link: link, thumb: "", duration: "", year: "" });
      }
    }
    return items;
  }

  function parseDetail(html, item) {
    var doc = new DOMParser().parseFromString(html, "text/html");
    var info = doc.querySelectorAll("#mv-info .mvic-info p");
    var sources = [];
    var sourceLinks = doc.querySelectorAll("a[id='#iframe'][href]");
    var genres = doc.querySelectorAll("#mv-info .mvic-info a[href*='/genre/']");
    var castLinks = doc.querySelectorAll("#mv-info .mvic-info a[href*='/cast/']");

    function labeledValue(label) {
      for (var i = 0; i < info.length; i++) {
        var strong = info[i].querySelector("strong");
        if (!strong || cleanNode(strong).replace(/:\s*$/, "").toLowerCase() !== label.toLowerCase()) continue;
        var copy = info[i].cloneNode(true);
        var copyStrong = copy.querySelector("strong");
        if (copyStrong) copyStrong.parentNode.removeChild(copyStrong);
        return cleanNode(copy);
      }
      return "";
    }

    for (var s = 0; s < sourceLinks.length; s++) {
      var source = sourceLinks[s];
      if (source.closest && source.closest(".uam-wrapper, .ads")) continue;
      var sourceUrl = absoluteUrl(source.getAttribute("href"), item.link);
      if (sourceUrl && sourceUrl.indexOf("localnews.click") < 0 && sources.indexOf(sourceUrl) < 0) sources.push(sourceUrl);
    }
    sources.sort(function (a, b) { return sourceRank(a) - sourceRank(b); });

    var genreNames = [];
    for (var g = 0; g < genres.length; g++) {
      var genreName = cleanNode(genres[g]);
      if (genreName && genreNames.indexOf(genreName) < 0) genreNames.push(genreName);
    }
    var castNames = [];
    for (var c = 0; c < castLinks.length; c++) {
      var castName = cleanNode(castLinks[c]);
      if (castName && castNames.indexOf(castName) < 0) castNames.push(castName);
    }

    var poster = doc.querySelector("#mv-info .thumb.mvic-thumb img[src]");
    return {
      title: item.title,
      thumb: poster ? absoluteUrl(poster.getAttribute("src"), item.link) : item.thumb,
      duration: labeledValue("Duration") || item.duration,
      year: cleanNode(doc.querySelector("#mv-info .mvic-info a[href*='/release-year/']")) || item.year,
      desc: cleanNode(doc.querySelector("#mv-info .mvic-desc .desc[itemprop='description']")),
      cast: castNames.join(", "),
      genre: genreNames.join(", "),
      iframeSrc: sources[0] || "",
      sources: sources,
      link: item.link
    };
  }

  function sourceRank(url) {
    if (/mixdrop|miiiixdrop/i.test(url)) return 0;
    if (/easyvidplayer|seekplayer/i.test(url)) return 1;
    if (/embedseek|upns/i.test(url)) return 2;
    if (/luluvid/i.test(url)) return 3;
    if (/doply/i.test(url)) return 4;
    if (/\/\/voe\.sx\//i.test(url)) return 5;
    return 6;
  }

  function unpackMixdrop(html) {
    var direct = /MDCore\.(?:wurl|furl)\s*=\s*["']([^"']+\.mp4[^"']*)["']/i.exec(html);
    if (direct) return absoluteUrl(direct[1].indexOf("//") === 0 ? "https:" + direct[1] : direct[1], "https://mixdrop.my/");

    var packed = /\}\(\s*'((?:\\.|[^'])*)'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*'((?:\\.|[^'])*)'\.split\('\|'\)/.exec(html);
    if (!packed) return "";
    var payload = packed[1].replace(/\\'/g, "'").replace(/\\\\/g, "\\");
    var radix = Number(packed[2]);
    var count = Number(packed[3]);
    var keys = packed[4].split("|");
    if (radix < 2 || radix > 36) return "";
    for (var i = count - 1; i >= 0; i--) {
      if (!keys[i]) continue;
      payload = payload.replace(new RegExp("\\b" + i.toString(radix) + "\\b", "g"), keys[i]);
    }
    direct = /MDCore\.(?:wurl|furl)\s*=\s*["']([^"']+\.mp4[^"']*)["']/i.exec(payload);
    if (!direct) return "";
    return absoluteUrl(direct[1].indexOf("//") === 0 ? "https:" + direct[1] : direct[1], "https://mixdrop.my/");
  }

  function resolvePlayableSource(url) {
    if (!/mixdrop|miiiixdrop/i.test(url)) return Promise.resolve({ url: url, direct: false });
    return fetch(url, { cache: "no-store" }).then(function (response) {
      if (!response.ok) throw new Error("Player returned HTTP " + response.status);
      return response.text();
    }).then(function (html) {
      var mediaUrl = unpackMixdrop(html);
      return { url: mediaUrl || url, direct: Boolean(mediaUrl) };
    }).catch(function () {
      return { url: url, direct: false };
    });
  }

  function loadHostedPlayer(url, playbackToken) {
    if (playbackToken !== state.playbackToken || player.hidden) return;
    playerFrame.textContent = "";
    byId("player-message").textContent = "Loading hosted player...";
    byId("player-message").hidden = false;
    var frame = document.createElement("iframe");
    frame.src = url;
    frame.setAttribute("allowfullscreen", "");
    frame.setAttribute("sandbox", "allow-scripts allow-same-origin allow-presentation allow-forms");
    frame.addEventListener("load", function () {
      if (playbackToken === state.playbackToken) byId("player-message").hidden = true;
    });
    playerFrame.appendChild(frame);
  }

  function buildUrl() {
    if (state.tab === "scenes") return SCENES_BASE + "/videos/page/" + state.page + "/";
    if (state.tab === "viewed") return BASE + "/most-viewed/page/" + state.page + "/";
    if (state.tab === "rated") return BASE + "/most-rating/page/" + state.page + "/";
    if (state.tab === "years" && state.year) return BASE + "/release-year/" + state.year + "/page/" + state.page + "/";
    return BASE + "/movies/page/" + state.page + "/";
  }

  function loadList() {
    showStatus('<div style="color:#8a8a9e;text-align:center;padding:30px;">Loading catalog...</div>');
    var url = buildUrl();
    fetch(url, { cache: "no-store" }).then(function (r) {
      if (!r.ok) throw new Error("HTTP " + r.status);
      return r.text();
    }).then(function (html) {
      state.items = extractMovies(html, url);
      if (!state.items.length) state.items = extractFallback(html, url);
      if (!state.items.length) throw new Error("No catalog items found in the server response");
      state.selected = 0;
      render();
    }).catch(function (err) {
      showStatus('<div style="color:#ff826f;text-align:center;padding:30px;"><strong>LOAD FAILED</strong><br><small>' + escHtml(err.message || "Network error") + '</small><br><br><button id="retry-btn" style="border:1px solid #b536e6;background:#14141e;color:#b536e6;padding:8px 20px;font-weight:900;">RETRY</button></div>');
      var rb = byId("retry-btn");
      if (rb) rb.addEventListener("click", function () { loadList(); });
    });
  }

  function render() {
    var q = search.value.trim().toLowerCase();
    var filtered = state.items.filter(function (item) { return !q || item.title.toLowerCase().indexOf(q) >= 0; });
    state.selected = Math.max(0, Math.min(state.selected, filtered.length - 1));
    list.textContent = "";
    filtered.forEach(function (item, index) {
      var card = document.createElement("button");
      card.className = "card" + (index === state.selected ? " selected" : "");
      card.setAttribute("data-index", index);
      var img = item.thumb ? document.createElement("img") : document.createElement("span");
      img.className = item.thumb ? "thumb" : "thumb thumb-fallback";
      if (item.thumb) { img.src = item.thumb; img.alt = ""; img.onerror = function () { img.removeAttribute("src"); img.className = "thumb thumb-fallback"; img.textContent = item.title.charAt(0); }; }
      else img.textContent = item.title.charAt(0).toUpperCase();
      var copy = document.createElement("span");
      copy.className = "card-copy";
      var t = document.createElement("strong");
      t.textContent = item.title;
      var m = document.createElement("span");
      m.textContent = (item.duration || "") + (item.year ? " | " + item.year : "");
      copy.appendChild(t);
      copy.appendChild(m);
      var star = document.createElement("span");
      star.className = "star";
      star.textContent = isFavorite(item) ? "*" : ">";
      card.appendChild(img);
      card.appendChild(copy);
      card.appendChild(star);
      list.appendChild(card);
    });
    empty.hidden = filtered.length !== 0;
    renderPagination();
    focusSelected(false);
  }

  function renderPagination() {
    pagination.textContent = "";
    if (state.tab === "favorites") {
      pagination.hidden = true;
      return;
    }
    var previous = document.createElement("button");
    previous.textContent = "PREV";
    previous.disabled = state.page <= 1;
    previous.addEventListener("click", function () {
      if (state.page <= 1) return;
      state.page--;
      loadList();
      window.scrollTo(0, 0);
    });
    var current = document.createElement("button");
    current.textContent = "PAGE " + state.page;
    current.disabled = true;
    current.className = "selected";
    var next = document.createElement("button");
    next.textContent = "NEXT";
    next.addEventListener("click", function () {
      state.page++;
      loadList();
      window.scrollTo(0, 0);
    });
    pagination.appendChild(previous);
    pagination.appendChild(current);
    pagination.appendChild(next);
    pagination.hidden = false;
  }

  function focusSelected(scroll) {
    Array.prototype.forEach.call(list.querySelectorAll(".card"), function (c, i) { c.classList.toggle("selected", i === state.selected); });
    var sel = list.querySelector('[data-index="' + state.selected + '"]');
    if (sel && scroll !== false) sel.scrollIntoView({ block: "nearest" });
  }

  function isFavorite(item) { return state.favorites.some(function (f) { return f.link === item.link; }); }

  function toggleFavorite(item) {
    if (!item) return;
    var idx = -1;
    for (var i = 0; i < state.favorites.length; i++) { if (state.favorites[i].link === item.link) { idx = i; break; } }
    if (idx >= 0) { state.favorites.splice(idx, 1); notify("Removed"); }
    else { state.favorites.unshift(item); notify("Saved"); }
    save("kai-vod-favorites", state.favorites);
    if (state.tab === "favorites") { state.items = state.favorites; render(); }
  }

  function openDetail(item) {
    if (!item || !item.link) return;
    detail.innerHTML = '<div style="color:#8a8a9e;text-align:center;padding:30px;">Loading details...</div>';
    detail.hidden = false;
    browse.hidden = true;
    pushView("detail");
    updateSoftkeys();
    fetch(item.link, { cache: "no-store" }).then(function (r) {
      if (!r.ok) throw new Error("HTTP " + r.status);
      return r.text();
    }).then(function (html) {
      state.current = parseDetail(html, item);
      renderDetail(state.current);
    }).catch(function () {
      state.current = item;
      renderDetail(item);
    });
  }

  function renderDetail(info) {
    var h = '<div class="detail-card">';
    if (info.thumb) h += '<img src="' + escHtml(info.thumb) + '" alt="" onerror="this.style.display=\'none\'">';
    h += '<h1>' + escHtml(info.title) + '</h1>';
    h += '<div class="meta">' + escHtml(info.duration || "") + (info.year ? " | " + escHtml(info.year) : "") + '</div>';
    if (info.genre) h += '<div class="genre">' + escHtml(info.genre) + '</div>';
    if (info.cast) h += '<div class="cast">Starring: ' + escHtml(info.cast) + '</div>';
    if (info.desc) h += '<div class="desc">' + escHtml(info.desc) + '</div>';
    if (info.iframeSrc) h += '<button class="primary" id="btn-play">WATCH NOW</button>';
    else h += '<button class="primary" id="btn-open">OPEN IN BROWSER</button>';
    h += '<button id="btn-fav">' + (isFavorite(info) ? "REMOVE FROM SAVED" : "SAVE TO FAVORITES") + '</button>';
    h += '</div>';
    detail.innerHTML = h;
    var pb = byId("btn-play"), ob = byId("btn-open"), fb = byId("btn-fav");
    if (pb) pb.addEventListener("click", function () { playVideo(info); });
    if (ob) ob.addEventListener("click", function () { window.location.href = info.link; });
    if (fb) fb.addEventListener("click", function () { toggleFavorite(info); renderDetail(info); });
  }

  function playVideo(info, sourceIndex) {
    if (!info.iframeSrc) { notify("No playable source found"); return; }
    var sources = info.sources && info.sources.length ? info.sources : [info.iframeSrc];
    state.sourceIndex = typeof sourceIndex === "number" ? sourceIndex : 0;
    if (state.sourceIndex < 0 || state.sourceIndex >= sources.length) state.sourceIndex = 0;
    var playbackToken = ++state.playbackToken;
    player.hidden = false;
    byId("player-title").textContent = info.title;
    byId("player-message").textContent = "Loading server " + (state.sourceIndex + 1) + " of " + sources.length + "...";
    byId("player-message").hidden = false;
    playerFrame.textContent = "";
    resolvePlayableSource(sources[state.sourceIndex]).then(function (resolved) {
      if (playbackToken !== state.playbackToken || player.hidden) return;
      if (resolved.direct) {
        var video = document.createElement("video");
        video.src = resolved.url;
        video.controls = true;
        video.autoplay = true;
        video.playsInline = true;
        video.addEventListener("loadedmetadata", function () { byId("player-message").hidden = true; });
        video.addEventListener("error", function () {
          byId("player-message").textContent = "Direct stream blocked; using hosted player...";
          byId("player-message").hidden = false;
          loadHostedPlayer(sources[state.sourceIndex], playbackToken);
        });
        playerFrame.appendChild(video);
        Promise.resolve(video.play()).catch(function () {
          byId("player-message").textContent = "Press play to start the video.";
          byId("player-message").hidden = false;
        });
      } else {
        loadHostedPlayer(resolved.url, playbackToken);
      }
    });
    pushView("player");
    updateSoftkeys();
  }

  function nextSource() {
    if (!state.current) return;
    var sources = state.current.sources && state.current.sources.length ? state.current.sources : [state.current.iframeSrc];
    if (sources.length < 2) { notify("No other server available"); return; }
    playVideo(state.current, (state.sourceIndex + 1) % sources.length);
  }

  function togglePlayback() {
    var video = playerFrame.querySelector("video");
    if (!video) { notify("Tap the hosted player to start"); return; }
    if (video.paused) Promise.resolve(video.play()).catch(function () { notify("Press play on the video"); });
    else video.pause();
  }

  function closePlayer() { state.playbackToken++; playerFrame.innerHTML = ""; player.hidden = true; updateSoftkeys(); }

  function back() {
    if (!player.hidden) { closePlayer(); return; }
    if (!detail.hidden) { detail.hidden = true; browse.hidden = false; updateSoftkeys(); return; }
    if (state.historyView !== "browse") { history.back(); return; }
    window.close();
  }

  function updateSoftkeys() {
    byId("soft-left").textContent = !player.hidden || !detail.hidden ? "BACK" : "EXIT";
    byId("soft-center").textContent = !player.hidden ? "PLAY" : "SELECT";
    byId("soft-right").textContent = !player.hidden ? "SERVER" : !detail.hidden ? "SAVE" : "SEARCH";
  }

  function escHtml(s) { return String(s || "").replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;"); }

  function updateClock() {
    var now = new Date();
    byId("clock").textContent = ("0" + now.getHours()).slice(-2) + ":" + ("0" + now.getMinutes()).slice(-2);
  }

  function showYearPicker() {
    yearPicker.textContent = "";
    yearPicker.hidden = false;
    var cy = new Date().getFullYear();
    for (var y = cy; y >= 1970; y--) {
      var btn = document.createElement("button");
      btn.textContent = y;
      if (y === state.year) btn.className = "selected";
      btn.addEventListener("click", (function (yr) { return function () {
        state.year = yr; state.page = 1; loadList();
        Array.prototype.forEach.call(yearPicker.querySelectorAll("button"), function (b) { b.classList.toggle("selected", Number(b.textContent) === yr); });
      }; })(y));
      yearPicker.appendChild(btn);
    }
  }

  document.querySelectorAll(".tabs button").forEach(function (btn) {
    btn.addEventListener("click", function () {
      var tab = btn.getAttribute("data-tab");
      state.tab = tab; state.page = 1; state.year = null; state.selected = 0;
      document.querySelectorAll(".tabs button").forEach(function (b) { b.classList.toggle("selected", b === btn); });
      yearPicker.hidden = true;
      if (tab === "years") { showYearPicker(); if (!state.year) { list.textContent = ""; empty.hidden = true; return; } }
      if (tab === "favorites") { state.items = state.favorites; render(); }
      else loadList();
    });
  });

  list.addEventListener("click", function (e) {
    var card = e.target.closest("[data-index]");
    if (!card) return;
    state.selected = Number(card.getAttribute("data-index"));
    var items = state.tab === "favorites" ? state.favorites : state.items;
    var q = search.value.trim().toLowerCase();
    var f = items.filter(function (item) { return !q || item.title.toLowerCase().indexOf(q) >= 0; });
    openDetail(f[state.selected]);
  });

  search.addEventListener("input", function () { state.selected = 0; render(); });

  byId("soft-left").addEventListener("click", back);
  byId("soft-center").addEventListener("click", function () {
    if (!player.hidden) togglePlayback();
  });
  byId("soft-right").addEventListener("click", function () {
    if (!player.hidden) nextSource();
    else if (!detail.hidden) toggleFavorite(state.current);
    else search.focus();
  });

  document.addEventListener("keydown", function (e) {
    var k = e.key;
    if (k === "SoftLeft" || k === "Backspace") { e.preventDefault(); back(); return; }
    if (k === "SoftRight") { e.preventDefault(); if (!player.hidden) nextSource(); else if (!detail.hidden) toggleFavorite(state.current); else search.focus(); return; }
    if (!player.hidden) { if (k === "Enter") { e.preventDefault(); togglePlayback(); } return; }
    if (!detail.hidden) {
      if (k === "Enter") { e.preventDefault(); if (state.current && state.current.iframeSrc) playVideo(state.current); else if (state.current && state.current.link) window.location.href = state.current.link; }
      return;
    }
    var items = state.tab === "favorites" ? state.favorites : state.items;
    var q = search.value.trim().toLowerCase();
    var f = items.filter(function (item) { return !q || item.title.toLowerCase().indexOf(q) >= 0; });
    if (k === "ArrowDown") { e.preventDefault(); state.selected = Math.min(f.length - 1, state.selected + 1); focusSelected(); }
    else if (k === "ArrowUp") { e.preventDefault(); state.selected = Math.max(0, state.selected - 1); focusSelected(); }
    else if (k === "Enter" && document.activeElement !== search) { e.preventDefault(); openDetail(f[state.selected]); }
    else if (k === "*") { e.preventDefault(); search.focus(); search.select(); }
    else if (k === "#") { e.preventDefault(); toggleFavorite(f[state.selected]); }
  });

  window.addEventListener("popstate", function (e) {
    var v = e.state && e.state.kaiVod ? e.state.kaiVod : "browse";
    state.historyView = v;
    if (!player.hidden && v !== "player") closePlayer();
    if (!detail.hidden && v !== "detail") { detail.hidden = true; browse.hidden = false; }
    updateSoftkeys();
  });

  updateClock();
  setInterval(updateClock, 30000);
  history.replaceState({ kaiVod: "browse" }, "");
  updateSoftkeys();

  function waitForBridge() {
    var checks = 0;
    function tick() {
      checks++;
      if (window.KaiRuntimeReady) {
        showStatus('<div style="color:#8a8a9e;text-align:center;padding:30px;">Connecting to Kai Runtime...</div>');
        window.KaiRuntimeReady.then(function (status) {
          if (status && status.systemXHR) loadList();
          else {
            showStatus('<div style="color:#ff826f;text-align:center;padding:30px;"><strong>NO systemXHR PERMISSION</strong><br><small>Reinstall the app with systemXHR granted.</small></div>');
          }
        }).catch(function (err) {
          showStatus('<div style="color:#ff826f;text-align:center;padding:30px;"><strong>BRIDGE ERROR</strong><br><small>' + escHtml(err.message || String(err)) + '</small><br><br><button id="retry-btn" style="border:1px solid #b536e6;background:#14141e;color:#b536e6;padding:8px 20px;font-weight:900;">RETRY</button></div>');
          var rb = byId("retry-btn");
          if (rb) rb.addEventListener("click", function () { waitForBridge(); });
        });
        return;
      }
      if (window.KaiRuntime || (navigator && navigator.kaiRuntime)) {
        loadList();
        return;
      }
      if (checks >= 20) {
        // Older runtimes expose the fetch proxy before their public API object.
        loadList();
        return;
      }
      showStatus('<div style="color:#8a8a9e;text-align:center;padding:30px;">Waiting for Kai Runtime...</div>');
      setTimeout(tick, 250);
    }
    tick();
  }

  showStatus('<div style="color:#8a8a9e;text-align:center;padding:30px;">Starting Kai VOD...</div>');
  waitForBridge();
})();
