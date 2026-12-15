/*
 * Languages of the panel. The English text of the code is the key of its translations, in the page
 * (I18N.t('New report')), in the Blocks (name, ports, documentation) and in the messages of the server:
 * whoever adds a text writes it once in English and adds a row to one of the messages*.js files. A text
 * without a row shows in English; TextsTest fails the build when one is missing.
 *
 *   ReportsTexts.add([[english, portuguese, spanish], ...])     fixed texts
 *   ReportsTexts.addFromPortuguese([[portuguese, english, spanish], ...])  the ready-made reports
 *   ReportsTexts.addServer([[english, portuguese, spanish], ...])  messages with {0}, {1}... for the values
 */
(function () {
    'use strict';

    const templates = [];

    function register(rows, source, languages) {
        const dictionaries = { pt: {}, en: {}, es: {} };
        rows.forEach((row) => {
            dictionaries[source][row[0]] = row[0];
            languages.forEach((language, i) => { dictionaries[language][row[0]] = row[i + 1]; });
        });
        window.I18N.register(dictionaries);
    }

    function addServer(rows) {
        register(rows, 'en', ['pt', 'es']);
        rows.forEach(([text, , , values]) => {
            const pieces = text.split(/\{(\d)\}/);
            templates.push({
                text,
                values, // 'types': the values are names of data types
                weight: pieces.filter((_, i) => i % 2 === 0).join('').length,
                params: pieces.filter((_, i) => i % 2 === 1),
                regex: new RegExp('^' + pieces.map((p, i) => (i % 2 ? '([\\s\\S]*?)' : p.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))).join('') + '$')
            });
        });
        templates.sort((a, b) => b.weight - a.weight); // the most specific first
    }

    /** The translation, or null when the text is not a message of the server (a name, an id, a technical detail). */
    function translated(text) {
        const parts = text.split('; ');
        if (parts.length > 1) {
            const all = parts.map(translated);
            if (all.every((p) => p !== null)) return all.join('; ');
        }
        for (const template of templates) {
            const match = template.regex.exec(text);
            if (!match) continue;
            const values = {};
            template.params.forEach((name, i) => {
                const value = match[i + 1];
                values[name] = template.values === 'types' ? window.I18N.t(value) : server(value);
            });
            return window.I18N.t(template.text, values);
        }
        return null;
    }

    /** A message of the server in the current language. Its values may be messages too (a problem inside a problem). */
    function server(text) {
        if (!text || typeof text !== 'string' || window.I18N.locale === 'en') return text;
        const known = translated(text);
        return known === null ? text : known;
    }

    window.ReportsTexts = {
        add: (rows) => register(rows, 'en', ['pt', 'es']),
        addFromPortuguese: (rows) => register(rows, 'pt', ['en', 'es']),
        addServer,
        server
    };
})();
