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
        tab: 'inputs',
        lastExecution: null
    };

    let templateEditor = null;

    // ---------------------------------------------------------------- status and messages

    function setStatus(text, ready) {
        $('status-text').textContent = text;
        $('status-dot').classList.toggle('ready', !!ready);
    }

    function showMessage(text, kind, details) {
        const box = clear($('message'));
        box.className = 'message ' + (kind || 'info');
        box.appendChild(el('div', null, text));
        if (details && details.length) box.appendChild(el('ul', null, details.map((d) => el('li', null, d))));
        box.appendChild(el('button.icon', { onclick: () => { box.className = 'message hidden'; } }, 'Close'));
    }

    function fail(error) {
        showMessage(error.message || String(error), 'error', error.details);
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
        showMessage('There are unsaved changes. Click again to discard them, or save first.', 'warn');
        return false;
    }

    // ---------------------------------------------------------------- navigation

    function showSection(name) {
        // A message belongs to the screen it was shown on.
        if (name === 'blocks') $('message').className = 'message hidden';
        ['reports', 'blocks'].forEach((s) => {
            $('nav-' + s).classList.toggle('active', s === name);
            $('side-' + s).classList.toggle('hidden', s !== name);
        });
        $('view-blocks').classList.toggle('hidden', name !== 'blocks');
        $('view-report').classList.toggle('hidden', name !== 'reports' || !state.report);
        $('view-empty').classList.toggle('hidden', name !== 'reports' || !!state.report);
        if (name === 'blocks') loadBlocks().then(renderBlocksView).catch(fail);
    }

    function showTab(name) {
        state.tab = name;
        document.querySelectorAll('.tab').forEach((t) => t.classList.toggle('active', t.dataset.tab === name));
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
            list.appendChild(el('div.side-empty', null, 'No report yet.', el('br'), 'Use "New report" to start blank or from a template.'));
            return;
        }
        if (!reports.length) {
            list.appendChild(el('div.side-empty', null, 'No report matches "' + state.reportQuery.trim() + '".'));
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
                        r.publishedVersion ? 'Published v' + r.publishedVersion : 'Draft',
                        el('span', null, '-'), timeAgo(r.updatedAt),
                        mine ? null : el('span', null, '- ' + (r.ownerName || r.ownerId))))));
        });
    }

    /** "5 min ago", "3 h ago", "2 d ago", or the date. */
    function timeAgo(value) {
        const t = new Date(value).getTime();
        if (isNaN(t)) return '';
        const s = Math.max(0, (Date.now() - t) / 1000);
        if (s < 60) return 'just now';
        if (s < 3600) return Math.round(s / 60) + ' min ago';
        if (s < 86400) return Math.round(s / 3600) + ' h ago';
        if (s < 86400 * 30) return Math.round(s / 86400) + ' d ago';
        return new Date(t).toLocaleDateString();
    }

    // ---------------------------------------------------------------- new report dialog (blank or from a template)

    async function loadReadyMade() {
        state.readyMade = await api.get('/ready-made');
        $('btn-browse-templates').textContent = 'Browse templates (' + state.readyMade.length + ')';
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
        if (!state.newReport.nameTouched) $('new-report-name').value = template ? template.name : '';
        $('new-report-description').placeholder = template ? template.description || '' : 'What is this report for?';
        renderTemplatePicker();
        const note = clear($('template-note'));
        if (template) note.appendChild(templateDetail(template));
        $('modal-hint').textContent = template
            ? 'You get your own copy of the template: change it as you like.'
            : 'You will add inputs, blocks and the template yourself.';
    }

    function renderTemplatePicker() {
        const box = clear($('template-picker'));
        box.appendChild(el('button.template-card.blank' + (state.newReport.choice === 'blank' ? '.selected' : ''), {
            type: 'button', onclick: () => choose('blank')
        },
            el('div.template-name', null, 'Blank report'),
            el('div.template-desc', null, 'An empty report: you add the inputs, connect the blocks in the Flow and write the template.')));
        state.readyMade.forEach((r) => box.appendChild(templateCard(r, state.newReport.choice === r.id, () => choose(r.id))));
    }

    function templateCard(r, selected, onclick) {
        const missing = r.blocks.filter((b) => !b.usable).length;
        return el('button.template-card' + (selected ? '.selected' : ''), { type: 'button', onclick },
            el('div.template-top', null, el('div.template-name', null, r.name), r.category ? el('span.chip', null, r.category) : null),
            r.description ? el('div.template-desc', null, r.description) : null,
            el('div.template-foot', null,
                el('span', null, r.inputs.length ? 'Asks for: ' + r.inputs.filter((i) => i.required).map((i) => i.label || i.name).join(', ') : 'No input'),
                missing
                    ? el('span.readiness.warn', { title: r.blocks.filter((b) => !b.usable).map((b) => b.id + ': ' + b.problem).join('\n') },
                        missing + ' block(s) missing')
                    : el('span.readiness.ok', null, 'Ready to run')));
    }

    function templateDetail(r) {
        const missing = r.blocks.filter((b) => !b.usable);
        return el('div.template-detail', null,
            el('div', null, 'Blocks used: ', r.blocks.map((b) => el('span.chip.' + (b.usable ? 'ok' : 'error'),
                { title: b.usable ? 'Usable' : b.problem }, b.id))),
            missing.length ? el('div.template-warn', null, state.me && state.me.admin
                ? 'Some blocks are not available yet. You can create the report now; it runs once you release them on the Blocks screen.'
                : 'Some blocks are not available yet. You can create the report now; it runs once an admin releases them.') : null);
    }

    async function createReport() {
        const template = chosenTemplate();
        const name = $('new-report-name').value.trim();
        const description = $('new-report-description').value.trim() || null;
        if (!template && !name) {
            $('new-report-name').focus();
            return showMessage('Give the report a name.', 'warn');
        }
        const report = template
            ? await api.post('/ready-made/' + template.id + '/instantiate', { name: name || null, description })
            : await api.post('/reports', { name, description });
        closeNewReport();
        await loadReports();
        await selectReport(report.id);
        if (template) {
            showMessage(template.runnable
                ? 'Report created from "' + template.name + '". Fill the inputs on the Preview tab to run it.'
                : 'Report created from "' + template.name + '". It runs once the missing blocks are released.',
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
        $('report-name').textContent = r.name;
        $('report-meta').textContent = (r.description ? r.description + ' - ' : '') + 'owner ' + (r.ownerName || r.ownerId)
            + (r.readyMadeId ? ' - from ready-made ' + r.readyMadeId + ' v' + r.readyMadeVersion : '')
            + ' - updated ' + formatDate(r.updatedAt);
        const select = clear($('version-select'));
        state.versions.forEach((v) => select.appendChild(el('option', { value: v.version },
            'v' + v.version + ' - ' + (v.status === 'DRAFT' ? 'draft' : 'published'))));
        select.value = state.view.version.version;
        const draft = isDraft();
        const editable = canEdit();
        $('version-status').textContent = draft ? 'DRAFT' : 'PUBLISHED';
        $('version-status').className = 'chip ' + (draft ? 'warn' : 'ok');
        $('btn-save').classList.toggle('hidden', !draft || !editable);
        $('btn-publish').classList.toggle('hidden', !draft || !editable);
        const hasDraft = state.versions.some((v) => v.status === 'DRAFT');
        $('btn-new-draft').classList.toggle('hidden', hasDraft || !editable);
        $('btn-rename').classList.toggle('hidden', !editable);
        $('btn-delete').classList.toggle('hidden', !editable);
        $('readonly-note').classList.toggle('hidden', draft && editable);
        $('readonly-note').textContent = !editable ? 'Only the owner or an admin can change this report.'
            : 'Published versions are frozen. Create a new draft to change it.';
        templateEditor.setReadOnly(!draft || !editable);
    }

    function renderValidation() {
        const box = clear($('validation'));
        box.classList.remove('stale');
        const v = state.view.validation;
        const groups = [['Inputs', v.inputs], ['Flow', v.flow], ['Template', v.template], ['Page', v.page], ['Blocks', v.blocks]];
        const total = groups.reduce((n, g) => n + g[1].length, 0);
        if (!total) {
            box.appendChild(el('div.valid', null, el('span.dot.ready'), ' Ready to run'));
            return;
        }
        const details = el('details', null, el('summary', null, total + (total === 1 ? ' problem' : ' problems') + ' to solve before running or publishing'));
        groups.filter((g) => g[1].length).forEach(([name, problems]) => {
            details.appendChild(el('div.problem-group', null, el('strong', null, name), el('ul', null, problems.map((p) => el('li', null, p)))));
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
        const list = state.inputs.filter((i) => i.name).map((i) => ({ path: 'inputs.' + i.name, type: i.type, source: 'report input' }));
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
        if (!list.length) box.appendChild(el('div.muted', null, 'Add inputs and nodes to get variables.'));
        list.forEach((v) => box.appendChild(el('button.variable', {
            title: 'From ' + v.source + '. Click to insert.',
            onclick: () => { if (isDraft() && canEdit()) templateEditor.insertVariable(v.path); }
        }, el('code', null, '{{' + v.path + '}}'), el('span.type', null, v.type))));
    }

    // ---------------------------------------------------------------- inputs tab

    function renderInputs() {
        const box = clear($('inputs-editor'));
        const disabled = !isDraft() || !canEdit();
        if (!state.inputs.length) box.appendChild(el('div.placeholder.small', null, 'No input. Inputs are what people type when they run the report, e.g. propertyId.'));
        state.inputs.forEach((input, index) => {
            box.appendChild(el('div.input-row', null,
                el('input', { value: input.name || '', placeholder: 'name', disabled, oninput: (e) => { input.name = e.target.value.trim(); markDirty(); } }),
                typeSelect(input, disabled),
                pickerSelect(input, disabled),
                el('input', { value: input.label || '', placeholder: 'label shown in the form', disabled, oninput: (e) => { input.label = e.target.value; markDirty(); } }),
                el('label.check', null, el('input', { type: 'checkbox', checked: input.required, disabled, onchange: (e) => { input.required = e.target.checked; markDirty(); } }), ' required'),
                disabled ? null : el('button.icon.danger', { onclick: () => { state.inputs.splice(index, 1); markDirty(); renderInputs(); renderFlow(); } }, 'Remove')));
        });
        if (!disabled) {
            box.appendChild(el('button.btn-secondary', {
                onclick: () => { state.inputs.push({ name: '', type: 'string', required: true, label: '' }); markDirty(); renderInputs(); }
            }, 'Add input'));
        }
    }

    function typeSelect(input, disabled) {
        const select = el('select', { disabled, onchange: (e) => { input.type = e.target.value; markDirty(); renderFlow(); } },
            TYPES.map((t) => el('option', { value: t }, t)));
        select.value = input.type || 'string';
        return select;
    }

    function pickerSelect(input, disabled) {
        const select = el('select', {
            disabled,
            title: 'How the run form asks for this input: typed, or picked from the GIS datasets of the Data Library',
            onchange: (e) => { input.picker = e.target.value || null; markDirty(); }
        }, PICKERS.map(([value, label]) => el('option', { value }, label)));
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
        showMessage('Draft v' + number + ' saved.', 'ok');
    }

    async function publish() {
        if (state.dirty) await save();
        const number = state.view.version.version;
        await api.post('/reports/' + state.report.id + '/versions/' + number + '/publish');
        await loadReports();
        await selectReport(state.report.id, number);
        showMessage('Version ' + number + ' published.', 'ok');
    }

    async function newDraft() {
        const draft = await api.post('/reports/' + state.report.id + '/versions');
        await selectReport(state.report.id, draft.version);
        showMessage('Draft v' + draft.version + ' created from the latest version.', 'ok');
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
            $('btn-delete').textContent = 'Click to confirm';
            setTimeout(() => { $('btn-delete').classList.remove('armed'); $('btn-delete').textContent = 'Delete'; }, 4000);
            return;
        }
        await api.del('/reports/' + state.report.id);
        state.report = null;
        clearRun();
        state.dirty = false;
        await loadReports();
        showSection('reports');
        showMessage('Report deleted. Its executions remain in the history.', 'ok');
    }

    // ---------------------------------------------------------------- preview and execution

    function renderPreviewInputs() {
        // Coming back to the tab must not lose what was typed or loaded from a file (same report only).
        const kept = state.runInputsReport === state.report.id ? runInputs(true) : {};
        state.runInputsReport = state.report.id;
        const box = clear($('run-inputs'));
        const inputs = state.inputs.filter((i) => i.name);
        if (!inputs.length) box.appendChild(el('div.muted', null, 'This report has no inputs.'));
        inputs.forEach((input) => {
            const id = 'run-input-' + input.name;
            if (input.picker === 'gis-dataset' || input.picker === 'gis-feature') {
                const field = el('select', { id }, el('option', { value: '' }, '-'));
                if (input.picker === 'gis-dataset') field.onchange = () => loadGisFeatures(field.value);
                box.appendChild(el('div.field', null, el('label', { for: id }, (input.label || input.name) + (input.required ? ' *' : '')), field));
                return;
            }
            const field = input.type === 'boolean'
                ? el('select', { id }, el('option', { value: '' }, '-'), el('option', { value: 'true' }, 'true'), el('option', { value: 'false' }, 'false'))
                : STRUCTURED.includes(input.type)
                    ? el('textarea', { id, rows: 3, placeholder: 'JSON' })
                    : el('input', { id, type: input.type === 'date' ? 'date' : 'text', placeholder: input.type });
            if (kept[input.name] != null) field.value = kept[input.name];
            box.appendChild(el('div.field', null, el('label', { for: id }, (input.label || input.name) + (input.required ? ' *' : '')), field,
                input.type === 'geometry' ? window.ReportsGeoFile.control(field) : null));
        });
        loadGisDatasets(inputs);
        $('run-version-note').textContent = state.dirty
            ? 'Unsaved changes are saved before the preview runs.'
            : 'Runs version ' + state.view.version.version + '.';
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
            select.appendChild(el('option', { value: '' }, result.available ? '-' : '- (no GIS data in the Data Library)'));
            result.datasets.forEach((d) => select.appendChild(el('option', { value: String(d.id), disabled: !d.polygonCount },
                d.name + (d.category ? ' · ' + d.category : '') + ' (' + d.polygonCount + ' polygon' + (d.polygonCount === 1 ? '' : 's') + ')')));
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
            select.appendChild(el('option', { value: '' }, dataset ? '- (all polygons of the dataset)' : '-'));
            features.forEach((f) => select.appendChild(el('option', { value: String(f.id), disabled: !f.polygon },
                f.label + (f.areaHa != null ? ' (' + f.areaHa + ' ha)' : ' (' + f.geometryType.toLowerCase() + ')'))));
            if (truncated) select.appendChild(el('option', { value: '', disabled: true }, 'only the first features are listed'));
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
                ? 'Execution #' + execution.id + ' stored. Some sections are still being processed: the report completes by itself, you can leave this page.'
                : 'Execution #' + execution.id + ' stored (' + execution.status + ').', hasResult(execution) ? 'ok' : 'error');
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

    function statusChip(status) {
        return 'span.chip.' + (status === 'COMPLETED' ? 'ok' : status === 'WAITING' ? 'warn' : 'error');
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
                    showMessage('Execution #' + now.id + ' is complete.', 'ok');
                    return;
                }
            } catch (e) { /* offline for a moment: try again */ }
            if (shown()) watchWaiting(execution);
        }, 30000);
    }

    /** Status, error, one row per Block, and the report in a sandboxed frame (no scripts, no origin). */
    function renderRun(execution, html) {
        state.lastExecution = execution;
        watchWaiting(execution);
        renderFlow();
        const box = clear($('run-result'));
        box.appendChild(executionSummary(execution));
        box.appendChild(blockRunsTable(execution.blocks || []));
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
            el(statusChip(execution.status), null, execution.status),
            el('span.muted', null, (execution.id ? '#' + execution.id + ' - ' : 'preview - ') + 'v' + execution.reportVersion
                + ' - ' + (execution.durationMs == null ? '-' : execution.durationMs + ' ms')));
        if (execution.error) {
            summary.appendChild(el('div.run-error', null,
                el('strong', null, execution.error.message),
                execution.error.stage ? el('span.muted', null, ' (' + execution.error.stage + ')') : null,
                el('ul', null, (execution.error.details || []).map((d) => el('li', null, d)))));
        }
        return summary;
    }

    function blockRunsTable(blocks) {
        if (!blocks.length) return el('div');
        return el('table.table', null,
            el('thead', null, el('tr', null, ['Node', 'Block', 'Status', 'Time', 'Outputs'].map((h) => el('th', null, h)))),
            el('tbody', null, blocks.map((b) => el('tr', null,
                el('td', null, b.nodeId),
                el('td', null, b.blockId + ' ' + b.blockVersion),
                el('td', null, el('span.chip.' + (b.status === 'COMPLETED' ? 'ok' : b.status === 'SKIPPED' ? 'muted' : 'error'), null, b.status)),
                el('td', null, b.durationMs + ' ms'),
                el('td', null, b.error ? el('span.error-text', null, b.error) : el('code.json', null, shortJson(b.outputs)))))));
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
        const box = clear($('executions'));
        if (!list.length) {
            box.appendChild(el('div.placeholder.small', null, 'No stored execution yet. Use Execute in the Preview tab.'));
            return;
        }
        box.appendChild(el('table.table', null,
            el('thead', null, el('tr', null, ['#', 'Version', 'Status', 'By', 'When', 'Time', ''].map((h) => el('th', null, h)))),
            el('tbody', null, list.map((e) => el('tr', null,
                el('td', null, String(e.id), e.rerunOf ? el('span.muted', null, ' (re-run of #' + e.rerunOf + ')') : null),
                el('td', null, 'v' + e.reportVersion),
                el('td', null, el(statusChip(e.status), null, e.status)),
                el('td', null, e.startedBy || '-'),
                el('td', null, formatDate(e.createdAt)),
                el('td', null, e.durationMs == null ? '-' : e.durationMs + ' ms'),
                el('td.actions', null,
                    el('button.icon', { onclick: () => showExecution(e.id).catch(fail) }, 'Details'),
                    e.status === 'WAITING' ? el('button.icon', { disabled: true, title: 'Available once the execution completes' }, 'PDF') : null,
                    e.status === 'WAITING' ? el('button.icon', { disabled: true, title: 'Available once the execution completes' }, 'Evidence') : null,
                    e.status === 'COMPLETED' ? el('button.icon', { onclick: () => api.download('GET', '/executions/' + e.id + '/result?format=pdf', undefined, slug(state.report.name) + '-' + e.id + '.pdf').catch(fail) }, 'PDF') : null,
                    e.status === 'COMPLETED' ? el('button.icon', { title: 'Maps, images and tables as separate files, with source and dates', onclick: () => api.download('GET', '/executions/' + e.id + '/evidence', undefined, slug(state.report.name) + '-' + e.id + '-evidencias.zip').catch(fail) }, 'Evidence') : null,
                    el('button.icon', { onclick: (ev) => guarded(ev.target, () => rerun(e.id)) }, 'Re-run')))))));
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
        const notes = result.warnings.slice();
        notes.unshift(result.identicalValues ? 'Every block produced the same outputs as in #' + id + '.'
            : 'The outputs differ from #' + id + ' (or one of the runs failed).');
        showMessage('Re-run #' + result.execution.id + ' of #' + id + ': ' + result.execution.status,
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
            el('span.chip.' + (v.status === 'DRAFT' ? 'warn' : 'ok'), null, 'v' + v.version + ' ' + v.status.toLowerCase()),
            el('span.muted', null, ' created ' + formatDate(v.createdAt) + (v.publishedAt ? ', published ' + formatDate(v.publishedAt) : '')))));
        clear($('diff-output'));
    }

    async function showDiff() {
        const diff = await api.get('/reports/' + state.report.id + '/versions/' + $('diff-from').value + '/diff/' + $('diff-to').value);
        const box = clear($('diff-output'));
        diff.parts.forEach((part) => {
            const lines = el('pre.diff');
            part.lines.forEach((line) => lines.appendChild(el('div.diff-' + line.op.toLowerCase(), null,
                (line.op === 'ADDED' ? '+ ' : line.op === 'REMOVED' ? '- ' : '  ') + line.text)));
            box.appendChild(el('details', { open: part.changed },
                el('summary', null, part.name, ' ', el('span.chip.' + (part.changed ? 'warn' : 'ok'), null, part.changed ? 'changed' : 'same')),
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
     * in the catalog, nobody released it yet) or missing data (cannot be released, or lost its data).
     */
    function blockState(b) {
        if (b.usable) return 'released';
        if (b.availability.status === 'AVAILABLE' && !b.release) return 'to-release';
        return 'missing';
    }

    const BLOCK_STATES = {
        released: { label: 'Released', hint: 'in use: anyone can add it to a flow' },
        'to-release': { label: 'Ready to release', hint: 'its data is in the catalog; an admin can turn it on' },
        missing: { label: 'Missing data', hint: 'its data is not in the catalog yet' }
    };

    const BLOCK_FILTERS = [
        { id: 'all', label: 'All', test: () => true },
        { id: 'released', label: 'Released', test: (b) => blockState(b) === 'released' },
        { id: 'to-release', label: 'Ready to release', admin: true, test: (b) => blockState(b) === 'to-release' },
        { id: 'missing', label: 'Missing data', admin: true, test: (b) => blockState(b) === 'missing' }
    ];

    function categoryOf(b) {
        return (b.docs && b.docs.category) || 'Other';
    }

    function blockMatches(b, ignore) {
        const f = state.blockFilter;
        const filter = BLOCK_FILTERS.find((x) => x.id === f.status) || BLOCK_FILTERS[0];
        if (ignore !== 'status' && !filter.test(b)) return false;
        if (ignore !== 'category' && f.category && categoryOf(b) !== f.category) return false;
        const q = f.q.trim().toLowerCase();
        if (q) {
            const d = b.definition;
            const text = (d.id + ' ' + d.name + ' ' + (d.description || '') + ' ' + ((b.docs && b.docs.summary) || '')).toLowerCase();
            if (!text.includes(q)) return false;
        }
        return true;
    }

    function setBlockFilter(status) {
        state.blockFilter.status = status;
        renderBlocksView();
    }

    /** Sidebar of the Blocks screen: state filters and sources, each with how many blocks it would show. */
    function renderBlockFilters() {
        const admin = state.me && state.me.admin;
        const filters = clear($('block-filters'));
        BLOCK_FILTERS.filter((f) => admin || !f.admin).forEach((f) => {
            const n = state.blocks.filter((b) => f.test(b) && blockMatches(b, 'status')).length;
            filters.appendChild(el('button.filter-item' + (state.blockFilter.status === f.id ? '.active' : ''), {
                onclick: () => setBlockFilter(f.id)
            }, el('span', null, f.label), el('span.count', null, String(n))));
        });
        const categories = clear($('block-categories'));
        const names = [...new Set(state.blocks.map(categoryOf))].sort();
        [null].concat(names).forEach((c) => {
            const n = state.blocks.filter((b) => (!c || categoryOf(b) === c) && blockMatches(b, 'category')).length;
            categories.appendChild(el('button.filter-item' + (state.blockFilter.category === c ? '.active' : ''), {
                onclick: () => { state.blockFilter.category = c; renderBlocksView(); }
            }, el('span', null, c || 'All sources'), el('span.count', null, String(n))));
        });
    }

    /** The counters on top are filters too: click "Ready to release" to see what is left to turn on. */
    function renderBlockStats(admin) {
        const box = clear($('block-stats'));
        box.classList.toggle('hidden', !admin);
        if (!admin) return;
        const count = (id) => state.blocks.filter((b) => (id === 'all' || blockState(b) === id) && blockMatches(b, 'status')).length;
        [['all', 'All blocks'], ['released', 'Released'], ['to-release', 'Ready to release'], ['missing', 'Missing data']].forEach(([id, label]) => {
            box.appendChild(el('button.stat.' + id + (state.blockFilter.status === id ? '.active' : ''), {
                type: 'button', title: BLOCK_STATES[id] ? BLOCK_STATES[id].hint : 'every block of the app',
                onclick: () => setBlockFilter(state.blockFilter.status === id ? 'all' : id)
            }, el('div.stat-value', null, String(count(id))), el('div.stat-label', null, label)));
        });
    }

    function renderBlocksView() {
        const box = clear($('blocks'));
        const admin = state.me && state.me.admin;
        $('blocks-intro').textContent = admin
            ? 'Turn on (release) a block once its data is in the catalog; from then on everyone can use it in a flow. Click a card for the details.'
            : 'The blocks you can use in your flows. Click a card for the details.';
        $('catalog-actions').classList.toggle('hidden', !admin);
        renderBlockFilters();
        renderBlockStats(admin);

        const toRelease = state.blocks.filter((b) => blockState(b) === 'to-release' && blockMatches(b, 'status'));
        const releaseAll = $('btn-release-all');
        releaseAll.classList.toggle('hidden', !admin || !toRelease.length);
        releaseAll.textContent = 'Release all ready (' + toRelease.length + ')';
        releaseAll.onclick = (e) => guarded(e.target, () => releaseBlocks(toRelease));

        if (!state.blocks.length) {
            box.appendChild(el('div.placeholder', null, admin ? 'The app has no block yet.' : 'No block is available yet.'));
            return;
        }
        const shown = state.blocks.filter((b) => blockMatches(b));
        if (!shown.length) {
            box.appendChild(el('div.placeholder', null, state.blockFilter.status === 'to-release'
                ? 'Nothing left to release: every block with data is already on.' : 'No block matches the filters.'));
        }
        const groups = {};
        shown.forEach((b) => { (groups[categoryOf(b)] = groups[categoryOf(b)] || []).push(b); });
        Object.keys(groups).sort().forEach((category) => {
            box.appendChild(el('div.block-group', null, category, el('span.count', null, String(groups[category].length))));
            box.appendChild(el('div.block-grid', null, groups[category].map((b) => blockTile(b, admin))));
        });
        const origin = state.blocks[0].availability.catalogOrigin;
        $('catalog-origin').textContent = 'Read from: ' + origin + (state.blocks[0].availability.catalogError ? ' - ' + state.blocks[0].availability.catalogError : '');
    }

    async function releaseBlocks(blocks) {
        const failed = [];
        for (const b of blocks) {
            try {
                await api.post('/blocks/' + b.definition.id + '/release');
            } catch (e) {
                failed.push(b.definition.id + ': ' + e.message);
            }
        }
        await loadBlocks();
        renderBlocksView();
        if (failed.length) showMessage('Some blocks could not be released.', 'warn', failed);
        else showMessage(blocks.length + ' block(s) released.', 'ok');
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
            return el('button.btn-secondary', { onclick: (e) => { stop(e); guarded(e.target, () => toggleRelease(b)); } }, 'Revoke');
        }
        return el('button.btn', {
            disabled: b.availability.status !== 'AVAILABLE',
            title: b.availability.status !== 'AVAILABLE' ? 'Its data is not in the catalog yet' : 'Turn it on for everyone',
            onclick: (e) => { stop(e); guarded(e.target, () => toggleRelease(b)); }
        }, 'Release');
    }

    function blockTile(b, admin) {
        const d = b.definition;
        const st = blockState(b);
        return el('div.block-tile.' + st, { tabindex: '0', role: 'button', onclick: () => openBlock(b),
            onkeydown: (e) => { if (e.key === 'Enter') openBlock(b); } },
            el('div.tile-top', null, el('span.chip', null, categoryOf(b)), el('span.list-meta', null, 'v' + d.version)),
            el('div.tile-name', null, d.name),
            el('div.tile-summary', null, (b.docs && b.docs.summary) || d.description || ''),
            el('div.tile-ports', null, 'Needs ',
                d.inputs.filter((p) => p.required).map((p) => el('code', { title: p.description || '' }, p.name + ' ')),
                d.inputs.some((p) => p.required) ? null : 'nothing', ' - gives ', String(d.outputs.length), ' output(s)'),
            el('div.tile-foot', null,
                el('span.state-badge.' + st, { title: BLOCK_STATES[st].hint }, admin ? BLOCK_STATES[st].label : 'Ready to use'),
                releaseButton(b, admin)));
    }

    /** Everything about a block: what it does, its ports, the data it reads and who released it. */
    function openBlock(b) {
        const admin = state.me && state.me.admin;
        const d = b.definition;
        const a = b.availability;
        const st = blockState(b);
        $('block-modal-title').textContent = d.name;
        const body = clear($('block-modal-body'));
        body.appendChild(el('div.block-detail-meta', null,
            el('span.state-badge.' + st, null, admin ? BLOCK_STATES[st].label : 'Ready to use'),
            el('span.muted', null, BLOCK_STATES[st].hint),
            el('span.chip', null, categoryOf(b)), el('code', null, d.id + ' ' + d.version)));
        if (window.ReportsFlowGraph) body.appendChild(window.ReportsFlowGraph.docsPanel(b, 'node'));
        body.appendChild(el('div.editor-label', null, 'Inputs'));
        body.appendChild(el('div.ports-summary', null, d.inputs.length ? d.inputs.map((p) => el('div', null,
            el('code', null, p.name), el('span.type', null, p.type), p.required ? el('span.req', null, ' required') : el('span.muted', null, ' optional'),
            p.description ? el('span.muted', null, ' - ' + p.description) : null)) : el('span.muted', null, 'none')));
        body.appendChild(el('div.editor-label', null, 'Outputs'));
        body.appendChild(el('div.ports-summary', null, d.outputs.map((p) => el('div', null,
            el('code', null, p.name), el('span.type', null, p.type), p.description ? el('span.muted', null, ' - ' + p.description) : null))));
        if (a.checks.length) {
            body.appendChild(el('div.editor-label', null, 'Data it reads'));
            body.appendChild(el('table.table.compact', null,
                el('thead', null, el('tr', null, ['Data', 'Columns', 'Status', 'Last update', 'Source'].map((h) => el('th', null, h)))),
                el('tbody', null, a.checks.map((c) => el('tr', null,
                    el('td', null, el('code', null, c.requirement.schema + '.' + c.requirement.table)),
                    el('td', null, c.requirement.columns.join(', ')),
                    el('td', null, el('span.chip.' + (c.status === 'AVAILABLE' ? 'ok' : c.status === 'STALE' ? 'warn' : 'error'), null, c.status),
                        c.problems.length ? el('div.error-text', null, c.problems.join('; ')) : null),
                    el('td', null, c.lastUpdate || '-'),
                    el('td', null, c.sourceId || '-'))))));
        }
        const foot = clear($('block-modal-foot'));
        foot.appendChild(el('span.muted', null, b.release
            ? 'Released by ' + (b.release.releasedByName || b.release.releasedBy) + ' on ' + formatDate(b.release.releasedAt) + ' (v' + b.release.blockVersion + ')'
            : 'Not released yet.'));
        const button = releaseButton(b, admin);
        if (button) foot.appendChild(button);
        foot.appendChild(el('button.btn-secondary', { onclick: closeBlock }, 'Close'));
        $('block-modal').classList.add('open');
    }

    function closeBlock() {
        $('block-modal').classList.remove('open');
    }

    async function refreshCatalog() {
        await api.post('/catalog/refresh');
        await loadBlocks();
        renderBlocksView();
        showMessage('Catalog read again.', 'ok');
    }

    // ---------------------------------------------------------------- boot

    function bind() {
        $('nav-reports').onclick = () => showSection('reports');
        $('nav-blocks').onclick = () => { if (confirmDiscard()) showSection('blocks'); };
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
        document.querySelectorAll('.tab').forEach((t) => { t.onclick = () => showTab(t.dataset.tab); });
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

    async function boot() {
        bind();
        try {
            state.me = await api.get('/me');
            $('user-badge').textContent = (state.me.username || state.me.id) + ' - ' + state.me.role;
            if (!state.me.databaseReady) {
                setStatus('database not ready', false);
                showMessage('The database is not ready yet: ' + (state.me.databaseError || 'unknown error'), 'error');
                return;
            }
            await loadBlocks();
            await loadReports();
            await loadReadyMade();
            setStatus('ready', true);
            showSection('reports');
        } catch (e) {
            setStatus('error', false);
            fail(e);
        }
    }

    document.addEventListener('DOMContentLoaded', boot);
})();
