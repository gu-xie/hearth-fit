(function () {
  var root = document.documentElement;
  var media =
    typeof window.matchMedia === "function"
      ? window.matchMedia("(prefers-color-scheme: light)")
      : { matches: false, addEventListener: null, addListener: null };

  function readPreference() {
    try {
      var value = window.localStorage.getItem("hf_theme");
      return value === "light" || value === "dark" ? value : "system";
    } catch (e) {
      return "system";
    }
  }

  var preference = readPreference();

  function apply() {
    if (preference === "light" || preference === "dark") {
      root.setAttribute("data-theme", preference);
    } else {
      root.removeAttribute("data-theme");
    }
    var resolved = preference === "system" ? (media.matches ? "light" : "dark") : preference;
    root.style.colorScheme = resolved;
    var meta = document.querySelector('meta[name="theme-color"]');
    if (!meta && document.head) {
      meta = document.createElement("meta");
      meta.name = "theme-color";
      document.head.appendChild(meta);
    }
    if (meta) {
      meta.content = resolved === "light" ? "#EDF2F7" : "#0B111B";
    }
  }

  function notify() {
    window.dispatchEvent(new Event("hearth-theme-change"));
  }

  window.hearthTheme = {
    get: function () {
      return preference;
    },
    set: function (value) {
      preference = value === "light" || value === "dark" ? value : "system";
      try {
        if (preference === "system") window.localStorage.removeItem("hf_theme");
        else window.localStorage.setItem("hf_theme", preference);
      } catch (e) {}
      apply();
      notify();
    },
  };

  var onMediaChange = function () {
    apply();
    if (preference === "system") notify();
  };
  if (typeof media.addEventListener === "function") {
    media.addEventListener("change", onMediaChange);
  } else if (typeof media.addListener === "function") {
    media.addListener(onMediaChange);
  }

  window.addEventListener("storage", function (event) {
    if (event.key === "hf_theme" || event.key === null) {
      preference = readPreference();
      apply();
      notify();
    }
  });

  apply();
})();
