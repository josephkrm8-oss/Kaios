(function () {
  "use strict";

  var state = {
    source: "m3u",
    kind: "live",
    category: "all",
    categories: { live: [], vod: [], series: [] },
    items: { live: [], vod: [], series: [] },
    favorites: load("kai-iptv-favorites", []),
    selected: 0,
    filtered: [],
    config: load("kai-iptv-config", {}),
    current: null,
    fallbackTried: false,
    episodeMode: false
  };

  var setup = byId("setup");
  var library = byId("library");
  var list = byId("content-list");
  var empty = byId("empty");
  var search = byId("search");
  var categorySheet = byId("category-sheet");
  var categoryList = byId("category-list");
  var player = byId("player");
  var video = byId("video");
  var toastTimer = 0;
  var historyView = "setup";
  var episodeTitle = "Series";

  function byId(id) { return document.getElementById(id); }

  function load(key, fallback) {
    try {
      var value = JSON.parse(localStorage.getItem(key));
      return value === null ? fallback : value;
    } catch (_) {
      return fallback;
    }
  }

  function save(key, value) {
    try { localStorage.setItem(key, JSON.stringify(value)); } catch (_) {}
  }

  function pushView(view) {
    if (historyView === view) return;
    history.pushState({ kaiIptv: view }, "");
    historyView = view;
  }

  function text(value, fallback) {
    return value === undefined || value === null || value === "" ? (fallback || "") : String(value);
  }

  function safeUrl(value) {
    var url = text(value).trim();
    if (!url) throw new Error("Enter a server or playlist URL");
    if (!/^https?:\/\//i.test(url)) url = "http://" + url;
    return url;
  }

  function setStatus(message, error) {
    var node = byId("setup-status");
    node.textContent = message || "";
    node.className = "status" + (error ? " error" : "");
  }

  function notify(message) {
    clearTimeout(toastTimer);
    var toast = byId("toast");
    toast.textContent = message;
    toast.hidden = false;
    toastTimer = setTimeout(function () { toast.hidden = true; }, 2200);
  }

  function request(url, responseType) {
    return fetch(url, { cache: "no-store", credentials: "omit" }).then(function (response) {
      if (!response.ok) throw new Error("Provider returned HTTP " + response.status);
      return responseType === "json" ? response.json() : response.text();
    });
  }

  function normalizeServer(value) {
    var server = safeUrl(value).replace(/\/+$/, "");
    server = server.replace(/\/player_api\.php.*$/i, "").replace(/\/get\.php.*$/i, "");
    return server;
  }

  function apiUrl(action, extra) {
    var config = state.config;
    var query = "username=" + encodeURIComponent(config.username) + "&password=" + encodeURIComponent(config.password);
    if (action) query += "&action=" + encodeURIComponent(action);
    if (extra) query += "&" + extra;
    return config.server + "/player_api.php?" + query;
  }

  function parseAttributes(line) {
    var attributes = {};
    line.replace(/([\w-]+)="([^"]*)"/g, function (_, key, value) {
      attributes[key.toLowerCase()] = value;
      return _;
    });
    return attributes;
  }

  function parseM3u(source) {
    var lines = source.replace(/^\uFEFF/, "").split(/\r?\n/);
    var items = [];
    var pending = null;
    lines.forEach(function (raw) {
      var line = raw.trim();
      if (!line) return;
      if (line.indexOf("#EXTINF:") === 0) {
        var comma = line.indexOf(",");
        var attrs = parseAttributes(line);
        pending = {
          id: "m3u-" + items.length + "-" + Date.now(),
          name: comma >= 0 ? line.slice(comma + 1).trim() : attrs["tvg-name"] || "Untitled",
          logo: attrs["tvg-logo"] || "",
          category: attrs["group-title"] || "Uncategorized",
          kind: "live"
        };
      } else if (line.charAt(0) !== "#") {
        var item = pending || {
          id: "m3u-" + items.length + "-" + Date.now(),
          name: line.split("/").pop() || "Stream",
          logo: "",
          category: "Uncategorized",
          kind: "live"
        };
        item.url = line;
        if (/\.(mp4|mkv|avi|mov|webm)(?:[?#]|$)/i.test(line)) item.kind = "vod";
        items.push(item);
        pending = null;
      }
    });
    if (!items.length) throw new Error("No playable entries found in this M3U playlist");
    return items;
  }

  function m3uCategories(items, kind) {
    var names = {};
    items.filter(function (item) { return item.kind === kind; }).forEach(function (item) { names[item.category] = true; });
    return Object.keys(names).sort().map(function (name) { return { id: name, name: name }; });
  }

  function loadM3uText(source, label) {
    var parsed = parseM3u(source);
    state.source = "m3u";
    state.items.live = parsed.filter(function (item) { return item.kind === "live"; });
    state.items.vod = parsed.filter(function (item) { return item.kind === "vod"; });
    state.items.series = [];
    state.categories.live = m3uCategories(parsed, "live");
    state.categories.vod = m3uCategories(parsed, "vod");
    state.categories.series = [];
    state.config = { type: "m3u", url: byId("m3u-url").value, name: label || "M3U Playlist" };
    save("kai-iptv-config", state.config);
    if (source.length <= 3 * 1024 * 1024) {
      save("kai-iptv-m3u-cache", { source: source, label: label || "M3U Playlist" });
    } else {
      localStorage.removeItem("kai-iptv-m3u-cache");
      notify("Playlist saved by URL; file is too large to cache");
    }
    openLibrary("live");
  }

  function connectM3u(url) {
    setStatus("Downloading playlist...");
    request(safeUrl(url), "text").then(function (body) {
      loadM3uText(body, "M3U Playlist");
    }).catch(function (error) { setStatus(error.message, true); });
  }

  function connectXtream(server, username, password) {
    state.config = {
      type: "xtream",
      server: normalizeServer(server),
      username: text(username).trim(),
      password: text(password),
      name: "Xtream Provider"
    };
    if (!state.config.username || !state.config.password) {
      setStatus("Enter your username and password", true);
      return;
    }
    setStatus("Authenticating...");
    request(apiUrl(), "json").then(function (profile) {
      if (!profile.user_info || String(profile.user_info.auth) !== "1") throw new Error("Provider rejected these credentials");
      state.config.name = text(profile.server_info && profile.server_info.url, "Xtream Provider");
      save("kai-iptv-config", state.config);
      setStatus("Loading catalog...");
      return Promise.all([
        request(apiUrl("get_live_categories"), "json").catch(function () { return []; }),
        request(apiUrl("get_vod_categories"), "json").catch(function () { return []; }),
        request(apiUrl("get_series_categories"), "json").catch(function () { return []; })
      ]);
    }).then(function (categories) {
      state.source = "xtream";
      state.categories.live = mapCategories(categories[0]);
      state.categories.vod = mapCategories(categories[1]);
      state.categories.series = mapCategories(categories[2]);
      state.items = { live: [], vod: [], series: [] };
      return loadXtreamKind("live");
    }).then(function () {
      openLibrary("live");
    }).catch(function (error) { setStatus(error.message, true); });
  }

  function mapCategories(categories) {
    return (Array.isArray(categories) ? categories : []).map(function (category) {
      return { id: text(category.category_id), name: text(category.category_name, "Uncategorized") };
    });
  }

  function categoryName(kind, id) {
    var match = state.categories[kind].filter(function (category) { return category.id === text(id); })[0];
    return match ? match.name : "Uncategorized";
  }

  function loadXtreamKind(kind) {
    if (state.items[kind].length) return Promise.resolve();
    var actions = { live: "get_live_streams", vod: "get_vod_streams", series: "get_series" };
    return request(apiUrl(actions[kind]), "json").then(function (entries) {
      entries = Array.isArray(entries) ? entries : [];
      state.items[kind] = entries.map(function (entry) {
        var id = text(entry.stream_id || entry.series_id);
        return {
          id: kind + "-" + id,
          streamId: id,
          name: text(entry.name, "Untitled"),
          logo: text(entry.stream_icon || entry.cover),
          category: categoryName(kind, entry.category_id),
          categoryId: text(entry.category_id),
          kind: kind,
          extension: text(entry.container_extension, kind === "vod" ? "mp4" : "m3u8"),
          rating: text(entry.rating_5based || entry.rating)
        };
      });
    });
  }

  function streamUrl(item) {
    if (item.url) return item.url;
    var c = state.config;
    var auth = encodeURIComponent(c.username) + "/" + encodeURIComponent(c.password) + "/";
    if (item.kind === "live") return c.server + "/live/" + auth + item.streamId + ".m3u8";
    if (item.kind === "vod") return c.server + "/movie/" + auth + item.streamId + "." + (item.extension || "mp4");
    if (item.kind === "episode") return c.server + "/series/" + auth + item.streamId + "." + (item.extension || "mp4");
    return "";
  }

  function openLibrary(kind) {
    setup.hidden = true;
    library.hidden = false;
    state.category = "all";
    setKind(kind || "live");
    pushView("library");
  }

  function setKind(kind) {
    state.kind = kind;
    state.episodeMode = false;
    state.category = "all";
    state.selected = 0;
    Array.prototype.forEach.call(document.querySelectorAll("#media-tabs button"), function (button) {
      button.classList.toggle("selected", button.getAttribute("data-kind") === kind);
    });
    byId("section-title").textContent = kind === "live" ? "Live TV" : kind === "vod" ? "Movies" : kind === "series" ? "Series" : "Saved";
    search.placeholder = "Search " + (kind === "live" ? "channels" : kind);
    if (kind === "favorites") {
      render();
    } else if (state.source === "xtream") {
      list.innerHTML = '<div class="status">Loading catalog...</div>';
      loadXtreamKind(kind).then(render).catch(function (error) { notify(error.message); render(); });
    } else {
      render();
    }
  }

  function visibleItems() {
    var entries = state.kind === "favorites" ? favoriteItems() : state.items[state.kind] || [];
    var query = search.value.trim().toLowerCase();
    return entries.filter(function (item) {
      var categoryMatch = state.category === "all" || item.categoryId === state.category || item.category === state.category;
      var searchMatch = !query || item.name.toLowerCase().indexOf(query) >= 0 || text(item.category).toLowerCase().indexOf(query) >= 0;
      return categoryMatch && searchMatch;
    });
  }

  function favoriteItems() {
    var all = state.items.live.concat(state.items.vod, state.items.series);
    return state.favorites.map(function (favorite) {
      return all.filter(function (item) { return item.id === favorite.id; })[0] || favorite;
    });
  }

  function isFavorite(item) {
    return state.favorites.some(function (favorite) { return favorite.id === item.id; });
  }

  function render() {
    state.filtered = visibleItems();
    state.selected = Math.max(0, Math.min(state.selected, state.filtered.length - 1));
    byId("provider-name").textContent = text(state.config.name, state.source === "xtream" ? "XTREAM" : "M3U PLAYLIST");
    byId("item-count").textContent = state.filtered.length;
    byId("category-button").textContent = state.category === "all" ? "ALL" : "FILTER";
    list.textContent = "";
    state.filtered.forEach(function (item, index) {
      var card = document.createElement("button");
      card.className = "card" + (index === state.selected ? " selected" : "");
      card.setAttribute("data-index", index);
      var image = item.logo ? document.createElement("img") : document.createElement("span");
      image.className = item.logo ? "thumb" : "thumb thumb-fallback";
      if (item.logo) { image.src = item.logo; image.alt = ""; image.onerror = function () { image.removeAttribute("src"); image.className = "thumb thumb-fallback"; image.textContent = item.name.charAt(0); }; }
      else image.textContent = item.name.charAt(0).toUpperCase();
      var copy = document.createElement("span");
      copy.className = "card-copy";
      var title = document.createElement("strong");
      title.textContent = item.name;
      var meta = document.createElement("span");
      meta.textContent = text(item.category, item.kind) + (item.rating ? "  |  " + item.rating : "");
      copy.appendChild(title);
      copy.appendChild(meta);
      var star = document.createElement("span");
      star.className = "star";
      star.textContent = isFavorite(item) ? "*" : ">";
      card.appendChild(image);
      card.appendChild(copy);
      card.appendChild(star);
      list.appendChild(card);
    });
    empty.hidden = state.filtered.length !== 0;
    focusSelected(false);
  }

  function focusSelected(scroll) {
    Array.prototype.forEach.call(list.querySelectorAll(".card"), function (card, index) {
      card.classList.toggle("selected", index === state.selected);
    });
    var selected = list.querySelector('[data-index="' + state.selected + '"]');
    if (selected && scroll !== false) selected.scrollIntoView({ block: "nearest" });
  }

  function activate(item) {
    if (!item) return;
    if (item.kind === "series") {
      openSeries(item);
      return;
    }
    play(item);
  }

  function openSeries(series) {
    state.episodeMode = true;
    episodeTitle = series.name;
    list.innerHTML = '<div class="status">Loading episodes...</div>';
    request(apiUrl("get_series_info", "series_id=" + encodeURIComponent(series.streamId)), "json").then(function (info) {
      var episodes = [];
      Object.keys(info.episodes || {}).sort(function (a, b) { return Number(a) - Number(b); }).forEach(function (season) {
        (info.episodes[season] || []).forEach(function (episode) {
          episodes.push({
            id: "episode-" + episode.id,
            streamId: text(episode.id),
            name: "S" + season + " E" + text(episode.episode_num) + "  " + text(episode.title, series.name),
            category: series.name,
            kind: "episode",
            extension: text(episode.container_extension, "mp4"),
            logo: series.logo
          });
        });
      });
      state.filtered = episodes;
      state.selected = 0;
      byId("section-title").textContent = series.name;
      byId("item-count").textContent = episodes.length;
      renderEpisodeList(episodes);
      pushView("episodes");
    }).catch(function (error) { notify(error.message); render(); });
  }

  function renderEpisodeList(episodes) {
    list.textContent = "";
    episodes.forEach(function (item, index) {
      var button = document.createElement("button");
      button.className = "card" + (index === 0 ? " selected" : "");
      button.setAttribute("data-index", index);
      button.innerHTML = '<span class="thumb thumb-fallback">E</span><span class="card-copy"><strong></strong><span></span></span><span class="star">&gt;</span>';
      button.querySelector("strong").textContent = item.name;
      button.querySelector(".card-copy span").textContent = item.category;
      list.appendChild(button);
    });
  }

  function play(item) {
    state.current = item;
    state.fallbackTried = false;
    player.hidden = false;
    byId("player-title").textContent = item.name;
    byId("player-badge").textContent = item.kind === "live" ? "LIVE" : item.kind === "episode" ? "EPISODE" : "MOVIE";
    byId("player-message").textContent = "Loading stream...";
    byId("player-message").hidden = false;
    pushView("player");
    video.src = streamUrl(item);
    video.play().catch(function () { byId("player-message").textContent = "Press SELECT to start"; });
    updateSoftkeys();
  }

  function closePlayer() {
    video.pause();
    video.removeAttribute("src");
    video.load();
    player.hidden = true;
    state.current = null;
    updateSoftkeys();
  }

  function togglePlayback() {
    if (video.paused) video.play().catch(function () { notify("Playback could not start"); });
    else video.pause();
  }

  function toggleFavorite(item) {
    if (!item) return;
    var index = state.favorites.map(function (favorite) { return favorite.id; }).indexOf(item.id);
    if (index >= 0) {
      state.favorites.splice(index, 1);
      notify("Removed from saved");
    } else {
      state.favorites.unshift(item);
      notify("Saved to favorites");
    }
    save("kai-iptv-favorites", state.favorites);
    if (player.hidden) render();
  }

  function openCategories() {
    if (state.kind === "favorites") return;
    categoryList.textContent = "";
    [{ id: "all", name: "All categories" }].concat(state.categories[state.kind] || []).forEach(function (category) {
      var button = document.createElement("button");
      button.textContent = category.name;
      button.setAttribute("data-category", category.id);
      if (category.id === state.category) button.className = "selected";
      categoryList.appendChild(button);
    });
    categorySheet.hidden = false;
    categoryList.querySelector("button").focus();
    pushView("categories");
    updateSoftkeys();
  }

  function closeSheet() {
    categorySheet.hidden = true;
    updateSoftkeys();
    focusSelected();
  }

  function back() {
    if (!player.hidden || !categorySheet.hidden || state.episodeMode || !library.hidden) {
      history.back();
      return;
    }
    window.close();
  }

  window.addEventListener("popstate", function (event) {
    var view = event.state && event.state.kaiIptv ? event.state.kaiIptv : "setup";
    historyView = view;
    if (!player.hidden && view !== "player") closePlayer();
    if (!categorySheet.hidden && view !== "categories") closeSheet();
    if (state.episodeMode && view !== "episodes" && view !== "player") {
      state.episodeMode = false;
      state.selected = 0;
      byId("section-title").textContent = "Series";
      render();
    }
    if (view === "setup") {
      library.hidden = true;
      setup.hidden = false;
    } else {
      setup.hidden = true;
      library.hidden = false;
      if (view === "episodes") byId("section-title").textContent = episodeTitle;
    }
    updateSoftkeys();
  });

  function updateSoftkeys() {
    byId("soft-left").textContent = !player.hidden || !categorySheet.hidden || !library.hidden ? "BACK" : "EXIT";
    byId("soft-center").textContent = !player.hidden ? (video.paused ? "PLAY" : "PAUSE") : "SELECT";
    byId("soft-right").textContent = !player.hidden ? "SAVE" : !categorySheet.hidden ? "CLOSE" : !library.hidden ? "FILTER" : "SOURCE";
  }

  function updateClock() {
    var now = new Date();
    byId("clock").textContent = ("0" + now.getHours()).slice(-2) + ":" + ("0" + now.getMinutes()).slice(-2);
  }

  Array.prototype.forEach.call(document.querySelectorAll(".source-tab"), function (button) {
    button.addEventListener("click", function () {
      state.source = button.getAttribute("data-source");
      Array.prototype.forEach.call(document.querySelectorAll(".source-tab"), function (tab) { tab.classList.toggle("selected", tab === button); });
      byId("m3u-form").hidden = state.source !== "m3u";
      byId("xtream-form").hidden = state.source !== "xtream";
      setStatus("");
    });
  });

  byId("m3u-form").addEventListener("submit", function (event) {
    event.preventDefault();
    connectM3u(byId("m3u-url").value);
  });

  byId("m3u-file").addEventListener("change", function () {
    var file = this.files && this.files[0];
    if (!file) return;
    setStatus("Reading " + file.name + "...");
    var reader = new FileReader();
    reader.onload = function () {
      try { loadM3uText(String(reader.result || ""), file.name); }
      catch (error) { setStatus(error.message, true); }
    };
    reader.onerror = function () { setStatus("Could not read this file", true); };
    reader.readAsText(file);
  });

  byId("xtream-form").addEventListener("submit", function (event) {
    event.preventDefault();
    connectXtream(byId("xtream-server").value, byId("xtream-user").value, byId("xtream-password").value);
  });

  byId("media-tabs").addEventListener("click", function (event) {
    var button = event.target.closest("[data-kind]");
    if (button) setKind(button.getAttribute("data-kind"));
  });

  list.addEventListener("click", function (event) {
    var card = event.target.closest("[data-index]");
    if (!card) return;
    state.selected = Number(card.getAttribute("data-index"));
    activate(state.filtered[state.selected]);
  });

  search.addEventListener("input", function () { state.selected = 0; render(); });
  byId("category-button").addEventListener("click", openCategories);
  byId("soft-left").addEventListener("click", back);
  byId("soft-right").addEventListener("click", function () {
    if (!player.hidden) toggleFavorite(state.current);
    else if (!categorySheet.hidden) history.back();
    else if (!library.hidden) openCategories();
  });

  categorySheet.addEventListener("click", function (event) {
    var action = event.target.getAttribute("data-action");
    var category = event.target.getAttribute("data-category");
    if (action === "close-sheet") history.back();
    if (category !== null) {
      state.category = category;
      state.selected = 0;
      history.back();
      setTimeout(render, 0);
    }
  });

  video.addEventListener("playing", function () {
    byId("player-message").hidden = true;
    byId("play-state").textContent = "PLAYING";
    updateSoftkeys();
  });
  video.addEventListener("pause", function () { byId("play-state").textContent = "PAUSED"; updateSoftkeys(); });
  video.addEventListener("timeupdate", function () {
    if (state.current && state.current.kind === "live") byId("player-time").textContent = "LIVE";
    else byId("player-time").textContent = formatTime(video.currentTime) + " / " + formatTime(video.duration);
  });
  video.addEventListener("error", function () {
    if (state.current && state.current.kind === "live" && !state.current.url && !state.fallbackTried && /\.m3u8(?:[?#]|$)/i.test(video.src)) {
      state.fallbackTried = true;
      video.src = video.src.replace(/\.m3u8(?:[?#]|$)/i, ".ts");
      video.play().catch(function () {});
      return;
    }
    byId("player-message").hidden = false;
    byId("player-message").textContent = "Stream unavailable or unsupported";
  });

  function formatTime(seconds) {
    if (!isFinite(seconds)) return "--:--";
    seconds = Math.max(0, Math.floor(seconds));
    return Math.floor(seconds / 60) + ":" + ("0" + seconds % 60).slice(-2);
  }

  document.addEventListener("keydown", function (event) {
    var key = event.key;
    if (key === "SoftLeft" || key === "Backspace") { event.preventDefault(); back(); return; }
    if (key === "SoftRight") {
      event.preventDefault();
      if (!player.hidden) toggleFavorite(state.current);
      else if (!categorySheet.hidden) history.back();
      else if (!library.hidden) openCategories();
      return;
    }
    if (!player.hidden) {
      if (key === "Enter") { event.preventDefault(); togglePlayback(); }
      else if (key === "ArrowLeft" && isFinite(video.duration)) { event.preventDefault(); video.currentTime = Math.max(0, video.currentTime - 10); }
      else if (key === "ArrowRight" && isFinite(video.duration)) { event.preventDefault(); video.currentTime = Math.min(video.duration, video.currentTime + 10); }
      else if (key === "ArrowUp") { event.preventDefault(); video.volume = Math.min(1, video.volume + .1); notify("Volume " + Math.round(video.volume * 100)); }
      else if (key === "ArrowDown") { event.preventDefault(); video.volume = Math.max(0, video.volume - .1); notify("Volume " + Math.round(video.volume * 100)); }
      return;
    }
    if (!library.hidden && categorySheet.hidden) {
      if (/^[1-4]$/.test(key)) {
        event.preventDefault();
        setKind(["live", "vod", "series", "favorites"][Number(key) - 1]);
      } else if (key === "ArrowDown") {
        event.preventDefault();
        state.selected = Math.min(state.filtered.length - 1, state.selected + 1);
        focusSelected();
      } else if (key === "ArrowUp") {
        event.preventDefault();
        state.selected = Math.max(0, state.selected - 1);
        focusSelected();
      } else if (key === "Enter" && document.activeElement !== search) {
        event.preventDefault();
        activate(state.filtered[state.selected]);
      } else if (key === "*") {
        event.preventDefault(); search.focus(); search.select();
      } else if (key === "#") {
        event.preventDefault(); toggleFavorite(state.filtered[state.selected]);
      }
    }
  });

  if (state.config.type === "m3u") byId("m3u-url").value = text(state.config.url);
  if (state.config.type === "xtream") {
    byId("xtream-server").value = text(state.config.server);
    byId("xtream-user").value = text(state.config.username);
    byId("xtream-password").value = text(state.config.password);
  }
  updateClock();
  setInterval(updateClock, 30000);
  history.replaceState({ kaiIptv: "setup" }, "");
  updateSoftkeys();

  if (state.config.type === "m3u") {
    var cachedM3u = load("kai-iptv-m3u-cache", null);
    if (cachedM3u && cachedM3u.source) {
      setStatus("Restoring saved playlist...");
      setTimeout(function () {
        try { loadM3uText(cachedM3u.source, cachedM3u.label); }
        catch (error) { setStatus(error.message, true); }
      }, 0);
    } else if (state.config.url) {
      setStatus("Restoring saved playlist...");
      setTimeout(function () { connectM3u(state.config.url); }, 0);
    }
  } else if (state.config.type === "xtream" && state.config.server && state.config.username && state.config.password) {
    state.source = "xtream";
    Array.prototype.forEach.call(document.querySelectorAll(".source-tab"), function (tab) {
      tab.classList.toggle("selected", tab.getAttribute("data-source") === "xtream");
    });
    byId("m3u-form").hidden = true;
    byId("xtream-form").hidden = false;
    setStatus("Restoring saved provider...");
    setTimeout(function () {
      connectXtream(state.config.server, state.config.username, state.config.password);
    }, 0);
  }
})();
