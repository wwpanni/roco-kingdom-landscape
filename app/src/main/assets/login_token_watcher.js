(function () {
  if (window.__rocoTokenWatcherInstalled) {
    return;
  }
  window.__rocoTokenWatcherInstalled = true;

  var lastPayload = '';

  function decode(value) {
    try {
      return decodeURIComponent(value);
    } catch (e) {
      return value;
    }
  }

  function good(value) {
    return !!value
      && value.length > 0
      && value.length <= 1024
      && value.indexOf('{{') < 0
      && value.indexOf('}}') < 0
      && !/[{}<>\s"']/.test(value);
  }

  function scan() {
    try {
      var href = String(location.href || '');
      var html = document.documentElement ? String(document.documentElement.outerHTML || '') : '';
      var source = href + '\n' + html;
      var keys = ['angel_uin', 'angel_key', 'skey', 'pskey'];
      var tokens = {};
      for (var i = 0; i < keys.length; i++) {
        var key = keys[i];
        var match = source.match(new RegExp(key + '=([^&"\'<>\\s]+)'));
        if (match) {
          var value = decode(match[1]);
          if (good(value)) {
            tokens[key] = value;
          }
        }
      }
      if (tokens.angel_uin && tokens.angel_key) {
        var payload = JSON.stringify({ href: href, tokens: tokens });
        if (payload !== lastPayload) {
          lastPayload = payload;
          try {
            if (window.RocoClassic && window.RocoClassic.onLoginTokens) {
              window.RocoClassic.onLoginTokens(payload);
            }
          } catch (e) {
          }
        }
      }
    } catch (e) {
    }
  }

  scan();
  setInterval(scan, 900);
})();
