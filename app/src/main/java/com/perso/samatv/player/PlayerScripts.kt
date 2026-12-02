package com.perso.samatv.player

import java.util.Locale

/** JavaScript snippets evaluated in the playback WebView (main frame only). */
object PlayerScripts {

    /**
     * Runs on the Anime-Sama season page. Selects the wanted episode and player through the
     * page's own pickers and lets the page load the video into its #playerDF iframe, then
     * reports that iframe's URL.
     *
     * Returns "wait" (page not ready), "selected" (selection just applied), "src:<url>" or "error:<msg>".
     * The site may re-select an episode on its own (saved progress), so the selection is re-applied
     * whenever it drifts.
     */
    fun resolve(episode: Int, player: Int): String = """
        (function (ep, pl) {
          try {
            var se = document.getElementById('selectEpisodes');
            var sl = document.getElementById('selectLecteurs');
            var fr = document.getElementById('playerDF');
            if (!se || !sl || !fr || typeof eps1 === 'undefined' || typeof selectLecteur !== 'function') return 'wait';
            if (se.options.length <= ep || sl.options.length === 0) return 'wait';
            if (pl >= sl.options.length) pl = sl.options.length - 1;
            if (!window.__samaPicked || se.selectedIndex !== ep || sl.selectedIndex !== pl) {
              window.__samaPicked = true;
              se.selectedIndex = ep;
              sl.selectedIndex = pl;
              fr.src = 'about:blank';
              selectLecteur();
              return 'selected';
            }
            var src = fr.src || '';
            return /^https?:\/\//.test(src) ? 'src:' + src : 'wait';
          } catch (e) {
            return 'error:' + e;
          }
        })($episode, $player)
    """.trimIndent()

    /**
     * Runs on the video host's page. Finds the <video>, keeps it playing, resumes at [startSec],
     * reports progress to SamaBridge and, once playback starts, hides everything but the video
     * (overlays, banners, fake buttons) and stretches it to the whole screen.
     * Reports the video's direct URL to SamaBridge.source() so the native player can take over, and
     * stays muted while window.__samaMute is true (the app is still deciding which player to use).
     * Exposes window.__samaCmd(cmd, arg) for the remote control. Safe to inject repeatedly.
     */
    fun controller(startSec: Double): String = """
        (function (START) {
          if (window.__samaCtl) return 'ready';
          window.__samaCtl = true;
          var css = document.createElement('style');
          css.textContent =
            'html.__sama_fs, html.__sama_fs body { background: #000 !important; overflow: hidden !important; }' +
            'html.__sama_fs body * { visibility: hidden !important; }' +
            'html.__sama_fs video.__sama_v { visibility: visible !important; position: fixed !important;' +
            ' left: 0 !important; top: 0 !important; width: 100vw !important; height: 100vh !important;' +
            ' max-width: none !important; max-height: none !important; transform: none !important;' +
            ' z-index: 2147483647 !important; background: #000 !important; object-fit: contain !important; }';
          (document.head || document.documentElement).appendChild(css);

          var v = null, resumed = !(START > 0), userPaused = false, reported = '';

          function pick() {
            var vs = document.getElementsByTagName('video'), best = null, area = -1;
            for (var i = 0; i < vs.length; i++) {
              var r = vs[i].getBoundingClientRect(), a = r.width * r.height;
              if ((vs[i].currentSrc || vs[i].src) && a > area) { best = vs[i]; area = a; }
            }
            return best;
          }

          function attach(next) {
            if (v) v.classList.remove('__sama_v');
            v = next;
            v.classList.add('__sama_v');
            v.addEventListener('ended', function () { try { SamaBridge.ended(); } catch (e) {} });
          }

          window.__samaCmd = function (cmd, arg) {
            if (!v) return 'novideo';
            if (cmd === 'toggle') { if (v.paused) { userPaused = false; v.play(); } else { userPaused = true; v.pause(); } }
            else if (cmd === 'play') { userPaused = false; v.play(); }
            else if (cmd === 'pause') { userPaused = true; v.pause(); }
            else if (cmd === 'seekTo') { v.currentTime = Math.max(0, arg); }
            else if (cmd === 'seek') {
              var d = isFinite(v.duration) ? v.duration : 0, t = v.currentTime + arg;
              if (d) t = Math.min(t, d - 1);
              v.currentTime = Math.max(0, t);
            }
            return 'ok';
          };

          setInterval(function () {
            var next = pick();
            if (next && next !== v) attach(next);
            if (!v) return;
            v.muted = !!window.__samaMute;
            var src = v.currentSrc || '';
            if (/^https?:\/\//.test(src) && src !== reported) {
              reported = src;
              try { SamaBridge.source(src); } catch (e) {}
            }
            var d = isFinite(v.duration) ? v.duration : 0;
            if (!resumed && d > 0) { resumed = true; if (START < d - 5) v.currentTime = START; }
            if (v.paused && !userPaused && !v.ended) {
              try { var p = v.play(); if (p && p.catch) p.catch(function () {}); } catch (e) {}
            }
            if (v.currentTime > 0 && !v.paused) document.documentElement.classList.add('__sama_fs');
            try { SamaBridge.progress(v.currentTime || 0, d, v.paused); } catch (e) {}
          }, 1000);
          return 'ok';
        })(${String.format(Locale.US, "%.1f", startSec)})
    """.trimIndent()

    /**
     * "playing" when a video runs in this document, "video" when one exists, "iframe:<url>" when
     * the player is nested in a (big enough) iframe that we should open directly, else "none".
     */
    val PROBE = """
        (function () {
          var vs = document.getElementsByTagName('video');
          for (var i = 0; i < vs.length; i++) if (vs[i].currentTime > 0 && !vs[i].paused) return 'playing';
          if (vs.length) return 'video';
          var best = null, area = 0, fs = document.getElementsByTagName('iframe');
          for (var j = 0; j < fs.length; j++) {
            var r = fs[j].getBoundingClientRect(), a = r.width * r.height, s = fs[j].src || '';
            if (a > area && /^https?:\/\//.test(s)) { area = a; best = s; }
          }
          return best && area > 40000 ? 'iframe:' + best : 'none';
        })()
    """.trimIndent()

    fun mute(muted: Boolean): String = "window.__samaMute = $muted;"

    fun command(name: String, arg: Double = 0.0): String =
        "window.__samaCmd && window.__samaCmd('$name', ${String.format(Locale.US, "%.1f", arg)})"
}
