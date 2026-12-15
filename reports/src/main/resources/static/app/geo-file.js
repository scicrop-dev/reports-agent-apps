/*
 * File button of a geometry input in the run form: reads the polygons of a KMZ, KML or GeoJSON file in
 * the browser and writes them as GeoJSON in the input. The file itself is never sent.
 */
(function () {
    'use strict';

    const { el, clear } = window.ReportsDom;
    const t = window.I18N.t;
    const MAX_FILE_BYTES = 20 * 1024 * 1024;
    const MAX_KML_BYTES = 50 * 1024 * 1024;

    // ---------------------------------------------------------------- KMZ (a ZIP with a KML inside)

    /** The KML of a KMZ: doc.kml, or the first .kml of the archive. */
    async function kmlOfKmz(buffer) {
        const view = new DataView(buffer);
        const broken = () => new Error('The KMZ file is damaged or is not a KMZ.');
        let end = buffer.byteLength - 22;
        while (end >= 0 && view.getUint32(end, true) !== 0x06054b50) end--;
        if (end < 0) throw broken();
        const entries = [];
        try {
            let at = view.getUint32(end + 16, true);
            for (let i = view.getUint16(end + 10, true); i > 0; i--) {
                if (view.getUint32(at, true) !== 0x02014b50) throw broken();
                const nameLength = view.getUint16(at + 28, true);
                entries.push({
                    name: new TextDecoder().decode(new Uint8Array(buffer, at + 46, nameLength)),
                    encrypted: (view.getUint16(at + 8, true) & 1) === 1,
                    method: view.getUint16(at + 10, true),
                    size: view.getUint32(at + 20, true),
                    offset: view.getUint32(at + 42, true)
                });
                at += 46 + nameLength + view.getUint16(at + 30, true) + view.getUint16(at + 32, true);
            }
            const kmls = entries.filter((e) => /\.kml$/i.test(e.name) && !e.name.startsWith('__MACOSX/'));
            const entry = kmls.find((e) => e.name.toLowerCase() === 'doc.kml') || kmls[0];
            if (!entry) throw new Error('The KMZ file has no KML inside.');
            if (entry.encrypted || (entry.method !== 0 && entry.method !== 8)) throw new Error('The KMZ file is protected or uses an unsupported compression.');
            const start = entry.offset + 30 + view.getUint16(entry.offset + 26, true) + view.getUint16(entry.offset + 28, true);
            const data = new Uint8Array(buffer, start, entry.size);
            return entry.method === 0 ? data : await inflate(data);
        } catch (e) {
            throw e instanceof RangeError || e instanceof TypeError ? broken() : e;
        }
    }

    /** Stops at MAX_KML_BYTES: a small archive can expand to gigabytes. */
    async function inflate(data) {
        const reader = new Blob([data]).stream().pipeThrough(new DecompressionStream('deflate-raw')).getReader();
        const chunks = [];
        let size = 0;
        for (;;) {
            const { done, value } = await reader.read();
            if (done) break;
            size += value.length;
            if (size > MAX_KML_BYTES) {
                reader.cancel();
                throw new Error('The KML inside the KMZ is too large.');
            }
            chunks.push(value);
        }
        return new Uint8Array(await new Blob(chunks).arrayBuffer());
    }

    // ---------------------------------------------------------------- KML

    function decode(bytes) {
        const declared = /encoding=["']([\w-]+)["']/.exec(new TextDecoder('latin1').decode(bytes.subarray(0, 200)));
        try {
            return new TextDecoder(declared ? declared[1] : 'utf-8').decode(bytes);
        } catch (e) {
            return new TextDecoder().decode(bytes);
        }
    }

    const all = (node, name) => Array.from(node.getElementsByTagNameNS('*', name));

    /** Positions of a KML node with coordinates ("lon,lat[,alt] ..."), without the altitude. */
    function positions(node) {
        const coordinates = node && all(node, 'coordinates')[0];
        if (!coordinates) return [];
        return coordinates.textContent.trim().split(/\s+/).filter(Boolean).map((p) => p.split(',').slice(0, 2).map(Number));
    }

    const closed = (ring) => ring.length > 3 && ring[0][0] === ring[ring.length - 1][0] && ring[0][1] === ring[ring.length - 1][1];

    function ringOf(node) {
        const ring = positions(node);
        return ring.length > 2 && !closed(ring) ? ring.concat([ring[0]]) : ring;
    }

    /** [{name, geometry}], one per polygon. A closed path counts as a polygon only when the file has none. */
    function polygonsOfKml(text) {
        const doc = new DOMParser().parseFromString(text, 'application/xml');
        if (doc.getElementsByTagName('parsererror').length) throw new Error('The KML is not valid XML.');
        const nameOf = (node) => {
            let placemark = node.parentNode;
            while (placemark && placemark.localName !== 'Placemark') placemark = placemark.parentNode;
            const name = placemark && Array.from(placemark.children).find((c) => c.localName === 'name');
            return name ? name.textContent.trim() : '';
        };
        const polygons = all(doc, 'Polygon').map((node) => ({
            name: nameOf(node),
            rings: [ringOf(all(node, 'outerBoundaryIs')[0])].concat(all(node, 'innerBoundaryIs').flatMap((b) => all(b, 'LinearRing')).map(ringOf).filter((r) => r.length > 3))
        }));
        const found = polygons.length ? polygons
            : all(doc, 'LineString').map((node) => ({ name: nameOf(node), rings: [positions(node)] })).filter((p) => closed(p.rings[0]));
        return found.filter((p) => p.rings[0].length > 3).map((p) => ({ name: p.name, geometry: { type: 'Polygon', coordinates: p.rings } }));
    }

    // ---------------------------------------------------------------- GeoJSON

    function polygonsOfGeoJson(text) {
        let json;
        try { json = JSON.parse(text); } catch (e) { throw new Error('The file is not valid JSON.'); }
        const found = [];
        const visit = (node, name) => {
            if (!node) return;
            if (node.type === 'FeatureCollection') (node.features || []).forEach((f) => visit(f, ''));
            else if (node.type === 'Feature') visit(node.geometry, String((node.properties && (node.properties.name || node.properties.Name)) || ''));
            else if (node.type === 'GeometryCollection') (node.geometries || []).forEach((g) => visit(g, name));
            else if (node.type === 'Polygon' || node.type === 'MultiPolygon') found.push({ name, geometry: { type: node.type, coordinates: node.coordinates } });
        };
        visit(json, '');
        return found;
    }

    // ---------------------------------------------------------------- file to polygons, and the form control

    function inDegrees(coordinates) {
        return typeof coordinates[0] === 'number'
            ? Math.abs(coordinates[0]) <= 180 && Math.abs(coordinates[1]) <= 90
            : Array.isArray(coordinates) && coordinates.length > 0 && coordinates.every(inDegrees);
    }

    async function read(file) {
        if (file.size > MAX_FILE_BYTES) throw new Error('The file is larger than 20 MB.');
        const extension = file.name.toLowerCase().split('.').pop();
        if (!['kmz', 'kml', 'geojson', 'json'].includes(extension)) throw new Error('Choose a KMZ, KML or GeoJSON file.');
        const buffer = await file.arrayBuffer();
        const polygons = extension === 'kmz' ? polygonsOfKml(decode(await kmlOfKmz(buffer)))
            : extension === 'kml' ? polygonsOfKml(decode(new Uint8Array(buffer)))
                : polygonsOfGeoJson(new TextDecoder().decode(buffer));
        if (!polygons.length) throw new Error('The file has no polygon. Points and open lines have no area to analyse.');
        if (!polygons.every((p) => inDegrees(p.geometry.coordinates))) throw new Error('The coordinates must be longitude/latitude in degrees.');
        return polygons;
    }

    /** File button for a geometry textarea; with several polygons, a list to keep all or only one. */
    function control(textarea) {
        const note = el('div.hint', { role: 'status' }, t('KMZ, KML or GeoJSON file, or paste the GeoJSON above.'));
        const choice = el('select.isp-input.hidden', { 'aria-label': t('Polygon of the file') });
        const input = el('input', { type: 'file', accept: '.kmz,.kml,.geojson,.json', 'aria-label': t('KMZ, KML or GeoJSON file') });
        let reading = 0;
        input.onchange = async () => {
            const turn = ++reading;
            const file = input.files[0];
            // The previous polygon must not run under the name of the new file.
            textarea.value = '';
            choice.classList.add('hidden');
            note.textContent = file ? t('Reading {name}...', { name: file.name }) : t('No file chosen.');
            if (!file) return;
            let polygons;
            try {
                polygons = await read(file);
            } catch (e) {
                if (turn === reading) note.textContent = file.name + ': ' + t(e.message || 'the file could not be read.');
                return;
            }
            if (turn !== reading) return;
            const use = () => {
                const picked = choice.value === '' ? polygons : [polygons[Number(choice.value)]];
                textarea.value = JSON.stringify(picked.length === 1 ? picked[0].geometry
                    : { type: 'GeometryCollection', geometries: picked.map((p) => p.geometry) });
                note.textContent = file.name + ': ' + (picked.length === 1 ? t('1 polygon loaded.')
                    : t('{n} polygons, used together as one area. Pick one if the file has more than the property.', { n: picked.length }));
            };
            clear(choice);
            choice.appendChild(el('option', { value: '' }, t('All {n} polygons', { n: polygons.length })));
            polygons.forEach((p, i) => choice.appendChild(el('option', { value: String(i) }, (i + 1) + '. ' + (p.name || t('unnamed')))));
            choice.value = '';
            choice.onchange = use;
            choice.classList.toggle('hidden', polygons.length === 1);
            use();
        };
        return el('div', null, input, choice, note);
    }

    window.ReportsGeoFile = { read, control };
})();
