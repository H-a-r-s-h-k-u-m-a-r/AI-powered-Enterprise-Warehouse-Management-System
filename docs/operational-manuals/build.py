"""Build the WarehouseOS training PDFs. Requires ReportLab in the Python environment."""

import argparse
from pathlib import Path
from xml.sax.saxutils import escape

import reportlab
from reportlab.graphics.shapes import Drawing, Line, Polygon
from reportlab.lib import colors
from reportlab.lib.enums import TA_RIGHT
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle, getSampleStyleSheet
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import (
    HRFlowable, Image, KeepTogether, PageBreak, Paragraph, SimpleDocTemplate,
    Spacer, Table, TableStyle,
)
from reportlab.platypus.tableofcontents import TableOfContents

from business import MANUALS as BUSINESS
from operations import MANUALS as OPERATIONS
from reference import MANUALS as REFERENCE

MANUALS = BUSINESS + OPERATIONS + REFERENCE
INK = colors.HexColor('#17283b')
BLUE = colors.HexColor('#17569a')
SLATE = colors.HexColor('#495d71')
LINE = colors.HexColor('#d9e2ec')
PALE = colors.HexColor('#eff5fb')
WIDTH = A4[0] - 100
FONT_DIR = Path(reportlab.__file__).with_name('fonts')
REGULAR = 'Training regular'
BOLD = 'Training bold'
pdfmetrics.registerFont(TTFont(REGULAR, str(FONT_DIR / 'Vera.ttf')))
pdfmetrics.registerFont(TTFont(BOLD, str(FONT_DIR / 'VeraBd.ttf')))
STYLES = getSampleStyleSheet()
STYLES.add(ParagraphStyle('BodyTraining', fontName=REGULAR, fontSize=9.3, leading=14,
                          textColor=INK, spaceAfter=7))
STYLES.add(ParagraphStyle('KickerTraining', fontName=BOLD, fontSize=9, leading=12,
                          textColor=BLUE, spaceAfter=12))
STYLES.add(ParagraphStyle('CoverTraining', fontName=BOLD, fontSize=34, leading=39,
                          textColor=INK, spaceAfter=16))
STYLES.add(ParagraphStyle('SectionTraining', fontName=BOLD, fontSize=19, leading=24,
                          textColor=INK, spaceBefore=8, spaceAfter=11, keepWithNext=True))
STYLES.add(ParagraphStyle('LabelTraining', fontName=BOLD, fontSize=10.3, leading=14,
                          textColor=BLUE, spaceBefore=8, spaceAfter=5, keepWithNext=True))
STYLES.add(ParagraphStyle('SmallTraining', fontName=REGULAR, fontSize=8.3, leading=11.5, textColor=SLATE, spaceAfter=4))
STYLES.add(ParagraphStyle('TableTraining', fontName=REGULAR, fontSize=8.3, leading=11, textColor=INK))
STYLES.add(ParagraphStyle('TableHeadTraining', fontName=BOLD, fontSize=8.3, leading=11,
                          textColor=BLUE))
STYLES.add(ParagraphStyle('FigureTraining', fontName=REGULAR, fontSize=8.2, leading=11, textColor=SLATE, alignment=TA_RIGHT,
                          spaceBefore=5, spaceAfter=8))


def para(text, style='BodyTraining'):
    return Paragraph(escape(text), STYLES[style])


class Section(Paragraph):
    def __init__(self, title, key):
        super().__init__(escape(title), STYLES['SectionTraining'])
        self.title = title
        self.key = key


class ManualPdf(SimpleDocTemplate):
    def afterFlowable(self, flowable):
        if isinstance(flowable, Section):
            self.canv.bookmarkPage(flowable.key)
            self.canv.addOutlineEntry(flowable.title, flowable.key, level=0, closed=False)
            self.notify('TOCEntry', (0, flowable.title, self.page, flowable.key))


def header_footer(canvas, pdf):
    width, height = A4
    canvas.setTitle(pdf.title)
    canvas.setAuthor('Harsh Kumar')
    canvas.setStrokeColor(LINE)
    canvas.setLineWidth(.7)
    canvas.line(50, 41, width - 50, 41)
    canvas.setFillColor(SLATE)
    canvas.setFont(REGULAR, 8)
    canvas.drawString(50, 27, 'WarehouseOS  /  ' + pdf.subject)
    canvas.drawRightString(width - 50, 27, str(pdf.page))
    if pdf.page > 1:
        canvas.setFillColor(BLUE)
        canvas.setFont(BOLD, 8)
        canvas.drawString(50, height - 33, 'WAREHOUSEOS')
        canvas.setFillColor(SLATE)
        canvas.drawRightString(width - 50, height - 33, pdf.title)
        canvas.line(50, height - 42, width - 50, height - 42)


def grid(headers, rows, fractions):
    table = Table([[para(h, 'TableHeadTraining') for h in headers]] +
                  [[para(text, 'TableTraining') for text in row] for row in rows],
                  [WIDTH * f for f in fractions], repeatRows=1, hAlign='LEFT')
    table.setStyle(TableStyle([
        ('BACKGROUND', (0, 0), (-1, 0), PALE),
        ('ROWBACKGROUNDS', (0, 1), (-1, -1), [colors.white, colors.HexColor('#f8fafc')]),
        ('LINEBELOW', (0, 0), (-1, 0), .75, LINE),
        ('VALIGN', (0, 0), (-1, -1), 'TOP'),
        ('LEFTPADDING', (0, 0), (-1, -1), 8), ('RIGHTPADDING', (0, 0), (-1, -1), 8),
        ('TOPPADDING', (0, 0), (-1, -1), 7), ('BOTTOMPADDING', (0, 0), (-1, -1), 7),
    ]))
    return table


def flow_diagram(nodes):
    rows = []
    for index, node in enumerate(nodes):
        if index:
            arrow = Drawing(15, 11)
            arrow.add(Line(7.5, 10, 7.5, 3, strokeColor=BLUE, strokeWidth=1))
            arrow.add(Polygon([4, 4, 11, 4, 7.5, 0], fillColor=BLUE, strokeColor=None))
            rows.append([arrow])
        rows.append([para(node, 'TableHeadTraining')])
    flow = Table(rows, colWidths=[WIDTH], hAlign='LEFT')
    flow.setStyle(TableStyle([
        ('ROWBACKGROUNDS', (0, 0), (-1, -1), [PALE, colors.white]),
        ('LINEBELOW', (0, 0), (-1, -1), .65, colors.white),
        ('LEFTPADDING', (0, 0), (-1, -1), 12),
        ('TOPPADDING', (0, 0), (-1, -1), 4), ('BOTTOMPADDING', (0, 0), (-1, -1), 4),
    ]))
    return flow


def linked_pdf(filename, title):
    return Paragraph(f'<link href="{filename}" color="#17569a">{escape(title)}</link>',
                     STYLES['BodyTraining'])


def image_block(path, caption):
    image = Image(str(path), kind='proportional', width=WIDTH, height=275)
    image.hAlign = 'LEFT'
    return KeepTogether([image, para(caption, 'FigureTraining')])


def document(path, title, key):
    return ManualPdf(str(path), pagesize=A4, leftMargin=50, rightMargin=50, topMargin=59,
                     bottomMargin=54, title=title, subject=key, author='Harsh Kumar', pageCompression=1)


def build_manual(entry, path, revision, preparation_date, screens):
    filename, key, title, audience, source, purpose, rights, prerequisites, flow, procedures, exercise, glossary = entry
    pdf = document(path / filename, title, key)
    cover = [para('WAREHOUSEOS', 'KickerTraining'), Spacer(1, 95),
             para('STANDARD OPERATING PROCEDURE', 'KickerTraining'), para(title, 'CoverTraining'),
             HRFlowable(width='100%', color=LINE, thickness=.75, spaceAfter=15), para(purpose),
             Spacer(1, 19), grid(('Document control', 'Value'), [
                 ('Document ID / version', key + ' / 1.0'), ('Classification', 'User training'),
                 ('Application revision', revision), ('Prepared by', 'Harsh Kumar'), ('Prepared on', preparation_date),
                 ('Audience', audience), ('Revision record', '1.0 - first training edition'),
             ], (.31, .69)), Spacer(1, 10), linked_pdf('Documentation_Index.pdf', 'Open documentation index')]

    toc = TableOfContents()
    toc.levelStyles = [ParagraphStyle('TrainingContents', fontName=REGULAR, fontSize=10.5, leading=17, textColor=INK,
                                      spaceAfter=6, firstLineIndent=0, leftIndent=0)]
    story = [*cover, PageBreak(), para('Contents', 'SectionTraining'), toc, Spacer(1, 20),
             para('Source references', 'LabelTraining'), para(source),
             linked_pdf('Role_and_Permission_Matrix.pdf', 'Role and Permission Matrix'),
             linked_pdf('Application_Support_Runbook.pdf', 'Application Support Runbook'), PageBreak(),
             Section('Getting started', 'start'), para(purpose), para('Roles and permissions', 'LabelTraining'),
             grid(('Role or grant', 'Scope and permitted work'), rights, (.34, .66)),
             para('Prerequisites', 'LabelTraining')]
    story.extend(para('• ' + item) for item in prerequisites)
    story.extend([para('Process flow', 'LabelTraining'),
                  flow_diagram([f'{index:02d}  {node}' for index, node in enumerate(flow, 1)]),
                  Spacer(1, 7), para('If a check fails, pause at the current step and follow its exception handling.', 'SmallTraining')])

    figure_index = 0
    for index, procedure in enumerate(procedures, 1):
        name, permission, navigation, fields, steps, outcome, impact, error, figures = procedure
        related = index - 1 if index > 1 else index + 1
        references = '<link href="#start" color="#17569a">Manual prerequisites and roles</link>'
        if related <= len(procedures):
            title = escape(procedures[related - 1][0])
            references += f' &nbsp;·&nbsp; Related procedure <link href="#procedure-{related}" color="#17569a">{title}</link>'
        story.extend([PageBreak(), para(f'{key}.{index:02d}', 'KickerTraining'), Section(name, f'procedure-{index}'),
                      para('Applicable roles and required permissions', 'LabelTraining'), para(permission),
                      para('Prerequisites and related procedures', 'LabelTraining'),
                      Paragraph(references, STYLES['SmallTraining']),
                      para('Navigation', 'LabelTraining'), para(navigation),
                      para('Fields and validation', 'LabelTraining'),
                      grid(('Field', 'Purpose', 'Input and example', 'Validation'), fields, (.20, .22, .26, .32)),
                      para('Procedure', 'LabelTraining')])
        story.extend(para(f'{step_number}. {step}') for step_number, step in enumerate(steps, 1))
        for label, value in (('Expected result and status', outcome), ('System and inventory impact', impact),
                             ('Common errors and troubleshooting', error)):
            story.extend([para(label, 'LabelTraining'), para(value)])
        if figures:
            paths = [(screens / (figure + '.png'), caption) for figure, caption in figures]
            if any(image_path.is_file() for image_path, _ in paths):
                story.extend([PageBreak(), Section('Screen reference - ' + name, f'figures-{index}')])
            for image_path, caption in paths:
                if image_path.is_file():
                    figure_index += 1
                    story.append(image_block(image_path, f'Figure {figure_index}. {caption}'))
                else:
                    story.append(para('Capture pending for ' + caption, 'SmallTraining'))

    prompt, result = exercise
    story.extend([PageBreak(), Section('Practice and verification', 'practice'), para(prompt),
                  para('Expected practice outcome', 'LabelTraining'), para(result),
                  para('Glossary', 'LabelTraining'), grid(('Term', 'Meaning'), glossary, (.28, .72)),
                  Spacer(1, 12), linked_pdf('Documentation_Index.pdf', 'Return to the documentation index')])
    pdf.multiBuild(story, onFirstPage=header_footer, onLaterPages=header_footer)


def build_index(path, revision, preparation_date):
    pdf = document(path / 'Documentation_Index.pdf', 'Operational Documentation Index', 'SOP library')
    story = [para('WAREHOUSEOS', 'KickerTraining'), Spacer(1, 75), para('Operational Documentation Index', 'CoverTraining'),
             para('Role-based standard operating procedures for WarehouseOS.'),
             para(f'Edition 1.0 / {revision} / {preparation_date} / Prepared by Harsh Kumar', 'SmallTraining'),
             Spacer(1, 15), para('How to use this library', 'LabelTraining'),
             para('Open the manual for your role. Start with Getting started, check permissions, then use the procedure and expected result. Keep the PDFs together so the manual links can resolve.'),
             para('Use an isolated synthetic training warehouse. Ask your supervisor for the correct tenant, warehouse and training-only grant before taking on a practice exercise.'),
             PageBreak(), Section('Manual directory', 'directory')]
    for filename, key, title, audience, *_ in MANUALS:
        story.append(KeepTogether([linked_pdf(filename, key + '  ' + title), para(audience, 'SmallTraining')]))
    pdf.build(story, onFirstPage=header_footer, onLaterPages=header_footer)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--screens', type=Path, required=True)
    parser.add_argument('--revision', required=True)
    parser.add_argument('--date', required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    for entry in MANUALS:
        build_manual(entry, args.output, args.revision, args.date, args.screens)
    build_index(args.output, args.revision, args.date)
    print(f'Built {len(MANUALS) + 1} PDFs.')


if __name__ == '__main__':
    main()
