/*
 * The REPORTS panel: report list, ready-made reports, the editor (Inputs, Flow, Template), Preview and PDF,
 * execution history with re-run, version diff, and the Blocks screen.
 *
 * State lives in one object; each section re-renders from it. Saving sends the whole draft; the
 * server answers with the version and its validation, which is shown as it comes.
 */
(function () {
    'use strict';

    const api = window.ReportsApi;
    const { el, clear, formatDate } = window.ReportsDom;
    const FlowEditor = window.ReportsFlowEditor;
    const t = window.I18N.t;
    const server = window.ReportsTexts.server;
    const TYPES = ['string', 'number', 'boolean', 'date', 'datetime', 'object', 'array', 'geometry'];
    const STRUCTURED = ['object', 'array', 'geometry'];
    // Run-form pickers an input can ask for (InputDefinition.picker): lists from the Data Library GIS.
    const PICKERS = [['', 'typed'], ['gis-dataset', 'GIS dataset'], ['gis-feature', 'GIS feature']];
    const $ = (id) => document.getElementById(id);

    const state = {
        me: null,
        blocks: [],
        reports: [],
        readyMade: [],
        reportQuery: '',
        newReport: { choice: 'blank', nameTouched: false }, // the New report dialog
        blockFilter: { q: '', status: 'all', category: null },
        report: null,
        versions: [],
        view: null,         // VersionView of the selected version
        inputs: [],         // working copy of the inputs
        flow: [],           // working model of the flow editor
        page: null,
        dirty: false,
        discardArmed: false,
        section: 'reports',
        tab: 'inputs',
        status: ['busy', t('Loading')],
        openBlock: null,    // the Block of the open dialog
        lastExecution: null
    };

    let templateEditor = null;

    // ---------------------------------------------------------------- status and messages

    /** The status pill of the app bar. text is a key of messages.js, so the pill follows the language. */
    function setStatus(tone, text) {
        state.status = [tone, text];
        window.ISPShell.setStatus(tone, t(text));
    }

    /** Each screen has its message box. */
    function messageBox() {
        return $(state.section === 'blocks' ? 'blocks-message' : 'message');
    }

    function hideMessages() {
        ['message', 'blocks-message'].forEach((id) => { $(id).className = 'message hidden'; });
    }

    function showMessage(text, kind, details) {
        const box = clear(messageBox());
        box.className = 'message ' + (kind || 'info');
        box.appendChild(el('div', null, text));
        if (details && details.length) box.appendChild(el('ul', null, details.map((d) => el('li', null, d))));
        box.appendChild(el('button.isp-btn.isp-btn-sm.isp-btn-ghost', { onclick: () => { box.className = 'message hidden'; } }, t('Close')));
    }

    function fail(error) {
        showMessage(server(error.message || String(error)), 'error', (error.details || []).map(server));
    }

    async function guarded(button, action) {
        if (button) button.disabled = true;
        try {
            await action();
        } catch (e) {
            fail(e);
        } finally {
            if (button) button.disabled = false;
        }
    }

    function markDirty() {
        if (!isDraft()) return;
        state.dirty = true;
        state.discardArmed = false;
        $('dirty').classList.remove('hidden');
        $('validation').classList.add('stale');
    }

    function isDraft() {
        return state.view && state.view.version.status === 'DRAFT';
    }

    function canEdit() {
        return state.report && state.me && (state.me.admin || state.me.id === state.report.ownerId);
    }

    /** Leaving unsaved work takes two clicks; a dialog would block the host's iframe. */
    function confirmDiscard() {
        if (!state.dirty || state.discardArmed) return true;
        state.discardArmed = true;
        showMessage(t('There are unsaved changes. Click again to discard them, or save first.'), 'warn');
        return false;
    }

    // ---------------------------------------------------------------- navigation

    function showSection(name) {
        // A message belongs to the screen it was shown on.
        if (name !== state.section) hideMessages();
        state.section = name;
        window.ISPShell.setScreen(name);
        $('screen-reports').hidden = name !== 'reports';
        $('screen-blocks').hidden = name !== 'blocks';
        const open = !!state.report;
        $('view-report').classList.toggle('hidden', !open);
        $('view-empty').classList.toggle('hidden', open);
        $('reports-title').hidden = open;
        $('report-crumbs').hidden = !open;
        $('report-actions').hidden = !open;
        if (name === 'blocks') loadBlocks().then(renderBlocksView).catch(fail);
    }

    /** Back to the start screen of Reports. */
    function closeReport() {
        if (!confirmDiscard()) return;
        state.report = null;
        state.dirty = false;
        clearRun();
        hideMessages();
        renderReportList();
        showSection('reports');
    }

    function showTab(name) {
        state.tab = name;
        document.querySelectorAll('[data-tab]').forEach((tab) => tab.setAttribute('aria-selected', String(tab.dataset.tab === name)));
        document.querySelectorAll('.tab-panel').forEach((p) => p.classList.toggle('hidden', p.id !== 'tab-' + name));
        if (name === 'template' && templateEditor) {
            refreshVariables();
            setTimeout(() => templateEditor.refresh(), 0);
        }
        if (name === 'preview') renderPreviewInputs();
        if (name === 'executions') loadExecutions().catch(fail);
        if (name === 'versions') renderVersionsTab();
    }

    // ---------------------------------------------------------------- reports list

    async function loadReports() {
        state.reports = await api.get('/reports');
        renderReportList();
    }

    const REPORT_ICON = '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><polyline points="14 2 14 8 20 8"/></svg>';
    const TEMPLATE_ICON = '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="3" width="7" height="7"/><rect x="14" y="3" width="7" height="7"/><rect x="14" y="14" width="7" height="7"/><rect x="3" y="14" width="7" height="7"/></svg>';

    /** A static, trusted SVG string as a node (never data: names and texts go through el()). */
    function icon(svg) {
        const span = el('span.report-icon');
        span.innerHTML = svg;
        return span;
    }

    function renderReportList() {
        const list = clear($('report-list'));
        const q = state.reportQuery.trim().toLowerCase();
        const reports = state.reports
            .filter((r) => !q || (r.name + ' ' + (r.description || '')).toLowerCase().includes(q))
            .sort((a, b) => String(b.updatedAt || '').localeCompare(String(a.updatedAt || '')));
        $('report-count').textContent = state.reports.length ? String(state.reports.length) : '';
        if (!state.reports.length) {
            list.appendChild(el('div.side-empty', null, t('No report yet.'), el('br'), t('Use "New report" to start blank or from a template.')));
            return;
        }
        if (!reports.length) {
            list.appendChild(el('div.side-empty', null, t('No report matches "{text}".', { text: state.reportQuery.trim() })));
            return;
        }
        reports.forEach((r) => {
            const mine = state.me && r.ownerId === state.me.id;
            list.appendChild(el('div.report-item' + (state.report && state.report.id === r.id ? '.active' : ''), {
                title: r.description || r.name,
                onclick: () => { if (confirmDiscard()) selectReport(r.id).catch(fail); }
            },
                icon(r.readyMadeId ? TEMPLATE_ICON : REPORT_ICON),
                el('div.report-text', null,
                    el('div.report-name', null, r.name),
                    el('div.report-meta', null,
                        el('span.status-dot' + (r.publishedVersion ? '.published' : '')),
                        r.publishedVersion ? t('Published v{n}', { n: r.publishedVersion }) : t('Draft'),
                        el('span', null, '-'), timeAgo(r.updatedAt),
                        mine ? null : el('span', null, '- ' + (r.ownerName || r.ownerId))))));
        });
    }

    /** "5 minutes ago", "3 hours ago", "2 days ago", or the date, in the language of the page. */
    function timeAgo(value) {
        const time = new Date(value).getTime();
        if (isNaN(time)) return '';
        const s = Math.max(0, (Date.now() - time) / 1000);
        const relative = new Intl.RelativeTimeFormat(window.I18N.tag, { numeric: 'auto', style: 'short' });
        if (s < 60) return t('just now');
        if (s < 3600) return relative.format(-Math.round(s / 60), 'minute');
        if (s < 86400) return relative.format(-Math.round(s / 3600), 'hour');
        if (s < 86400 * 30) return relative.format(-Math.round(s / 86400), 'day');
        return new Date(time).toLocaleDateString(window.I18N.tag);
    }

    // ---------------------------------------------------------------- new report dialog (blank or from a template)

    async function loadReadyMade() {
        state.readyMade = await api.get('/ready-made');
        $('btn-browse-templates').textContent = t('Browse templates ({n})', { n: state.readyMade.length });
        $('btn-browse-templates').classList.toggle('hidden', !state.readyMade.length);
        renderEmptyTemplates();
    }

    /** choice: 'blank' or a ready-made id. The dialog is in the page: a browser dialog would block the host's iframe. */
    function openNewReport(choice) {
        if (!confirmDiscard()) return;
        state.newReport = { choice: choice || 'blank', nameTouched: false };
        $('new-report-name').value = '';
        $('new-report-description').value = '';
        applyChoice();
        $('new-report-modal').classList.add('open');
        setTimeout(() => $('new-report-name').focus(), 0);
    }

    function closeNewReport() {
        $('new-report-modal').classList.remove('open');
    }

    function chosenTemplate() {
        return state.readyMade.find((r) => r.id === state.newReport.choice) || null;
    }

    function choose(choice) {
        state.newReport.choice = choice;
        applyChoice();
    }

    /** Re-renders the picker and fills the name with the template's, unless the person typed one. */
    function applyChoice() {
        const template = chosenTemplate();
        if (!state.newReport.nameTouched) $('new-report-name').value = template ? t(template.name) : '';
        $('new-report-description').placeholder = template ? t(template.description || '') : t('What is this report for?');
        renderTemplatePicker();
        const note = clear($('template-note'));
        if (template) note.appendChild(templateDetail(template));
        $('modal-hint').textContent = template
            ? t('You get your own copy of the template: change it as you like.')
            : t('You will add inputs, blocks and the template yourself.');
    }

    function renderTemplatePicker() {
        const box = clear($('template-picker'));
        box.appendChild(el('button.template-card.blank' + (state.newReport.choice === 'blank' ? '.selected' : ''), {
            type: 'button', onclick: () => choose('blank')
        },
            el('div.template-name', null, t('Blank report')),
            el('div.template-desc', null, t('An empty report: you add the inputs, connect the blocks in the Flow and write the template.'))));
        state.readyMade.forEach((r) => box.appendChild(templateCard(r, state.newReport.choice === r.id, () => choose(r.id))));
    }

    function templateCard(r, selected, onclick) {
        const missing = r.blocks.filter((b) => !b.usable).length;
        return el('button.template-card' + (selected ? '.selected' : ''), { type: 'button', onclick },
            el('div.template-top', null, el('div.template-name', null, t(r.name)), r.category ? el('span.isp-chip', null, t(r.category)) : null),
            r.description ? el('div.template-desc', null, t(r.description)) : null,
            el('div.template-foot', null,
                el('span', null, r.inputs.length ? asksFor(r) : t('No input')),
                missing
                    ? el('span.readiness.warn', { title: r.blocks.filter((b) => !b.usable).map((b) => b.id + ': ' + server(b.problem)).join('\n') },
                        t(missing === 1 ? '{n} block missing' : '{n} blocks missing', { n: missing }))
                    : el('span.readiness.ok', null, t('Ready to run'))));
    }

    /** The required inputs or, when none is required, the first ones: the person gives one of them. */
    function asksFor(r) {
        const required = r.inputs.filter((i) => i.required);
        return t('Asks for: {inputs}', { inputs: (required.length ? required : r.inputs.slice(0, 1)).map((i) => t(i.label || i.name)).join(', ') });
    }

    function templateDetail(r) {
        const missing = r.blocks.filter((b) => !b.usable);
        return el('div.template-detail', null,
            el('div', null, t('Blocks used:'), ' ', r.blocks.map((b) => el('span.isp-chip.' + (b.usable ? 'ok' : 'err'),
                { title: b.usable ? t('Usable') : server(b.problem) }, b.id))),
            missing.length ? el('div.template-warn', null, state.me && state.me.admin
                ? t('Some blocks are not available yet. You can create the report now; it runs once you release them on the Blocks screen.')
                : t('Some blocks are not available yet. You can create the report now; it runs once an admin releases them.')) : null);
    }

    async function createReport() {
        const template = chosenTemplate();
        const name = $('new-report-name').value.trim();
        const description = $('new-report-description').value.trim() || null;
        if (!template && !name) {
            $('new-report-name').focus();
            return showMessage(t('Give the report a name.'), 'warn');
        }
        const report = template
            ? await api.post('/ready-made/' + template.id + '/instantiate', { name: name || null, description: description || t(template.description || '') || null })
            : await api.post('/reports', { name, description });
        closeNewReport();
        await loadReports();
        await selectReport(report.id);
        if (template) {
            showMessage(template.runnable
                ? t('Report created from "{name}". Fill the inputs on the Preview tab to run it.', { name: t(template.name) })
                : t('Report created from "{name}". It runs once the missing blocks are released.', { name: t(template.name) }),
                template.runnable ? 'ok' : 'warn');
            showTab('preview');
        }
    }

    /** The empty screen offers the first templates as shortcuts. */
    function renderEmptyTemplates() {
        const box = clear($('empty-templates'));
        state.readyMade.slice(0, 3).forEach((r) => box.appendChild(templateCard(r, false, () => openNewReport(r.id))));
    }

    async function selectReport(id, versionNumber) {
        state.report = await api.get('/reports/' + id);
        state.versions = await api.get('/reports/' + id + '/versions');
        const chosen = versionNumber || (state.versions[0] && state.versions[0].version);
        await selectVersion(chosen);
        renderReportList();
        showSection('reports');
    }

    async function selectVersion(number) {
        const shown = state.view && state.view.version ? state.view.version.reportId + ':' + state.view.version.version : null;
        state.view = await api.get('/reports/' + state.report.id + '/versions/' + number);
        const v = state.view.version;
        state.inputs = (v.inputs || []).map((i) => Object.assign({}, i));
        state.flow = FlowEditor.fromFlow(v.flow);
        state.page = Object.assign({}, v.page);
        state.dirty = false;
        state.discardArmed = false;
        // Saving reloads the same version: keep its preview. Another report or version starts clean.
        if (shown !== state.report.id + ':' + v.version) clearRun();
        $('dirty').classList.add('hidden');
        templateEditor.setValue(v.templateHtml, v.templateCss);
        refreshVariables();
        renderReportHead();
        renderInputs();
        renderFlow();
        renderPage();
        renderValidation();
        showTab(state.tab);
    }

    function renderReportHead() {
        const r = state.report;
        const draft = isDraft();
        const editable = canEdit();
        $('crumb-name').textContent = r.name;
        $('crumb-name').title = r.name;
        $('report-meta').textContent = [r.description,
            t('owner: {name}', { name: r.ownerName || r.ownerId }),
            r.readyMadeId ? t('from the ready-made report {id} v{version}', { id: r.readyMadeId, version: r.readyMadeVersion }) : null,
            t('updated {date}', { date: formatDate(r.updatedAt) })].filter(Boolean).join(' - ');
        const select = clear($('version-select'));
        state.versions.forEach((v) => select.appendChild(el('option', { value: v.version }, 'v' + v.version)));
        select.value = state.view.version.version;
        $('version-status').textContent = t(draft ? 'Draft' : 'Published');
        $('version-status').className = 'isp-chip ' + (draft ? 'warn' : 'ok');
        $('btn-save').classList.toggle('hidden', !draft || !editable);
        $('btn-publish').classList.toggle('hidden', !draft || !editable);
        const hasDraft = state.versions.some((v) => v.status === 'DRAFT');
        $('btn-new-draft').classList.toggle('hidden', hasDraft || !editable);
        $('btn-rename').classList.toggle('hidden', !editable);
        $('btn-delete').classList.toggle('hidden', !editable);
        $('readonly-note').classList.toggle('hidden', draft && editable);
        $('readonly-note').textContent = !editable ? t('Only the owner or an admin can change this report.')
            : t('Published versions are frozen. Create a new draft to change it.');
        templateEditor.setReadOnly(!draft || !editable);
    }

    function renderValidation() {
        const box = clear($('validation'));
        box.classList.remove('stale');
        box.dataset.stale = t('checked at the last save');
        const v = state.view.validation;
        const groups = [[t('Inputs'), v.inputs], [t('Flow'), v.flow], [t('Template'), v.template], [t('Page'), v.page], [t('Blocks'), v.blocks]];
        const total = groups.reduce((n, g) => n + g[1].length, 0);
        if (!total) {
            box.appendChild(el('div.valid', null, el('span.isp-dot.ok'), ' ', t('Ready to run')));
            return;
        }
        const details = el('details', null, el('summary', null, t(total === 1 ? '{n} problem to solve before running or publishing' : '{n} problems to solve before running or publishing', { n: total })));
        groups.filter((g) => g[1].length).forEach(([name, problems]) => {
            details.appendChild(el('div.problem-group', null, el('strong', null, name), el('ul', null, problems.map((p) => el('li', null, server(p))))));
        });
        box.appendChild(details);
    }

    /**
     * The variables of what is being edited, saved or not: report inputs plus the outputs of each
     * node's Block. Same rule as the server's TemplateScope, which validates on save.
     */
    function localVariables() {
        const byId = {};
        state.blocks.forEach((b) => { byId[b.definition.id] = b.definition; });
        const list = state.inputs.filter((i) => i.name).map((i) => ({ path: 'inputs.' + i.name, type: i.type, source: t('report input') }));
        [['name', 'string'], ['version', 'number'], ['executionId', 'number'], ['generatedAt', 'string'], ['generatedAtIso', 'datetime'], ['number', 'string'], ['date', 'string']]
            .forEach(([name, type]) => list.push({ path: 'report.' + name, type, source: 'report' }));
        state.flow.forEach((node) => {
            const def = byId[node.block];
            (def ? def.outputs : []).forEach((o) => list.push({ path: node.id + '.' + o.name, type: o.type, source: node.block }));
        });
        return list;
    }

    function refreshVariables() {
        const list = localVariables();
        templateEditor.setVariables(list);
        const box = clear($('variable-list'));
        if (!list.length) box.appendChild(el('div.muted', null, t('Add inputs and nodes to get variables.')));
        list.forEach((v) => box.appendChild(el('button.variable', {
            title: t('From {source}. Click to insert.', { source: t(v.source) }),
            onclick: () => { if (isDraft() && canEdit()) templateEditor.insertVariable(v.path); }
        }, el('code', null, '{{' + v.path + '}}'), el('span.type', null, t(v.type)))));
    }

    // ---------------------------------------------------------------- inputs tab

    function renderInputs() {
        const box = clear($('inputs-editor'));
        const disabled = !isDraft() || !canEdit();
        if (!state.inputs.length) box.appendChild(el('div.placeholder.small', null, t('No input. Inputs are what people type when they run the report, e.g. propertyId.')));
        state.inputs.forEach((input, index) => {
            box.appendChild(el('div.input-row', null,
                el('input.isp-input', { value: input.name || '', placeholder: t('name'), disabled, oninput: (e) => { input.name = e.target.value.trim(); markDirty(); } }),
                typeSelect(input, disabled),
                pickerSelect(input, disabled),
                el('input.isp-input', { value: input.label || '', placeholder: t('label shown in the form'), disabled, oninput: (e) => { input.label = e.target.value; markDirty(); } }),
                el('label.check', null, el('input', { type: 'checkbox', checked: input.required, disabled, onchange: (e) => { input.required = e.target.checked; markDirty(); } }), ' ' + t('required')),
                disabled ? null : el('button.isp-btn.isp-btn-sm.isp-btn-ghost', { onclick: () => { state.inputs.splice(index, 1); markDirty(); renderInputs(); renderFlow(); } }, t('Remove'))));
        });
        if (!disabled) {
            box.appendChild(el('button.isp-btn.isp-btn-sm', {
                onclick: () => { state.inputs.push({ name: '', type: 'string', required: true, label: '' }); markDirty(); renderInputs(); }
            }, t('Add input')));
        }
    }

    function typeSelect(input, disabled) {
        const select = el('select.isp-input', { disabled, onchange: (e) => { input.type = e.target.value; markDirty(); renderFlow(); } },
            TYPES.map((type) => el('option', { value: type }, t(type))));
        select.value = input.type || 'string';
        return select;
    }

    function pickerSelect(input, disabled) {
        const select = el('select.isp-input', {
            disabled,
            title: t('How the run form asks for this input: typed, or picked from the GIS datasets of the Data Library'),
            onchange: (e) => { input.picker = e.target.value || null; markDirty(); }
        }, PICKERS.map(([value, label]) => el('option', { value }, t(label))));
        select.value = input.picker || '';
        return select;
    }

    // ---------------------------------------------------------------- flow tab

    function renderFlow() {
        FlowEditor.render($('flow-editor'), state.flow, {
            blocks: state.blocks,
            inputs: state.inputs.filter((i) => i.name),
            readOnly: !isDraft() || !canEdit(),
            // The last run of this report, so each node can show how it went and what it returned.
            lastRun: state.lastExecution && state.report && state.lastExecution.reportId === state.report.id ? state.lastExecution : null,
            onChange: () => { markDirty(); renderFlow(); },
            onDirty: markDirty
        });
    }

    // ---------------------------------------------------------------- page settings

    function renderPage() {
        const disabled = !isDraft() || !canEdit();
        ['size', 'orientation', 'marginMm'].forEach((field) => {
            const input = $('page-' + field);
            input.disabled = disabled;
            input.value = state.page[field] == null ? '' : state.page[field];
            input.onchange = () => {
                state.page[field] = field === 'marginMm' ? Number(input.value) : input.value;
                markDirty();
            };
        });
    }

    // ---------------------------------------------------------------- save / publish / drafts

    function draftBody() {
        const byId = {};
        state.blocks.forEach((b) => { byId[b.definition.id] = b.definition; });
        return {
            inputs: state.inputs,
            flow: FlowEditor.toFlow(state.flow, byId),
            templateHtml: templateEditor.getHtml(),
            templateCss: templateEditor.getCss(),
            page: state.page
        };
    }

    async function save() {
        const number = state.view.version.version;
        state.view = await api.put('/reports/' + state.report.id + '/versions/' + number, draftBody());
        state.dirty = false;
        $('dirty').classList.add('hidden');
        refreshVariables();
        renderValidation();
        showMessage(t('Draft v{n} saved.', { n: number }), 'ok');
    }

    async function publish() {
        if (state.dirty) await save();
        const number = state.view.version.version;
        await api.post('/reports/' + state.report.id + '/versions/' + number + '/publish');
        await loadReports();
        await selectReport(state.report.id, number);
        showMessage(t('Version {n} published.', { n: number }), 'ok');
    }

    async function newDraft() {
        const draft = await api.post('/reports/' + state.report.id + '/versions');
        await selectReport(state.report.id, draft.version);
        showMessage(t('Draft v{n} created from the latest version.', { n: draft.version }), 'ok');
    }

    async function rename() {
        const name = $('rename-input').value.trim();
        if (!name) return;
        state.report = await api.put('/reports/' + state.report.id, { name, description: state.report.description });
        $('rename-box').classList.add('hidden');
        renderReportHead();
        await loadReports();
    }

    async function deleteReport() {
        if (!$('btn-delete').classList.contains('armed')) {
            $('btn-delete').classList.add('armed');
            $('btn-delete').textContent = t('Click to confirm');
            setTimeout(() => { $('btn-delete').classList.remove('armed'); $('btn-delete').textContent = t('Delete'); }, 4000);
            return;
        }
        await api.del('/reports/' + state.report.id);
        state.report = null;
        clearRun();
        state.dirty = false;
        await loadReports();
        showSection('reports');
        showMessage(t('Report deleted. Its executions remain in the history.'), 'ok');
    }

    // ---------------------------------------------------------------- preview and execution

    function renderPreviewInputs() {
        // Coming back to the tab must not lose what was typed or loaded from a file (same report only).
        const kept = state.runInputsReport === state.report.id ? runInputs(true) : {};
        state.runInputsReport = state.report.id;
        const box = clear($('run-inputs'));
        const inputs = state.inputs.filter((i) => i.name);
        if (!inputs.length) box.appendChild(el('div.muted', null, t('This report has no inputs.')));
        inputs.forEach((input) => {
            const id = 'run-input-' + input.name;
            if (input.picker === 'gis-dataset' || input.picker === 'gis-feature') {
                const field = el('select.isp-input', { id }, el('option', { value: '' }, '-'));
                if (input.picker === 'gis-dataset') field.onchange = () => loadGisFeatures(field.value);
                box.appendChild(el('div.field', null, el('label', { for: id }, (input.label || input.name) + (input.required ? ' *' : '')), field));
                return;
            }
            const field = input.type === 'boolean'
                ? el('select.isp-input', { id }, el('option', { value: '' }, '-'), el('option', { value: 'true' }, t('yes')), el('option', { value: 'false' }, t('no')))
                : STRUCTURED.includes(input.type)
                    ? el('textarea.isp-input', { id, rows: 3, placeholder: 'JSON' })
                    : el('input.isp-input', { id, type: input.type === 'date' ? 'date' : 'text', placeholder: t(input.type) });
            if (kept[input.name] != null) field.value = kept[input.name];
            box.appendChild(el('div.field', null, el('label', { for: id }, (input.label || input.name) + (input.required ? ' *' : '')), field,
                input.type === 'geometry' ? window.ReportsGeoFile.control(field) : null));
        });
        loadGisDatasets(inputs);
        $('run-version-note').textContent = state.dirty
            ? t('Unsaved changes are saved before the preview runs.')
            : t('Runs version {n}.', { n: state.view.version.version });
    }

    /** Fills the gis-dataset pickers of the run form; an instance without GIS data says so in the list. */
    async function loadGisDatasets(inputs) {
        const pickers = inputs.filter((i) => i.picker === 'gis-dataset').map((i) => $('run-input-' + i.name)).filter(Boolean);
        if (!pickers.length) return;
        let result;
        try {
            result = await api.get('/gis/datasets');
        } catch (e) {
            result = { available: false, datasets: [] };
        }
        pickers.forEach((select) => {
            clear(select);
            select.appendChild(el('option', { value: '' }, result.available ? '-' : t('- (no GIS data in the Data Library)')));
            result.datasets.forEach((d) => select.appendChild(el('option', { value: String(d.id), disabled: !d.polygonCount },
                d.name + (d.category ? ' · ' + d.category : '') + ' (' + t(d.polygonCount === 1 ? '{n} polygon' : '{n} polygons', { n: d.polygonCount }) + ')')));
            if (applyPickerValue(select) && select.value) loadGisFeatures(select.value);
        });
    }

    /** Fills the gis-feature pickers with the features of the dataset picked; only polygons can be chosen. */
    async function loadGisFeatures(dataset) {
        const pickers = state.inputs.filter((i) => i.name && i.picker === 'gis-feature').map((i) => $('run-input-' + i.name)).filter(Boolean);
        if (!pickers.length) return;
        let features = [];
        let truncated = false;
        if (dataset) {
            try {
                const result = await api.get('/gis/datasets/' + encodeURIComponent(dataset) + '/features');
                features = result.features;
                truncated = result.truncated;
            } catch (e) {
                features = [];
            }
        }
        pickers.forEach((select) => {
            clear(select);
            select.appendChild(el('option', { value: '' }, dataset ? t('- (all polygons of the dataset)') : '-'));
            features.forEach((f) => select.appendChild(el('option', { value: String(f.id), disabled: !f.polygon },
                f.label + (f.areaHa != null ? ' (' + f.areaHa + ' ha)' : ' (' + f.geometryType.toLowerCase() + ')'))));
            if (truncated) select.appendChild(el('option', { value: '', disabled: true }, t('only the first features are listed')));
            applyPickerValue(select);
        });
    }

    /** @param raw the text of each field as it is, to put it back in a rebuilt form */
    function runInputs(raw) {
        const values = {};
        state.inputs.filter((i) => i.name).forEach((input) => {
            const node = $('run-input-' + input.name);
            if (!node || node.value === '') return;
            if (raw) {
                values[input.name] = node.value;
            } else if (STRUCTURED.includes(input.type)) {
                try { values[input.name] = JSON.parse(node.value); } catch (e) { values[input.name] = node.value; }
            } else {
                values[input.name] = node.value;
            }
        });
        return values;
    }

    async function runPreview() {
        if (state.dirty) await save();
        setRunning(true);
        try {
            const result = await api.post('/reports/' + state.report.id + '/preview',
                { version: state.view.version.version, inputs: runInputs() });
            renderRun(result.execution, result.html);
        } finally {
            setRunning(false);
        }
    }

    async function runPreviewPdf() {
        if (state.dirty) await save();
        setRunning(true);
        try {
            await api.download('POST', '/reports/' + state.report.id + '/preview/pdf',
                { version: state.view.version.version, inputs: runInputs() }, slug(state.report.name) + '-preview.pdf');
        } finally {
            setRunning(false);
        }
    }

    async function runExecute() {
        if (state.dirty) await save();
        setRunning(true);
        try {
            const execution = await api.post('/reports/' + state.report.id + '/execute',
                { version: state.view.version.version, inputs: runInputs() });
            let html = null;
            if (hasResult(execution)) html = await api.get('/executions/' + execution.id + '/result');
            renderRun(execution, html);
            // the history may have been opened while it ran, showing the execution still VALIDATING
            if (state.tab === 'executions') loadExecutions().catch(fail);
            showMessage(execution.status === 'WAITING'
                ? t('Execution #{id} stored. Some sections are still being processed: the report completes by itself, you can leave this page.', { id: execution.id })
                : t('Execution #{id} stored ({status}).', { id: execution.id, status: executionStatus(execution.status) }), hasResult(execution) ? 'ok' : 'error');
        } finally {
            setRunning(false);
        }
    }

    function setRunning(running) {
        $('run-spinner').classList.toggle('hidden', !running);
        if (running) showPreviewLoading(true);
        else if (!state.previewPending && $('preview-frame').classList.contains('hidden')) {
            // no new report to draw (a PDF download or a failed request): show what was there before
            $('preview-loading').classList.add('hidden');
            const previous = !!$('preview-frame').srcdoc;
            $('preview-frame').classList.toggle('hidden', !previous);
            $('preview-empty').classList.toggle('hidden', previous);
        }
        ['btn-preview', 'btn-preview-pdf', 'btn-execute', 'btn-clear-inputs'].forEach((id) => { $(id).disabled = running; });
    }

    /** WAITING has a result too: only some sections are still being processed. */
    function hasResult(execution) {
        return execution.status === 'COMPLETED' || execution.status === 'WAITING';
    }

    const EXECUTION_STATUS = {
        CREATED: 'Created', VALIDATING: 'Validating', RUNNING: 'Running', RENDERING: 'Rendering', GENERATING_OUTPUT: 'Generating output',
        WAITING: 'Processing', COMPLETED: 'Completed', FAILED: 'Failed', CANCELLED: 'Cancelled'
    };

    function executionStatus(code) {
        return t(EXECUTION_STATUS[code] || code);
    }

    function statusChip(code) {
        return el('span.isp-chip.' + (code === 'COMPLETED' ? 'ok' : code === 'FAILED' || code === 'CANCELLED' ? 'err' : 'warn'), null, executionStatus(code));
    }

    /** While a WAITING execution is on screen, looks for its complete result. */
    function watchWaiting(execution) {
        clearTimeout(state.waitingTimer);
        if (execution.status !== 'WAITING') return;
        const shown = () => state.lastExecution && state.lastExecution.id === execution.id;
        state.waitingTimer = setTimeout(async () => {
            if (!shown()) return;
            try {
                const now = await api.get('/executions/' + execution.id);
                if (now.status !== 'WAITING') {
                    const html = hasResult(now) ? await api.get('/executions/' + now.id + '/result') : null;
                    if (!shown()) return;
                    renderRun(now, html);
                    showMessage(t('Execution #{id} is complete.', { id: now.id }), 'ok');
                    return;
                }
            } catch (e) { /* offline for a moment: try again */ }
            if (shown()) watchWaiting(execution);
        }, 30000);
    }

    function renderRunDetails(execution) {
        const box = clear($('run-result'));
        box.appendChild(executionSummary(execution));
        box.appendChild(blockRunsTable(execution.blocks || []));
    }

    /** Status, error, one row per Block, and the report in a sandboxed frame (no scripts, no origin). */
    function renderRun(execution, html) {
        state.lastExecution = execution;
        watchWaiting(execution);
        renderFlow();
        renderRunDetails(execution);
        const frame = $('preview-frame');
        $('preview-empty').classList.toggle('hidden', !!html);
        if (!html) {
            frame.srcdoc = '';
            showPreviewLoading(false);
            return;
        }
        // A report with images takes seconds to draw: keep the spinner until the frame has loaded.
        state.previewPending = true;
        showPreviewLoading(true);
        frame.onload = () => {
            state.previewPending = false;
            showPreviewLoading(false);
            frame.classList.remove('hidden');
        };
        frame.srcdoc = withPreviewFrame(html);
    }

    function showPreviewLoading(loading) {
        $('preview-loading').classList.toggle('hidden', !loading);
        if (loading) {
            $('preview-frame').classList.add('hidden');
            $('preview-empty').classList.add('hidden');
        }
    }

    /** Back to "run a preview": the result of another report (or version) must not stay on screen. */
    function clearRun() {
        state.lastExecution = null;
        clear($('run-result'));
        const frame = $('preview-frame');
        state.previewPending = false;
        frame.onload = null;
        frame.srcdoc = '';
        frame.classList.add('hidden');
        $('preview-loading').classList.add('hidden');
        $('preview-empty').classList.remove('hidden');
    }

    /**
     * The report CSS is written for the PDF, where the page margins come from @page, so its body has
     * no margin. In the preview frame only, show it as a sheet with margins on a grey background.
     */
    const PREVIEW_PAGE_CSS = '<style>html { background: #e5e7eb; }'
        + ' body { box-sizing: border-box; max-width: 210mm; margin: 16px auto !important; padding: 18mm 16mm !important;'
        + ' background: #ffffff; box-shadow: 0 1px 4px rgba(0, 0, 0, 0.18); }'
        + ' @media (max-width: 640px) { body { margin: 0 !important; padding: 16px !important; } }</style>';

    function withPreviewFrame(html) {
        const end = html.indexOf('</head>');
        return end < 0 ? PREVIEW_PAGE_CSS + html : html.slice(0, end) + PREVIEW_PAGE_CSS + html.slice(end);
    }

    function executionSummary(execution) {
        const summary = el('div.run-summary', null,
            statusChip(execution.status),
            el('span.muted', null, (execution.id ? '#' + execution.id + ' - ' : t('preview') + ' - ') + 'v' + execution.reportVersion
                + ' - ' + (execution.durationMs == null ? '-' : execution.durationMs + ' ms')));
        if (execution.error) {
            summary.appendChild(el('div.run-error', null,
                el('strong', null, server(execution.error.message)),
                execution.error.stage ? el('span.muted', null, ' (' + executionStatus(execution.error.stage) + ')') : null,
                el('ul', null, (execution.error.details || []).map((d) => el('li', null, server(d))))));
        }
        return summary;
    }

    function blockRunsTable(blocks) {
        const box = el('div.isp-card.table-card');
        if (!blocks.length) return el('div');
        window.ISPTable.mount(box, {
            columns: [
                { key: 'nodeId', label: () => t('Node') },
                { key: 'blockId', label: () => t('Block'), render: (b, td) => { td.textContent = b.blockId + ' ' + b.blockVersion; } },
                { key: 'status', label: () => t('Status'), value: (b) => runStatus(b.status), render: (b, td) => {
                    td.appendChild(el('span.isp-chip' + (b.status === 'COMPLETED' ? '.ok' : b.status === 'SKIPPED' ? '' : '.err'), null, runStatus(b.status)));
                } },
                { key: 'durationMs', label: () => t('Time'), type: 'number', render: (b, td) => { td.textContent = b.durationMs + ' ms'; } },
                { key: 'outputs', label: () => t('Outputs'), value: (b) => (b.error ? server(b.error) : shortJson(b.outputs)), render: (b, td) => {
                    td.appendChild(b.error ? el('span.error-text', null, server(b.error)) : el('code.json', null, shortJson(b.outputs)));
                } }
            ]
        }).setRows(blocks);
        return box;
    }

    function runStatus(code) {
        return t(window.ReportsFlowGraph.RUN_STATUS[code] || code);
    }

    function shortJson(value) {
        const text = JSON.stringify(value);
        return text && text.length > 160 ? text.slice(0, 160) + '...' : (text || '');
    }

    function slug(text) {
        return (text || 'report').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '') || 'report';
    }

    // ---------------------------------------------------------------- executions tab

    /** While an execution of the open history is WAITING, reload the list every 30 s so it shows when it completes. */
    function watchHistory(reportId, list) {
        clearTimeout(state.historyTimer);
        if (!list.some((e) => e.status === 'WAITING')) return;
        state.historyTimer = setTimeout(() => {
            if (state.tab === 'executions' && state.report && state.report.id === reportId) loadExecutions().catch(fail);
        }, 30000);
    }

    async function loadExecutions() {
        const reportId = state.report.id;
        const list = await api.get('/reports/' + reportId + '/executions');
        watchHistory(reportId, list);
        if (!state.history) state.history = mountHistory();
        state.history.setRows(list);
    }

    function mountHistory() {
        const open = (id, format, file) => () => api.download('GET', '/executions/' + id + format, undefined, slug(state.report.name) + '-' + id + file).catch(fail);
        const button = (text, title, onclick) => el('button.isp-btn.isp-btn-sm', { type: 'button', title, disabled: !onclick, onclick }, text);
        return window.ISPTable.mount($('executions'), {
            columns: [
                { key: 'id', label: '#', type: 'number', render: (e, td) => {
                    td.append(String(e.id));
                    if (e.rerunOf) td.appendChild(el('span.muted', null, ' ' + t('(re-run of #{id})', { id: e.rerunOf })));
                } },
                { key: 'reportVersion', label: () => t('Version'), type: 'number', render: (e, td) => { td.textContent = 'v' + e.reportVersion; } },
                { key: 'status', label: () => t('Status'), value: (e) => executionStatus(e.status), render: (e, td) => { td.appendChild(statusChip(e.status)); } },
                { key: 'startedBy', label: () => t('By') },
                { key: 'createdAt', label: () => t('When'), type: 'date', render: (e, td) => { td.textContent = formatDate(e.createdAt); } },
                { key: 'durationMs', label: () => t('Time'), type: 'number', render: (e, td) => { td.textContent = e.durationMs == null ? '-' : e.durationMs + ' ms'; } },
                { key: 'actions', label: '', sortable: false, render: (e, td) => {
                    const done = e.status === 'COMPLETED';
                    const later = e.status === 'WAITING' ? t('Available once the execution completes') : null;
                    td.appendChild(el('div.actions', null,
                        button(t('Details'), null, () => showExecution(e.id).catch(fail)),
                        done || later ? button('PDF', later, done ? open(e.id, '/result?format=pdf', '.pdf') : null) : null,
                        done || later ? button(t('Evidence'), later || t('Maps, images and tables as separate files, with source and dates'), done ? open(e.id, '/evidence', '-evidencias.zip') : null) : null,
                        button(t('Re-run'), null, (event) => guarded(event.target, () => rerun(e.id)))));
                } }
            ],
            empty: () => t('No stored execution yet. Use Execute in the Preview tab.')
        });
    }

    async function showExecution(id) {
        const execution = await api.get('/executions/' + id);
        let html = null;
        if (hasResult(execution)) html = await api.get('/executions/' + id + '/result');
        showTab('preview');
        fillRunInputs(execution.inputs || {});
        renderRun(execution, html);
    }

    /** Empties the run form (also what came from Details); the result below stays. */
    function clearRunInputs() {
        state.runInputsReport = null;
        state.pickerValues = {};
        renderPreviewInputs();
    }

    /** The form shows the inputs that execution used, so Details tells what it ran with. */
    function fillRunInputs(values) {
        state.pickerValues = {};
        state.inputs.filter((i) => i.name).forEach((input) => {
            const node = $('run-input-' + input.name);
            const value = values[input.name];
            if (!node) return;
            const text = value == null ? '' : STRUCTURED.includes(input.type) ? JSON.stringify(value) : String(value);
            // the options of a GIS picker arrive later: set it once they are there
            if (input.picker === 'gis-dataset' || input.picker === 'gis-feature') state.pickerValues[input.name] = text;
            else node.value = text;
        });
    }

    /** A value fillRunInputs kept for a picker whose options had not loaded yet. */
    function applyPickerValue(select) {
        const name = select.id.slice('run-input-'.length);
        const pending = state.pickerValues || {};
        if (!(name in pending)) return false;
        select.value = pending[name];
        delete pending[name];
        return true;
    }

    async function rerun(id) {
        const result = await api.post('/executions/' + id + '/rerun');
        const notes = result.warnings.map(server);
        notes.unshift(result.identicalValues ? t('Every block produced the same outputs as in #{id}.', { id })
            : t('The outputs differ from #{id} (or one of the runs failed).', { id }));
        showMessage(t('Re-run #{id} of #{of}: {status}', { id: result.execution.id, of: id, status: executionStatus(result.execution.status) }),
            hasResult(result.execution) ? 'ok' : 'error', notes);
        await loadExecutions();
    }

    // ---------------------------------------------------------------- versions tab

    function renderVersionsTab() {
        const from = clear($('diff-from'));
        const to = clear($('diff-to'));
        state.versions.slice().reverse().forEach((v) => {
            from.appendChild(el('option', { value: v.version }, 'v' + v.version));
            to.appendChild(el('option', { value: v.version }, 'v' + v.version));
        });
        const current = state.view.version.version;
        to.value = current;
        from.value = Math.max(1, current - 1);
        const list = clear($('version-list'));
        state.versions.forEach((v) => list.appendChild(el('div.list-item.compact', null,
            el('span.isp-chip.' + (v.status === 'DRAFT' ? 'warn' : 'ok'), null, 'v' + v.version + ' - ' + t(v.status === 'DRAFT' ? 'Draft' : 'Published')),
            el('span.muted', null, ' ' + t('created {date}', { date: formatDate(v.createdAt) }) + (v.publishedAt ? ', ' + t('published {date}', { date: formatDate(v.publishedAt) }) : '')))));
        clear($('diff-output'));
    }

    const DIFF_PARTS = { inputs: 'Inputs', flow: 'Flow', page: 'Page', templateHtml: 'Template HTML', templateCss: 'Template CSS' };

    async function showDiff() {
        const diff = await api.get('/reports/' + state.report.id + '/versions/' + $('diff-from').value + '/diff/' + $('diff-to').value);
        const box = clear($('diff-output'));
        diff.parts.forEach((part) => {
            const lines = el('pre.diff');
            part.lines.forEach((line) => lines.appendChild(el('div.diff-' + line.op.toLowerCase(), null,
                (line.op === 'ADDED' ? '+ ' : line.op === 'REMOVED' ? '- ' : '  ') + line.text)));
            box.appendChild(el('details', { open: part.changed },
                el('summary', null, t(DIFF_PARTS[part.name] || part.name), ' ', el('span.isp-chip.' + (part.changed ? 'warn' : 'ok'), null, part.changed ? t('changed') : t('same'))),
                lines));
        });
    }

    // ---------------------------------------------------------------- blocks

    async function loadBlocks() {
        state.blocks = await api.get('/blocks');
        return state.blocks;
    }

    /**
     * The state of a Block for the person releasing it: released (usable), ready to release (its data is
     * in the catalog, nobody released it yet), missing data (cannot be released, or lost its data) or
     * unsupported (it does not read the database of this instance).
     */
    function blockState(b) {
        if (b.usable) return 'released';
        if (b.availability.status === 'UNSUPPORTED') return 'unsupported';
        if (b.availability.status === 'AVAILABLE' && !b.release) return 'to-release';
        return 'missing';
    }

    const CATALOG_ORIGINS = { host: 'the IS catalog', information_schema: 'this database' };
    const DATA_STATUS = { AVAILABLE: 'Available', STALE: 'Out of date', MISSING_DATA: 'Missing' };

    const BLOCK_STATES = {
        released: { label: 'Released', hint: 'in use: anyone can add it to a flow' },
        'to-release': { label: 'Ready to release', hint: 'its data is in the catalog; an admin can turn it on' },
        missing: { label: 'Missing data', hint: 'its data is not in the catalog yet' },
        unsupported: { label: 'Not on this database', hint: 'this block does not read Oracle yet' }
    };

    const BLOCK_FILTERS = [
        { id: 'all', label: 'All', test: () => true },
        { id: 'released', label: 'Released', test: (b) => blockState(b) === 'released' },
        { id: 'to-release', label: 'Ready to release', admin: true, test: (b) => blockState(b) === 'to-release' },
        { id: 'missing', label: 'Missing data', admin: true, test: (b) => blockState(b) === 'missing' },
        { id: 'unsupported', label: 'Not on this database', admin: true, test: (b) => blockState(b) === 'unsupported' }
    ];

    function categoryOf(b) {
        return (b.docs && b.docs.category) || t('Other');
    }

    function byText(a, b) {
        return t(a).localeCompare(t(b), window.I18N.tag);
    }

    function blockMatches(b, ignore) {
        const f = state.blockFilter;
        const filter = BLOCK_FILTERS.find((x) => x.id === f.status) || BLOCK_FILTERS[0];
        if (ignore !== 'status' && !filter.test(b)) return false;
        if (ignore !== 'category' && f.category && categoryOf(b) !== f.category) return false;
        const q = f.q.trim().toLowerCase();
        if (q) {
            const d = b.definition;
            const text = [d.id, d.name, d.description, b.docs && b.docs.summary].filter(Boolean).map((x) => x + ' ' + t(x)).join(' ').toLowerCase();
            if (!text.includes(q)) return false;
        }
        return true;
    }

    /** "Not on this database" only where there is such a Block. */
    function shownFilters(admin) {
        return BLOCK_FILTERS.filter((f) => (admin || !f.admin) && (f.id !== 'unsupported' || state.blocks.some(f.test)));
    }

    function setBlockFilter(status) {
        state.blockFilter.status = status;
        renderBlocksView();
    }

    /** Sidebar of the Blocks screen: state filters and sources, each with how many blocks it would show. */
    function renderBlockFilters() {
        const admin = state.me && state.me.admin;
        const filters = clear($('block-filters'));
        shownFilters(admin).forEach((f) => {
            const n = state.blocks.filter((b) => f.test(b) && blockMatches(b, 'status')).length;
            filters.appendChild(el('button.filter-item' + (state.blockFilter.status === f.id ? '.active' : ''), {
                onclick: () => setBlockFilter(f.id)
            }, el('span', null, t(f.label)), el('span.count', null, String(n))));
        });
        const categories = clear($('block-categories'));
        const names = [...new Set(state.blocks.map(categoryOf))].sort(byText);
        [null].concat(names).forEach((c) => {
            const n = state.blocks.filter((b) => (!c || categoryOf(b) === c) && blockMatches(b, 'category')).length;
            categories.appendChild(el('button.filter-item' + (state.blockFilter.category === c ? '.active' : ''), {
                onclick: () => { state.blockFilter.category = c; renderBlocksView(); }
            }, el('span', null, t(c || 'All sources')), el('span.count', null, String(n))));
        });
    }

    /** The counters on top are filters too: click "Ready to release" to see what is left to turn on. */
    function renderBlockStats(admin) {
        const box = clear($('block-stats'));
        box.classList.toggle('hidden', !admin);
        if (!admin) return;
        const count = (id) => state.blocks.filter((b) => (id === 'all' || blockState(b) === id) && blockMatches(b, 'status')).length;
        shownFilters(admin).forEach(({ id, label }) => {
            box.appendChild(el('button.stat.' + id + (state.blockFilter.status === id ? '.active' : ''), {
                type: 'button', title: t(BLOCK_STATES[id] ? BLOCK_STATES[id].hint : 'every block of the app'),
                onclick: () => setBlockFilter(state.blockFilter.status === id ? 'all' : id)
            }, el('div.stat-value', null, String(count(id))), el('div.stat-label', null, t(label))));
        });
    }

    function renderBlocksView() {
        const box = clear($('blocks'));
        const admin = state.me && state.me.admin;
        $('blocks-intro').textContent = admin
            ? t('Turn on (release) a block once its data is in the catalog; from then on everyone can use it in a flow. Click a card for the details.')
            : t('The blocks you can use in your flows. Click a card for the details.');
        $('catalog-origin').hidden = !admin;
        $('btn-refresh-catalog').hidden = !admin;
        renderBlockFilters();
        renderBlockStats(admin);

        const toRelease = state.blocks.filter((b) => blockState(b) === 'to-release' && blockMatches(b, 'status'));
        const releaseAll = $('btn-release-all');
        releaseAll.hidden = !admin || !toRelease.length;
        releaseAll.textContent = t('Release all ready ({n})', { n: toRelease.length });
        releaseAll.onclick = (e) => guarded(e.target, () => releaseBlocks(toRelease));

        if (!state.blocks.length) {
            box.appendChild(el('div.placeholder', null, admin ? t('The app has no block yet.') : t('No block is available yet.')));
            return;
        }
        const shown = state.blocks.filter((b) => blockMatches(b));
        if (!shown.length) {
            box.appendChild(el('div.placeholder', null, state.blockFilter.status === 'to-release'
                ? t('Nothing left to release: every block with data is already on.') : t('No block matches the filters.')));
        }
        const groups = {};
        shown.forEach((b) => { (groups[categoryOf(b)] = groups[categoryOf(b)] || []).push(b); });
        Object.keys(groups).sort(byText).forEach((category) => {
            box.appendChild(el('div.block-group', null, t(category), el('span.count', null, String(groups[category].length))));
            box.appendChild(el('div.block-grid', null, groups[category].map((b) => blockTile(b, admin))));
        });
        const origin = state.blocks[0].availability.catalogOrigin;
        $('catalog-origin').textContent = t('Catalog read from: {origin}', { origin: t(CATALOG_ORIGINS[origin] || origin) }) + (state.blocks[0].availability.catalogError ? ' - ' + server(state.blocks[0].availability.catalogError) : '');
    }

    async function releaseBlocks(blocks) {
        const failed = [];
        for (const b of blocks) {
            try {
                await api.post('/blocks/' + b.definition.id + '/release');
            } catch (e) {
                failed.push(b.definition.id + ': ' + server(e.message));
            }
        }
        await loadBlocks();
        renderBlocksView();
        if (failed.length) showMessage(t('Some blocks could not be released.'), 'warn', failed);
        else showMessage(t(blocks.length === 1 ? '{n} block released.' : '{n} blocks released.', { n: blocks.length }), 'ok');
    }

    async function toggleRelease(b) {
        if (b.release) await api.del('/blocks/' + b.definition.id + '/release');
        else await api.post('/blocks/' + b.definition.id + '/release');
        await loadBlocks();
        renderBlocksView();
        const fresh = state.blocks.find((x) => x.definition.id === b.definition.id);
        if ($('block-modal').classList.contains('open') && fresh) openBlock(fresh);
    }

    /** The Release / Revoke button of a block, or null when there is nothing to do. */
    function releaseButton(b, admin) {
        if (!admin) return null;
        const stop = (e) => e.stopPropagation();
        if (b.release) {
            return el('button.isp-btn.isp-btn-sm', { onclick: (e) => { stop(e); guarded(e.target, () => toggleRelease(b)); } }, t('Revoke'));
        }
        return el('button.isp-btn.isp-btn-sm', {
            disabled: b.availability.status !== 'AVAILABLE',
            title: t(b.availability.status === 'AVAILABLE' ? 'Turn it on for everyone' : b.availability.status === 'UNSUPPORTED' ? 'this block does not read Oracle yet' : 'its data is not in the catalog yet'),
            onclick: (e) => { stop(e); guarded(e.target, () => toggleRelease(b)); }
        }, t('Release'));
    }

    function blockTile(b, admin) {
        const d = b.definition;
        const st = blockState(b);
        return el('div.block-tile.' + st, { tabindex: '0', role: 'button', onclick: () => openBlock(b),
            onkeydown: (e) => { if (e.key === 'Enter') openBlock(b); } },
            el('div.tile-top', null, el('span.isp-chip', null, t(categoryOf(b))), el('span.list-meta', null, 'v' + d.version)),
            el('div.tile-name', null, t(d.name)),
            el('div.tile-summary', null, t((b.docs && b.docs.summary) || d.description || '')),
            el('div.tile-ports', null, t('Needs') + ' ',
                d.inputs.filter((p) => p.required).map((p) => el('code', { title: t(p.description || '') }, p.name + ' ')),
                d.inputs.some((p) => p.required) ? null : t('nothing'), ' - ', t(d.outputs.length === 1 ? 'gives {n} output' : 'gives {n} outputs', { n: d.outputs.length })),
            el('div.tile-foot', null,
                el('span.state-badge.' + st, { title: t(BLOCK_STATES[st].hint) }, t(admin ? BLOCK_STATES[st].label : 'Ready to use')),
                releaseButton(b, admin)));
    }

    /** Everything about a block: what it does, its ports, the data it reads and who released it. */
    function openBlock(b) {
        const admin = state.me && state.me.admin;
        const d = b.definition;
        const a = b.availability;
        const st = blockState(b);
        state.openBlock = b;
        $('block-modal-title').textContent = t(d.name);
        const body = clear($('block-modal-body'));
        body.appendChild(el('div.block-detail-meta', null,
            el('span.state-badge.' + st, null, t(admin ? BLOCK_STATES[st].label : 'Ready to use')),
            el('span.muted', null, t(BLOCK_STATES[st].hint)),
            el('span.isp-chip', null, t(categoryOf(b))), el('code', null, d.id + ' ' + d.version)));
        if (window.ReportsFlowGraph) body.appendChild(window.ReportsFlowGraph.docsPanel(b, 'node'));
        body.appendChild(el('div.editor-label', null, t('Inputs')));
        body.appendChild(el('div.ports-summary', null, d.inputs.length ? d.inputs.map((p) => el('div', null,
            el('code', null, p.name), el('span.type', null, t(p.type)), p.required ? el('span.req', null, ' ' + t('required')) : el('span.muted', null, ' ' + t('optional')),
            p.description ? el('span.muted', null, ' - ' + t(p.description)) : null)) : el('span.muted', null, t('none'))));
        body.appendChild(el('div.editor-label', null, t('Outputs')));
        body.appendChild(el('div.ports-summary', null, d.outputs.map((p) => el('div', null,
            el('code', null, p.name), el('span.type', null, t(p.type)), p.description ? el('span.muted', null, ' - ' + t(p.description)) : null))));
        if (a.checks.length) {
            body.appendChild(el('div.editor-label', null, t('Data it reads')));
            const table = el('div.isp-card.table-card');
            body.appendChild(table);
            window.ISPTable.mount(table, {
                columns: [
                    { key: 'data', label: () => t('Data'), value: (c) => c.requirement.schema + '.' + c.requirement.table, render: (c, td) => { td.appendChild(el('code', null, c.requirement.schema + '.' + c.requirement.table)); } },
                    { key: 'columns', label: () => t('Columns'), value: (c) => c.requirement.columns.join(', ') },
                    { key: 'status', label: () => t('Status'), value: (c) => t(DATA_STATUS[c.status] || c.status), render: (c, td) => {
                        td.appendChild(el('span.isp-chip.' + (c.status === 'AVAILABLE' ? 'ok' : c.status === 'STALE' ? 'warn' : 'err'), null, t(DATA_STATUS[c.status] || c.status)));
                        if (c.problems.length) td.appendChild(el('div.error-text', null, c.problems.map(server).join('; ')));
                    } },
                    { key: 'lastUpdate', label: () => t('Last update'), type: 'date', render: (c, td) => { td.textContent = formatDate(c.lastUpdate); } },
                    { key: 'sourceId', label: () => t('Source'), value: (c) => t(c.sourceId || '') }
                ]
            }).setRows(a.checks);
        }
        const foot = clear($('block-modal-foot'));
        foot.appendChild(el('span.muted', null, b.release
            ? t('Released by {name} on {date} (v{version})', { name: b.release.releasedByName || b.release.releasedBy, date: formatDate(b.release.releasedAt), version: b.release.blockVersion })
            : t('Not released yet.')));
        const button = releaseButton(b, admin);
        if (button) foot.appendChild(button);
        foot.appendChild(el('button.isp-btn.isp-btn-sm', { onclick: closeBlock }, t('Close')));
        $('block-modal').classList.add('open');
    }

    function closeBlock() {
        state.openBlock = null;
        $('block-modal').classList.remove('open');
    }

    async function refreshCatalog() {
        await api.post('/catalog/refresh');
        await loadBlocks();
        renderBlocksView();
        showMessage(t('Catalog read again.'), 'ok');
    }

    // ---------------------------------------------------------------- boot

    function bind() {
        window.addEventListener('isp-screen', (e) => showSection(e.detail.screen));
        window.addEventListener('app-locale', redraw);
        $('crumb-reports').onclick = closeReport;
        $('btn-new-report').onclick = () => openNewReport('blank');
        $('btn-browse-templates').onclick = () => openNewReport(state.readyMade[0] ? state.readyMade[0].id : 'blank');
        $('btn-empty-template').onclick = () => openNewReport(state.readyMade[0] ? state.readyMade[0].id : 'blank');
        $('btn-empty-blank').onclick = () => openNewReport('blank');
        $('btn-create').onclick = (e) => guarded(e.target, createReport);
        $('btn-modal-close').onclick = closeNewReport;
        $('btn-modal-cancel').onclick = closeNewReport;
        $('new-report-modal').addEventListener('click', (e) => { if (e.target.id === 'new-report-modal') closeNewReport(); });
        $('new-report-name').addEventListener('input', () => { state.newReport.nameTouched = true; });
        $('new-report-modal').addEventListener('keydown', (e) => {
            if (e.key === 'Escape') closeNewReport();
            if (e.key === 'Enter' && e.target.tagName === 'INPUT') guarded($('btn-create'), createReport);
        });
        $('report-search').addEventListener('input', (e) => { state.reportQuery = e.target.value; renderReportList(); });
        $('block-search').addEventListener('input', (e) => { state.blockFilter.q = e.target.value; renderBlocksView(); });
        $('btn-block-modal-close').onclick = closeBlock;
        $('block-modal').addEventListener('click', (e) => { if (e.target.id === 'block-modal') closeBlock(); });
        document.addEventListener('keydown', (e) => { if (e.key === 'Escape') closeBlock(); });
        document.querySelectorAll('[data-tab]').forEach((tab) => { tab.onclick = () => showTab(tab.dataset.tab); });
        $('version-select').onchange = (e) => {
            if (!confirmDiscard()) { e.target.value = state.view.version.version; return; }
            selectVersion(Number(e.target.value)).catch(fail);
        };
        $('btn-save').onclick = (e) => guarded(e.target, save);
        $('btn-publish').onclick = (e) => guarded(e.target, publish);
        $('btn-new-draft').onclick = (e) => guarded(e.target, newDraft);
        $('btn-rename').onclick = () => { $('rename-input').value = state.report.name; $('rename-box').classList.toggle('hidden'); };
        $('btn-rename-ok').onclick = (e) => guarded(e.target, rename);
        $('btn-delete').onclick = (e) => guarded(e.target, deleteReport);
        $('btn-preview').onclick = () => runPreview().catch(fail);
        $('btn-preview-pdf').onclick = () => runPreviewPdf().catch(fail);
        $('btn-execute').onclick = () => runExecute().catch(fail);
        $('btn-clear-inputs').onclick = clearRunInputs;
        $('btn-diff').onclick = (e) => guarded(e.target, showDiff);
        $('btn-refresh-catalog').onclick = (e) => guarded(e.target, refreshCatalog);
        templateEditor = window.ReportsTemplateEditor.create($('html-editor'), $('css-editor'), { onChange: markDirty, readOnly: true });
    }

    /** The language changed: draws again what JavaScript drew, keeping what was typed. */
    function redraw() {
        hideMessages();
        shellTexts();
        window.ISPShell.setStatus(state.status[0], t(state.status[1]));
        if (!state.me) return;
        renderReportList();
        $('btn-browse-templates').textContent = t('Browse templates ({n})', { n: state.readyMade.length });
        renderEmptyTemplates();
        if ($('new-report-modal').classList.contains('open')) applyChoice();
        if (state.section === 'blocks') renderBlocksView();
        if (state.openBlock) openBlock(state.openBlock);
        if (!state.report) return;
        const stale = $('validation').classList.contains('stale');
        renderReportHead();
        renderValidation();
        $('validation').classList.toggle('stale', stale);
        refreshVariables();
        renderInputs();
        renderFlow();
        if (state.lastExecution) renderRunDetails(state.lastExecution);
        if (state.history) state.history.refresh();
        if (state.tab === 'versions') renderVersionsTab();
        if (state.tab === 'preview') {
            // The GIS lists load again: keep what was picked.
            state.pickerValues = {};
            state.inputs.filter((i) => i.picker).forEach((i) => { const node = $('run-input-' + i.name); if (node && node.value) state.pickerValues[i.name] = node.value; });
            renderPreviewInputs();
        }
    }

    /** Texts of the app bar the kit does not redraw. */
    function shellTexts() {
        const button = $('theme');
        button.setAttribute('data-label-light', t('Light mode'));
        button.setAttribute('data-label-dark', t('Dark mode'));
        button.title = t(document.documentElement.getAttribute('data-theme') === 'light' ? 'Dark mode' : 'Light mode');
        button.setAttribute('aria-label', button.title);
    }

    async function boot() {
        window.I18N.apply();
        shellTexts();
        // The kit stops the click inside a popover before its own language listener sees it (infinitestack-back#1550).
        document.querySelectorAll('#pop-lang [data-i18n-locale]').forEach((b) => b.addEventListener('click', () => window.I18N.setLocale(b.dataset.i18nLocale)));
        bind();
        try {
            state.me = await api.get('/me');
            if (!state.me.databaseReady) {
                setStatus('err', 'Database not ready');
                showMessage(t('The database is not ready yet: {error}', { error: state.me.databaseError || t('unknown error') }), 'error');
                return;
            }
            await loadBlocks();
            await loadReports();
            await loadReadyMade();
            setStatus('ok', 'Ready');
            showSection('reports');
        } catch (e) {
            setStatus('err', 'Error');
            fail(e);
        }
    }

    document.addEventListener('DOMContentLoaded', boot);
})();
