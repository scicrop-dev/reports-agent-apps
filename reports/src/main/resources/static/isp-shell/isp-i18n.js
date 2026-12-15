/*
 * IS Agent App i18n - v1.0.0
 *
 * Languages of the Agent Apps: Portuguese (Brazil), English and Spanish. No dependencies, no
 * network. Load it (without defer) before the app's messages file:
 *
 *   <script th:src="@{${pluginAssetsPath} + '/isp-shell/isp-i18n.js'}"></script>
 *   <script th:src="@{${pluginAssetsPath} + '/app/messages.js'}"></script>
 *
 * messages.js calls I18N.register({ pt: {...}, en: {...}, es: {...} }); the page then calls
 * I18N.apply() once its own script runs.
 *
 * Which language:
 *   1. the choice made in any Agent App (localStorage 'isp.locale'), shared by all apps;
 *   2. else the language of the IS front (localStorage 'is.locale', 'pt' | 'en'): same origin;
 *   3. else English, like the IS.
 * Choosing pt or en in the app also writes 'is.locale', so the IS follows. Spanish is not a
 * language of the IS front: choosing it leaves 'is.locale' alone (the IS would fall back to
 * English otherwise).
 *
 * Markup:
 *   data-i18n="key"              text content
 *   data-i18n-html="key"         inner HTML (only for trusted text of the messages file)
 *   data-i18n-placeholder="key"  placeholder
 *   data-i18n-title="key"        title and aria-label (icon buttons)
 *   data-i18n-aria="key"         aria-label only
 *   data-i18n-locale="pt"        language menu item: click switches, aria-checked follows
 * JavaScript: I18N.t('key', { name: 'x' }) with {name} placeholders; I18N.tag ('pt-BR' |
 * 'en-US' | 'es-ES') for Intl dates, numbers and collation. Switching emits `app-locale`
 * (detail: { locale }): redraw what JavaScript drew.
 */
(function () {
    'use strict';

    var APP_KEY = 'isp.locale';
    var IS_KEY = 'is.locale';
    var SUPPORTED = ['pt', 'en', 'es'];
    var IS_SUPPORTED = ['pt', 'en'];
    var FALLBACK = 'en';
    var TAGS = { pt: 'pt-BR', en: 'en-US', es: 'es-ES' };
    /** Each language named in itself: whoever looks for theirs need not read the current one. */
    var LABELS = { pt: 'Português (Brasil)', en: 'English', es: 'Español' };
    var MESSAGES = { pt: {}, en: {}, es: {} };

    function read(key) {
        try { return localStorage.getItem(key); } catch (e) { return null; }
    }
    function write(key, value) {
        try { localStorage.setItem(key, value); } catch (e) { /* not persisted */ }
    }
    function supported(value) { return SUPPORTED.indexOf(value) >= 0; }

    function initialLocale() {
        var app = read(APP_KEY);
        if (supported(app)) return app;
        var is = read(IS_KEY);
        if (supported(is)) return is;
        return FALLBACK;
    }

    var locale = initialLocale();

    function register(dictionaries) {
        Object.keys(dictionaries || {}).forEach(function (lang) {
            MESSAGES[lang] = MESSAGES[lang] || {};
            var source = dictionaries[lang];
            Object.keys(source).forEach(function (key) { MESSAGES[lang][key] = source[key]; });
        });
    }

    function lookup(key) {
        var order = [locale, FALLBACK, 'pt'];
        for (var i = 0; i < order.length; i++) {
            var dict = MESSAGES[order[i]];
            if (dict && dict[key] !== undefined) return dict[key];
        }
        return undefined;
    }

    function t(key, params) {
        var text = lookup(key);
        if (text === undefined) return key;
        if (params) {
            text = String(text).replace(/\{(\w+)\}/g, function (match, name) {
                return params[name] === undefined || params[name] === null ? match : String(params[name]);
            });
        }
        return text;
    }

    function each(root, selector, fn) {
        Array.prototype.forEach.call((root || document).querySelectorAll(selector), fn);
    }

    /** Translates every marked element under root (the whole page by default). */
    function apply(root) {
        document.documentElement.lang = TAGS[locale];
        each(root, '[data-i18n]', function (el) { el.textContent = t(el.getAttribute('data-i18n')); });
        each(root, '[data-i18n-html]', function (el) { el.innerHTML = t(el.getAttribute('data-i18n-html')); });
        each(root, '[data-i18n-placeholder]', function (el) { el.placeholder = t(el.getAttribute('data-i18n-placeholder')); });
        each(root, '[data-i18n-aria]', function (el) { el.setAttribute('aria-label', t(el.getAttribute('data-i18n-aria'))); });
        each(root, '[data-i18n-title]', function (el) {
            var text = t(el.getAttribute('data-i18n-title'));
            el.title = text;
            el.setAttribute('aria-label', text);
        });
        each(root, '[data-i18n-locale]', function (el) {
            var lang = el.getAttribute('data-i18n-locale');
            if (!el.textContent.trim()) el.textContent = LABELS[lang] || lang;
            el.setAttribute('aria-checked', lang === locale ? 'true' : 'false');
        });
    }

    function switchTo(next) {
        locale = next;
        apply();
        window.dispatchEvent(new CustomEvent('app-locale', { detail: { locale: next } }));
    }

    function setLocale(next) {
        if (!supported(next) || next === locale) return;
        write(APP_KEY, next);
        if (IS_SUPPORTED.indexOf(next) >= 0) write(IS_KEY, next);
        switchTo(next);
    }

    window.I18N = {
        register: register,
        t: t,
        apply: apply,
        setLocale: setLocale,
        get locale() { return locale; },
        get tag() { return TAGS[locale]; },
        supported: SUPPORTED.slice(),
        labels: LABELS
    };

    // Another tab (another app, or the IS) changed the language: follow it.
    window.addEventListener('storage', function (ev) {
        if ((ev.key === APP_KEY || ev.key === IS_KEY) && supported(ev.newValue) && ev.newValue !== locale) {
            if (ev.key === IS_KEY) write(APP_KEY, ev.newValue);
            switchTo(ev.newValue);
        }
    });

    // Language menu items: <button data-i18n-locale="es">.
    document.addEventListener('click', function (ev) {
        var item = ev.target.closest && ev.target.closest('[data-i18n-locale]');
        if (item) setLocale(item.getAttribute('data-i18n-locale'));
    });
})();
