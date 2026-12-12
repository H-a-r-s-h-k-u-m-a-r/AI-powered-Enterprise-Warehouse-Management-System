"""Build the branded technical package from editable sources and reviewed evidence."""

import argparse
import json
import re
import shutil
import sys
from collections import Counter
from copy import deepcopy
from pathlib import Path
from xml.sax.saxutils import escape

from reportlab.graphics import renderSVG
from reportlab.graphics.shapes import Drawing, Line, Polygon, Rect, String
from reportlab.platypus import KeepTogether, PageBreak, Paragraph, Spacer
from reportlab.platypus.tableofcontents import TableOfContents

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / 'docs/operational-manuals'))
from build import (BLUE, INK, LINE, PALE, STYLES, WIDTH, ParagraphStyle, REGULAR, BOLD,
                   Section, document, header_footer, image_block, para)

SYSTEM = [
    ['Browser / React', 'Public HTTPS / ngrok', 'Caddy / same origin'],
    ['Keycloak / OIDC', 'Spring Boot / WMS', 'FastAPI / loopback'],
    ['Identity DB', 'PostgreSQL V79', 'Gemini / optional'],
]
SYSTEM_EDGES = [
    ('Browser / React', 'Public HTTPS / ngrok'), ('Public HTTPS / ngrok', 'Caddy / same origin'),
    ('Caddy / same origin', 'Spring Boot / WMS'), ('Caddy / same origin', 'Keycloak / OIDC'),
    ('Spring Boot / WMS', 'Keycloak / OIDC'), ('Spring Boot / WMS', 'FastAPI / loopback'),
    ('Keycloak / OIDC', 'Identity DB'), ('Spring Boot / WMS', 'PostgreSQL V79'),
    ('FastAPI / loopback', 'Gemini / optional'),
]
DELIVERY = [
    ['GitHub / main', 'Actions / regression', 'Images / Trivy'],
    ['Code + migrations', 'Seeded upgrade / Edge', 'Approval / GHCR'],
    ['Windows demo', 'PostgreSQL copies', 'Release bundle'],
]
DELIVERY_EDGES = [
    ('GitHub / main', 'Actions / regression'), ('Actions / regression', 'Images / Trivy'),
    ('GitHub / main', 'Code + migrations'), ('Actions / regression', 'Seeded upgrade / Edge'),
    ('Images / Trivy', 'Approval / GHCR'), ('Approval / GHCR', 'Release bundle'),
    ('Code + migrations', 'Windows demo'), ('Seeded upgrade / Edge', 'PostgreSQL copies'),
]
LIFECYCLE = [
    ['Scope / master data', 'PO / ASN', 'Receive / inspect'],
    ['Release / allocate', 'Order / wave plan', 'Put away / ledger'],
    ['Pick / stage', 'Load / confirm', 'Dispatch / reconcile'],
]
LIFECYCLE_EDGES = [
    ('Scope / master data', 'PO / ASN'), ('PO / ASN', 'Receive / inspect'),
    ('Receive / inspect', 'Put away / ledger'), ('Put away / ledger', 'Order / wave plan'),
    ('Order / wave plan', 'Release / allocate'), ('Release / allocate', 'Pick / stage'),
    ('Pick / stage', 'Load / confirm'), ('Load / confirm', 'Dispatch / reconcile'),
]
AI = [
    ['Signed operator', 'Spring / scope + ACL', 'FastAPI / typed plan'],
    ['Audit / evidence', 'Approved read tools', 'Gemini / optional'],
    ['Recovery / approval', 'Verified state check', 'Domain command'],
]
AI_EDGES = [
    ('Signed operator', 'Spring / scope + ACL'), ('Spring / scope + ACL', 'FastAPI / typed plan'),
    ('FastAPI / typed plan', 'Gemini / optional'), ('Spring / scope + ACL', 'Approved read tools'),
    ('Approved read tools', 'Audit / evidence'), ('Audit / evidence', 'Recovery / approval'),
    ('Recovery / approval', 'Verified state check'), ('Verified state check', 'Domain command'),
]
OPERATIONS = [
    ['Console / jobs', 'Spring domain command', 'Automation simulator'],
    ['Scheduler attempts', 'PostgreSQL / outbox', 'Device acknowledgements'],
    ['Diagnostic evidence', 'Integrator / delivery', 'Approved receiver'],
]
OPERATIONS_EDGES = [
    ('Console / jobs', 'Scheduler attempts'), ('Scheduler attempts', 'Diagnostic evidence'),
    ('Spring domain command', 'PostgreSQL / outbox'), ('PostgreSQL / outbox', 'Integrator / delivery'),
    ('Integrator / delivery', 'Approved receiver'), ('Automation simulator', 'Device acknowledgements'),
]
ENTITY_GROUPS = {
    'erd-scope': [['tenant.tenant_master', 'tenant.company_master', 'facility.warehouse_master'],
                  ['iam.user_profile', 'iam.user_role', 'facility.warehouse_zone'],
                  ['iam.role_master', 'facility.location_master', 'master.item_master']],
    'erd-stock': [['master.item_master', 'inbound.purchase_order', 'inbound.purchase_order_line'],
                  ['facility.location_master', 'inventory.inventory_balance', 'inventory.inventory_lpn'],
                  ['inventory.inventory_transaction', 'inbound.asn', 'inbound.asn_line']],
    'erd-fulfillment': [['outbound.outbound_order', 'outbound.outbound_order_line', 'wave.wave_header'],
                        ['wave.allocation_result', 'wave.order_commitment', 'shipping.shipment_line'],
                        ['inventory.reservation', 'task.work_task', 'packing.carton'],
                        ['shipping.shipment', 'shipping.shipment_carton', 'picking.confirmation']],
    'erd-evidence': [['audit.audit_event', 'event.outbox_event', 'event.outbox_delivery'],
                     ['integration.message', 'integration.message_attempt', 'event.delivery_attempt'],
                     ['support.incident', 'support.investigation', 'support.evidence'],
                     ['recovery.request', 'recovery.approval', 'recovery.attempt']],
}


def chart(rows, edges):
    ncol = max(map(len, rows))
    frame_width = WIDTH - 18
    room = frame_width - 4
    w = (room - 20 * (ncol - 1)) / ncol
    h = 31
    step = 57
    drawing = Drawing(frame_width, len(rows) * step + 8)
    locations = {v: (2 + j * (w + 20), 9 + (len(rows) - i - 1) * step)
                 for i, row in enumerate(rows) for j, v in enumerate(row)}
    from math import atan2, cos, sin
    for start, end in edges:
        x1, y1 = locations[start]
        x2, y2 = locations[end]
        if abs(y1 - y2) < 1:
            a = (x1 + (w if x2 > x1 else 0), y1 + h / 2)
            b = (x2 + (0 if x2 > x1 else w), y2 + h / 2)
        else:
            a = (x1 + w / 2, y1 + (0 if y2 < y1 else h))
            b = (x2 + w / 2, y2 + (h if y2 < y1 else 0))
        direction = atan2(b[1] - a[1], b[0] - a[0])
        drawing.add(Line(*a, *b, strokeColor=BLUE, strokeWidth=.8))
        arrow = [*b]
        for angle in (direction + 2.55, direction - 2.55):
            arrow += [b[0] + 5 * cos(angle), b[1] + 5 * sin(angle)]
        drawing.add(Polygon(arrow, fillColor=BLUE, strokeColor=None))
    for label, (x, y) in locations.items():
        drawing.add(Rect(x, y, w, h, strokeColor=LINE, fillColor=PALE, strokeWidth=.75))
        drawing.add(String(x + w / 2, y + 12, label, textAnchor='middle', fontName=BOLD,
                           fillColor=INK, fontSize=7.5 if len(label) > 22 else 8.3))
    return drawing


def create_diagrams(schema, out):
    specs = {
        'system': (SYSTEM, SYSTEM_EDGES), 'delivery': (DELIVERY, DELIVERY_EDGES),
        'lifecycle': (LIFECYCLE, LIFECYCLE_EDGES), 'ai': (AI, AI_EDGES),
        'operations': (OPERATIONS, OPERATIONS_EDGES),
    }
    tables = set(schema['tables'])
    for name, rows in ENTITY_GROUPS.items():
        subset = {key for row in rows for key in row}
        missing = subset - tables
        if missing:
            raise ValueError(f'Unverified entities in {name}: {sorted(missing)}')
        links = {(row['table'], row['references']) for row in schema['constraints']
                 if row['kind'] == 'f' and row['table'] in subset and row['references'] in subset
                 and row['table'] != row['references']}
        specs[name] = (rows, sorted(links))
    out.mkdir(parents=True, exist_ok=True)
    diagrams = {}
    for name, (rows, edges) in specs.items():
        diagrams[name] = chart(rows, edges)
        renderSVG.drawToFile(diagrams[name], str(out / f'{name}.svg'))
        ids = {item: f'n{pos}' for pos, item in enumerate(key for row in rows for key in row)}
        lines = ['flowchart TB']
        lines += [f'    {identity}["{key}"]' for key, identity in ids.items()]
        lines += [f'    {ids[a]} --> {ids[b]}' for a, b in edges]
        (out / f'{name}.mmd').write_text('\n'.join(lines) + '\n', encoding='utf-8')
    evidence = ['# V79 schema evidence', '', 'Catalog metadata collected with a read-only PostgreSQL session.',
                '', f"{len(tables)} visible base tables, {len(schema['constraints'])} catalog constraints and {len(schema['indexes'])} indexes.",
                'Counts include migration history and partition-level metadata.', '', '## Tables by schema', '']
    for namespace, count in sorted(Counter(t.split('.')[0] for t in tables).items()):
        evidence.append(f'- {namespace} {count}')
    for key, rows in ENTITY_GROUPS.items():
        subset = {v for row in rows for v in row}
        evidence += ['', f'## {key}', '', 'A line joins a dependent table to its referenced table. Some connections go through bridge tables outside this view.', '']
        links = [c for c in schema['constraints'] if c['table'] in subset and c['kind'] == 'f']
        for c in links[:35]:
            evidence.append(f"- {c['table']} / {c['name']} / {c['type']}")
        evidence += ['', 'Selected index definitions', '']
        for idx in [i for i in schema['indexes'] if i['table'] in subset][:15]:
            evidence.append(f"- {idx['definition']}")
    (out / 'schema-evidence.md').write_text('\n'.join(evidence) + '\n', encoding='utf-8')
    return diagrams


def formatted(text, style='BodyTraining'):
    safe = escape(text)
    safe = re.sub(r'\[([^\]]+)\]\((https://[^ )]+)\)', r'<link color="#17569a" href="\2">\1</link>', safe)
    return Paragraph(safe, STYLES[style])


def render(source, target, diagrams, screenshots, revision):
    text = source.read_text(encoding='utf-8').splitlines()
    assert text[0].startswith('# ')
    title = text.pop(0)[2:]
    pdf = document(target, title, 'Technical submission')
    toc = TableOfContents()
    toc.levelStyles = [ParagraphStyle('Contents', fontName=REGULAR, fontSize=9, leading=14, leftIndent=0)]
    author = 'Prepared by Harsh Kumar'
    story = [para('WAREHOUSEOS', 'KickerTraining'), Spacer(1, 92), para(title, 'CoverTraining'),
             para('AI-powered Enterprise Warehouse Management System'),
             para(author, 'SmallTraining'), para('Repository evidence and synthetic verification', 'SmallTraining'),
             para(revision, 'SmallTraining'), PageBreak(), para('Contents', 'SectionTraining'), toc, PageBreak()]
    serial = figure = 0
    for line in text:
        if not line:
            continue
        if line.startswith('## '):
            serial += 1
            story.append(Section(line[3:], f'section-{serial}'))
        elif line.startswith('@figure '):
            key, caption = line[8:].split(' | ', 1)
            figure += 1
            caption = f'Figure {figure}. {caption}'
            if key in diagrams:
                story.append(KeepTogether([deepcopy(diagrams[key]), para(caption, 'FigureTraining')]))
            else:
                shot = screenshots / (key + '.png')
                if not shot.is_file():
                    raise ValueError(f'Missing reviewed figure: {shot}')
                story.append(image_block(shot, caption))
        else:
            story.append(formatted(line))
    pdf.multiBuild(story, onFirstPage=header_footer, onLaterPages=header_footer)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--schema', type=Path, required=True)
    parser.add_argument('--reviewed-screens', type=Path, required=True)
    parser.add_argument('--revision', required=True)
    args = parser.parse_args()
    output = REPO / 'output'
    schema = json.loads(args.schema.read_text(encoding='utf-8-sig'))
    diagrams = create_diagrams(schema, output / 'diagrams')
    destination = output / 'screenshots'
    destination.mkdir(exist_ok=True)
    sources = sorted((output / 'technical/sources').glob('*.md')) + sorted((output / 'demo/sources').glob('*.md'))
    assert len(sources) == 15
    screenshots = {'overview','items','receiving','inventory','wave-planner','picking','shipment-confirmed',
                   'copilot','workbench','support-evidence','recovery','automation','intelligence','jobs','deliveries'}
    for source in sources:
        screenshots.update(key for key in re.findall(r'^@figure ([^ ]+) \| ', source.read_text(encoding='utf-8'), re.M)
                           if key not in diagrams)
    for key in sorted(screenshots):
        shutil.copyfile(args.reviewed_screens / (key + '.png'), destination / (key + '.png'))
    for source in sources:
        render(source, source.parent.parent / (source.stem + '.pdf'), diagrams, destination, args.revision)
    print(f'{len(sources)} PDFs with {len(diagrams)} catalog and architecture diagrams.')


if __name__ == '__main__':
    main()
