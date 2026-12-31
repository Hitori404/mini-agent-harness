"""只在隔离测试容器中运行，使用合成样本测试实际分析入口和独立阅读器。"""
import csv
import io
import json
import os
import subprocess
import zipfile
from pathlib import Path

import openpyxl
from docx import Document
from PIL import Image
from pypdf import PdfReader

assert os.getuid() == 65534 and not Path("/var/run/docker.sock").exists()
os.chdir("/tmp/output")
Path("/tmp/input").mkdir(exist_ok=True)
sample = openpyxl.Workbook()
sample.active.append(["月份", "销售额"])
sample.active.append(["一月", 10])
sample.active.append(["一月", 5])
sample.active.append(["二月", 17])
input_file = Path("/tmp/input/sales")
sample.save(input_file)
code = """
import os, json, socket, csv
from pathlib import Path
import pandas as pd
import numpy as np
import matplotlib.pyplot as plt
from PIL import Image
from docx import Document
from reportlab.pdfgen import canvas
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.cidfonts import UnicodeCIDFont
try:
    socket.socket()
except PermissionError:
    pass
else:
    raise RuntimeError("network")
assert not any(key.startswith(("AGENT_", "MYSQL_", "DOCKER_")) for key in os.environ)
df = pd.read_excel(inputs["sales"], engine="openpyxl")
month = df.groupby("月份", sort=False)["销售额"].sum()
assert np.array_equal(month.to_numpy(), [15, 17])
month.to_excel("月报.xlsx")
plt.rcParams["font.sans-serif"] = ["Noto Sans CJK JP"]
fig, ax = plt.subplots(figsize=(6,4), dpi=100)
ax.bar(month.index, month.values, label="销售额")
ax.set_title("销售月报")
ax.legend()
fig.savefig("图表.png")
Image.open("图表.png").convert("RGB").save("图表.jpg")
doc = Document()
doc.add_heading("销售月报", 0)
doc.add_paragraph("一月为 15，二月为 17")
doc.add_picture("图表.png")
doc.save("月报.docx")
pdfmetrics.registerFont(UnicodeCIDFont("STSong-Light"))
report = canvas.Canvas("月报.pdf")
report.setFont("STSong-Light", 16)
report.drawString(40, 720, "销售月报 一月为 15，二月为 17")
report.save()
values = ["五月", '带"引号"', None, "甲\\n乙"]
for name in ("内容.txt", "内容.md", "内容.json"):
    Path(name).write_text(json.dumps(values, ensure_ascii=False), encoding="utf-8")
with open("内容.csv", "w", encoding="utf-8", newline="") as stream:
    csv.writer(stream).writerow(values)
"""
outputs = ["月报.xlsx", "月报.docx", "月报.pdf", "图表.png", "图表.jpg"]
outputs += ["内容.txt", "内容.md", "内容.json", "内容.csv"]
job = dict(code=code, inputs=[dict(id="sales", name="sales.xlsx")], outputs=outputs)
Path("/tmp/job.json").write_text(json.dumps(job))


def invoke(name, *args):
    proc = subprocess.run(["/usr/local/bin/python", "-IB", "/opt/analysis/" + name + ".py", *args], timeout=60)
    return proc.returncode


assert invoke("validate", "input") == 0
assert invoke("runner") == 0, "runner"
assert invoke("validate", "output") == 0, "output"
assert openpyxl.load_workbook("月报.xlsx").active["B2"].value == 15
assert "一月为 15" in Document("月报.docx").paragraphs[1].text
assert "销售月报" in PdfReader("月报.pdf").pages[0].extract_text()
for name in outputs[3:5]:
    assert Image.open(name).size == (600, 400)
values = ["五月", '带"引号"', None, "甲\n乙"]
for name in outputs[5:8]:
    assert json.loads(Path(name).read_text()) == values
with open("内容.csv", encoding="utf-8", newline="") as stream:
    assert next(csv.reader(stream)) == ["五月", '带"引号"', "", "甲\n乙"]
print("D01 D02 D03 OK")
Path("额外.txt").write_text("未声明")
assert invoke("validate", "output") != 0
scan = io.BytesIO()
Image.new("RGB", (24, 24)).save(scan, "PDF")
for name, data in [("扫描.pdf", scan.getvalue()), ("损坏.pdf", b"%PDF-"), ("损坏.xlsx", b"invalid"),
                   ("外链.docx", b'<Relationships><r TargetMode="External"/></Relationships>'),
                   ("宏.docx", b"macro"), ("过度展开.docx", b"0" * 3_000_000)]:
    if name.endswith("docx"):
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
            archive.writestr("word/document.xml", "<document/>")
            archive.writestr("[Content_Types].xml", "<types/>")
            archive.writestr("word/vbaProject.bin" if data == b"macro" else "_rels/.rels", data)
        data = buffer.getvalue()
    input_file.write_bytes(data)
    job["inputs"][0]["name"] = name
    Path("/tmp/job.json").write_text(json.dumps(job))
    assert invoke("validate", "input") != 0
print("D04 P05 negative samples OK")
