"""以独立受限进程检查输入与声明的产物。不会解析或执行文档内的代码。"""
import csv
import json
import os
import stat
import sys
import zipfile
from pathlib import Path

from defusedxml.ElementTree import fromstring


def office(path, extension):
    with zipfile.ZipFile(path) as archive:
        entries = archive.infolist()
        if len(entries) > 2000 or sum(item.file_size for item in entries) > 64_000_000:
            raise ValueError("size")
        names = set()
        for entry in entries:
            name = entry.filename.lower()
            if (name.startswith("/") or ".." in name.split("/") or name in names or "\\" in name
                    or "vbaproject" in name or "/embeddings/" in name or "/externallinks/" in name
                    or entry.flag_bits & 1 or entry.file_size > 20_000_000
                    or entry.file_size > 300 * max(1, entry.compress_size)):
                raise ValueError("office")
            names.add(name)
            if name.endswith((".xml", ".rels")):
                root = fromstring(archive.read(entry))
                for node in root.iter():
                    if (node.attrib.get("TargetMode", "").lower() == "external"
                            or "macroenabled" in node.attrib.get("ContentType", "").lower()
                            or node.tag.endswith(("}instrText", "}fldSimple", "}f"))):
                        raise ValueError("active content")
        required = "word/document.xml" if extension == ".docx" else "xl/workbook.xml"
        if required not in names or "[content_types].xml" not in names:
            raise ValueError("format")


def document(path, name):
    info = path.lstat()
    if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size > 10_000_000:
        raise ValueError("file")
    extension = Path(name).suffix.lower()
    if extension in (".docx", ".xlsx"):
        office(path, extension)
    elif extension in (".png", ".jpg", ".jpeg"):
        from PIL import Image
        with Image.open(path) as image:
            if image.format != ("PNG" if extension == ".png" else "JPEG") or image.width * image.height > 20_000_000:
                raise ValueError("image")
            image.verify()
    elif extension == ".pdf":
        from pypdf import PdfReader
        pdf = PdfReader(path, strict=True)
        if pdf.is_encrypted or len(pdf.pages) > 200 or any(
                key in pdf.root_object for key in ("/OpenAction", "/AA", "/Names", "/AcroForm")):
            raise ValueError("pdf")
        found = False
        for page in pdf.pages:
            if "/AA" in page or "/Annots" in page:
                raise ValueError("pdf")
            if page.extract_text().strip():
                found = True
        if not found:
            raise ValueError("scan")
    elif extension in (".txt", ".md", ".csv", ".json"):
        text = path.read_text(encoding="utf-8-sig")
        if "\x00" in text:
            raise ValueError("binary")
        if extension == ".json":
            json.loads(text)
        if extension == ".csv":
            with path.open(encoding="utf-8-sig", newline="") as stream:
                for row in csv.reader(stream, strict=True):
                    if len(row) > 16_384:
                        raise ValueError("csv")
    else:
        raise ValueError("format")


def main():
    spec = json.loads(Path("/tmp/job.json").read_bytes())
    if sys.argv[1] == "input":
        for item in spec["inputs"]:
            document(Path("/tmp/input") / item["id"], item["name"])
    else:
        directory = Path("/tmp/output")
        if directory.is_symlink() or set(os.listdir(directory)) != set(spec["outputs"]):
            raise ValueError("manifest")
        for name in spec["outputs"]:
            document(directory / name, name)


if __name__ == "__main__":
    try:
        main()
    except Exception:
        sys.exit(1)
