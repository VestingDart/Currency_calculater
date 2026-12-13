/*
 * Runs before the page is painted (classic script in <head>): applies the saved theme and
 * language so there is no flash of the wrong theme. Saved values are JSON (see state.js).
 * Default theme: the system's light/dark setting (dark if the browser states none).
 * Default language: German if the browser prefers German, else English.
 */
(function () {
  var root = document.documentElement;

  function read(key) {
    try {
      var raw = localStorage.getItem('cc.' + key);
      return raw == null ? null : JSON.parse(raw);
    } catch (e) {
      return null;
    }
  }

  var theme = read('theme');
  if (theme !== 'light' && theme !== 'dark') {
    var light = window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches;
    theme = light ? 'light' : 'dark';
  }
  root.setAttribute('data-theme', theme);

  var lang = read('lang');
  if (lang !== 'en' && lang !== 'de') {
    lang = 'en';
    var prefs = navigator.languages && navigator.languages.length ? navigator.languages : [navigator.language || 'en'];
    for (var i = 0; i < prefs.length; i++) {
      var l = String(prefs[i]).toLowerCase();
      if (l.indexOf('de') === 0) {
        lang = 'de';
        break;
      }
      if (l.indexOf('en') === 0) break;
    }
  }
  root.setAttribute('lang', lang);

  var meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.setAttribute('content', theme === 'light' ? '#f3f5f9' : '#0b0f17');
})();
