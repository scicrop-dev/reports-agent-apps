/*
 * IS Agent App table - v1.0.0
 *
 * Sorting and pagination of a data table, with the behavior of the IS front's BaseTable
 * (design.md, "Tabelas: ordenação e paginação"). No dependencies, no network. Draws a
 * .isp-table and a .isp-pager from isp-shell.css. Texts in pt/en/es through isp-i18n.js when it
 * is loaded (load this file after it); Portuguese otherwise.
 *
 *   const table = ISPTable.mount(document.getElementById('box'), {
 *       columns: [
 *           { key: 'name',  label: () => I18N.t('col.name') },              // sortable text
 *           { key: 'sent',  label: 'Enviadas', type: 'number' },             // numbers by value
 *           { key: 'when',  label: 'Quando', type: 'date',                   // dates by value
 *             render: (row, td) => { td.textContent = fmt(row.when); } },
 *           { key: 'pick',  label: '', sortable: false, render: ... }       // no value: no sort
 *       ],
 *       rowKey: row => row.id,          // optional: keeps a stable order for ties
 *       empty: () => 'Nada ainda.',     // text of the empty state
 *       onRow: (row, tr) => {}          // optional: attributes or events on each <tr>
 *   });
 *   table.setRows(list);                // keeps sort; goes to the last page if the current is gone
 *   table.refresh();                    // redraw (for example on `app-locale`)
 *
 * Sort: click cycles ascending, descending, original order; only one column at a time; empty
 * values last in both directions; ties keep the original order; changing it goes back to page 1.
 * Pages: 25 rows by default, 10/25/50/100; "26-50 de 120"; first, previous, numbers (first, last
 * and current +-1, with gaps), next, last; navigation hidden with a single page; footer hidden
 * without rows.
 */
(function () {
    'use strict';

    var TEXTS = {
        pt: { range: '{from}-{to} de {total}', perPage: 'Linhas por página', first: 'Primeira página',
              prev: 'Página anterior', next: 'Próxima página', last: 'Última página', page: 'Página {page}',
              sortBy: 'Ordenar por {label}', empty: 'Nenhum registro.' },
        en: { range: '{from}-{to} of {total}', perPage: 'Rows per page', first: 'First page',
              prev: 'Previous page', next: 'Next page', last: 'Last page', page: 'Page {page}',
              sortBy: 'Sort by {label}', empty: 'No records.' },
        es: { range: '{from}-{to} de {total}', perPage: 'Filas por página', first: 'Primera página',
              prev: 'Página anterior', next: 'Página siguiente', last: 'Última página', page: 'Página {page}',
              sortBy: 'Ordenar por {label}', empty: 'Ningún registro.' }
    };
    if (window.I18N && window.I18N.register) {
        var dict = {};
        Object.keys(TEXTS).forEach(function (lang) {
            dict[lang] = {};
            Object.keys(TEXTS[lang]).forEach(function (k) { dict[lang]['isptable.' + k] = TEXTS[lang][k]; });
        });
        window.I18N.register(dict);
    }

    function t(key, params) {
        var text = window.I18N ? window.I18N.t('isptable.' + key, params) : TEXTS.pt[key];
        if (!window.I18N && params) {
            text = text.replace(/\{(\w+)\}/g, function (m, n) { return params[n] === undefined ? m : String(params[n]); });
        }
        return text;
    }
    function tag() { return window.I18N ? window.I18N.tag : 'pt-BR'; }

    var SIZES = [10, 25, 50, 100];

    function isEmpty(v) {
        return v === null || v === undefined || v === '' || (typeof v === 'number' && isNaN(v));
    }

    function sortValue(column, row) {
        var raw = column.value ? column.value(row) : row[column.key];
        if (isEmpty(raw)) return null;
        if (column.type === 'number') { var n = Number(raw); return isNaN(n) ? null : n; }
        if (column.type === 'date') { var d = raw instanceof Date ? raw.getTime() : Date.parse(raw); return isNaN(d) ? null : d; }
        return String(raw);
    }

    function el(tag, className, text) {
        var node = document.createElement(tag);
        if (className) node.className = className;
        if (text !== undefined && text !== null) node.textContent = text;
        return node;
    }

    function labelOf(column) {
        return typeof column.label === 'function' ? column.label() : (column.label || '');
    }

    function mount(container, options) {
        var columns = options.columns || [];
        var rows = [];
        var sortKey = null, sortDir = null;   // 'asc' | 'desc' | null (original order)
        var page = 1;
        var size = SIZES.indexOf(options.pageSize) >= 0 ? options.pageSize : 25;

        var table = el('table', 'isp-table' + (options.className ? ' ' + options.className : ''));
        var thead = el('thead');
        var tbody = el('tbody');
        table.appendChild(thead);
        table.appendChild(tbody);
        var empty = el('div', 'isp-empty');
        var pager = el('div', 'isp-pager');
        container.innerHTML = '';
        container.appendChild(table);
        container.appendChild(empty);
        container.appendChild(pager);

        function ordered() {
            var indexed = rows.map(function (row, i) { return { row: row, i: i }; });
            if (!sortKey || !sortDir) return indexed.map(function (x) { return x.row; });
            var column = columns.filter(function (c) { return c.key === sortKey; })[0];
            var collator = new Intl.Collator(tag(), { numeric: true, sensitivity: 'base' });
            var sign = sortDir === 'asc' ? 1 : -1;
            indexed.forEach(function (x) { x.v = sortValue(column, x.row); });
            indexed.sort(function (a, b) {
                if (a.v === null && b.v === null) return a.i - b.i;
                if (a.v === null) return 1;            // empty last, both directions
                if (b.v === null) return -1;
                var cmp = typeof a.v === 'string' || typeof b.v === 'string'
                    ? collator.compare(String(a.v), String(b.v)) : (a.v - b.v);
                return cmp !== 0 ? sign * cmp : a.i - b.i;
            });
            return indexed.map(function (x) { return x.row; });
        }

        function drawHead() {
            thead.innerHTML = '';
            var tr = el('tr');
            columns.forEach(function (column) {
                var th = el('th');
                if (column.width) th.style.width = column.width;
                if (column.headRender) {
                    column.headRender(th);
                } else if (column.sortable === false) {
                    th.appendChild(el('span', null, labelOf(column)));
                    th.style.padding = '10px 12px';
                } else {
                    var active = sortKey === column.key && sortDir;
                    th.setAttribute('aria-sort', active ? (sortDir === 'asc' ? 'ascending' : 'descending') : 'none');
                    var button = el('button');
                    button.type = 'button';
                    button.title = t('sortBy', { label: labelOf(column) });
                    button.appendChild(el('span', null, labelOf(column)));
                    var arrow = el('span', 'isp-arrow', active ? (sortDir === 'asc' ? '↑' : '↓') : '');
                    arrow.setAttribute('aria-hidden', 'true');
                    button.appendChild(arrow);
                    button.onclick = function () {
                        if (sortKey !== column.key) { sortKey = column.key; sortDir = 'asc'; }
                        else if (sortDir === 'asc') sortDir = 'desc';
                        else if (sortDir === 'desc') { sortDir = null; sortKey = null; }
                        else sortDir = 'asc';
                        page = 1;
                        draw();
                    };
                    th.appendChild(button);
                }
                tr.appendChild(th);
            });
            thead.appendChild(tr);
        }

        function drawBody(list) {
            tbody.innerHTML = '';
            list.forEach(function (row) {
                var tr = el('tr');
                columns.forEach(function (column) {
                    var td = el('td', column.cellClass || null);
                    if (column.render) column.render(row, td);
                    else { var v = row[column.key]; td.textContent = isEmpty(v) ? '' : String(v); }
                    tr.appendChild(td);
                });
                if (options.onRow) options.onRow(row, tr);
                tbody.appendChild(tr);
            });
        }

        function pagerButton(label, title, target, disabled, current) {
            var b = el('button', null, label);
            b.type = 'button';
            b.title = title;
            b.setAttribute('aria-label', title);
            b.disabled = !!disabled;
            if (current) b.setAttribute('aria-current', 'page');
            b.onclick = function () { page = target; draw(); };
            return b;
        }

        function drawPager(total, pages) {
            pager.innerHTML = '';
            pager.hidden = total === 0;
            if (!total) return;
            var from = (page - 1) * size + 1, to = Math.min(total, page * size);
            pager.appendChild(el('span', null, t('range', { from: from, to: to, total: total })));
            var spacer = el('span'); spacer.style.flex = '1'; pager.appendChild(spacer);

            var label = el('label', null, t('perPage') + ' ');
            var select = el('select', 'isp-input');
            select.style.cssText = 'width:auto;height:28px;padding:0 6px';
            SIZES.forEach(function (n) { var o = el('option', null, String(n)); o.value = String(n); select.appendChild(o); });
            select.value = String(size);
            select.onchange = function () { size = Number(select.value); page = 1; draw(); };
            label.appendChild(select);
            pager.appendChild(label);

            if (pages <= 1) return;
            pager.appendChild(pagerButton('«', t('first'), 1, page === 1));
            pager.appendChild(pagerButton('‹', t('prev'), page - 1, page === 1));
            var shown = [];
            for (var p = 1; p <= pages; p++) {
                if (p === 1 || p === pages || Math.abs(p - page) <= 1) shown.push(p);
            }
            var last = 0;
            shown.forEach(function (p) {
                if (p - last > 1) pager.appendChild(el('span', null, '...'));
                pager.appendChild(pagerButton(String(p), t('page', { page: p }), p, false, p === page));
                last = p;
            });
            pager.appendChild(pagerButton('›', t('next'), page + 1, page === pages));
            pager.appendChild(pagerButton('»', t('last'), pages, page === pages));
        }

        function draw() {
            var list = ordered();
            var total = list.length;
            var pages = Math.max(1, Math.ceil(total / size));
            if (page > pages) page = pages;           // the list shrank: go to the last page
            drawHead();
            drawBody(list.slice((page - 1) * size, page * size));
            table.hidden = total === 0 && !options.headWhenEmpty;
            empty.hidden = total !== 0;
            empty.textContent = total ? '' : (options.empty ? options.empty() : t('empty'));
            drawPager(total, pages);
        }

        draw();
        return {
            setRows: function (list) { rows = (list || []).slice(); draw(); },
            refresh: draw,
            visibleRows: function () { return ordered().slice((page - 1) * size, page * size); },
            allRows: function () { return rows.slice(); }
        };
    }

    window.ISPTable = { mount: mount };
})();
