(function () {
  "use strict";

  var HOME = "about:home";
  var SEARCH = "https://duckduckgo.com/lite/?q=";
  var viewport = document.getElementById("viewport");
  var frame = document.createElement("iframe");
  frame.id = "browser";
  frame.className = "browser-frame";
  frame.title = "Web page";
  frame.setAttribute("mozbrowser", "true");
  frame.setAttribute("remote", "true");
  frame.setAttribute("referrerpolicy", "strict-origin-when-cross-origin");
  var startPage = document.getElementById("start-page");
  var address = document.getElementById("address");
  var progress = document.getElementById("progress");
  var security = document.getElementById("security");
  var tabCount = document.getElementById("tab-count");
  var sheet = document.getElementById("sheet");
  var sheetTitle = document.getElementById("sheet-title");
  var sheetContent = document.getElementById("sheet-content");
  var toast = document.getElementById("toast");
  var toastTimer = 0;
  var navStack = [];
  var navIndex = -1;
  var nativeBrowserFrame = typeof frame.getCanGoBack === "function";
  var embeddedMode = nativeBrowserFrame || localStorage.getItem("kai-browser-embedded") === "1";
  var tabs = load("kai-browser-tabs", [{ id: Date.now(), title: "Start", url: HOME }]);
  var activeTab = Number(localStorage.getItem("kai-browser-active")) || tabs[0].id;
  var bookmarks = load("kai-browser-bookmarks", []);
  var historyItems = load("kai-browser-history", []);

  function attachFrame() {
    if (!frame.parentNode) viewport.insertBefore(frame, sheet);
  }

  function detachFrame() {
    frame.removeAttribute("src");
    if (frame.parentNode) frame.parentNode.removeChild(frame);
  }

  function load(key, fallback) {
    try {
      var parsed = JSON.parse(localStorage.getItem(key));
      return Array.isArray(parsed) && parsed.length ? parsed : fallback;
    } catch (_) {
      return fallback;
    }
  }

  function save() {
    localStorage.setItem("kai-browser-tabs", JSON.stringify(tabs));
    localStorage.setItem("kai-browser-active", String(activeTab));
    localStorage.setItem("kai-browser-bookmarks", JSON.stringify(bookmarks));
    localStorage.setItem("kai-browser-history", JSON.stringify(historyItems.slice(0, 80)));
    tabCount.textContent = tabs.length + (tabs.length === 1 ? " TAB" : " TABS");
  }

  function active() {
    for (var i = 0; i < tabs.length; i++) if (tabs[i].id === activeTab) return tabs[i];
    activeTab = tabs[0].id;
    return tabs[0];
  }

  function normalize(value) {
    var text = String(value || "").trim();
    if (!text) return HOME;
    if (text === HOME) return HOME;
    if (/^https?:/i.test(text)) return text;
    if (/^[\w.-]+\.[a-z]{2,}(?:[/:?#].*)?$/i.test(text)) return "https://" + text;
    return SEARCH + encodeURIComponent(text);
  }

  function setSecurity(url) {
    security.className = "security";
    if (url === HOME) {
      security.textContent = "START";
    } else if (/^https:/i.test(url)) {
      security.textContent = "SECURE";
      security.classList.add("secure");
    } else {
      security.textContent = "OPEN";
      security.classList.add("unsafe");
    }
  }

  function showHome() {
    frame.removeAttribute("src");
    if (!embeddedMode) detachFrame();
    startPage.hidden = false;
    address.value = "";
    setSecurity(HOME);
    active().url = HOME;
    active().title = "Start";
    save();
  }

  function navigate(value, record) {
    var url = normalize(value);
    closeSheet();
    if (url === HOME) {
      showHome();
      return;
    }
    startPage.hidden = true;
    address.value = url;
    setSecurity(url);
    progress.style.width = "35%";
    active().url = url;
    active().title = url.replace(/^https?:\/\//, "").split("/")[0];
    if (record !== false) {
      navStack = navStack.slice(0, navIndex + 1);
      navStack.push(url);
      navIndex = navStack.length - 1;
      historyItems.unshift({ title: active().title, url: url, time: Date.now() });
      historyItems = historyItems.filter(function (item, index, list) {
        return index === list.findIndex(function (other) { return other.url === item.url; });
      }).slice(0, 80);
    }
    save();
    if (!embeddedMode) {
      localStorage.setItem("kai-browser-last-url", url);
      active().url = HOME;
      active().title = "Start";
      save();
      startPage.hidden = false;
      address.value = "";
      progress.style.width = "0";
      setSecurity(HOME);
      window.location.assign(url);
      return;
    }
    attachFrame();
    frame.setAttribute("src", url);
  }

  function browserMethod(name) {
    try {
      if (typeof frame[name] === "function") {
        frame[name]();
        return true;
      }
    } catch (_) {}
    return false;
  }

  function goBack() {
    if (!sheet.hidden) { closeSheet(); return; }
    if (browserMethod("goBack")) return;
    if (navIndex > 0) navigate(navStack[--navIndex], false);
    else showHome();
  }

  function goForward() {
    if (browserMethod("goForward")) return;
    if (navIndex + 1 < navStack.length) navigate(navStack[++navIndex], false);
  }

  function reload() {
    if (active().url === HOME) return;
    progress.style.width = "35%";
    if (!browserMethod("reload")) frame.src = frame.src;
  }

  function notify(message) {
    clearTimeout(toastTimer);
    toast.textContent = message;
    toast.hidden = false;
    toastTimer = setTimeout(function () { toast.hidden = true; }, 2400);
  }

  function closeSheet() {
    sheet.hidden = true;
    sheetContent.textContent = "";
  }

  function itemButton(title, subtitle, action, danger) {
    var button = document.createElement("button");
    if (danger) button.className = "danger";
    button.textContent = title;
    if (subtitle) {
      var small = document.createElement("small");
      small.textContent = subtitle;
      button.appendChild(small);
    }
    button.addEventListener("click", action);
    return button;
  }

  function openMenu() {
    sheetTitle.textContent = "Browser menu";
    sheetContent.textContent = "";
    sheetContent.appendChild(itemButton("New tab", "Open another start page", newTab));
    sheetContent.appendChild(itemButton("Tabs", tabs.length + " open", showTabs));
    sheetContent.appendChild(itemButton("Add bookmark", active().title, addBookmark));
    sheetContent.appendChild(itemButton("Bookmarks", bookmarks.length + " saved", showBookmarks));
    sheetContent.appendChild(itemButton("History", historyItems.length + " pages", showHistory));
    sheetContent.appendChild(itemButton("Open page directly", "Fallback for sites that block frames", openDirect));
    if (!nativeBrowserFrame) {
      sheetContent.appendChild(itemButton(
        embeddedMode ? "Use direct compatibility mode" : "Use embedded frame mode",
        embeddedMode ? "Recommended: sites load as top-level pages" : "Limited: some sites block frames and cookies",
        toggleEmbeddedMode
      ));
    }
    sheet.hidden = false;
    sheetContent.querySelector("button").focus();
  }

  function newTab() {
    var tab = { id: Date.now(), title: "Start", url: HOME };
    tabs.push(tab);
    activeTab = tab.id;
    save();
    closeSheet();
    showHome();
  }

  function showTabs() {
    sheetTitle.textContent = "Tabs";
    sheetContent.textContent = "";
    tabs.forEach(function (tab) {
      sheetContent.appendChild(itemButton((tab.id === activeTab ? "• " : "") + tab.title, tab.url, function () {
        activeTab = tab.id;
        save();
        navigate(tab.url, false);
      }));
    });
    if (tabs.length > 1) sheetContent.appendChild(itemButton("Close current tab", "", closeCurrentTab, true));
    sheet.hidden = false;
  }

  function closeCurrentTab() {
    tabs = tabs.filter(function (tab) { return tab.id !== activeTab; });
    activeTab = tabs[tabs.length - 1].id;
    save();
    navigate(active().url, false);
  }

  function addBookmark() {
    if (active().url === HOME) { notify("Open a page first"); return; }
    if (!bookmarks.some(function (mark) { return mark.url === active().url; })) {
      bookmarks.unshift({ title: active().title, url: active().url });
      save();
      notify("Bookmark saved");
    } else {
      notify("Already bookmarked");
    }
    closeSheet();
  }

  function showBookmarks() {
    sheetTitle.textContent = "Bookmarks";
    sheetContent.textContent = "";
    if (!bookmarks.length) sheetContent.innerHTML = '<p class="empty">No bookmarks yet</p>';
    bookmarks.forEach(function (mark) {
      sheetContent.appendChild(itemButton(mark.title, mark.url, function () { navigate(mark.url); }));
    });
    sheet.hidden = false;
  }

  function showHistory() {
    sheetTitle.textContent = "History";
    sheetContent.textContent = "";
    if (!historyItems.length) sheetContent.innerHTML = '<p class="empty">No history yet</p>';
    historyItems.forEach(function (entry) {
      sheetContent.appendChild(itemButton(entry.title, entry.url, function () { navigate(entry.url); }));
    });
    if (historyItems.length) sheetContent.appendChild(itemButton("Clear history", "", function () {
      historyItems = [];
      save();
      showHistory();
    }, true));
    sheet.hidden = false;
  }

  function openDirect() {
    if (active().url === HOME) { notify("Open a page first"); return; }
    window.location.href = active().url;
  }

  function toggleEmbeddedMode() {
    embeddedMode = !embeddedMode;
    localStorage.setItem("kai-browser-embedded", embeddedMode ? "1" : "0");
    if (embeddedMode) attachFrame();
    else detachFrame();
    closeSheet();
    showHome();
    notify(embeddedMode ? "Embedded mode enabled" : "Direct compatibility mode enabled");
  }

  function action(name) {
    if (name === "back") goBack();
    else if (name === "forward") goForward();
    else if (name === "reload") reload();
    else if (name === "home") showHome();
    else if (name === "menu") openMenu();
    else if (name === "close-sheet") closeSheet();
  }

  function moveFocus(direction) {
    var controls = Array.prototype.slice.call(document.querySelectorAll("button, input"))
      .filter(function (control) { return !control.disabled && control.offsetParent !== null; });
    if (!controls.length) return;
    var index = controls.indexOf(document.activeElement);
    index = index < 0 ? 0 : (index + direction + controls.length) % controls.length;
    controls[index].focus();
  }

  document.addEventListener("click", function (event) {
    var actionButton = event.target.closest("[data-action]");
    var urlButton = event.target.closest("[data-url]");
    if (actionButton) action(actionButton.getAttribute("data-action"));
    else if (urlButton) navigate(urlButton.getAttribute("data-url"));
  });

  document.getElementById("address-form").addEventListener("submit", function (event) {
    event.preventDefault();
    navigate(address.value);
    address.blur();
  });

  document.getElementById("start-search").addEventListener("submit", function (event) {
    event.preventDefault();
    navigate(document.getElementById("start-query").value);
  });

  frame.addEventListener("mozbrowserloadstart", function () { progress.style.width = "65%"; });
  frame.addEventListener("mozbrowserloadend", function () { progress.style.width = "100%"; setTimeout(function () { progress.style.width = "0"; }, 220); });
  frame.addEventListener("load", function () { progress.style.width = "0"; });
  frame.addEventListener("mozbrowsertitlechange", function (event) {
    active().title = event.detail || active().title;
    save();
  });
  frame.addEventListener("mozbrowserlocationchange", function (event) {
    var url = event.detail || active().url;
    active().url = url;
    address.value = url;
    setSecurity(url);
    save();
  });
  frame.addEventListener("mozbrowsererror", function () {
    notify("Page failed. Try Menu > Open page directly");
  });

  document.addEventListener("keydown", function (event) {
    if (event.key === "SoftLeft") { event.preventDefault(); goBack(); }
    else if (event.key === "SoftRight") { event.preventDefault(); openMenu(); }
    else if (event.key === "*") { event.preventDefault(); address.focus(); address.select(); }
    else if (event.key === "#") { event.preventDefault(); reload(); }
    else if (event.key === "0" && document.activeElement !== address) { event.preventDefault(); showHome(); }
    else if (event.key === "EndCall") { event.preventDefault(); window.close(); }
    else if (event.key === "Backspace" && document.activeElement !== address) { event.preventDefault(); goBack(); }
    else if ((sheet.hidden === false || !frame.hasAttribute("src")) &&
      (event.key === "ArrowDown" || event.key === "ArrowRight")) {
      event.preventDefault();
      moveFocus(1);
    } else if ((sheet.hidden === false || !frame.hasAttribute("src")) &&
      (event.key === "ArrowUp" || event.key === "ArrowLeft")) {
      event.preventDefault();
      moveFocus(-1);
    } else if (event.key === "Enter" && document.activeElement === address) {
      event.preventDefault();
      navigate(address.value);
      address.blur();
    } else if (event.key === "Enter" && document.activeElement &&
      document.activeElement.tagName === "BUTTON") {
      event.preventDefault();
      document.activeElement.click();
    }
  });

  if (embeddedMode) attachFrame();
  save();
  var selected = active();
  if (selected.url && selected.url !== HOME) navigate(selected.url, false);
  else showHome();
})();
