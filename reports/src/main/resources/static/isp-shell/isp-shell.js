/*
 * IS Agent App Shell — v1.0.0
 *
 * Behavior of the shell markup from isp-shell.css. No dependencies, no network. Load it with
 * `defer` after the support kit. Everything is opt-in through data attributes, so an app that
 * leaves an item out of its app bar needs no code change here. See app-shell/README.md.
 *
 *   data-isp-back            "Back to IS" link: points to <IS origin>/agents/fleet
 *   data-isp-pop="<id>"      button that opens/closes the popover with that id
 *   data-isp-support         opens the IS support kit (ISSupport.open())
 *   data-isp-search          the app search button; Ctrl+K / Cmd+K clicks it
 *   data-isp-theme="<key>"   light/dark toggle; the choice is kept in localStorage under <key>
 *   data-isp-nav="<screen>"  rail item; ISPShell.setScreen(screen) marks it as current
 *   data-isp-status          status pill; ISPShell.setStatus(tone, text, detail) fills it
 *
 * Events: `isp-screen` (detail: { screen }) when a rail item is clicked, `app-theme`
 * (detail: { light }) when the theme changes.
 */
(function () {
    'use strict';

    var root = document.documentElement;

    /** The IS front lives at the origin of the app page (the app is proxied under /api/plugins/). */
    var IS_HOME = location.origin + '/agents/fleet';

    function all(selector, scope) {
        return Array.prototype.slice.call((scope || document).querySelectorAll(selector));
    }

    // ── Popovers ─────────────────────────────────────────────────────────────────────────────
    function closePopovers(except) {
        all('[data-isp-pop]').forEach(function (btn) {
            var pop = document.getElementById(btn.getAttribute('data-isp-pop'));
            if (!pop || pop === except) return;
            pop.hidden = true;
            btn.setAttribute('aria-expanded', 'false');
        });
    }

    function bindPopovers() {
        all('[data-isp-pop]').forEach(function (btn) {
            var pop = document.getElementById(btn.getAttribute('data-isp-pop'));
            if (!pop) return;
            pop.hidden = true;
            btn.setAttribute('aria-expanded', 'false');
            btn.setAttribute('aria-haspopup', 'true');
            btn.addEventListener('click', function (ev) {
                ev.stopPropagation();
                var open = pop.hidden;
                closePopovers(pop);
                pop.hidden = !open;
                btn.setAttribute('aria-expanded', open ? 'true' : 'false');
            });
            // A click on an item closes the menu; a click on its padding does not.
            pop.addEventListener('click', function (ev) {
                ev.stopPropagation();
                if (ev.target.closest('a, button')) closePopovers();
            });
        });
        document.addEventListener('click', function () { closePopovers(); });
        document.addEventListener('keydown', function (ev) { if (ev.key === 'Escape') closePopovers(); });
    }

    // ── Theme ────────────────────────────────────────────────────────────────────────────────
    function isLight() { return root.getAttribute('data-theme') === 'light'; }

    function bindTheme() {
        all('[data-isp-theme]').forEach(function (btn) {
            var key = btn.getAttribute('data-isp-theme');
            var show = function () {
                var label = isLight() ? (btn.getAttribute('data-label-dark') || 'Modo escuro')
                                      : (btn.getAttribute('data-label-light') || 'Modo claro');
                btn.title = label;
                btn.setAttribute('aria-label', label);
                btn.setAttribute('aria-pressed', isLight() ? 'true' : 'false');
            };
            btn.addEventListener('click', function () {
                var toLight = !isLight();
                if (toLight) root.setAttribute('data-theme', 'light'); else root.removeAttribute('data-theme');
                try { localStorage.setItem(key, toLight ? 'light' : 'dark'); } catch (e) { /* no storage */ }
                show();
                window.dispatchEvent(new CustomEvent('app-theme', { detail: { light: toLight } }));
            });
            show();
        });
    }

    // ── Public API ───────────────────────────────────────────────────────────────────────────
    var ISPShell = window.ISPShell = {
        /** Marks the rail item of `screen` as the current page. */
        setScreen: function (screen) {
            all('[data-isp-nav]').forEach(function (item) {
                if (item.getAttribute('data-isp-nav') === screen) item.setAttribute('aria-current', 'page');
                else item.removeAttribute('aria-current');
            });
        },

        /** Status pill: tone is 'ok' | 'warn' | 'err' | 'busy' | '' (neutral). */
        setStatus: function (tone, text, detail) {
            all('[data-isp-status]').forEach(function (pill) {
                var dot = pill.querySelector('.isp-dot');
                if (dot) dot.className = 'isp-dot' + (tone ? ' ' + tone : '');
                var t = pill.querySelector('.isp-status-text');
                if (t) t.textContent = text || '';
                var d = pill.querySelector('.isp-status-detail');
                if (d) d.textContent = detail || '';
                pill.hidden = !text;
            });
        },

        /** Shows or hides the small dot on an icon button (e.g. new notices). */
        setBadge: function (buttonId, on) {
            var btn = document.getElementById(buttonId);
            var dot = btn && btn.querySelector('.isp-badge-dot');
            if (dot) dot.hidden = !on;
        },

        /** Count bubble on a rail item; 0 or empty hides it. */
        setCount: function (screen, n) {
            all('[data-isp-nav="' + screen + '"] .isp-count').forEach(function (c) {
                c.textContent = n ? String(n) : '';
                c.hidden = !n;
            });
        },

        closePopovers: closePopovers,
        isHome: IS_HOME
    };

    function init() {
        all('[data-isp-back]').forEach(function (a) { a.href = IS_HOME; });

        all('[data-isp-support]').forEach(function (btn) {
            btn.addEventListener('click', function () {
                // The kit may be absent on an IS version without it: the button then does nothing.
                if (window.ISSupport) window.ISSupport.open();
            });
        });

        var search = document.querySelector('[data-isp-search]');
        if (search) {
            document.addEventListener('keydown', function (ev) {
                if ((ev.ctrlKey || ev.metaKey) && (ev.key === 'k' || ev.key === 'K')) {
                    ev.preventDefault();
                    search.click();
                }
            });
        }

        all('[data-isp-nav]').forEach(function (item) {
            item.addEventListener('click', function (ev) {
                var screen = item.getAttribute('data-isp-nav');
                if (item.tagName === 'A' && item.getAttribute('href') && item.getAttribute('href').charAt(0) !== '#') return;
                ev.preventDefault();
                ISPShell.setScreen(screen);
                window.dispatchEvent(new CustomEvent('isp-screen', { detail: { screen: screen } }));
            });
        });

        bindPopovers();
        bindTheme();
    }

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
    else init();
})();
