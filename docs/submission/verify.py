"""Structural and render checks for the UTF-8 WarehouseOS submission."""

import argparse
from pathlib import Path
import re
import subprocess
from xml.etree import ElementTree
from zipfile import ZipFile

from PIL import Image, ImageDraw
from pypdf import PdfReader
import reportlab
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

REPO = Path(__file__).resolve().parents[2]
OUTPUT = REPO / 'output'
PRESENTATION = 'WarehouseOS_Hackathon_Presentation'
NAMESPACES = {'a': 'http://schemas.openxmlformats.org/drawingml/2006/main',
              'p': 'http://schemas.openxmlformats.org/presentationml/2006/main'}


def verify_slides(directory):
    pictures = sorted(directory.glob('slide-*.png'))
    assert len(pictures) == 20
    path = OUTPUT / 'presentation' / (PRESENTATION + '.pdf')
    fonts = Path(reportlab.__file__).with_name('fonts')
    pdfmetrics.registerFont(TTFont('SlideSearch', str(fonts / 'Vera.ttf')))
    pdf = canvas.Canvas(str(path), pagesize=(960, 540))
    pdf.setTitle('WarehouseOS Hackathon Presentation')
    pdf.setAuthor('Harsh Kumar')
    with ZipFile(path.with_suffix('.pptx')) as package:
        assert package.testzip() is None
        names = package.namelist()
        assert sum(bool(re.fullmatch(r'ppt/slides/slide\d+\.xml', n)) for n in names) == 20
        notes = [n for n in names if re.fullmatch(r'ppt/notesSlides/notesSlide\d+\.xml', n)]
        assert len(notes) == 20
        assert all(len(package.read(n)) > 500 for n in notes)
        for index, picture in enumerate(pictures, 1):
            pdf.drawImage(str(picture), 0, 0, 960, 540)
            root = ElementTree.fromstring(package.read(f'ppt/slides/slide{index}.xml'))
            pdf.saveState()
            for item in root.findall('.//p:sp', NAMESPACES):
                offset = item.find('p:spPr/a:xfrm/a:off', NAMESPACES)
                if offset is None:
                    continue
                text = ' '.join(child.text or '' for child in item.findall('.//a:t', NAMESPACES))
                if not text:
                    continue
                layer = pdf.beginText(int(offset.attrib['x']) / 12700, 530 - int(offset.attrib['y']) / 12700)
                layer.setFont('SlideSearch', 12)
                layer.setTextRenderMode(3)
                layer.textLine(text)
                pdf.drawText(layer)
            pdf.restoreState()
            if index == 18:
                pdf.linkURL('https://cilantro-apple-cardinal.ngrok-free.dev', (72, 322, 378, 368))
                pdf.linkURL('https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System',
                            (72, 132, 378, 187))
            pdf.showPage()
    pdf.save()
    assert 'WarehouseOS' in PdfReader(path).pages[0].extract_text()


def inspect(path, pdftoppm, rendered):
    reader = PdfReader(path)
    all_text = []
    links = 0
    for page in reader.pages:
        width, height = [float(getattr(page.mediabox, key)) for key in ('width', 'height')]
        if path.parent.name != 'presentation':
            assert abs(width - 595.28) < .02 and abs(height - 841.89) < .02, path
            words = page.extract_text()
            assert len(words.strip()) > 30, path
            all_text.append(words)
        links += len(page.get('/Annots', []))
    if path.parent.name != 'presentation' and path.stem != 'Documentation_Index':
        assert reader.outline and links, path
    if path.stem == 'Documentation_Index':
        assert links == 18 and reader.outline, path
    assert 'Capture pending for ' not in '\n'.join(all_text), path
    prefix = rendered / path.stem
    subprocess.run([pdftoppm, '-r', '56', '-png', str(path), str(prefix)], check=True)
    pictures = sorted(rendered.glob(path.stem + '-*.png'))
    assert len(pictures) == len(reader.pages), path
    return len(pictures), pictures, links


def contact_sheet(pictures, label, target):
    columns = 5
    width, height = 167, 220
    rows = (len(pictures) + columns - 1) // columns
    sheet = Image.new('RGB', (columns * width, rows * height + 23), '#e8eef5')
    annotation = ImageDraw.Draw(sheet)
    annotation.text((8, 6), label, fill='#17283b')
    for index, item in enumerate(pictures):
        thumbnail = Image.open(item).convert('RGB')
        thumbnail.thumbnail((width - 11, height - 22))
        x = (index % columns) * width
        y = (index // columns) * height + 23
        sheet.paste(thumbnail, (x + (width - thumbnail.width) // 2, y))
        annotation.text((x + 7, y + height - 18), f'{item.stem.rsplit("-", 1)[-1]}', fill='#17283b')
    sheet.save(target)


def build_package():
    allowed_folders = ('pdf', 'technical', 'demo', 'diagrams', 'screenshots', 'presentation', 'test-evidence')
    included = [entry for folder in allowed_folders for entry in (OUTPUT / folder).rglob('*')
                if entry.is_file() and entry.suffix.lower() in ('.pdf', '.pptx', '.png', '.svg', '.mmd', '.md')]
    included += [OUTPUT / 'SUBMISSION_INDEX.md']
    extras = ['FINAL_RELEASE_REPORT.md', 'DOCUMENTATION_STATUS.md', 'docs/container-security.md',
              'docs/uat-backlog.md', 'docs/deployment.md', 'docs/demo-guide.md', 'docs/architecture.md',
              'docs/production-operations.md', 'docs/operational-manuals/README.md', 'docs/operational-manuals/build.py',
              'docs/operational-manuals/business.py', 'docs/operational-manuals/operations.py',
              'docs/operational-manuals/reference.py', 'docs/submission/README.md', 'docs/submission/build.py',
              'docs/submission/slides.mjs', 'docs/submission/verify.py']
    path = OUTPUT / 'WarehouseOS_Hackathon_Submission.zip'
    from zipfile import ZIP_DEFLATED
    with ZipFile(path, 'w', compression=ZIP_DEFLATED, compresslevel=7) as archive:
        for source in sorted(included) + [REPO / name for name in extras]:
            archive.write(source, source.relative_to(REPO).as_posix())
    with ZipFile(path) as archive:
        assert archive.testzip() is None
        names = archive.namelist()
        assert len(names) == len(set(names)) and sum(name.endswith('.pdf') for name in names) == 35
    print(f'{len(names)} permitted files in the verified ZIP, {path.stat().st_size:,} bytes.')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--slides', type=Path, required=True)
    parser.add_argument('--rendered', type=Path, required=True)
    parser.add_argument('--poppler', required=True)
    parser.add_argument('--zip', action='store_true')
    args = parser.parse_args()
    args.rendered.mkdir(parents=True, exist_ok=True)
    verify_slides(args.slides)
    for group, expected in [('pdf', 19), ('technical', 13), ('demo', 2), ('presentation', 1)]:
        total = 0
        files = sorted((OUTPUT / group).glob('*.pdf'))
        assert len(files) == expected
        for doc in files:
            count, pictures, links = inspect(doc, args.poppler, args.rendered)
            total += count
            contact_sheet(pictures, doc.stem, args.rendered / (doc.stem + '.contact.png'))
            print(f'{group}/{doc.name} | {count} pages | {links} links')
        print(f'{group} total | {len(files)} files | {total} pages')
    if args.zip:
        build_package()


if __name__ == '__main__':
    main()
